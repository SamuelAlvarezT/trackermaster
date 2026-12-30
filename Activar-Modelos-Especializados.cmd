@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
node --experimental-strip-types agent/cli.ts model-route-preview
if errorlevel 1 exit /b 1
echo Activacion de rutas para informes futuros del agente de PC: Gemma diario, Flash avanzado o Helium semanal, Hydrogen mensual.
echo Solo modelos con prueba ficticia reciente y exitosa. Los informes parciales o provisionales siguen locales.
echo Autorizar permite a futuras ejecuciones del agente enviar metricas REALES de tareas, habitos y Focus agregadas a Google.
echo Sin titulos, identificadores, notas, diario ni finanzas. Se mantiene el limite diario configurado.
echo No inicia ni cambia programaciones, no llama a Gemini ahora, no toca Android ni escribe Firebase ahora.
echo Confirma Free Tier y cuota antes de habilitar.
choice /c SN /n /m "Autorizas estas rutas automaticas de informes futuros? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
node --experimental-strip-types agent/cli.ts specialist-enable --confirm-aggregate-reports-free-tier
exit /b %errorlevel%
