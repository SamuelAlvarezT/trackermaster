@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Reintento exclusivamente de modelos que devolvieron HTTP 503 hoy.
echo Maximo una solicitud ficticia adicional por modelo fallido; se conserva el recibo de la primera prueba.
echo No se repiten respuestas exitosas, reservas incompletas ni errores de cuota o autenticacion.
echo No se lee Firebase ni se envian datos personales. Verifica Free Tier y cuota.
choice /c SN /n /m "Autorizas los reintentos ficticios HTTP 503? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
node --experimental-strip-types agent/cli.ts specialist-batch --confirm-synthetic-retry-free-tier
exit /b %errorlevel%
