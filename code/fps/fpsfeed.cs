// fpsfeed.exe <pid> <outfile> [intervalMs]
// Runs PresentMon (next to this exe) for one game process and pushes its FPS (frames in the
// last second) straight to Macro Deck's variable game_fps every intervalMs (default 100), over
// the Macro Deck MCP (url + token from ~/.claude.json). Also writes the value to <outfile>.
// Started by Macro Deck (elevated - PresentMon needs admin) when the wallpaper switcher sees a
// game; exits when the game exits, when <outfile>.stop appears, or after 10 s without frames.
// Pushes/writes 0 on exit. Old 1-per-second version: fpsfeed.cs.bak-1s.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

static class FpsFeed {
  static string Out, McpUrl, McpAuth, McpSid;

  static void Write(int fps) {
    try { string tmp = Out + ".tmp"; File.WriteAllText(tmp, fps.ToString()); File.Copy(tmp, Out, true); File.Delete(tmp); } catch { }
  }

  static void LoadMcp() {
    try {
      var js = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
      string home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
      var root = (Dictionary<string, object>)js.DeserializeObject(File.ReadAllText(Path.Combine(home, ".claude.json")));
      var srv = (Dictionary<string, object>)((Dictionary<string, object>)((Dictionary<string, object>)((Dictionary<string, object>)root["projects"])[Environment.GetFolderPath(Environment.SpecialFolder.UserProfile).Replace("\\", "/")])["mcpServers"])["macro-deck"];
      McpUrl = (string)srv["url"];
      McpAuth = (string)((Dictionary<string, object>)srv["headers"])["Authorization"];
    } catch { McpUrl = null; }
  }

  static string Post(string body, out string sid) {
    var rq = (HttpWebRequest)WebRequest.Create(McpUrl);
    rq.Method = "POST"; rq.ContentType = "application/json"; rq.Timeout = 3000; rq.ReadWriteTimeout = 3000;
    rq.Accept = "application/json, text/event-stream"; rq.Proxy = null;
    rq.Headers["Authorization"] = McpAuth;
    if (McpSid != null) rq.Headers["Mcp-Session-Id"] = McpSid;
    byte[] b = Encoding.UTF8.GetBytes(body);
    using (var s = rq.GetRequestStream()) s.Write(b, 0, b.Length);
    using (var r = (HttpWebResponse)rq.GetResponse())
    using (var rd = new StreamReader(r.GetResponseStream())) { sid = r.Headers["Mcp-Session-Id"]; return rd.ReadToEnd(); }
  }

  static void Push(int fps) {
    if (McpUrl == null) return;
    for (int t = 0; t < 2; t++) {
      try {
        string sid;
        if (McpSid == null) {
          Post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"fpsfeed\",\"version\":\"2\"}}}", out sid);
          McpSid = sid;
          Post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", out sid);
        }
        string res = Post("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"run_action\",\"arguments\":{" +
          "\"integrationId\":\"app.macro-deck.variables\",\"actionId\":\"set-variable\",\"parameters\":{\"variable\":\"game_fps\",\"operation\":\"set\",\"value\":\"" + fps + "\"}}}}", out sid);
        if (res.Contains("\"isError\":true") || !res.Contains("Succeeded")) throw new Exception(res);
        return;
      } catch { McpSid = null; }
    }
  }

  static int Main(string[] a) {
    if (a.Length < 2) return 1;
    Out = a[1];
    int interval = 100;
    if (a.Length > 2) int.TryParse(a[2], out interval);
    if (interval < 30) interval = 30;
    string stop = Out + ".stop";
    try { File.Delete(stop); } catch { }
    LoadMcp();
    string pm = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "PresentMon.exe");
    var psi = new ProcessStartInfo(pm, "--process_id " + a[0] + " --output_stdout --v1_metrics --no_console_stats" +
        " --session_name DeckFps --stop_existing_session --terminate_on_proc_exit") {
      UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true, CreateNoWindow = true };
    Process p;
    try { p = Process.Start(psi); } catch { Write(0); Push(0); return 2; }
    p.ErrorDataReceived += (s, e) => { };
    p.BeginErrorReadLine();

    // Frames are timed with PresentMon's own TimeInSeconds column (stdout arrives in bursts)
    var frames = new Queue<double>();
    var sw = Stopwatch.StartNew();
    long lastFrame = 0;
    double latest = 0;
    object gate = new object();
    var reader = new Thread(() => {
      string line; int col = -1;
      while ((line = p.StandardOutput.ReadLine()) != null) {
        string[] f = line.Split(',');
        if (col < 0) {   // CSV header
          for (int i = 0; i < f.Length; i++) if (f[i].Trim('\uFEFF').Equals("TimeInSeconds", StringComparison.OrdinalIgnoreCase)) col = i;
          if (col < 0) col = 7;
          continue;
        }
        double t;
        if (col >= f.Length || !double.TryParse(f[col], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out t)) continue;
        lock (gate) { frames.Enqueue(t); if (t > latest) latest = t; lastFrame = sw.ElapsedMilliseconds; }
      }
    }) { IsBackground = true };
    reader.Start();

    int last = -1;
    long lastPush = 0;
    while (!p.HasExited && !File.Exists(stop)) {
      Thread.Sleep(interval);
      long now = sw.ElapsedMilliseconds; int fps;
      lock (gate) {
        while (frames.Count > 0 && frames.Peek() <= latest - 1.0) frames.Dequeue();
        fps = now - lastFrame > 2000 ? 0 : frames.Count;          // nothing new for 2 s = not rendering
        if (now > 15000 && now - lastFrame > 10000) break;          // game gone quiet
      }
      // push on change; re-send every 2 s anyway so the phone graph keeps scrolling
      if (fps != last || now - lastPush > 2000) { Push(fps); last = fps; lastPush = now; Write(fps); }
    }
    try { if (!p.HasExited) p.Kill(); } catch { }
    // make sure the ETW session is gone too
    try { Process.Start(new ProcessStartInfo(pm, "--session_name DeckFps --terminate_existing_session") { UseShellExecute = false, CreateNoWindow = true }).WaitForExit(5000); } catch { }
    Write(0); Push(0);
    try { File.Delete(stop); } catch { }
    return 0;
  }
}
