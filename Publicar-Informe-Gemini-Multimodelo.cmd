@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
for /f %%D in ('node -e "console.log(new Intl.DateTimeFormat('en-CA',{timeZone:'America/Bogota'}).format(new Date(Date.now()-86400000)))"') do set "day=%%D"
if not defined day exit /b 1
echo Piloto manual Gemini multimodelo: ultimo dia cerrado %day% en Colombia.
echo Comprobando presupuesto y cobertura, sin contactar a Gemini.
node --experimental-strip-types agent/cli.ts pilot-route-check %day%
set "status=%errorlevel%"
if "%status%"=="3" (echo EL INFORME YA EXISTE. No se modificara. & exit /b 0)
if "%status%"=="4" (echo COBERTURA INCOMPLETA. No se enviaran metricas a Google. & exit /b 4)
if not "%status%"=="0" (echo PILOTO BLOQUEADO. No se enviaron metricas a Gemini. Revisa el resultado. & exit /b %status%)
echo Maximo dos solicitudes: Gemini 3.5 Flash-Lite y SOLO si falla de forma recuperable, Gemini 3.1 Flash-Lite.
echo Solo se enviaran conteos agregados de tareas y habitos, minutos Focus y diferencias disponibles.
echo Sin nombres, titulos, identificadores, notas, diario o finanzas. No se cambiaran metas, informes previos ni automatizaciones.
echo Se creara un unico informe privado en Firebase. Si fallan los modelos, se conserva el resumen local.
echo Verifica en AI Studio que el proyecto sigue en Free Tier y tiene cuota para hasta dos solicitudes.
choice /c SN /n /m "Confirmas Free Tier, cuota y autorizas la prueba real y publicacion? [S/N] "
if not "%errorlevel%"=="1" (echo CANCELADO. & exit /b 1)
node --experimental-strip-types agent/cli.ts pilot-route-create %day% --confirm-routed-free-tier-aggregate
set "status=%errorlevel%"
if "%status%"=="0" echo INFORME PUBLICADO Y VERIFICADO. Revisa selectedModel y fallbackAttempted.
if not "%status%"=="0" echo PUBLICACION NO CONFIRMADA. No repitas antes de revisar el resultado.
exit /b %status%
