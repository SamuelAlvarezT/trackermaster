@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
node --experimental-strip-types agent/cli.ts antigravity-disable
exit /b %errorlevel%
