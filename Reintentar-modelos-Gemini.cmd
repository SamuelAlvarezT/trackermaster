@echo off
cd /d "%~dp0"
echo Confirmacion: proyecto Gemini Free Tier SIN facturacion.
echo Solo se usan las solicitudes pendientes del tope total de 10 de hoy.
echo No se cambia el limite diario regular ni se activa ningun servicio de pago.
choice /C SN /N /M "Pulsa S para autorizar o N para cancelar: "
if not "%errorlevel%"=="1" goto cancelado
powershell.exe -NoProfile -File "%~dp0web\agent\validate-live.ps1" -RetryFive -ConfirmedByLauncher
goto terminar
:cancelado
echo Cancelado sin solicitudes de IA.
:terminar
echo.
pause
