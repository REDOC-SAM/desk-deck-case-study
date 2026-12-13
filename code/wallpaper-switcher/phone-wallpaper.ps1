# Makes a phone-sized looping video of a Wallpaper Engine wallpaper and uploads it to
# the desk phone (Deck Home, port 8194), which plays it while the laptop is idle.
#   Video wallpapers are just re-encoded.
#   Scene/web wallpapers are opened in a 1280x720 WE window and screen-recorded for 24 s,
#   then the ends are cross-faded so the loop has no visible jump.
# Called by switcher.ps1 when the phone's copy is out of date; runs hidden, no input needed.
param([Parameter(Mandatory)][string]$Wallpaper, [Parameter(Mandatory)][string]$Name, [string]$Phone = '192.168.1.20')

$ErrorActionPreference = 'Stop'
$WE     = 'C:\Program Files (x86)\Steam\steamapps\common\wallpaper_engine\wallpaper64.exe'
$FFmpeg = 'C:\ffmpeg\bin\ffmpeg.exe'
$Work   = Join-Path $PSScriptRoot 'phone-video'
$Log    = Join-Path $PSScriptRoot 'switcher.log'
function Log($m) { "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss.fff')  [phone-wallpaper] $m" | Add-Content $Log }
New-Item -ItemType Directory -Force $Work | Out-Null
$raw = Join-Path $Work 'raw.mkv'; $out = Join-Path $Work 'wallpaper.mp4'
Remove-Item $raw, $out -ErrorAction SilentlyContinue

Add-Type -Path (Join-Path $PSScriptRoot 'idle.cs') -ErrorAction SilentlyContinue
[Cover2]::SetProcessDPIAware() | Out-Null

try {
  $dir  = Split-Path $Wallpaper
  $proj = Get-Content (Join-Path $dir 'project.json') -Raw | ConvertFrom-Json
  $loopFilter = '[0:v]split[a][b];[a]trim=2:24,setpts=PTS-STARTPTS[a1];[b]trim=0:2,setpts=PTS-STARTPTS[b1];[a1][b1]xfade=transition=fade:duration=2:offset=20,format=yuv420p[v]'

  if ($proj.type -eq 'video') {
    # Already a video: scale/crop to 1280x720 and re-encode for the old phone
    & $FFmpeg -hide_banner -loglevel error -y -i (Join-Path $dir $proj.file) -an `
      -vf 'scale=1280:720:force_original_aspect_ratio=increase,crop=1280:720,fps=30,format=yuv420p' `
      -c:v libx264 -profile:v main -level 3.1 -preset slow -crf 23 -movflags +faststart $out
  } else {
    $title = 'PhoneWallpaperRec'
    $input0 = [Cover2]::LastInputTick()
    & $WE -control openWallpaper -file $Wallpaper -playInWindow $title -width 1280 -height 720
    $h = [IntPtr]::Zero
    for ($i = 0; $i -lt 30 -and $h -eq [IntPtr]::Zero; $i++) {
      Start-Sleep -Milliseconds 500
      $p = Get-Process wallpaper64 -ErrorAction SilentlyContinue | Where-Object MainWindowTitle -eq $title | Select-Object -First 1
      if ($p) { $h = $p.MainWindowHandle }
    }
    if ($h -eq [IntPtr]::Zero) { throw 'WE preview window did not open' }
    $r = [Cover2]::PlaceTopmost($h, 100, 100)     # returns "x,y" of the client area on screen
    Start-Sleep 4                                  # let the scene settle
    $x, $y = $r -split ','
    & $FFmpeg -hide_banner -loglevel error -y -f gdigrab -framerate 30 -offset_x $x -offset_y $y -video_size 1280x720 `
      -draw_mouse 0 -t 24 -i desktop -c:v libx264 -preset ultrafast -crf 10 $raw
    $p = Get-Process wallpaper64 -ErrorAction SilentlyContinue | Where-Object MainWindowTitle -eq $title
    if ($p) { $p | ForEach-Object { $_.CloseMainWindow() | Out-Null } }
    if ([Cover2]::LastInputTick() -ne $input0) { throw 'laptop was used during the recording - will retry next idle' }
    & $FFmpeg -hide_banner -loglevel error -y -i $raw -filter_complex $loopFilter -map '[v]' `
      -c:v libx264 -profile:v main -level 3.1 -preset slow -crf 23 -r 30 -an -movflags +faststart $out
  }
  if (-not (Test-Path $out)) { throw 'ffmpeg produced no video' }

  $wc = New-Object Net.WebClient
  $wc.UploadData("http://$Phone`:8194/video?name=$Name", 'PUT', [IO.File]::ReadAllBytes($out)) | Out-Null
  Log "uploaded $([int]((Get-Item $out).Length / 1KB)) KB for $Wallpaper"
} catch {
  Log "failed: $($_.Exception.Message)"
} finally {
  Remove-Item $raw -ErrorAction SilentlyContinue
}
