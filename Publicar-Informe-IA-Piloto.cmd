@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Comprobacion previa de solo lectura: informe diario del 2026-12-24 y presupuesto.
echo Si Android no ha completado la sincronizacion de ese dia, no se contactara a Gemini.
node --experimental-strip-types agent/cli.ts pilot-ai-check 2026-12-24
set "status=%errorlevel%"
if "%status%"=="3" (echo EL INFORME YA EXISTE. No se modificara. & exit /b 0)
if "%status%"=="4" (echo COBERTURA PARCIAL. No se contactara a Gemini ni se solicitara autorizacion. & echo unknownHabitCount: habitos con evidencia desconocida. unknownTaskCount: tareas sin fecha de finalizacion verificable. & exit /b 4)
if not "%status%"=="0" (echo NO SE AUTORIZA EL PILOTO: revisa sincronizacion, informe y cuota. & exit /b %status%)
echo Se creara solo un informe nuevo del 24 de diciembre en Firebase privado, si sus datos son completos.
echo Google Gemini 3.5 Flash-Lite recibira metricas REALES agregadas: conteos de tareas y habitos sin nombres, minutos de Focus y diferencias agregadas.
echo NO se enviaran titulos, nombres, identificadores, notas, conversaciones del diario ni datos financieros.
echo La unica generacion tiene limite de 35 segundos. Si falla, se conservara el resumen local.
echo No se modificaran metas, propuestas, informes anteriores, reglas, GitHub ni programaciones.
echo Confirma que AI Studio sigue en Free Tier y tiene cuota disponible.
choice /c SN /n /m "Autorizas enviar esas metricas agregadas a Google y publicar el informe unico? [S/N] "
if not "%errorlevel%"=="1" (echo Piloto cancelado. & exit /b 1)
node --experimental-strip-types agent/cli.ts pilot-ai-create 2026-12-24 --confirm-aggregate-to-google
set "status=%errorlevel%"
if "%status%"=="0" echo INFORME PILOTO PUBLICADO Y VERIFICADO. Revisa la fuente del resumen.
if not "%status%"=="0" echo PUBLICACION NO CONFIRMADA. No repitas sin revisar el resultado y la reserva.
exit /b %status%
