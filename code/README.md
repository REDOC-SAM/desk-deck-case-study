# Desk Deck: code

The code behind the [case study](../README.md). It is written for one setup, not as a
reusable product. In this public copy, the network addresses, MAC address and user paths have
been replaced with placeholders (laptop `192.168.1.10`, phone `192.168.1.20`, `%USERPROFILE%`).
Macro Deck folder IDs are left as they are; they only mean something to my Macro Deck install.

## What's here

| Folder / file | What it does |
|---|---|
| `launcher/` | **Deck Home**, the phone's home-screen app (Java, built without Gradle). Shows the Macro Deck web client full-screen and stretches its grid cells. Turns the screen off and on with the laptop. Keeps Wi-Fi alive, with a low-power mode during power cuts. Plays the idle wallpaper video. Repairs the Claude usage tile. Runs the 30-second folder timer. Small HTTP endpoint on `:8194` for the laptop. |
| `wallpaper-switcher/` | Runs at login. Swaps the Wallpaper Engine wallpaper on the laptop screen while the main monitor is covered. Sends the wallpaper video to the phone when the laptop is idle. Switches the phone to the Gaming page plus FPS during games. Reports Claude usage to the phone, with a zero-token `/usage` fallback. |
| `phone-display.ps1` | Sets phone brightness over wireless adb (called by Macro Deck automations: Bright / Dim). |
| `audiodev.cs`, `audioswitch.ps1` | Read and switch the Windows default output device (Macro Deck audio automations). |
| `focuslaunch.cs` | Opens an app or shortcut from a deck button and brings it to the front. |
| `fps/fpsfeed.cs` | Wraps Intel PresentMon and pushes the game's FPS to Macro Deck about 10 times a second. |
| `gaming/` | Python scripts that build Macro Deck folders over its MCP API (`mcp.py`) and evaluate JS in the phone's WebView over adb (`cdp.py`). |

No secrets are stored here. The Macro Deck MCP token is read at runtime from Claude Code's
config (`~/.claude.json`).

## Building

### Phone app

```bash
cd launcher && bash build.sh        # Git Bash; needs a portable JDK + Android build-tools in launcher/tools
adb install -r deckhome.apk
adb shell dpm set-active-admin app.deckhome/.AdminReceiver               # lets it turn the screen off
adb shell pm grant app.deckhome android.permission.WRITE_SECURE_SETTINGS # battery saver during power cuts
adb tcpip 5555                                                           # wireless adb
```

`build.sh` creates a fresh debug signing key on first build. `launcher/tools/` needs a portable
JDK, Android build-tools and the platform `android.jar`. The script picks up the first folder under
`tools/jdk`, `tools/bt` and `tools/pf`.

### Windows helpers

These are compiled with the C# compiler that ships with Windows:

```powershell
$csc = 'C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe'
& $csc /nologo /out:audiodev.exe audiodev.cs
& $csc /nologo /target:winexe /out:focuslaunch.exe focuslaunch.cs
& $csc /nologo /target:winexe /r:System.Web.Extensions.dll /out:fps\fpsfeed.exe fps\fpsfeed.cs
```

- Download Intel PresentMon v2.6.0 (console build) from its GitHub releases into `fps/`.
- `wallpaper-switcher/cover.cs` and `idle.cs` are compiled at runtime by `switcher.ps1` (`Add-Type`).
- Put any video at `wallpaper-switcher/gaming-wallpaper/video.mp4`.
- External tools: ffmpeg (`C:\ffmpeg\bin`), adb (`%USERPROFILE%\platform-tools`), Wallpaper Engine (Steam), Macro Deck 3.
