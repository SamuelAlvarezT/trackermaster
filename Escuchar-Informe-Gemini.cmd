@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
if "%~1"=="" (
  echo Indica el ID del informe, por ejemplo daily-2026-12-25.
  exit /b 2
)
node --experimental-strip-types agent/cli.ts report-tts-budget
if errorlevel 1 (
  echo AUDIO BLOQUEADO. Revisa reason. Primero valida Gemini TTS.
  exit /b 2
)
echo Se leera exclusivamente un informe guardado, sin cambiar Firebase.
echo Google recibira solo totales de tareas, habitos y Focus y el estado del periodo.
echo No se enviaran nombres, notas, diario, finanzas, fechas ni texto de analisis.
echo El WAV se guardara en agent-state\report-audio, fuera del sitio web.
echo Una generacion como maximo, sin reintentos. Confirma Free Tier y cuota.
choice /c SN /n /m "Autorizas generar el resumen de audio privado? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
node --experimental-strip-types agent/cli.ts report-tts-create "%~1" --confirm-speak-aggregate-free-tier
set "status=%errorlevel%"
if "%status%"=="0" echo AUDIO LISTO. Abre la ruta path indicada para escucharlo.
if not "%status%"=="0" echo AUDIO NO CONFIRMADO. No repitas sin revisar el resultado.
exit /b %status%
