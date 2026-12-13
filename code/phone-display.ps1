<#
  phone-display.ps1 - sets the desk phone's screen brightness over Wi-Fi (wireless adb).
  Called by Macro Deck automations:
    phone-display.ps1 -Action Bright   (Macro Deck started / phone connected -> max brightness)
    phone-display.ps1 -Action Dim      (Macro Deck stopping, i.e. laptop shutting down -> minimum)
  The screen itself is never turned off: the phone has a PIN the laptop cannot enter.
  Phone: Moto E3 Power (XT1706) on the home router Wi-Fi, found by its Wi-Fi MAC.
  If the phone restarts, wireless adb must be re-enabled once over USB:
    %USERPROFILE%\platform-tools\adb.exe tcpip 5555
  Log: phone-display.log next to this file.
#>
param([ValidateSet('Bright', 'Dim')][string]$Action = 'Bright')

$adb      = "$env:USERPROFILE\platform-tools\adb.exe"
$phoneMac = 'AA-BB-CC-DD-EE-FF'   # the phone's Wi-Fi MAC
$lastIp   = '192.168.1.20'
$port     = 5555
$log      = Join-Path $PSScriptRoot 'phone-display.log'

function Log($m) {
    try {
        "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') [$Action] $m" | Add-Content -Path $log -Encoding utf8
        if ((Get-Item $log).Length -gt 200KB) { Get-Content $log -Tail 300 | Set-Content $log -Encoding utf8 }
    } catch {}
}

function Find-PhoneIps {
    # Live ARP entries for the phone's MAC first (skip 'Permanent' leftovers like the old hotspot one), then the last known IP.
    $live = Get-NetNeighbor -AddressFamily IPv4 -ErrorAction SilentlyContinue |
            Where-Object { $_.LinkLayerAddress -eq $phoneMac -and $_.State -in 'Reachable', 'Stale', 'Delay', 'Probe' } |
            ForEach-Object IPAddress
    return @($live) + $lastIp | Select-Object -Unique
}

function Connect-Phone {
    foreach ($ip in Find-PhoneIps) {
        $target = "${ip}:$port"
        $job = Start-Job { param($a, $t) & $a connect $t 2>&1 } -ArgumentList $adb, $target
        if (-not (Wait-Job $job -Timeout 4)) { Stop-Job $job; Remove-Job $job -Force; continue }
        $out = (Receive-Job $job) -join ' '; Remove-Job $job -Force
        if ($out -match 'connected to' -and ((& $adb -s $target get-state 2>&1) -join '') -eq 'device') { return $target }
    }
    return $null
}

$level = if ($Action -eq 'Dim') { 0 } else { 115 }   # 115/255 = 45% brightness when connected
# Dim must be quick (laptop is shutting down); Bright may wait for the phone to come online.
$deadline = if ($Action -eq 'Dim') { (Get-Date).AddSeconds(8) } else { (Get-Date).AddMinutes(5) }

while ((Get-Date) -lt $deadline) {
    $t = Connect-Phone
    if ($t) {
        & $adb -s $t shell settings put system screen_brightness_mode 0 | Out-Null
        & $adb -s $t shell settings put system screen_brightness $level | Out-Null
        Log "Brightness $level set on $t"
        exit 0
    }
    Start-Sleep -Seconds $(if ($Action -eq 'Dim') { 1 } else { 10 })
}
Log 'Phone not reachable. If it restarted, plug it in by USB once and run: adb tcpip 5555'
exit 1
