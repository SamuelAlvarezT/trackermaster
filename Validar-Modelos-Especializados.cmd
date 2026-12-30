@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Validacion de especialistas: Gemma, Flash avanzado, Hydrogen, Helium, Embedding y Decision 1.
echo Vista previa local, sin contactar a Google ni Firebase.
node --experimental-strip-types agent/cli.ts specialist-preview
if errorlevel 1 exit /b 1
echo Se usaran exclusivamente casos FICTICIOS, una generacion por modelo pendiente y hasta el presupuesto diario configurado.
echo No se leera Firebase, no se publicaran informes ni se cambiaran programaciones.
echo Verifica Free Tier y cuota en AI Studio. Los modelos no disponibles se omiten o se registran como fallidos.
choice /c SN /n /m "Autorizas validar los modelos pendientes con datos ficticios? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
node --experimental-strip-types agent/cli.ts specialist-batch --confirm-synthetic-free-tier
exit /b %errorlevel%
