@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
node --experimental-strip-types agent/cli.ts model-route-preview
if errorlevel 1 exit /b 1
echo Se creara una tarea de Windows para informes privados diarios, semanales y mensuales.
echo Horarios: 08:00 a diario, domingo 20:00 y al iniciar sesion. Solo mientras tu usuario tenga sesion activa.
echo No se recuperaran periodos cerrados antes de hoy; hasta 7 dias, 2 semanas y 2 meses recientes por ejecucion.
echo Solo con Android sincronizado. Los pilotos y los informes definitivos completos se conservan.
echo Gemini recibe totales agregados, nunca titulos, notas, diario o finanzas. Hasta 2 llamadas por informe, dentro del limite diario.
echo Puede leer y escribir informes y propuestas en Firebase privado. No aprueba propuestas ni cambia metas.
echo Verifica que Google AI Studio sigue en Free Tier y que Firebase conserva cuota.
choice /c SN /n /m "Autorizas esta automatizacion recurrente? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
powershell.exe -NoProfile -File "%~dp0web\agent\register-current-windows.ps1"
exit /b %errorlevel%
