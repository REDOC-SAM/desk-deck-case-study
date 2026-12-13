package app.deckhome;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Tiny HTTP endpoint (port 8194) the laptop's wallpaper switcher talks to.
 * Only the laptop (MainActivity.DECK_HOST) is answered.
 *   GET /saver?on=1&id=<idle session>  show the idle wallpaper video
 *   GET /saver?on=0                    hide it
 *   GET /game?on=1|0                   a game is running (resend every few s) / ended
 *   GET /status                       "name=<uploaded video name> showing=<bool>"
 *   PUT /video?name=<name>             replace the video (body = mp4)
 */
final class SaverServer {
    static final int PORT = 8194;
    private static Thread thread;

    static synchronized void start(Context ctx) {
        if (thread != null && thread.isAlive()) return;
        final Context app = ctx.getApplicationContext();
        thread = new Thread(new Runnable() {
            @Override public void run() {
                while (true) {
                    try {
                        ServerSocket ss = new ServerSocket();
                        ss.setReuseAddress(true);
                        ss.bind(new InetSocketAddress(PORT));
                        while (true) {
                            Socket s = ss.accept();
                            try { handle(app, s); } catch (Exception ignored) { }
                            try { s.close(); } catch (Exception ignored) { }
                        }
                    } catch (Exception e) {
                        try { Thread.sleep(5000); } catch (InterruptedException ie) { return; }
                    }
                }
            }
        }, "saver-server");
        thread.setDaemon(true);
        thread.start();
    }

    private static String readLine(InputStream in) throws Exception {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') if (c != '\r') b.append((char) c);
        if (c < 0 && b.length() == 0) return null;
        return b.toString();
    }

    private static String param(String query, String key) {
        if (query == null) return null;
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals(key)) return kv.substring(i + 1);
        }
        return null;
    }

    private static void handle(Context app, Socket s) throws Exception {
        s.setSoTimeout(30000);
        OutputStream out = s.getOutputStream();
        String remote = s.getInetAddress().getHostAddress();
        if (!MainActivity.DECK_HOST.equals(remote)) { reply(out, 403, "forbidden"); return; }
        InputStream in = new BufferedInputStream(s.getInputStream());
        String req = readLine(in);
        if (req == null) return;
        String[] parts = req.split(" ");
        if (parts.length < 2) { reply(out, 400, "bad request"); return; }
        String method = parts[0], target = parts[1], path = target, query = null;
        int q = target.indexOf('?');
        if (q >= 0) { path = target.substring(0, q); query = target.substring(q + 1); }
        long len = 0;
        String h;
        while ((h = readLine(in)) != null && h.length() > 0) {
            int c = h.indexOf(':');
            if (c > 0 && h.substring(0, c).trim().equalsIgnoreCase("Content-Length"))
                len = Long.parseLong(h.substring(c + 1).trim());
        }

        if ("/saver".equals(path)) {
            if ("1".equals(param(query, "on"))) MainActivity.showSaverStatic(param(query, "id"));
            else MainActivity.hideSaverStatic(false);
            reply(out, 200, "showing=" + MainActivity.saverShowing);
        } else if ("/usage".equals(path)) {
            // Claude usage health from the laptop: real fetch age (s) + real percentages
            try {
                MainActivity.pushUsage(Double.parseDouble(param(query, "age")),
                        Integer.parseInt(param(query, "five")), Integer.parseInt(param(query, "seven")));
                reply(out, 200, MainActivity.takeRecheck() ? "ok recheck" : "ok");
            } catch (Exception e) { reply(out, 400, "bad usage params"); }
        } else if ("/game".equals(path)) {
            // Laptop: a game is running (repeated every few s, expires after 20 s) or ended
            MainActivity.setGame("1".equals(param(query, "on")));
            reply(out, 200, "ok");
        } else if ("/log".equals(path)) {
            reply(out, 200, MainActivity.readEvents());
        } else if ("/status".equals(path)) {
            String name = app.getSharedPreferences("saver", 0).getString("name", "");
            reply(out, 200, "name=" + name + " showing=" + MainActivity.saverShowing);
        } else if ("/video".equals(path) && "PUT".equals(method) && len > 0) {
            File tmp = new File(app.getFilesDir(), "wallpaper.tmp");
            FileOutputStream fo = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            long left = len;
            int n;
            while (left > 0 && (n = in.read(buf, 0, (int) Math.min(buf.length, left))) > 0) {
                fo.write(buf, 0, n);
                left -= n;
            }
            fo.close();
            if (left != 0) { tmp.delete(); reply(out, 400, "short body"); return; }
            MainActivity.hideSaverStatic(false);
            File dst = MainActivity.saverFile(app);
            dst.delete();
            if (!tmp.renameTo(dst)) { reply(out, 500, "rename failed"); return; }
            String name = param(query, "name");
            app.getSharedPreferences("saver", 0).edit().putString("name", name == null ? "" : name).apply();
            reply(out, 200, "stored " + len);
        } else {
            reply(out, 404, "not found");
        }
    }

    private static void reply(OutputStream out, int code, String body) throws Exception {
        byte[] b = body.getBytes("UTF-8");
        String head = "HTTP/1.1 " + code + " X\r\nContent-Type: text/plain\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(b);
        out.flush();
    }
}
