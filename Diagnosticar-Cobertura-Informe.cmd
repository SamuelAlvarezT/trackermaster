@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Diagnostico de solo lectura del informe diario del 24 de diciembre.
echo No se publicaran informes ni se contactara a Gemini. Solo se mostraran recuentos de cobertura.
node --experimental-strip-types agent/cli.ts pilot-ai-check 2026-12-24
set "status=%errorlevel%"
if "%status%"=="4" (echo COBERTURA PARCIAL. unknownHabitCount indica habitos sin evidencia suficiente. unknownTaskCount indica tareas sin fecha de finalizacion verificable. & exit /b 0)
if "%status%"=="0" echo COBERTURA COMPLETA. No se ha publicado nada.
if "%status%"=="3" echo EL INFORME YA EXISTE. No se ha modificado.
exit /b %status%
