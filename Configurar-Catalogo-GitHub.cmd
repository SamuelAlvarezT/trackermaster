@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Configuracion exclusiva del catalogo TrackMaster y secretos del repositorio privado.
node "web\deploy\configure-catalog-agent.cjs" --configure
exit /b %errorlevel%
