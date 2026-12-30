@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
set "model=%~1"
if not defined model set "model=gemini-decision-2"
echo Comprobacion de presupuesto local para %model%. Sin contacto con Google ni Firebase.
node --experimental-strip-types agent/cli.ts specialist-budget "%model%"
set "status=%errorlevel%"
if not "%status%"=="0" (echo PRUEBA BLOQUEADA. No se hizo ninguna solicitud a Google. & exit /b %status%)
echo Una consulta de metadatos y como maximo una solicitud ficticia, hasta 90 segundos.
echo No se leeran registros personales ni se publicaran informes. No se aumentara el limite configurado.
echo Verifica Free Tier y cuota disponible en AI Studio antes de seguir.
choice /c SN /n /m "Autorizas la prueba ficticia de este modelo? [S/N] "
if not "%errorlevel%"=="1" (echo CANCELADO. & exit /b 1)
node --experimental-strip-types agent/cli.ts specialist-validate "%model%" --confirm-one-synthetic-free-tier
set "status=%errorlevel%"
if "%status%"=="0" echo MODELO VALIDADO CON CASO FICTICIO.
if not "%status%"=="0" echo VALIDACION NO COMPLETADA. No repitas sin revisar el resultado.
exit /b %status%
