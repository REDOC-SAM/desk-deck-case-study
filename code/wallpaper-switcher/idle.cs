using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;

// Helpers for the phone idle-wallpaper / gaming-page logic in switcher.ps1.
public static class Cover2 {
  [StructLayout(LayoutKind.Sequential)] struct LASTINPUTINFO { public uint cbSize; public uint dwTime; }
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int L, T, R, B; }
  [StructLayout(LayoutKind.Sequential)] struct MONITORINFO { public int cbSize; public RECT rcMonitor; public RECT rcWork; public uint dwFlags; }
  [StructLayout(LayoutKind.Sequential)] struct POINT { public int X, Y; }
  delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] static extern bool GetLastInputInfo(ref LASTINPUTINFO i);
  [DllImport("kernel32.dll")] static extern uint GetTickCount();
  [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
  [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint f);
  [DllImport("user32.dll")] static extern bool ClientToScreen(IntPtr h, ref POINT p);
  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr h);
  [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out RECT r);
  [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int i);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern IntPtr MonitorFromPoint(POINT p, uint f);
  [DllImport("user32.dll")] static extern bool GetMonitorInfo(IntPtr m, ref MONITORINFO mi);
  [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr h, int a, out int v, int s);

  // Tick (ms since boot, wraps) of the last keyboard/mouse input in this session
  public static uint LastInputTick() {
    var i = new LASTINPUTINFO(); i.cbSize = (uint)Marshal.SizeOf(i);
    GetLastInputInfo(ref i); return i.dwTime;
  }
  public static double IdleSeconds() { return unchecked(GetTickCount() - LastInputTick()) / 1000.0; }

  // Moves a window topmost to (x,y); returns its client area's screen position "x,y"
  public static string PlaceTopmost(IntPtr h, int x, int y) {
    SetWindowPos(h, new IntPtr(-1), x, y, 0, 0, 0x0001 | 0x0040);
    System.Threading.Thread.Sleep(500);
    var p = new POINT(); ClientToScreen(h, ref p);
    return p.X + "," + p.Y;
  }

  // PIDs of visible windows covering the WHOLE primary monitor (fullscreen / borderless games,
  // fullscreen video) - unlike maximized apps, which only cover the work area.
  public static List<uint> FullscreenPids() {
    var res = new List<uint>();
    var mi = new MONITORINFO(); mi.cbSize = Marshal.SizeOf(mi);
    GetMonitorInfo(MonitorFromPoint(new POINT(), 1), ref mi);
    RECT m = mi.rcMonitor;
    EnumWindows((h, l) => {
      if (!IsWindowVisible(h) || IsIconic(h)) return true;
      // Maximized windows aren't fullscreen - with an auto-hiding taskbar they still cover the
      // whole monitor, but they must not block the idle wallpaper or count as games.
      if (IsZoomed(h)) return true;
      int cloaked; if (DwmGetWindowAttribute(h, 14, out cloaked, 4) == 0 && cloaked != 0) return true;
      int ex = GetWindowLong(h, -20);
      if ((ex & 0x20) != 0 || (ex & 0x80) != 0) return true;
      var sb = new StringBuilder(256); GetClassName(h, sb, 256);
      string c = sb.ToString();
      if (c == "Progman" || c == "WorkerW" || c == "Shell_TrayWnd") return true;
      RECT r; GetWindowRect(h, out r);
      if (r.L <= m.L && r.T <= m.T && r.R >= m.R && r.B >= m.B) {
        uint pid; GetWindowThreadProcessId(h, out pid);
        if (!res.Contains(pid)) res.Add(pid);
      }
      return true;
    }, IntPtr.Zero);
    return res;
  }

  // ---- Peak level of the default playback device (0..1); > 0 means something is playing ----
  [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MMDeviceEnumeratorCom { }
  [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IMMDeviceEnumerator { int NotImpl1(); int GetDefaultAudioEndpoint(int flow, int role, out IMMDevice d); }
  [Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IMMDevice { int Activate(ref Guid iid, int ctx, IntPtr p, [MarshalAs(UnmanagedType.IUnknown)] out object o); }
  [Guid("C02216F6-8C67-4B5B-9D00-D008E73E0064"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IAudioMeterInformation { int GetPeakValue(out float v); }

  public static float AudioPeak() {
    try {
      var en = (IMMDeviceEnumerator)new MMDeviceEnumeratorCom();
      IMMDevice dev; if (en.GetDefaultAudioEndpoint(0, 1, out dev) != 0) return 0;
      Guid iid = typeof(IAudioMeterInformation).GUID; object o;
      dev.Activate(ref iid, 23, IntPtr.Zero, out o);
      float v; ((IAudioMeterInformation)o).GetPeakValue(out v);
      Marshal.ReleaseComObject(o); Marshal.ReleaseComObject(dev); Marshal.ReleaseComObject(en);
      return v;
    } catch { return 0; }
  }
}
