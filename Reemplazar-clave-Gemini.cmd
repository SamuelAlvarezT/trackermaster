@echo off
cd /d "%~dp0"
powershell.exe -NoProfile -File "%~dp0web\agent\validate-live.ps1" -ReplaceGeminiKey
echo.
pause
