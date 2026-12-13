@echo off
rem Stops every running switcher and puts the original wallpaper back if it was switched.
powershell -NoProfile -ExecutionPolicy Bypass -Command "Get-CimInstance Win32_Process -Filter \"Name='powershell.exe'\" | Where-Object { $_.CommandLine -like '*wallpaper-switcher\switcher.ps1*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }; $s='%~dp0state.json'; if(Test-Path $s){ $o=(Get-Content $s -Raw|ConvertFrom-Json).original; & 'C:\Program Files (x86)\Steam\steamapps\common\wallpaper_engine\wallpaper64.exe' -control openWallpaper -file $o -monitor 1; Remove-Item $s }; Remove-Item '%~dp0switcher.pid' -EA SilentlyContinue"
echo Switcher stopped.
