# Switches the Windows output device (audiodev.exe set <name>) when a deck volume slider moves.
# Skipped during Macro Deck's first 60 s: at startup every volume variable gets its first value,
# which fires "Variable Changed" and would otherwise switch the output on every boot.
param([Parameter(Mandatory)][string]$Device)
$host_ = Get-Process MacroDeckHost -ErrorAction SilentlyContinue | Sort-Object StartTime | Select-Object -First 1
if ($host_ -and ((Get-Date) - $host_.StartTime).TotalSeconds -lt 60) { exit 0 }
& "$PSScriptRoot\audiodev.exe" set $Device
