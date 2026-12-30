@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Validando contratos de voz, sin llamadas a Google.
set "workers=1"
for /f "delims=" %%W in ('powershell.exe -NoProfile -File "%~dp0app\gradle-workers.ps1"') do if "%%W"=="2" set "workers=2"
call gradlew.bat --offline :core:data:testDebugUnitTest --tests "*ReportSpeechContractTest" --tests "*TaskTranscribeContractTest" --max-workers=%workers%
if errorlevel 1 (echo PRUEBAS NO COMPLETADAS. No se instalara la aplicacion. & exit /b 1)
powershell.exe -NoProfile -File "%~dp0app\actualizar-android.ps1"
set "status=%errorlevel%"
if "%status%"=="0" echo GEMINI TTS INSTALADO. En Estadisticas pulsa Escuchar con Gemini.
exit /b %status%
