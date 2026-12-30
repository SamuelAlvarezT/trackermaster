@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Validando clasificacion local, privacidad y respaldo Decision 1/2. No se contactara a Google durante las pruebas nuevas.
set "workers=1"
for /f "delims=" %%W in ('powershell.exe -NoProfile -File "%~dp0app\gradle-workers.ps1"') do if "%%W"=="2" set "workers=2"
echo Gradle: %workers% worker(s), segun RAM disponible.
call gradlew.bat --offline :core:domain:testDebugUnitTest --tests "*TaskPriorityRulesTest" :core:data:testDebugUnitTest --tests "*TaskDecisionContractTest" --max-workers=%workers%
if errorlevel 1 (echo PRUEBAS NO COMPLETADAS. No se instalara la aplicacion. & exit /b 1)
echo Pruebas correctas. Actualizando la variante principal con conservacion de datos y verificacion de firma.
powershell.exe -NoProfile -File "%~dp0app\actualizar-android.ps1"
set "status=%errorlevel%"
if "%status%"=="0" echo DECISION 1 Y 2 INSTALADOS EN TRACKMASTER. Activa el respaldo en Tareas tras confirmar Free Tier.
exit /b %status%
