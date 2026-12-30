@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Comprobacion de solo lectura: verificando si el informe anterior existe.
node --experimental-strip-types agent/cli.ts pilot-status 2026-12-23
set "status=%errorlevel%"
if "%status%"=="3" (echo EL INFORME YA EXISTE. Se conserva sin cambios. & exit /b 0)
if not "%status%"=="0" (echo NO SE PUDO VERIFICAR EL INFORME. No se publicara. & exit /b 1)
echo Piloto: crear solamente el informe diario del 2026-12-23 en tu Firebase privado.
echo Usara metricas sincronizadas con el motor local; cero llamadas a Gemini u otros modelos.
echo No sustituira informes, no creara propuestas ni cambiara habitos, metas o programaciones.
echo Puede consumir lecturas de Firestore y una escritura. No se enviaran datos a GitHub.
echo Asegurate de que Android haya terminado de sincronizar.
choice /c SN /n /m "Autorizas publicar este unico informe? [S/N] "
if not "%errorlevel%"=="1" (echo Publicacion cancelada. & exit /b 1)
node --experimental-strip-types agent/cli.ts pilot-create 2026-12-23 --confirm-create-only
set "result=%errorlevel%"
if "%result%"=="0" echo INFORME PERSONAL LOCAL PUBLICADO Y VERIFICADO.
if not "%result%"=="0" echo PUBLICACION NO CONFIRMADA. Comprueba si existe el informe antes de repetir.
exit /b %result%
