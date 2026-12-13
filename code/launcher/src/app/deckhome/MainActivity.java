package app.deckhome;

import android.app.Activity;
import android.app.admin.DevicePolicyManager;
import android.os.PowerManager;
import android.os.BatteryManager;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.provider.Settings;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.SupplicantState;
import android.os.SystemClock;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Handler;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.VideoView;
import android.media.MediaPlayer;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Home-screen app that shows the Macro Deck web client full-screen.
 * Escape hatch: tap the top-left corner 5 times within 3 seconds to open the
 * phone's original launcher.
 */
public class MainActivity extends Activity {

    static final String DECK_URL = "http://192.168.1.10:8193/";
    static final String DECK_HOST = "192.168.1.10";
    static final long RETRY_MS = 5000;

    /** Screen goes off once Macro Deck has been unreachable this long (and nobody touched the phone). */
    static final long OFF_AFTER_MS = 30 * 1000L;
    static final long PROBE_MS = 10 * 1000L;

    private static volatile long lastDeckSeen = SystemClock.elapsedRealtime();
    private static volatile long lastUserActivity = SystemClock.elapsedRealtime();
    private static volatile boolean weTurnedScreenOff = false;
    private static volatile MainActivity current;
    private static Thread watchdog;
    private static PowerManager.WakeLock cpuLock;
    private static WifiManager.WifiLock wifiLock;
    /** Wi-Fi watchdog: Android 6 stops scanning ~15 min after a drop while the screen is off,
     *  so a router blip left the phone offline until someone touched it. */
    private static volatile long wifiDownSince = 0;
    private static volatile long lastWifiKick = 0;
    private static volatile long lastWifiToggle = 0;

    private WebView web;
    private VideoView saver;
    private FrameLayout root;
    /** Idle-session id the laptop sent with the current/last "show"; a touch dismisses that session. */
    static volatile String saverSession = null;
    static volatile String dismissedSession = null;
    static volatile boolean saverShowing = false;
    /** Last "show" from the laptop (it repeats every 60 s while idle); no repeat for this long = hide. */
    static volatile long saverLastOn = 0;
    static final long SAVER_STALE_MS = 150 * 1000L;
    /** Main-thread heartbeat: if the UI thread stops answering for this long, restart the app. */
    static volatile long uiAlive = SystemClock.elapsedRealtime();
    static final long UI_HANG_MS = 30 * 1000L;
    private static final Handler mainHandler = new Handler(android.os.Looper.getMainLooper());
    private static Context appCtx;

    /** Small event log in the app's files dir (GET :8194/log), so a stuck phone can be diagnosed later. */
    static synchronized void event(String msg) {
        if (appCtx == null) return;
        try {
            File f = new File(appCtx.getFilesDir(), "events.log");
            if (f.length() > 64 * 1024) {
                File old = new File(appCtx.getFilesDir(), "events.old.log");
                old.delete(); f.renameTo(old);
            }
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date())
                    + "  " + msg + "\n");
            w.close();
        } catch (Exception ignored) { }
    }

    static String readEvents() {
        if (appCtx == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String n : new String[] { "events.old.log", "events.log" }) {
            File f = new File(appCtx.getFilesDir(), n);
            if (!f.exists()) continue;
            try {
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                byte[] b = new byte[(int) f.length()]; int off = 0, r;
                while (off < b.length && (r = in.read(b, off, b.length - off)) > 0) off += r;
                in.close(); sb.append(new String(b, 0, off, "UTF-8"));
            } catch (Exception ignored) { }
        }
        return sb.toString();
    }
    private final Handler handler = new Handler();
    private boolean showingError = false;

    private boolean swallowGesture = false;
    private int cornerTaps = 0;
    private long firstCornerTap = 0;

    private final Runnable retry = new Runnable() {
        @Override public void run() {
            if (showingError) {
                showingError = false;
                web.loadUrl(DECK_URL);
            }
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);

        WebView.setWebContentsDebuggingEnabled(true); // inspect over adb only (chrome://inspect)
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.addJavascriptInterface(new DeckBridge(), "DeckHome");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return false; // keep everything inside the WebView
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) showOffline();
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onReceivedError(WebView v, int code, String desc, String url) {
                if (url != null && url.startsWith(DECK_URL.substring(0, DECK_URL.length() - 1))) showOffline();
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (url != null && url.startsWith(DECK_URL)) {
                    v.evaluateJavascript(USAGE_LABEL_JS, null);
                    v.evaluateJavascript(BIG_GRAPHS_JS, null);
                    v.evaluateJavascript(LABEL_FIX_JS, null);
                    v.evaluateJavascript(FOLDER_TIMER_JS, null);
                    String h = usageHealthJs();
                    if (h != null) v.evaluateJavascript(h, null);
                }
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (u != null && DECK_HOST.equals(u.getHost()) && u.getPath() != null
                        && MAIN_JS.matcher(u.getPath()).matches()) {
                    try { return patchedMainJs(u.toString()); } catch (Exception e) { return null; }
                }
                return null;
            }

            @Override
            public void onReceivedSslError(WebView v, SslErrorHandler h, SslError e) {
                h.cancel();
            }
        });

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        current = this;
        startWatchdog();
        SaverServer.start(this);
        if (state != null) web.restoreState(state);
        if (web.getUrl() == null) web.loadUrl(DECK_URL);
    }

    /**
     * Macro Deck sizes grid cells as squares, which leaves bars on a wide screen.
     * Serve the web client's main bundle with computeCellDimensions patched so
     * cells stretch to fill both axes. If the code changes in an update and the
     * pattern no longer matches, the bundle is served unchanged.
     */
    private static final Pattern MAIN_JS = Pattern.compile("^/main-[0-9a-f]+\\.js$");
    private static final Pattern SQUARE_CELLS = Pattern.compile(
            "var cellSize = Math\\.max\\(0, Math\\.min\\(cellFromWidth, cellFromHeight\\)\\);\\s*"
                    + "return \\{\\s*cellWidth: cellSize,\\s*cellHeight: cellSize,");
    private static final String FILL_CELLS =
            "var cellSize = Math.max(0, Math.min(cellFromWidth, cellFromHeight)); var __g = cellSize * ratio;"
                    + " return { cellWidth: Math.max(0, (availableWidth - (cols + 1) * __g) / cols),"
                    + " cellHeight: Math.max(0, (availableHeight - (rows + 1) * __g) / rows),";

    /**
     * Claude usage tile. The laptop (wallpaper switcher) reports every 10 s, via GET :8194/usage, the
     * freshest real numbers it has: Claude Code's cache in ~/.claude.json, or its own 0-token
     * `claude -p /usage` run when that cache is older than 150 s (never during games/fullscreen).
     * Those numbers are written onto the tile (percent text + bar) whenever the plugin lags behind.
     * The plugin's own "Updated <age> ago" line is blanked (it is the time since the percent last
     * changed); an amber line at the bottom of the tile warns when:
     *   - the real data is older than 170 s (e.g. right after a long game),
     *   - no report for 60 s (switcher on the laptop not running).
     */
    static final String USAGE_LABEL_JS = "(function(){if(window.__usageLbl)return;window.__usageLbl=1;window.__uLoad=Date.now();"
            + "var OK='',re=/^(Updated .+ ago|Refreshing.*)$/;"
            + "function fmt(s){return s<120?Math.round(s)+'s':Math.floor(s/60)+'m';}"
            + "function num(sel){var e=document.querySelector('[data-node-id$=\"'+sel+'\"]');if(!e)return null;"
            + "var m=/([0-9]+)/.exec(e.textContent||'');return m?+m[1]:null;}"
            + "function status(){var h=window.__usageHealth,now=Date.now();"
            + "if(!h)return now-window.__uLoad>60000?'Usage monitor offline':OK;"
            + "var since=(now-h.at)/1000;if(since>60)return 'Usage monitor offline · '+fmt(since);"
            + "var age=h.age+since;if(age>170){window.__mm=0;return 'Usage stale · fetched '+fmt(age)+' ago';}"
            // fresh real numbers win: write them onto the tile (text + bar) when the plugin lags behind
            + "if(num('hw-five-hour-percent')!==h.five)setPct('five-hour',h.five);"
            + "if(num('hw-seven-day-percent')!==h.seven)setPct('seven-day',h.seven);"
            + "return OK;}"
            + "function setPct(k,v){var e=document.querySelector('[data-node-id$=\"hw-'+k+'-percent\"]');if(!e)return;"
            + "var t=null;for(var i=0;i<e.childNodes.length;i++)if(e.childNodes[i].nodeType===3){t=e.childNodes[i];break;}"
            + "if(t)t.nodeValue=v+'%';else e.textContent=v+'%';"
            + "var b=document.querySelector('[data-node-id$=\"hw-'+k+'-bar\"] .widget-range-bar-fill');"
            + "if(b)b.style.width=Math.max(0,Math.min(100,v))+'%';}"
            // own warning line at the bottom of the usage tile (the plugin's own line comes and goes)
            + "function render(){var u=document.querySelector('[data-node-id^=\"usage.\"]');if(!u)return;"
            + "var tile=u.closest('.deck-grid-tile-content')||u.parentElement;if(!tile)return;"
            + "var w=tile.querySelector('.__uWarn');if(!w){w=document.createElement('div');w.className='__uWarn';"
            + "w.style.cssText='position:absolute;left:0;right:0;bottom:3px;text-align:center;color:#f5a524;"
            + "font-size:13px;font-weight:600;pointer-events:none;z-index:5;white-space:nowrap';"
            + "if(getComputedStyle(tile).position==='static')tile.style.position='relative';tile.appendChild(w);}"
            + "var s=status(),t=s?'⚠ '+s:'';if(w.textContent!==t)w.textContent=t;}"
            + "window.__usageRender=render;"
            // blank the plugin's misleading "Updated <age> ago" / "Refreshing..." line
            + "function fix(n){if(re.test((n.nodeValue||'').trim()))n.nodeValue=' ';}"
            + "function walk(r){if(r.nodeType===3){fix(r);return;}"
            + "var w=document.createTreeWalker(r,NodeFilter.SHOW_TEXT,null,false),t;while(t=w.nextNode())fix(t);}"
            + "walk(document.body);new MutationObserver(function(ms){ms.forEach(function(m){"
            + "if(m.type==='characterData')fix(m.target);else m.addedNodes.forEach(walk);});})"
            + ".observe(document.body,{subtree:true,childList:true,characterData:true});setInterval(render,1000);render();})();";

    /**
     * Plugin label text missing (2026-12-09): if the page loads before a plugin has finished
     * starting (~6 s after Macro Deck starts), its tiles show raw keys such as
     * "[[plugin:com.sagiv1011.claude-usage-meter:Widget....]]" until the page is reloaded.
     * After 10 s on the page and 5 s of seeing such text, reload. At most once a minute and
     * 3 times in 10 min (sessionStorage survives the reload). A reload drops the deck on the
     * start folder (no-headphones layout) and does not fire Client Connected, so the laptop's
     * switcher is asked (via the /usage reply) to fire it, which reruns the headphones check.
     */
    static final String LABEL_FIX_JS = "(function(){if(window.__lblFix)return;window.__lblFix=1;var t0=Date.now(),bad=0;"
            + "setInterval(function(){var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null,false),n,hit=null;"
            + "while(n=w.nextNode()){if((n.nodeValue||'').indexOf('[[plugin:')>=0){hit=n.nodeValue.trim();break;}}"
            + "if(!hit){bad=0;return;}if(++bad<5||Date.now()-t0<10000)return;"
            + "var s=sessionStorage,now=Date.now(),last=+(s.getItem('__lblAt')||0),cnt=+(s.getItem('__lblN')||0);"
            + "if(now-last>600000)cnt=0;if(now-last<60000||cnt>=3)return;"
            + "s.setItem('__lblAt',now);s.setItem('__lblN',cnt+1);"
            + "try{DeckHome.labelsBroken(hit.substring(0,60));}catch(e){}location.reload();},1000);})();";

    static volatile long recheckAt = 0;   // elapsedRealtime of the last label-fix reload, 0 = none pending

    /**
     * Folder timer (user, 2026-12-13). No touch for 30 s on any folder other than the info
     * layout ("Home" / "Home (no headphones)") -> back to the Home folder last shown. While a
     * game runs (the laptop's switcher sends GET /game?on=1 every few seconds) the Gaming
     * folder is the one to return to, including from Home after the user pressed Back.
     * Navigation goes through the web client's own DeckState (exposed by patchedMainJs), so
     * Macro Deck hears about it as a normal folder change and go-back keeps working.
     */
    static final String DECK_STATE = "this.deck = new DeckState();";
    static final long FOLDER_IDLE_MS = 30000;
    static final String FOLDER_TIMER_JS = "(function(){if(window.__fTimer)return;window.__fTimer=1;"
            + "var touch=Date.now(),cur=null,since=Date.now(),lastHome=null,warned=0;"
            + "function t(){touch=Date.now();}"
            + "['touchstart','mousedown','pointerdown'].forEach(function(e){document.addEventListener(e,t,true);});"
            + "function byName(fs,n){for(var i=0;i<fs.length;i++)if(fs[i].name===n)return fs[i].id;return null;}"
            + "setInterval(function(){var d=window.__mdDeck;if(!d){if(!warned++)try{DeckHome.folderTimer('no deck state, timer off');}catch(e){}return;}"
            + "var fs=d.folders.get()||[],id=d.location.get().folderId;if(!id)return;var now=Date.now();"
            + "if(id!==cur){cur=id;since=now;}"
            + "var homes=[byName(fs,'Home'),byName(fs,'Home (no headphones)')],gaming=byName(fs,'Gaming');"
            + "if(homes.indexOf(id)>=0)lastHome=id;"
            + "var game=false;try{game=DeckHome.gameOn();}catch(e){}"
            + "if(game&&gaming?id===gaming:homes.indexOf(id)>=0)return;"
            + "if(now-Math.max(touch,since)<" + FOLDER_IDLE_MS + ")return;"
            + "var to=game&&gaming?gaming:(lastHome||byName(fs,'Home (no headphones)'));if(!to||to===id)return;"
            + "var nm=function(x){for(var i=0;i<fs.length;i++)if(fs[i].id===x)return fs[i].name;return x;};"
            + "try{DeckHome.folderTimer(nm(id)+' -> '+nm(to)+(game?' (game running)':''));}catch(e){}"
            + "since=now;d.openFolder(to);},1000);})();";

    /** Until when (elapsedRealtime) the laptop says a game is running; see /game in SaverServer. */
    static volatile long gameUntil = 0;
    static void setGame(boolean on) {
        boolean was = SystemClock.elapsedRealtime() < gameUntil;
        gameUntil = on ? SystemClock.elapsedRealtime() + 20000 : 0;
        if (was != on) event(on ? "laptop: game running" : "laptop: game ended");
    }

    static final class DeckBridge {
        @JavascriptInterface public void labelsBroken(String sample) {
            event("plugin labels missing (" + sample + ") -> reloading deck");
            recheckAt = SystemClock.elapsedRealtime();
        }
        @JavascriptInterface public boolean gameOn() {
            return SystemClock.elapsedRealtime() < gameUntil;
        }
        @JavascriptInterface public void folderTimer(String what) {
            event("folder timer: " + what);
        }
    }

    /** True once, 10 s after a label-fix reload: the laptop should fire Client Connected. */
    static boolean takeRecheck() {
        long t = recheckAt;
        if (t == 0 || SystemClock.elapsedRealtime() - t < 10000) return false;
        recheckAt = 0;
        event("asked laptop to re-run the headphones check");
        return true;
    }

    /** Last usage-health report from the laptop (see USAGE_LABEL_JS). */
    static volatile String usageReport = null;   // "age,five,seven"
    static volatile long usageReportAt = 0;      // SystemClock.elapsedRealtime() of receipt

    static String usageHealthJs() {
        String r = usageReport;
        if (r == null) return null;
        String[] p = r.split(",");
        long ago = SystemClock.elapsedRealtime() - usageReportAt;
        return "window.__usageHealth={age:" + p[0] + ",five:" + p[1] + ",seven:" + p[2] + ",at:Date.now()-" + ago + "};"
                + "if(window.__usageRender)window.__usageRender();";
    }

    static void pushUsage(double age, int five, int seven) {
        usageReport = age + "," + five + "," + seven;
        usageReportAt = SystemClock.elapsedRealtime();
        final MainActivity a = current;
        if (a == null) return;
        a.runOnUiThread(new Runnable() { @Override public void run() {
            String js = usageHealthJs();
            if (js != null && a.web != null) a.web.evaluateJavascript(js, null);
        } });
    }

    /**
     * Graph tiles wider than ~1/3 of the screen (the Gaming page) get their value text
     * enlarged - Macro Deck has no font-size setting for graph tiles. 1x1 tiles are untouched.
     */
    static final String BIG_GRAPHS_JS = "(function(){if(window.__bigGraphs)return;window.__bigGraphs=1;"
            + "var st=document.createElement('style');"
            + "st.textContent='.big-graph [data-node-id$=\"valueLayer.valueRow\"]{transform:translateY(15px) scale(1.75);transform-origin:center center}'"
            + "+'.big-graph [data-node-id$=\"labels.title\"]{font-size:18px!important}';"
            + "document.head.appendChild(st);"
            + "function tag(){var t=document.querySelectorAll('.deck-grid-tile-content');"
            + "for(var i=0;i<t.length;i++){var e=t[i],g=e.querySelector('[data-node-id$=\"historyGraph.valueLayer\"]');"
            + "var big=!!g&&e.offsetWidth>window.innerWidth*0.3;"
            + "if(big!==e.classList.contains('big-graph'))e.classList.toggle('big-graph',big);}}"
            + "tag();setInterval(tag,1000);})();";

    private WebResourceResponse patchedMainJs(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        if (c.getResponseCode() != 200) { c.disconnect(); return null; }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        InputStream in = c.getInputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) buf.write(b, 0, n);
        in.close();
        c.disconnect();
        String js = buf.toString("UTF-8");
        Matcher m = SQUARE_CELLS.matcher(js);
        if (m.find()) js = m.replaceFirst(Matcher.quoteReplacement(FILL_CELLS));
        // Expose the client's deck state (open folder + openFolder()) for FOLDER_TIMER_JS
        if (js.contains(DECK_STATE)) js = js.replace(DECK_STATE, "this.deck = window.__mdDeck = new DeckState();");
        else event("folder timer: DeckState not found in " + url + " (timer off)");
        return new WebResourceResponse("application/javascript", "utf-8",
                new ByteArrayInputStream(js.getBytes("UTF-8")));
    }

    // ---- Power cuts: charger and router lose power together, so "unplugged" = Wi-Fi is down. ----
    /** On battery this long with no Wi-Fi -> low-power mode (Wi-Fi off, battery saver, no wake locks). */
    static final long LOW_POWER_AFTER_MS = 20 * 60 * 1000L;
    /** After the user wakes the phone during a cut, low-power comes back this long after the last touch. */
    static final long REARM_AFTER_WAKE_MS = 5 * 60 * 1000L;
    /** After power returns the router needs ~1-2 min to boot; scan hard for this long. */
    static final long FAST_SCAN_MS = 5 * 60 * 1000L;
    private static volatile long powerLostAt = 0;   // 0 = on charger
    private static volatile long powerBackAt = 0;
    private static volatile long wokenAt = 0;
    private static volatile boolean lowPower = false;
    private static BroadcastReceiver powerReceiver;

    private static boolean onCharger(Context app) {
        Intent b = app.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return b != null && b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    private static boolean wifiUp(WifiManager wm) {
        try {
            WifiInfo info = wm.getConnectionInfo();
            return wm.isWifiEnabled() && info != null
                    && info.getSupplicantState() == SupplicantState.COMPLETED && info.getIpAddress() != 0;
        } catch (Exception e) { return false; }
    }

    /** Android battery saver; needs WRITE_SECURE_SETTINGS granted once over adb (pm grant). */
    private static void batterySaver(Context app, boolean on) {
        try { Settings.Global.putInt(app.getContentResolver(), "low_power", on ? 1 : 0); } catch (Exception ignored) { }
    }

    private static void enterLowPower(Context app, WifiManager wm, PowerManager pm,
                                      DevicePolicyManager dpm, ComponentName admin) {
        lowPower = true;
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) { }
        try { wm.setWifiEnabled(false); } catch (Exception ignored) { }
        batterySaver(app, true);
        if (pm.isInteractive() && dpm.isAdminActive(admin)) {
            try { dpm.lockNow(); weTurnedScreenOff = true; } catch (Exception ignored) { }
        }
        try { if (cpuLock != null && cpuLock.isHeld()) cpuLock.release(); } catch (Exception ignored) { }
    }

    /** Wi-Fi back on and connecting right away (power came back, or the user woke the phone). */
    private static void exitLowPower(Context app, WifiManager wm) {
        boolean was = lowPower;
        lowPower = false;
        try { if (cpuLock != null && !cpuLock.isHeld()) cpuLock.acquire(); } catch (Exception ignored) { }
        if (was) batterySaver(app, false);
        try {
            if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
            if (!wm.isWifiEnabled()) wm.setWifiEnabled(true);
            wm.reconnect();
            wm.startScan();
        } catch (Exception ignored) { }
        wifiDownSince = 0;
        lastWifiKick = SystemClock.elapsedRealtime();
        if (watchdog != null) watchdog.interrupt();   // re-check now instead of in 10 s
    }

    /**
     * Follows the laptop's power state. Polls Macro Deck every 10 s (a partial wake
     * lock keeps polling while the screen is off). When the laptop has been
     * unreachable for 30 s - shut down, asleep or rebooting - and nobody touched the
     * phone, the screen is turned off (device-admin force-lock; the phone has no PIN).
     * When Macro Deck answers again, the screen is woken and the deck reloaded.
     * Also keeps Wi-Fi alive and handles power cuts (see LOW_POWER_AFTER_MS).
     */
    private void startWatchdog() {
        if (watchdog != null && watchdog.isAlive()) return;
        final Context app = getApplicationContext();
        appCtx = app;
        event("Deck Home started");
        final DevicePolicyManager dpm = (DevicePolicyManager) app.getSystemService(DEVICE_POLICY_SERVICE);
        final PowerManager pm = (PowerManager) app.getSystemService(POWER_SERVICE);
        final ComponentName admin = new ComponentName(app, AdminReceiver.class);
        cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "deckhome:watchdog");
        cpuLock.setReferenceCounted(false);
        cpuLock.acquire();
        final WifiManager wm = (WifiManager) app.getSystemService(WIFI_SERVICE);
        try {
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "deckhome:wifi");
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
        } catch (Exception ignored) { }
        if (!onCharger(app)) powerLostAt = SystemClock.elapsedRealtime();
        batterySaver(app, false);
        if (powerReceiver == null) {
            powerReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    String a = i.getAction();
                    long now = SystemClock.elapsedRealtime();
                    if (Intent.ACTION_POWER_DISCONNECTED.equals(a)) {
                        if (powerLostAt == 0) powerLostAt = now;
                    } else if (Intent.ACTION_POWER_CONNECTED.equals(a)) {
                        powerLostAt = 0; powerBackAt = now;
                        exitLowPower(app, wm);
                    } else if (Intent.ACTION_SCREEN_ON.equals(a)) {
                        if (lowPower || powerLostAt != 0) { wokenAt = now; exitLowPower(app, wm); }
                    }
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_POWER_CONNECTED);
            f.addAction(Intent.ACTION_POWER_DISCONNECTED);
            f.addAction(Intent.ACTION_SCREEN_ON);
            app.registerReceiver(powerReceiver, f);
        }
        watchdog = new Thread(new Runnable() {
            @Override public void run() {
                while (true) {
                    try { Thread.sleep(PROBE_MS); } catch (InterruptedException e) { /* woken early */ }
                    long now = SystemClock.elapsedRealtime();
                    boolean screenOn = pm.isInteractive();
                    // Frozen UI thread (2026-12-05: wallpaper ignored taps AND the laptop) -> restart the app;
                    // Android relaunches it at once because it is the home screen.
                    if (screenOn && now - uiAlive >= UI_HANG_MS) {
                        event("UI thread stuck " + ((now - uiAlive) / 1000) + " s (wallpaper "
                                + (saverShowing ? "on" : "off") + ") -> restarting Deck Home");
                        android.os.Process.killProcess(android.os.Process.myPid());
                    }
                    if (!screenOn) uiAlive = now;   // the UI may legitimately idle while the screen is off
                    mainHandler.post(new Runnable() { @Override public void run() { uiAlive = SystemClock.elapsedRealtime(); } });
                    // Laptop stopped repeating "show" (lost "off" message, laptop asleep...) -> hide it ourselves
                    if (saverShowing && now - saverLastOn >= SAVER_STALE_MS) hideSaverStatic("no word from laptop for "
                            + ((now - saverLastOn) / 1000) + " s");
                    boolean charging = onCharger(app);
                    if (charging && powerLostAt != 0) { powerLostAt = 0; powerBackAt = now; exitLowPower(app, wm); }
                    else if (!charging && powerLostAt == 0) powerLostAt = now;
                    if (lowPower) continue;   // asleep until power returns or the screen is woken
                    if (powerLostAt != 0 && !screenOn && !wifiUp(wm)
                            && now - powerLostAt >= LOW_POWER_AFTER_MS
                            && now - Math.max(wokenAt, lastUserActivity) >= REARM_AFTER_WAKE_MS) {
                        enterLowPower(app, wm, pm, dpm, admin);
                        continue;
                    }
                    checkWifi(wm, now);
                    if (deckReachable()) {
                        lastDeckSeen = now;
                        if (!screenOn && weTurnedScreenOff) wakeUp(app, pm);
                        if (screenOn) weTurnedScreenOff = false;
                        continue;
                    }
                    hideSaverStatic(false);
                    long idleSince = Math.max(lastDeckSeen, lastUserActivity);
                    if (screenOn && now - idleSince >= OFF_AFTER_MS && dpm.isAdminActive(admin)) {
                        try { dpm.lockNow(); weTurnedScreenOff = true; } catch (Exception ignored) { }
                    }
                }
            }
        }, "deck-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /**
     * Keeps the phone on Wi-Fi: reconnect + scan every 30 s while down (every 10 s for 5 min
     * after power returns), Wi-Fi off/on every 3 min - but no off/on during a power cut,
     * since the router is down too.
     */
    private static void checkWifi(WifiManager wm, long now) {
        try {
            if (!wm.isWifiEnabled()) {
                if (now - lastWifiToggle > 60_000) { lastWifiToggle = now; wm.setWifiEnabled(true); }
                return;
            }
            if (wifiUp(wm)) { wifiDownSince = 0; return; }
            if (wifiDownSince == 0) wifiDownSince = now;
            long down = now - wifiDownSince;
            boolean powerCut = powerLostAt != 0;
            boolean fast = powerBackAt != 0 && now - powerBackAt < FAST_SCAN_MS;
            if (!powerCut && !fast && down >= 180_000 && now - lastWifiToggle >= 180_000) {
                lastWifiToggle = now; lastWifiKick = now;
                wm.setWifiEnabled(false);
                try { Thread.sleep(3000); } catch (InterruptedException ignored) { }
                wm.setWifiEnabled(true);
            } else if (now - lastWifiKick >= (fast ? 10_000 : 30_000) && (fast || down >= 20_000)) {
                lastWifiKick = now;
                wm.reconnect();
                wm.startScan();
            }
        } catch (Exception ignored) { }
    }

    @SuppressWarnings("deprecation")
    private static void wakeUp(Context app, PowerManager pm) {
        PowerManager.WakeLock screen = pm.newWakeLock(PowerManager.FULL_WAKE_LOCK
                | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "deckhome:wake");
        screen.acquire(5000);
        weTurnedScreenOff = false;
        lastUserActivity = SystemClock.elapsedRealtime();
        app.startActivity(new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        final MainActivity a = current;
        if (a != null) a.runOnUiThread(new Runnable() {
            @Override public void run() {
                a.showingError = false;
                a.handler.removeCallbacks(a.retry);
                a.web.loadUrl(DECK_URL);
            }
        });
    }

    private static boolean deckReachable() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(DECK_URL).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setRequestMethod("HEAD");
            return c.getResponseCode() > 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void showOffline() {
        showingError = true;
        String html = "<html><body style='margin:0;background:#000;color:#9aa0aa;"
                + "font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100vh'>"
                + "<div style='text-align:center'><div style='font-size:42px'>Macro Deck offline</div>"
                + "<div style='font-size:24px;margin-top:16px'>Retrying every few seconds&hellip;</div></div></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
        handler.removeCallbacks(retry);
        handler.postDelayed(retry, RETRY_MS);
    }

    /** Video file the laptop uploaded (its idle-screen wallpaper). */
    static File saverFile(Context c) { return new File(c.getFilesDir(), "wallpaper.mp4"); }

    /** Laptop asks for the idle wallpaper (session = its idle-start id). */
    static void showSaverStatic(final String session) {
        final MainActivity a = current;
        if (a == null || session == null || session.equals(dismissedSession)) return;
        if (!saverFile(a).exists()) return;
        saverSession = session;
        saverLastOn = SystemClock.elapsedRealtime();
        a.runOnUiThread(new Runnable() { @Override public void run() { a.showSaver(); } });
    }

    static void hideSaverStatic(final boolean dismissedByTouch) {
        hideSaverStatic(dismissedByTouch ? "touch" : null);
    }

    /** why = null for routine calls (only logged when the wallpaper was actually up). */
    static void hideSaverStatic(final String why) {
        final MainActivity a = current;
        if ("touch".equals(why)) dismissedSession = saverSession;
        if (a == null || !saverShowing) return;
        event("wallpaper off requested (" + (why == null ? "laptop/deck" : why) + ")");
        a.runOnUiThread(new Runnable() { @Override public void run() { a.hideSaver(); } });
    }

    private void showSaver() {
        if (saverShowing) return;
        saverShowing = true;
        event("wallpaper on (session " + saverSession + ")");
        saver = new VideoView(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        root.addView(saver, lp);
        saver.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override public void onPrepared(MediaPlayer mp) { mp.setLooping(true); mp.setVolume(0f, 0f); }
        });
        saver.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override public boolean onError(MediaPlayer mp, int what, int extra) { hideSaver(); return true; }
        });
        saver.setVideoPath(saverFile(this).getAbsolutePath());
        saver.start();
    }

    private void hideSaver() {
        saverShowing = false;
        if (saver != null) {
            // Take it off the screen first: a stuck media player can't keep it visible then
            VideoView v = saver; saver = null;
            v.setVisibility(View.GONE);
            try { root.removeView(v); } catch (Exception ignored) { }
            try { v.stopPlayback(); } catch (Exception ignored) { }
            event("wallpaper off done");
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        lastUserActivity = SystemClock.elapsedRealtime();
        if (saverShowing && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // The touch that dismisses the wallpaper must not also press a deck button.
            swallowGesture = true;
            hideSaverStatic("touch");
        }
        if (swallowGesture) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) swallowGesture = false;
            return true;
        }
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            float zone = 90 * getResources().getDisplayMetrics().density;
            if (ev.getX() < zone && ev.getY() < zone) {
                long now = System.currentTimeMillis();
                if (now - firstCornerTap > 3000) { firstCornerTap = now; cornerTaps = 0; }
                if (++cornerTaps >= 5) { cornerTaps = 0; openOtherLauncher(); return true; }
            } else {
                cornerTaps = 0;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void openOtherLauncher() {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        List<ResolveInfo> all = getPackageManager().queryIntentActivities(home, PackageManager.MATCH_ALL);
        for (ResolveInfo r : all) {
            if (getPackageName().equals(r.activityInfo.packageName)) continue;
            if ("com.android.settings".equals(r.activityInfo.packageName)) continue;
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .setComponent(new ComponentName(r.activityInfo.packageName, r.activityInfo.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(i); return; } catch (Exception ignored) { }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Home pressed while already showing: if the deck is offline, retry now.
        if (showingError) { handler.removeCallbacks(retry); retry.run(); }
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastUserActivity = SystemClock.elapsedRealtime(); // e.g. screen just woken
        hideSystemUi();
        web.onResume();
    }

    @Override
    protected void onPause() {
        hideSaver();
        web.onPause();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        // This is the home screen: back never leaves it.
        if (!showingError && web.canGoBack()) web.goBack();
    }
}
