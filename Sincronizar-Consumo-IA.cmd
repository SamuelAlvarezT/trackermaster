@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Vista previa del contador local: sin llamadas a Gemini ni acceso a Firebase.
node --experimental-strip-types agent/cli.ts meter-preview
if not "%errorlevel%"=="0" (echo CONTADOR NO VALIDADO. No se publicara nada. & exit /b 1)
echo Se publicaran exclusivamente los recuentos de consumo por modelo, latencia, tokens, fecha y limite local en Firebase privado.
echo No se enviaran registros personales, prompts, credenciales ni textos de los informes.
echo Se mantendran intactos los informes, metas, programaciones y estado de ejecucion automatica.
echo Puede contabilizar lecturas de Firestore y una escritura. No consume cuota de Gemini.
choice /c SN /n /m "Autorizas sincronizar solo este contador en Firebase? [S/N] "
if not "%errorlevel%"=="1" (echo Sincronizacion cancelada. & exit /b 1)
node --experimental-strip-types agent/cli.ts meter-sync --confirm-meter-only
set "status=%errorlevel%"
if "%status%"=="0" echo CONSUMO DE IA SINCRONIZADO Y VERIFICADO. Recarga TrackMaster en Brave.
if not "%status%"=="0" echo SINCRONIZACION NO CONFIRMADA. No se repetira automaticamente.
exit /b %status%
