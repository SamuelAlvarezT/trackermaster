@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Comparacion de Gemini 3.5 Flash-Lite y Gemini 3.1 Flash-Lite.
echo Primero se comprueba el contador local, sin leer Firebase ni contactar a Gemini.
node --experimental-strip-types agent/cli.ts synthetic-budget
set "status=%errorlevel%"
if not "%status%"=="0" (echo COMPARACION NO DISPONIBLE. No se hicieron solicitudes a Gemini. & exit /b %status%)
echo Se usara el mismo caso FICTICIO de informe diario completo con ambos modelos.
echo Como maximo: una comprobacion de autenticacion y dos solicitudes de generacion.
echo No se leeran datos personales ni se publicaran informes; no se cambiara el limite regular.
echo Verifica primero en AI Studio que el proyecto sigue en Free Tier y tiene cuota suficiente.
choice /c SN /n /m "Confirmas Free Tier, cuota y autorizas las dos pruebas ficticias? [S/N] "
if not "%errorlevel%"=="1" (echo Comparacion cancelada. & exit /b 1)
node --experimental-strip-types agent/cli.ts synthetic-compare --confirm-free-tier-two
set "status=%errorlevel%"
if "%status%"=="0" echo COMPARACION SINTETICA COMPLETADA. Ambos modelos respondieron.
if not "%status%"=="0" echo COMPARACION INCOMPLETA O BLOQUEADA. No repitas sin revisar el resultado.
exit /b %status%
