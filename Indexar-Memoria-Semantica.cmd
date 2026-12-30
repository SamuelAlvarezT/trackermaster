@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
node --experimental-strip-types agent/cli.ts memory-preview
if errorlevel 1 exit /b 1
echo Indexacion ampliada: lee hasta 30 informes existentes y usa hasta 5 solicitudes de Embedding 2 dentro del saldo diario.
echo Solo envia metricas agregadas de informes definitivos completos. No modifica ni publica informes, metas o datos de Firebase.
echo El indice local se cifra; verifica Free Tier y cuota antes de continuar.
choice /c SN /n /m "Autorizas la indexacion real de estos informes? [S/N] "
if not "%errorlevel%"=="1" exit /b 1
node --experimental-strip-types agent/cli.ts memory-index --confirm-index-aggregate-free-tier
exit /b %errorlevel%
