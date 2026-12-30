@echo off
cd /d "%~dp0web" || exit /b 1
powershell.exe -NoProfile -File ".\agent\alta.ps1"
pause
