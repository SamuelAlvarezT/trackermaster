@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Reintento exclusivo de Gemini 3.1 Flash-Lite, sin repetir Gemini 3.5 Flash-Lite.
echo Verificando el informe ficticio previo y el presupuesto, sin contactar a Google ni Firebase.
node --experimental-strip-types agent/cli.ts synthetic-retry-budget
set "status=%errorlevel%"
if not "%status%"=="0" (echo REINTENTO BLOQUEADO. No se hizo ninguna solicitud. & exit /b %status%)
echo Se conserva el resultado previo. Una sola generacion ficticia, con tiempo maximo de 35 segundos.
echo Antes de continuar confirma en AI Studio que el proyecto sigue en Free Tier y conserva cuota.
choice /c SN /n /m "Autorizas una sola generacion ficticia para Gemini 3.1 Flash-Lite? [S/N] "
if not "%errorlevel%"=="1" (echo Reintento cancelado. & exit /b 1)
node --experimental-strip-types agent/cli.ts synthetic-retry --confirm-free-tier-one
set "status=%errorlevel%"
if "%status%"=="0" echo COMPARACION COMPLETADA CON REINTENTO UNICO.
if not "%status%"=="0" echo REINTENTO NO CONFIRMADO. No lo repitas: revisa el resultado.
exit /b %status%
