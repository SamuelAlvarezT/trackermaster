@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Validacion del asistente personal: solo metadatos y existencia de informes.
echo No se enviaran metricas a modelos, no se publicaran informes ni se cambiaran metas.
node --experimental-strip-types agent/cli.ts pilot-check
set "result=%errorlevel%"
if "%result%"=="0" echo ASISTENTE PERSONAL CONECTADO. Candidato para un unico informe identificado.
if "%result%"=="2" echo SIN CANDIDATO VERIFICADO. Revisa la sincronizacion o existencia de informes antes de publicar.
if not "%result%"=="0" if not "%result%"=="2" echo VALIDACION NO CONFIRMADA. No publiques informes todavia.
exit /b %result%
