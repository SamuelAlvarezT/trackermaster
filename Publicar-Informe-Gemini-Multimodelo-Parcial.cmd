@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Piloto excepcional del 25/12/2026: exactamente tres habitos desconocidos y cero tareas desconocidas.
echo Comprobando presupuesto y cobertura sin contactar a Gemini.
node --experimental-strip-types agent/cli.ts pilot-route-partial-check 2026-12-25
set "status=%errorlevel%"
if "%status%"=="3" (echo EL INFORME YA EXISTE. No se modificara. & exit /b 0)
if not "%status%"=="0" (echo PILOTO BLOQUEADO. La evidencia o el presupuesto no coinciden. No se contacto a Gemini. & exit /b %status%)
echo Se creara un unico informe privado marcado como COBERTURA PARCIAL.
echo Los tres habitos desconocidos no contaran como exitos ni fallos.
echo Google recibira solo totales agregados de habitos evaluables, conteos de tareas, minutos Focus y diferencia de enfoque.
echo Sin nombres, titulos, IDs, notas, diario, finanzas ni diferencias de cumplimiento de habitos.
echo Maximo dos generaciones de 35 segundos: Gemini 3.5 Flash-Lite y, solo ante un fallo recuperable, Gemini 3.1 Flash-Lite.
echo Si fallan, se conserva el resumen local. No se cambiaran metas, informes anteriores ni automatizaciones.
echo Confirma Free Tier y cuota disponible en AI Studio.
choice /c SN /n /m "Autorizas la prueba real parcial y la publicacion de este unico informe? [S/N] "
if not "%errorlevel%"=="1" (echo CANCELADO. & exit /b 1)
node --experimental-strip-types agent/cli.ts pilot-route-partial-create 2026-12-25 --confirm-dec25-routed-partial-free-tier
set "status=%errorlevel%"
if "%status%"=="0" echo INFORME PARCIAL PUBLICADO Y VERIFICADO. Revisa selectedModel y fallbackAttempted.
if not "%status%"=="0" echo PUBLICACION NO CONFIRMADA. No repitas antes de revisar el resultado.
exit /b %status%
