@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Validando contrato local de Gemini Transcribe 1. No se contactara a Google.
set "workers=1"
for /f "delims=" %%W in ('powershell.exe -NoProfile -File "%~dp0app\gradle-workers.ps1"') do if "%%W"=="2" set "workers=2"
call gradlew.bat --offline :core:data:testDebugUnitTest --tests "*TaskTranscribeContractTest" --max-workers=%workers%
if errorlevel 1 (echo PRUEBAS NO COMPLETADAS. No se instalara la aplicacion. & exit /b 1)
powershell.exe -NoProfile -File "%~dp0app\actualizar-android.ps1"
set "status=%errorlevel%"
if "%status%"=="0" echo TRANSCRIBE 1 INSTALADO. En Tareas pulsa Voz y valida con la frase ficticia.
exit /b %status%
