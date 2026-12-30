@echo off
setlocal
cd /d "%~dp0web" || exit /b 1
echo Diagnostico local: modelos, memoria y tarea programada. Sin llamadas a Google ni Firebase.
node --experimental-strip-types agent/cli.ts model-route-preview
if errorlevel 1 exit /b 1
node --experimental-strip-types agent/cli.ts memory-preview
if errorlevel 1 exit /b 1
powershell.exe -NoProfile -Command "$ErrorActionPreference='Stop'; try { $t=Get-ScheduledTask -TaskName 'TrackMaster Personal Assistant' -ErrorAction Stop; $i=Get-ScheduledTaskInfo -InputObject $t; [pscustomobject]@{Task=$t.TaskName;State=[string]$t.State;NextRun=$i.NextRunTime;LastResult=$i.LastTaskResult} | ConvertTo-Json -Compress } catch { Write-Host 'Consulta alternativa de solo lectura con schtasks:'; & schtasks.exe /Query /TN 'TrackMaster Personal Assistant' /FO LIST; if($LASTEXITCODE -ne 0){Write-Host 'No se pudo verificar la tarea programada. No se ha creado ni modificado ninguna.'; exit 2} }"
exit /b %errorlevel%
