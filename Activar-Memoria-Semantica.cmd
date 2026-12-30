@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
node --experimental-strip-types agent/cli.ts memory-preview
if errorlevel 1 exit /b 1
echo Embedding 2 creara vectores de periodos cerrados con cobertura completa.
echo Google recibira exclusivamente totales de tareas, habitos y Focus; sin titulos, IDs, fechas exactas, diario ni finanzas.
echo Los vectores se guardaran en el PC cifrados con AES-256-GCM y una clave protegida por DPAPI de este usuario de Windows.
echo No se escribira Firebase ni se llamara a Gemini ahora. No se cambiara el limite configurado ni las programaciones.
echo Solo activa envios futuros si confirmas Free Tier en AI Studio.
choice /c SN /n /m "Autorizas la memoria semantica de metricas agregadas? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
node --experimental-strip-types agent/cli.ts memory-enable --confirm-aggregate-memory-free-tier
exit /b %errorlevel%
