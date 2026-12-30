@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Validacion de solo lectura de la identidad exclusiva para los reintentos locales.
node "web\agent\catalog-local.mjs" health
exit /b %errorlevel%
