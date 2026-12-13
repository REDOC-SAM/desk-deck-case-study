// focuslaunch.exe <file-or-shortcut> [processName]
// Opens the file like a double-click, then brings the app's window to the front.
// Windows normally blocks background programs (Macro Deck) from taking focus, so a
// synthetic Alt key press is used to unlock SetForegroundWindow.
// processName: the process whose window should be focused (e.g. zen, claude,
// WindowsTerminal, WhatsApp.Root; "explorer" = File Explorer windows only). Without it, the first new visible window that appears is used.
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

static class FocusLaunch
{
    delegate bool EnumProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] static extern IntPtr GetWindow(IntPtr h, uint cmd);
    [DllImport("user32.dll")] static extern int GetWindowTextLength(IntPtr h);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern bool BringWindowToTop(IntPtr h);
    [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int cmd);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
    [DllImport("user32.dll")] static extern bool AllowSetForegroundWindow(int pid);
    [DllImport("user32.dll")] static extern void keybd_event(byte vk, byte scan, uint flags, UIntPtr extra);
    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int idx);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, StringBuilder s, int max);

    const int GWL_EXSTYLE = -20;
    const int WS_EX_TOOLWINDOW = 0x80;

    static List<IntPtr> AppWindows()
    {
        var list = new List<IntPtr>();
        EnumWindows((h, l) =>
        {
            if (IsWindowVisible(h) && GetWindow(h, 4 /*GW_OWNER*/) == IntPtr.Zero
                && GetWindowTextLength(h) > 0
                && (GetWindowLong(h, GWL_EXSTYLE) & WS_EX_TOOLWINDOW) == 0)
                list.Add(h);
            return true;
        }, IntPtr.Zero);
        return list; // top of the z-order first
    }

    static string ProcName(IntPtr h)
    {
        uint pid; GetWindowThreadProcessId(h, out pid);
        string name;
        try { name = Process.GetProcessById((int)pid).ProcessName; } catch { return ""; }
        // explorer.exe also owns the desktop/taskbar windows: only File Explorer
        // windows (class CabinetWClass) count as "explorer" so the desktop is never picked.
        if (string.Equals(name, "explorer", StringComparison.OrdinalIgnoreCase))
        {
            var cls = new StringBuilder(64);
            GetClassName(h, cls, cls.Capacity);
            if (cls.ToString() != "CabinetWClass") return "explorer-shell";
        }
        return name;
    }

    static void Focus(IntPtr h)
    {
        if (IsIconic(h)) ShowWindow(h, 9 /*SW_RESTORE*/);
        for (int i = 0; i < 3 && GetForegroundWindow() != h; i++)
        {
            keybd_event(0x12, 0, 0, UIntPtr.Zero);       // Alt down
            keybd_event(0x12, 0, 2, UIntPtr.Zero);       // Alt up
            BringWindowToTop(h);
            SetForegroundWindow(h);
            Thread.Sleep(100);
        }
    }

    static int Main(string[] args)
    {
        if (args.Length < 1) return 2;
        string target = args[0];
        string proc = args.Length > 1 ? args[1] : null;

        var before = new HashSet<IntPtr>(AppWindows());
        AllowSetForegroundWindow(-1 /*ASFW_ANY*/);
        DateTime started = DateTime.Now;
        Process.Start(new ProcessStartInfo(target) { UseShellExecute = true });

        IntPtr found = IntPtr.Zero;
        var deadline = started.AddSeconds(30);
        while (DateTime.Now < deadline)
        {
            Thread.Sleep(250);
            foreach (var h in AppWindows())
            {
                if (proc != null)
                {
                    if (string.Equals(ProcName(h), proc, StringComparison.OrdinalIgnoreCase)
                        && (!before.Contains(h) || (DateTime.Now - started).TotalSeconds > 1.5))
                    { found = h; break; }
                }
                else if (!before.Contains(h) && ProcName(h) != "explorer")
                { found = h; break; }
            }
            if (found != IntPtr.Zero) break;
        }
        if (found == IntPtr.Zero) return 1;

        Focus(found);
        // Some apps (splash screens, launchers) swap windows right after opening:
        // keep the chosen app in front for a few more seconds.
        for (int i = 0; i < 6; i++)
        {
            Thread.Sleep(500);
            if (proc == null) break;
            var fg = GetForegroundWindow();
            if (string.Equals(ProcName(fg), proc, StringComparison.OrdinalIgnoreCase)) continue;
            foreach (var h in AppWindows())
                if (string.Equals(ProcName(h), proc, StringComparison.OrdinalIgnoreCase)) { Focus(h); break; }
        }
        return 0;
    }
}
