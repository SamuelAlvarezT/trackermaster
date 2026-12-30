@echo off
setlocal
cd /d "%~dp0" || exit /b 1
echo Gemini 3.8 Flash TTS: prueba ficticia de audio, sin datos personales.
call "%~dp0Validar-Modelo-Especializado.cmd" gemini-3.8-flash-tts
exit /b %errorlevel%
