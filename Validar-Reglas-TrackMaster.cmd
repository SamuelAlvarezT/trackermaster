@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Validacion local de reglas de TrackMaster. Solo proyecto ficticio demo-trackmaster.
echo No se utiliza Firebase de produccion ni se publican reglas.
set "CI=true"
set "TRACKMASTER_TEST_PORT=8285"
rem Use an isolated CLI configuration rather than the user's Firebase login.
set "XDG_CONFIG_HOME=%TEMP%\TrackMaster-rules-validation"
set "FIREBASE_TOKEN="
set "GOOGLE_APPLICATION_CREDENTIALS="
if not exist "web\node_modules\firebase-tools\lib\bin\firebase.js" (
  echo Falta la dependencia local firebase-tools.
  exit /b 1
)
node "web\node_modules\firebase-tools\lib\bin\firebase.js" emulators:exec --config firebase.assistant-test.json --project demo-trackmaster --only firestore "cd web && node node_modules/vitest/vitest.mjs run --config vitest.rules.config.ts --configLoader native"
set "resultado=%errorlevel%"
if "%resultado%"=="0" (
  echo VALIDACION DE REGLAS COMPLETADA CORRECTAMENTE.
) else (
  echo VALIDACION DE REGLAS NO COMPLETADA. Codigo %resultado%.
)
exit /b %resultado%
