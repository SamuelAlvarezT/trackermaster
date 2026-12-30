@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo TrackMaster - comprobacion local de la integracion Gemini.
echo Sin solicitudes a Google o Firebase. No abre credenciales ni activa automatizaciones.
node --experimental-strip-types agent/cli.ts model-route-preview
set "status=%errorlevel%"
if "%status%"=="0" echo POLITICA GEMINI VERIFICADA LOCALMENTE.
exit /b %status%
