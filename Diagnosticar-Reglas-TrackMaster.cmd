@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Diagnostico de solo lectura: no se publicaran reglas ni se leeran datos personales.
node "web\deploy\publish-validated-rules.cjs" --diagnose
exit /b %errorlevel%
