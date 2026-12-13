// audiodev.exe - tiny helper for Macro Deck: read / switch the Windows default playback device.
//   audiodev get              -> prints the friendly name of the current default playback device
//   audiodev list             -> prints all active playback devices (marks the default with *)
//   audiodev set <text>       -> makes the first active playback device whose name contains <text> the default
// Built with the C# compiler that ships with Windows (.NET Framework). No installation needed.
using System;
using System.Runtime.InteropServices;

namespace AudioDev
{
    [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MMDeviceEnumeratorCom { }

    [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator
    {
        int EnumAudioEndpoints(int dataFlow, int stateMask, out IMMDeviceCollection devices);
        int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
    }

    [Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceCollection
    {
        int GetCount(out int count);
        int Item(int index, out IMMDevice device);
    }

    [Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice
    {
        int Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
        int OpenPropertyStore(int access, out IPropertyStore store);
        int GetId([MarshalAs(UnmanagedType.LPWStr)] out string id);
        int GetState(out int state);
    }

    [Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPropertyStore
    {
        int GetCount(out int count);
        int GetAt(int index, out PropertyKey key);
        int GetValue(ref PropertyKey key, out PropVariant value);
    }

    [StructLayout(LayoutKind.Sequential)] struct PropertyKey { public Guid fmtid; public int pid; }

    [StructLayout(LayoutKind.Explicit)]
    struct PropVariant
    {
        [FieldOffset(0)] public short vt;
        [FieldOffset(8)] public IntPtr pointer;
    }

    // Undocumented but long-stable Windows interface used by every "switch audio device" tool.
    [Guid("F8679F50-850A-41CF-9C72-430F290290C8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPolicyConfig
    {
        int GetMixFormat(); int GetDeviceFormat(); int ResetDeviceFormat(); int SetDeviceFormat();
        int GetProcessingPeriod(); int SetProcessingPeriod(); int GetShareMode(); int SetShareMode();
        int GetPropertyValue(); int SetPropertyValue();
        int SetDefaultEndpoint([MarshalAs(UnmanagedType.LPWStr)] string deviceId, int role);
        int SetEndpointVisibility();
    }
    [ComImport, Guid("870AF99C-171D-4F9E-AF0D-E63DF40C2BC9")] class PolicyConfigClient { }

    static class Program
    {
        const int eRender = 0, DEVICE_STATE_ACTIVE = 1;

        static string Name(IMMDevice d)
        {
            IPropertyStore store; d.OpenPropertyStore(0, out store);
            var key = new PropertyKey { fmtid = new Guid("a45c254e-df1c-4efd-8020-67d146a850e0"), pid = 14 }; // PKEY_Device_FriendlyName
            PropVariant v; store.GetValue(ref key, out v);
            return v.vt == 31 ? Marshal.PtrToStringUni(v.pointer) : "?";
        }

        static int Main(string[] args)
        {
            try
            {
                var en = (IMMDeviceEnumerator)new MMDeviceEnumeratorCom();
                IMMDevice def; en.GetDefaultAudioEndpoint(eRender, 0, out def);
                string defId; def.GetId(out defId);
                string cmd = args.Length > 0 ? args[0].ToLowerInvariant() : "get";
                if (cmd == "get") { Console.Write(Name(def)); return 0; }

                IMMDeviceCollection col; en.EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE, out col);
                int n; col.GetCount(out n);
                for (int i = 0; i < n; i++)
                {
                    IMMDevice d; col.Item(i, out d);
                    string id; d.GetId(out id);
                    string name = Name(d);
                    if (cmd == "list") Console.WriteLine((id == defId ? "* " : "  ") + name);
                    else if (cmd == "set" && args.Length > 1 && name.IndexOf(args[1], StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        if (id != defId)
                        {
                            var pc = (IPolicyConfig)new PolicyConfigClient();
                            for (int role = 0; role < 3; role++) pc.SetDefaultEndpoint(id, role); // console, multimedia, communications
                        }
                        Console.Write(name);
                        return 0;
                    }
                }
                if (cmd == "set") { Console.Error.Write("no active device matches"); return 2; }
                return 0;
            }
            catch (Exception e) { Console.Error.Write(e.Message); return 1; }
        }
    }
}
