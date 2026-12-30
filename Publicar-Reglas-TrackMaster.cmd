@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Comparacion y publicacion segura de reglas de Firebase TrackMaster.
node "web\deploy\publish-validated-rules.cjs" --publish
exit /b %errorlevel%
