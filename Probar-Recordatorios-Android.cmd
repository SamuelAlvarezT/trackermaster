@echo off
setlocal
cd /d "%~dp0" || exit /b 1
if not exist ".gradle\claude-tmp" mkdir ".gradle\claude-tmp"
set "LOG=%~dp0.gradle\claude-tmp\resultado.txt"
set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
echo INICIO %date% %time%> "%LOG%"
echo.
echo 1 de 3. Ejecutando las pruebas. Puede tardar varios minutos.
call gradlew.bat --offline --console=plain :core:domain:testDebugUnitTest :app:testDebugUnitTest --tests "com.trackermaster.app.reminder.*" --tests "com.trackermaster.core.domain.*" --tests "com.trackermaster.feature.habits.*" >> "%LOG%" 2>&1
if errorlevel 1 (
  echo RESULTADO PRUEBAS FALLARON>> "%LOG%"
  echo Las pruebas fallaron. No se instalo nada en el telefono.
  goto fin
)
echo RESULTADO PRUEBAS OK>> "%LOG%"
echo 2 de 3. Compilando e instalando en el telefono. Se conservan tus datos.
powershell.exe -NoProfile -File "%~dp0app\actualizar-android.ps1" >> "%LOG%" 2>&1
if errorlevel 1 (
  echo RESULTADO INSTALACION FALLO>> "%LOG%"
  echo No se completo la instalacion.
  goto fin
)
echo RESULTADO INSTALACION OK>> "%LOG%"
echo 3 de 3. Comprobando la alarma del recordatorio.
timeout /t 10 /nobreak >nul
"%ADB%" shell dumpsys alarm | findstr /c:"com.trackermaster.REMIND" >> "%LOG%" 2>&1
"%ADB%" shell "dumpsys package com.trackermaster.app | grep -E 'POST_NOTIFICATIONS|SCHEDULE_EXACT'" >> "%LOG%" 2>&1
"%ADB%" shell appops get com.trackermaster.app SCHEDULE_EXACT_ALARM >> "%LOG%" 2>&1
"%ADB%" shell getprop ro.build.version.release >> "%LOG%" 2>&1
echo Listo. La app quedo actualizada.
:fin
echo FIN>> "%LOG%"
echo.
echo Avisale a Claude que ya termino.
pause
