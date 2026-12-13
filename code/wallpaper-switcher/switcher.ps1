# Wallpaper Engine cover switcher
# While the main (primary) monitor is fully covered by a window - a fullscreen game
# or a maximized app like Zen - show the gaming wallpaper on the second monitor;
# restore the original one once the main monitor's desktop is visible again.

# ---- settings ---------------------------------------------------------------
$WE           = 'C:\Program Files (x86)\Steam\steamapps\common\wallpaper_engine\wallpaper64.exe'
$WEConfig     = 'C:\Program Files (x86)\Steam\steamapps\common\wallpaper_engine\config.json'
$GamingWP     = Join-Path $PSScriptRoot 'gaming-wallpaper\project.json'
$OtherMonitor = 1          # Wallpaper Engine -monitor index of the laptop screen
$ConfigKey    = 'Monitor0' # same screen's key in WE config.json (WE numbers them differently)
$PollMs       = 400
$OnChecks     = 1          # consecutive "covered" checks before switching   (~0.4 s)
$OffChecks    = 2          # consecutive "uncovered" checks before restoring (~0.8 s)
# Process names that should never count as covering the screen (e.g. 'claude','vlc')
$Ignore       = @()

# ---- desk phone (Deck Home) ----
$Phone        = '192.168.1.20'  # phone's IP; Deck Home listens on :8194
$IdleSeconds  = 60               # no keyboard/mouse for this long -> wallpaper video on the phone
$QuietSeconds = 10               # ...and no sound for this long (YouTube etc. keeps it off)
$GamingFolder = '7cbd6595-ded9-442b-9cd8-13289560a098'   # Macro Deck "Gaming" folder
$GameOnSec    = 3                # a game fullscreen this long -> phone shows the Gaming page
$GameOffSec   = 10               # gone this long -> phone goes back to the previous page
$FpsExe       = Join-Path $PSScriptRoot '..\fps\fpsfeed.exe'   # PresentMon wrapper (runs only during games)
$FpsFile      = Join-Path $PSScriptRoot '..\fps\fps.txt'
$FpsMs        = 100   # FPS tile update interval (ms) for fpsfeed.exe
# Fullscreen apps that are NOT games (browsers, players...); fullscreen video still blocks the wallpaper
$NotGames     = @('zen','chrome','msedge','firefox','brave','opera','vlc','mpv','PotPlayerMini64','explorer',
                  'WindowsTerminal','Code','ApplicationFrameHost','claude','Crunchyroll','wallpaper64','powershell')
# -----------------------------------------------------------------------------

$StateFile = Join-Path $PSScriptRoot 'state.json'
$LogFile   = Join-Path $PSScriptRoot 'switcher.log'
$PidFile   = Join-Path $PSScriptRoot 'switcher.pid'
# Only one copy may run at a time
$created = $false
$script:Mutex = New-Object Threading.Mutex($true, 'Local\WallpaperSwitcher', [ref]$created)
if (-not $created) { exit }
$PID | Set-Content $PidFile

Add-Type -Path (Join-Path $PSScriptRoot 'cover.cs')
Add-Type -Path (Join-Path $PSScriptRoot 'idle.cs')
[Cover]::SetProcessDPIAware() | Out-Null
# Windows shutting down / signing out? (SM_SHUTTINGDOWN). Launching anything then fails with
# "unable to start correctly (0xc0000142)" popups, so the script stops instead.
Add-Type -Namespace Win -Name Sys -MemberDefinition '[DllImport("user32.dll")] public static extern int GetSystemMetrics(int i);'
function Test-ShuttingDown { [Win.Sys]::GetSystemMetrics(0x2000) -ne 0 }

function Log($m) {
  "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss.fff')  $m" | Add-Content $LogFile
  if ((Get-Item $LogFile).Length -gt 1MB) { Get-Content $LogFile -Tail 2000 | Set-Content $LogFile }
}

# Name of a process whose window covers the main monitor, or $null
function Get-CoveringApp {
  foreach ($entry in [Cover]::Find()) {
    $procId = [int]($entry -split '\|')[0]
    $name = (Get-Process -Id $procId -ErrorAction SilentlyContinue).ProcessName
    if ($name -and $name -ne 'explorer' -and $name -notin $Ignore) { return $name }
  }
  return $null
}

function Get-CurrentWallpaper {
  try { (Get-Content $WEConfig -Raw | ConvertFrom-Json).($env:USERNAME).general.wallpaperconfig.selectedwallpapers.$ConfigKey.file } catch { $null }
}

function Set-Wallpaper($file) {
  if (-not (Get-Process wallpaper64 -ErrorAction SilentlyContinue)) { Log 'WE not running, skip'; return $false }
  & $WE -control openWallpaper -file $file -monitor $OtherMonitor
  return $true
}

# ---- desk phone ----------------------------------------------------------------
function Invoke-Phone($path) {
  try {
    $r = [Net.HttpWebRequest]::Create("http://$Phone`:8194$path"); $r.Timeout = 2000; $r.ReadWriteTimeout = 2000
    $resp = $r.GetResponse(); $txt = (New-Object IO.StreamReader($resp.GetResponseStream())).ReadToEnd(); $resp.Close(); $txt
  } catch { $null }
}

# Macro Deck MCP (the same server Claude Code uses); token read from Claude Code's config
$script:McpSid = $null; $script:McpHdr = $null
function Invoke-Deck($tool, $arguments) {
  for ($try = 0; $try -lt 2; $try++) {
    try {
      if (-not $script:McpHdr) {
        # Not ConvertFrom-Json: PS 5.1 rejects ~/.claude.json when project keys differ only by case.
        Add-Type -AssemblyName System.Web.Extensions
        $js = New-Object Web.Script.Serialization.JavaScriptSerializer
        $js.MaxJsonLength = [int]::MaxValue
        $srv = $js.DeserializeObject([IO.File]::ReadAllText("$env:USERPROFILE\.claude.json"))['projects'][($env:USERPROFILE -replace '\\', '/')]['mcpServers']['macro-deck']
        $script:McpUrl = $srv['url']
        $script:McpHdr = @{ Authorization = $srv['headers']['Authorization']; Accept = 'application/json, text/event-stream' }
      }
      if (-not $script:McpSid) {
        $init = @{ jsonrpc = '2.0'; id = 1; method = 'initialize'; params = @{ protocolVersion = '2025-03-26'; capabilities = @{}; clientInfo = @{ name = 'wallpaper-switcher'; version = '1' } } } | ConvertTo-Json -Depth 5
        $r = Invoke-WebRequest $script:McpUrl -Method Post -Headers $script:McpHdr -ContentType 'application/json' -Body $init -UseBasicParsing -TimeoutSec 5
        $script:McpSid = $r.Headers['Mcp-Session-Id']
        $h = $script:McpHdr.Clone(); $h['Mcp-Session-Id'] = $script:McpSid
        Invoke-WebRequest $script:McpUrl -Method Post -Headers $h -ContentType 'application/json' -Body '{"jsonrpc":"2.0","method":"notifications/initialized"}' -UseBasicParsing -TimeoutSec 5 | Out-Null
      }
      $h = $script:McpHdr.Clone(); $h['Mcp-Session-Id'] = $script:McpSid
      $body = @{ jsonrpc = '2.0'; id = 2; method = 'tools/call'; params = @{ name = $tool; arguments = $arguments } } | ConvertTo-Json -Depth 8
      $r = Invoke-WebRequest $script:McpUrl -Method Post -Headers $h -ContentType 'application/json' -Body $body -UseBasicParsing -TimeoutSec 10
      if ($r.Content -match '"isError"\s*:\s*true' -or $r.Content -notmatch 'Succeeded|triggered\W+true') { throw $r.Content }
      return $true
    } catch { $script:McpSid = $null; if ($try -eq 1) { Log "Macro Deck $tool failed: $($_.Exception.Message)" } }
  }
  return $false
}
function Set-DeckFolder([bool]$gaming) {
  if ($gaming) { $a = @{ integrationId = 'app.macro-deck.deck'; actionId = 'change-folder'; parameters = @{ folderId = $GamingFolder } } }
  else         { $a = @{ integrationId = 'app.macro-deck.deck'; actionId = 'go-back'; parameters = @{} } }
  return (Invoke-Deck 'run_action' $a)
}

function Set-DeckVar($name, $value) {
  Invoke-Deck 'run_action' @{ integrationId = 'app.macro-deck.variables'; actionId = 'set-variable'; parameters = @{ variable = $name; operation = 'set'; value = "$value" } } | Out-Null
}

# Short id of a wallpaper file - tells whether the phone already has a video of it
function Get-WallpaperId($file) {
  $sha = [Security.Cryptography.SHA1]::Create()
  (-join ($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($file.ToLower())) | ForEach-Object { $_.ToString('x2') })).Substring(0, 12)
}

# Claude usage for the phone's usage tile. Source 1: the cache Claude Code keeps in ~/.claude.json
# (only an open Claude Code window refreshes it, and not while it is busy with a long task).
# Source 2 (fallback): when that cache is older than $UsageStaleSec, run `claude -p /usage`
# ourselves - 0 tokens, ~4 s - at most every $UsageCliEverySec, never while a game/fullscreen app
# runs. The phone gets the fresher of the two, shows those numbers on the tile, and warns when
# even that is stale or these reports stop.
$UsageStaleSec    = 150
$UsageCliEverySec = 60
$UsageWork        = Join-Path $PSScriptRoot 'usage'
$script:UsageProc = $null; $script:UsageStarted = [datetime]::MinValue; $script:UsageOff = $false
$script:UsageCli  = $null   # @{ At = <datetime>; Five = n; Seven = n }
$script:UsageWasStale = $false

function Get-ClaudeExe {
  # Same copy the Macro Deck usage plugin uses (Claude desktop's bundled Claude Code), newest first
  $c = Get-ChildItem "$env:LOCALAPPDATA\Claude-Data\*\claude-code\*\*\claude.exe" -ErrorAction SilentlyContinue |
       Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($c) { return $c.FullName }
  $n = "$env:APPDATA\npm\node_modules\@anthropic-ai\claude-code\bin\claude.exe"
  if (Test-Path $n) { return $n }
  return $null
}

function Start-UsageCli {
  if (Test-ShuttingDown) { return }
  $exe = Get-ClaudeExe
  if (-not $exe) { Log 'usage fallback: claude.exe not found'; $script:UsageOff = $true; return }
  New-Item -ItemType Directory -Force $UsageWork | Out-Null
  $out = Join-Path $UsageWork 'usage.json'
  Remove-Item $out -ErrorAction SilentlyContinue
  $psi = New-Object Diagnostics.ProcessStartInfo 'cmd.exe'
  # cmd redirect to a file: no pipe to drain, no console window. PowerShell (not Git Bash) so /usage stays a slash command.
  $psi.Arguments = "/c `"`"$exe`" -p /usage --no-session-persistence --output-format json > `"$out`" 2>&1`""
  $psi.WorkingDirectory = $UsageWork; $psi.UseShellExecute = $false; $psi.CreateNoWindow = $true
  $script:UsageProc = [Diagnostics.Process]::Start($psi)
  $script:UsageStarted = Get-Date
}

function Receive-UsageCli {
  $p = $script:UsageProc
  if (-not $p) { return }
  if (-not $p.HasExited) {
    if (((Get-Date) - $script:UsageStarted).TotalSeconds -gt 60) { try { $p.Kill() } catch { }; $script:UsageProc = $null; Log 'usage fallback: timed out' }
    return
  }
  $script:UsageProc = $null
  try {
    $j = Get-Content (Join-Path $UsageWork 'usage.json') -Raw | ConvertFrom-Json
    # Safety: /usage must never cost anything. If it ever does, stop using it for good.
    $tokens = [int64]$j.usage.input_tokens + [int64]$j.usage.output_tokens + [int64]$j.usage.cache_creation_input_tokens + [int64]$j.usage.cache_read_input_tokens
    if ([double]$j.total_cost_usd -gt 0 -or $tokens -gt 0 -or [int]$j.num_turns -gt 0) {
      $script:UsageOff = $true
      Log "usage fallback DISABLED: /usage cost `$$($j.total_cost_usd), $tokens tokens, $($j.num_turns) turns"
      return
    }
    $f = [regex]::Match($j.result, 'Current session:\s*(\d+)% used')
    $s = [regex]::Match($j.result, 'Current week \(all models\):\s*(\d+)% used')
    if ($f.Success -and $s.Success) {
      $script:UsageCli = @{ At = $script:UsageStarted; Five = [int]$f.Groups[1].Value; Seven = [int]$s.Groups[1].Value }
    } else { Log "usage fallback: unexpected output: $($j.result -replace '\s+', ' ' | Select-Object -First 1)" }
  } catch { Log "usage fallback: $($_.Exception.Message)" }
}

function Update-UsageHealth {
  try {
    Receive-UsageCli
    $t = [IO.File]::ReadAllText("$env:USERPROFILE\.claude.json")
    $m = [regex]::Match($t, '"cachedUsageUtilization":\s*\{\s*"fetchedAtMs":\s*(\d+)')
    $f = [regex]::Match($t, '"five_hour":\s*\{\s*"utilization":\s*([\d.]+)')
    $s = [regex]::Match($t, '"seven_day":\s*\{\s*"utilization":\s*([\d.]+)')
    if (-not ($m.Success -and $f.Success -and $s.Success)) { return }   # file mid-write: next time
    $age = ([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() - [int64]$m.Groups[1].Value) / 1000
    $five = [int][Math]::Round([double]$f.Groups[1].Value); $seven = [int][Math]::Round([double]$s.Groups[1].Value)

    # Fresher numbers from our own /usage run?
    if ($script:UsageCli) {
      $cliAge = ((Get-Date) - $script:UsageCli.At).TotalSeconds
      if ($cliAge -lt $age) { $age = $cliAge; $five = $script:UsageCli.Five; $seven = $script:UsageCli.Seven }
    }
    $busy = $script:GamePage -or $script:GameSeen -gt 0 -or $script:FullCount -gt 0   # game / fullscreen: wait
    if ($age -gt $UsageStaleSec -and -not $busy -and -not $script:UsageOff -and -not $script:UsageProc -and
        ((Get-Date) - $script:UsageStarted).TotalSeconds -ge $UsageCliEverySec) { Start-UsageCli }
    $stale = $age -gt 170
    if ($stale -ne $script:UsageWasStale) { $script:UsageWasStale = $stale; Log "usage data $(if ($stale) { "stale ($([int]$age) s, busy=$busy)" } else { 'fresh again' })" }

    $ageTxt = ([Math]::Round($age, 1)).ToString([Globalization.CultureInfo]::InvariantCulture)
    $reply = Invoke-Phone ("/usage?age={0}&five={1}&seven={2}" -f $ageTxt, $five, $seven)
    # Deck Home reloaded the deck (plugin labels were missing): the reload lands on the start folder
    # and fires no Client Connected, so fire it here - reruns the headphones layout check.
    if ($reply -match 'recheck') {
      $ok = Invoke-Deck 'trigger_event' @{ eventId = 'macro-deck::client-connected' }
      Log "phone reloaded deck (plugin labels missing) -> client-connected fired: $ok"
    }
  } catch { }
}

$script:LastSound = Get-Date; $script:SaverOn = $false; $script:SaverSent = [datetime]::MinValue
$script:Game = $null; $script:GameSeen = 0; $script:GameGone = 0; $script:GamePage = $false
$script:Recorder = $null; $script:CheckedSession = $null
$script:FullCount = 0

# Called about once a second
function Update-Phone([bool]$switched) {
  $now = Get-Date
  if ([Cover2]::AudioPeak() -gt 0.001) { $script:LastSound = $now }

  # Fullscreen windows on the main monitor; the first one that isn't a browser/player is a game
  $procs = @([Cover2]::FullscreenPids() | ForEach-Object { Get-Process -Id $_ -ErrorAction SilentlyContinue } | Where-Object { $_ })
  $full  = @($procs | ForEach-Object { $_.ProcessName })
  $script:FullCount = $full.Count
  $gameP = $procs | Where-Object { $_.ProcessName -notin $NotGames } | Select-Object -First 1
  $game  = if ($gameP) { $gameP.ProcessName } else { $null }

  # Gaming page (+ FPS: fpsfeed.exe runs PresentMon; Macro Deck starts it because it runs elevated)
  if ($game) { $script:GameSeen++; $script:GameGone = 0 } else { $script:GameGone++; $script:GameSeen = 0 }
  if (-not $script:GamePage -and $script:GameSeen -ge $GameOnSec) {
    if (Set-DeckFolder $true) {
      $script:GamePage = $true; $script:Game = $game; $script:LastFps = $null
      Remove-Item "$FpsFile.stop" -ErrorAction SilentlyContinue
      Invoke-Deck 'run_action' @{ integrationId = 'app.macro-deck.system'; actionId = 'run-command'; parameters = @{
        shell = 'default'; timeout = 5; command = "start `"`" `"$FpsExe`" $($gameP.Id) `"$FpsFile`" $FpsMs" } } | Out-Null
      Log "Game '$game' (pid $($gameP.Id)) -> phone Gaming page + FPS"
    }
  } elseif ($script:GamePage -and $script:GameGone -ge $GameOffSec) {
    Set-DeckFolder $false | Out-Null; $script:GamePage = $false
    New-Item "$FpsFile.stop" -ItemType File -Force | Out-Null
    Set-DeckVar 'game_fps' 0
    Log "Game '$($script:Game)' closed -> phone back to previous page"
    Invoke-Phone '/game?on=0' | Out-Null; $script:GamePing = $null
  }
  # Deck Home's folder timer: while a game runs, 30 s without a touch on another page -> back to Gaming.
  # The phone forgets the game 20 s after the last ping, so a lost "on=0" can't keep it stuck.
  if ($script:GamePage -and (-not $script:GamePing -or ($now - $script:GamePing).TotalSeconds -ge 5)) {
    Invoke-Phone '/game?on=1' | Out-Null; $script:GamePing = $now   # also after a failure: no 2 s stall every pass
  }
  # (fpsfeed.exe pushes game_fps to Macro Deck itself every $FpsMs - no polling here)

  # Idle wallpaper: no input, no sound, nothing fullscreen
  $idle = [Cover2]::IdleSeconds()
  $want = $idle -ge $IdleSeconds -and ($now - $script:LastSound).TotalSeconds -ge $QuietSeconds -and
          $full.Count -eq 0 -and -not $script:GamePage
  if ($script:Recorder -and $script:Recorder.HasExited) { $script:Recorder = $null }

  if ($want) {
    $session = [string][Cover2]::LastInputTick()
    if ($script:CheckedSession -ne $session -and -not $script:Recorder -and -not $switched -and -not (Test-ShuttingDown)) {
      # Once per idle period: make sure the phone has a video of the current wallpaper
      $script:CheckedSession = $session
      $wp = Get-CurrentWallpaper
      $status = Invoke-Phone '/status'
      if ($wp -and $status -and $status -notmatch "name=$(Get-WallpaperId $wp) ") {
        Log "Phone video out of date -> recording $wp"
        $script:Recorder = Start-Process powershell -WindowStyle Hidden -PassThru -ArgumentList @(
          '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', "`"$(Join-Path $PSScriptRoot 'phone-wallpaper.ps1')`"",
          '-Wallpaper', "`"$wp`"", '-Name', (Get-WallpaperId $wp), '-Phone', $Phone)
      }
    }
    if (-not $script:Recorder -and (-not $script:SaverOn -or ($now - $script:SaverSent).TotalSeconds -ge 60)) {
      if (Invoke-Phone "/saver?on=1&id=$session") {
        if (-not $script:SaverOn) { Log "Idle $([int]$idle) s -> phone wallpaper on" }
        $script:SaverOn = $true; $script:SaverSent = $now
      }
    }
  } elseif ($script:SaverOn) {
    # Retry every pass until the phone confirms; a single lost request used to leave the video up
    if (Invoke-Phone '/saver?on=0') {
      $script:SaverOn = $false; $script:SaverOffFails = 0
      Log 'Laptop in use -> phone wallpaper off'
    } elseif ((++$script:SaverOffFails) % 20 -eq 1) { Log "phone wallpaper off FAILED (try $($script:SaverOffFails)), retrying" }
  }
}

# At login, give Wallpaper Engine time to start first
$waited = 0
while (-not (Get-Process wallpaper64 -ErrorAction SilentlyContinue) -and $waited -lt 120 -and -not (Test-ShuttingDown)) { Update-UsageHealth; Start-Sleep 5; $waited += 5 }
Update-UsageHealth
Start-Sleep 5

# If a previous run left the gaming wallpaper on, resume in "switched" state
# (it gets restored normally once the main screen is uncovered - no extra reload)
$switched = $false
if (Test-Path $StateFile) {
  if ((Get-Content $StateFile -Raw | ConvertFrom-Json).original) { $switched = $true } else { Remove-Item $StateFile }
}

Log "Started (pid $PID, switched=$switched)"
$on = 0; $off = 0; $tick = 0
while ($true) {
  if (Test-ShuttingDown) { Log 'Windows shutting down -> exit'; if ($script:UsageProc) { try { $script:UsageProc.Kill() } catch { } }; exit }
  # Desk phone: about once a second (every 3rd poll), and right away when the laptop wakes from idle
  $tick++
  if ($tick % 3 -eq 0 -or ($script:SaverOn -and [Cover2]::IdleSeconds() -lt 2)) {
    try { Update-Phone $switched } catch { Log "phone update error: $($_.Exception.Message)" }
  }
  if ($tick % 25 -eq 1) { Update-UsageHealth }   # every ~10 s

  $app = Get-CoveringApp
  if ($app) { $on++; $off = 0 } else { $off++; $on = 0 }

  if (-not $switched -and $on -ge $OnChecks) {
    $orig = Get-CurrentWallpaper
    if ($orig -and $orig -notlike '*wallpaper-switcher*') {
      @{ original = $orig } | ConvertTo-Json | Set-Content $StateFile
      if (Set-Wallpaper $GamingWP) { $switched = $true; Log "Covered by '$app' -> gaming wallpaper (saved $orig)" }
    }
  }
  elseif ($switched -and $off -ge $OffChecks) {
    $s = Get-Content $StateFile -Raw | ConvertFrom-Json
    if (Set-Wallpaper $s.original) {
      Remove-Item $StateFile
      $switched = $false
      Log "Main screen uncovered -> restored $($s.original)"
    }
  }
  Start-Sleep -Milliseconds $PollMs
}
