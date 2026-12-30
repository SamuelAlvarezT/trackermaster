$ErrorActionPreference = 'Stop'
$name = 'TrackMaster Personal Assistant'
$web = Split-Path -Parent $PSScriptRoot
$cli = Join-Path $PSScriptRoot 'cli.ts'
$node = (Get-Command node.exe -ErrorAction Stop).Source
$config = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'config.json') -Raw | ConvertFrom-Json
if ($config.allowGeminiReports -ne $true -or $config.allowSpecialistReports -ne $true) {
    throw 'La configuracion multimodelo no esta habilitada.'
}
if ((Get-TimeZone).Id -ne 'SA Pacific Standard Time') {
    throw 'El reloj de Windows debe usar la zona horaria de Bogota antes de programar.'
}
$identity = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$since = (Get-Date).ToString('yyyy-MM-dd')
# Enumeration must succeed: an access error is not evidence of absence.
$existing = @(Get-ScheduledTask -TaskPath '\' -ErrorAction Stop | Where-Object TaskName -eq $name)
if ($existing.Count -ne 0) {
    $existing | Select-Object TaskName, State | Format-Table -AutoSize
    throw 'Ya existe una tarea con este nombre. No se reemplazara.'
}
$action = New-ScheduledTaskAction -Execute $node -Argument ('--experimental-strip-types "' + $cli + '" run-due --scheduled-from ' + $since) -WorkingDirectory $web
$triggers = @(
    (New-ScheduledTaskTrigger -Daily -At '08:00'),
    (New-ScheduledTaskTrigger -Weekly -DaysOfWeek Sunday -At '20:00'),
    (New-ScheduledTaskTrigger -AtLogOn -User $identity)
)
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 15) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
$principal = New-ScheduledTaskPrincipal -UserId $identity -LogonType Interactive -RunLevel Limited
$task = Register-ScheduledTask -TaskName $name -TaskPath '\' -Action $action -Trigger $triggers -Settings $settings -Principal $principal -Description 'TrackMaster: informes recientes con IA, desde la fecha de activacion.'
$verified = Get-ScheduledTask -TaskName $name -TaskPath '\' -ErrorAction Stop
if ($verified.Actions.Count -ne 1 -or $verified.Actions[0].Arguments -ne $action.Arguments -or $verified.Triggers.Count -ne 3) {
    throw 'Registro no confirmado. Revisar antes de repetir.'
}
$info = Get-ScheduledTaskInfo -InputObject $verified
[pscustomobject]@{task=$verified.TaskName; state=[string]$verified.State; startDate=$since; nextRun=$info.NextRunTime.ToString('yyyy-MM-dd HH:mm:ss'); registered=$true; runNow=$false} | ConvertTo-Json -Compress
Write-Host 'AUTOMATIZACION REGISTRADA Y VERIFICADA. No se inicio una ejecucion manual.'
