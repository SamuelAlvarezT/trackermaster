@echo off
setlocal
title TrackMaster en PC

cd /d "%~dp0web" || goto missing_folder
if not exist "package.json" goto missing_folder

where npm.cmd >nul 2>&1
if errorlevel 1 goto missing_node

if not exist ".env.local" goto missing_config
if not exist "node_modules\.bin\vite.cmd" (
    echo Instalando dependencias de TrackMaster por primera vez...
    call npm.cmd ci
    if errorlevel 1 goto failed
)

set "BROWSER=%ProgramFiles%\BraveSoftware\Brave-Browser\Application\brave.exe"
if not exist "%BROWSER%" set "BROWSER=%LOCALAPPDATA%\BraveSoftware\Brave-Browser\Application\brave.exe"
if not exist "%BROWSER%" set "BROWSER=none"
echo TrackMaster abrira Brave si esta instalado.
echo Enlace: http://localhost:5173/?agenda
echo Inicia sesion con tu cuenta para ver el estado de Firebase en la parte superior.
echo El contador muestra el ultimo reporte de Android y la fecha en que se recibio.
echo Si no hay reporte, revisa Ajustes de TrackMaster en el telefono y manten la app abierta.
echo Deja esta ventana abierta mientras uses TrackMaster.
set "TRACKMASTER_WINDOWS_CONTEXT=1"
node "node_modules\vite\bin\vite.js" --configLoader native --host localhost --port 5173 --strictPort --open "/?agenda"
if errorlevel 1 goto failed
exit /b 0

:missing_folder
echo No se encontro la carpeta web de TrackMaster junto a este archivo.
goto failed

:missing_node
echo No se encontro npm. Instala Node.js y vuelve a abrir este archivo.
goto failed

:missing_config
echo Falta web\.env.local. Configura Firebase siguiendo docs\cloud-sync\SETUP.md.
goto failed

:failed
echo.
echo Si el puerto 5173 ya esta ocupado por TrackMaster, abre http://localhost:5173/?agenda
pause
exit /b 1
