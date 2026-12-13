using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;

// Finds top-level windows that fully cover the primary monitor's work area
// (maximized or fullscreen). Skips hidden, minimized, cloaked and click-through overlay windows.
public static class Cover {
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int L, T, R, B; }
  [StructLayout(LayoutKind.Sequential)] struct MONITORINFO { public int cbSize; public RECT rcMonitor; public RECT rcWork; public uint dwFlags; }
  [StructLayout(LayoutKind.Sequential)] struct POINT { public int X, Y; }
  delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out RECT r);
  [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int i);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern IntPtr MonitorFromPoint(POINT p, uint f);
  [DllImport("user32.dll")] static extern bool GetMonitorInfo(IntPtr m, ref MONITORINFO mi);
  [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
  [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr h, int a, out int v, int s);

  static readonly HashSet<string> SkipClass = new HashSet<string> {
    "Progman", "WorkerW", "Shell_TrayWnd", "Shell_SecondaryTrayWnd" };

  // Returns "pid|class" for every covering window
  public static List<string> Find() {
    var res = new List<string>();
    var mi = new MONITORINFO(); mi.cbSize = Marshal.SizeOf(mi);
    GetMonitorInfo(MonitorFromPoint(new POINT(), 1), ref mi);   // (0,0) is on the primary monitor
    RECT w = mi.rcWork;
    EnumWindows((h, l) => {
      if (!IsWindowVisible(h) || IsIconic(h)) return true;
      int cloaked; if (DwmGetWindowAttribute(h, 14, out cloaked, 4) == 0 && cloaked != 0) return true;
      int ex = GetWindowLong(h, -20);
      if ((ex & 0x20) != 0 || (ex & 0x80) != 0) return true;     // WS_EX_TRANSPARENT overlays, tool windows
      var sb = new StringBuilder(256); GetClassName(h, sb, 256);
      if (SkipClass.Contains(sb.ToString())) return true;
      RECT r; GetWindowRect(h, out r);
      if (r.L <= w.L && r.T <= w.T && r.R >= w.R && r.B >= w.B) {
        uint pid; GetWindowThreadProcessId(h, out pid);
        res.Add(pid + "|" + sb.ToString());
      }
      return true;
    }, IntPtr.Zero);
    return res;
  }
}
