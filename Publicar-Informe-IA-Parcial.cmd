@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Piloto excepcional del 24/12/2026: comprueba cobertura y presupuesto sin contactar a Gemini.
node --experimental-strip-types agent/cli.ts pilot-ai-partial-check 2026-12-24
set "status=%errorlevel%"
if "%status%"=="3" (echo EL INFORME YA EXISTE. No se modificara. & exit /b 0)
if not "%status%"=="0" (echo PILOTO BLOQUEADO. Debe haber exactamente un compromiso de habito desconocido, cero tareas desconocidas y sincronizacion fresca. & exit /b %status%)
echo Este informe se guardara como DATOS PARCIALES. El habito desconocido no contara como exito ni como fallo.
echo Gemini 3.5 Flash-Lite recibira solo recuentos agregados de habitos y tareas, minutos Focus y diferencias disponibles.
echo No se enviaran nombres, titulos, IDs, notas, diario o datos financieros. No se inferira el resultado faltante.
echo Una sola generacion de hasta 35 segundos; si falla, se conserva el resumen local con advertencia de cobertura.
echo Solo se creara este informe nuevo en Firebase. No se cambiaran metas, historial, reglas, GitHub ni programaciones.
echo Confirma que AI Studio sigue en Free Tier y tiene cuota disponible.
choice /c SN /n /m "Autorizas expresamente el envio de metricas PARCIALES a Google y la publicacion de este informe? [S/N] "
if not "%errorlevel%"=="1" (echo Piloto cancelado. & exit /b 1)
node --experimental-strip-types agent/cli.ts pilot-ai-partial-create 2026-12-24 --confirm-partial-aggregate-to-google
set "status=%errorlevel%"
if "%status%"=="0" echo INFORME PARCIAL PUBLICADO Y VERIFICADO. Revisa la fuente del resumen.
if not "%status%"=="0" echo PUBLICACION NO CONFIRMADA. No repitas sin revisar el resultado y la reserva.
exit /b %status%
