@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
node --experimental-strip-types agent/cli.ts antigravity-preview
if errorlevel 1 exit /b 1
echo Solo informes semanales cerrados, completos y con tareas verificables.
echo Google recibira totales numericos de tareas, habitos y minutos Focus.
echo Se guardara una interaccion remota en Google. Sin titulos, notas, diario ni finanzas.
echo Herramienta personalizada sin implementacion. No se ejecutara ninguna accion externa.
echo Maximo una interaccion por dia, dentro de tu limite local; sin aumentar cuota.
echo No se cambian metas ni horarios. Verifica Free Tier y condiciones de datos en AI Studio.
choice /c SN /n /m "Autorizas esta auditoria automatica de agregados semanales? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
node --experimental-strip-types agent/cli.ts antigravity-enable --confirm-weekly-aggregate-free-tier
exit /b %errorlevel%
