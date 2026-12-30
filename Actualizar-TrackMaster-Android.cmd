@echo off
cd /d "%~dp0" || exit /b 1
powershell.exe -NoProfile -File "%~dp0app\actualizar-android.ps1"
set "resultado=%errorlevel%"
pause
exit /b %resultado%
