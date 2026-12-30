@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Antigravity: auditor semanal especializado. Vista previa local.
node --experimental-strip-types agent/cli.ts antigravity-budget
if errorlevel 1 (
  echo PRUEBA BLOQUEADA SIN CONTACTAR A GOOGLE. Revisa el motivo en reason.
  echo Si ya existe una reserva de hoy, espera el siguiente dia de cuota.
  exit /b 2
)
echo Prueba ficticia exclusivamente, sin Firebase ni datos personales.
echo Una interaccion remota, limite objetivo 4000 tokens, hasta ocho consultas de estado.
echo El agente puede ejecutar varios pasos. La cancelacion puede no quedar confirmada.
echo Verifica en AI Studio Free Tier y cuota antes de seguir.
choice /c SN /n /m "Autorizas esta unica prueba ficticia? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
node --experimental-strip-types agent/cli.ts antigravity-validate --confirm-one-synthetic-free-tier
set "status=%errorlevel%"
if "%status%"=="0" echo ANTIGRAVITY VALIDADO. Aun no habilitado en informes reales.
if not "%status%"=="0" echo VALIDACION NO COMPLETADA. No repitas sin revisar el resultado.
exit /b %status%
