# Local onboarding. Keep all credentials outside the repository.
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$envFile = @{}
foreach ($line in (Get-Content -LiteralPath '.env.local')) {
    if ($line -match '^VITE_(\w+)=(.*)$') { $envFile[$Matches[1]] = $Matches[2].Trim().Trim('"').Trim("'") }
}
$project = $envFile.FIREBASE_PROJECT_ID
$owner = $envFile.OWNER_UID
if ($project -notmatch '^[a-z0-9-]+$' -or !$owner -or !$envFile.FIREBASE_API_KEY) { throw 'Revisa web/.env.local' }
$brave = Join-Path $env:ProgramFiles 'BraveSoftware\Brave-Browser\Application\brave.exe'
if (!(Test-Path -LiteralPath $brave)) { throw 'No se encontro Brave.' }
$configPath = Join-Path $PSScriptRoot 'config.json'
$dir = Join-Path $env:USERPROFILE ".trackmaster-agent\$project"
$secret = Join-Path $dir 'secrets.dpapi'
$utf = New-Object System.Text.UTF8Encoding($false)
if (!(Test-Path -LiteralPath $configPath)) {
    if (Test-Path -LiteralPath $secret) { throw 'Ya hay credenciales protegidas. Recupera la configuracion antes de continuar.' }
    Write-Host "Proyecto $project. Habilita Correo electronico/contrasena en Authentication > Metodo de acceso."
    Start-Process -FilePath $brave -ArgumentList "https://console.firebase.google.com/project/$project/authentication/providers"
    $email = (Read-Host 'Correo distinto del propietario que controles para crear el agente (Enter cancela)').Trim()
    if (!$email) { return }
    if ($email -notmatch '^[^@\s]+@[^@\s]+\.[^@\s]+$') { throw 'Correo no valido' }
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    $password = [Convert]::ToBase64String($bytes) + 'aA2!'
    $private = @{email=$email;password=$password;geminiKey=''} | ConvertTo-Json -Compress
    $protected = ConvertFrom-SecureString (ConvertTo-SecureString $private -AsPlainText -Force)
    New-Item -ItemType Directory -Path $dir -Force | Out-Null
    $body = @{email=$email;password=$password;returnSecureToken=$true} | ConvertTo-Json -Compress
    try {
        $reply = Invoke-RestMethod -Method Post -Uri "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$($envFile.FIREBASE_API_KEY)" -ContentType 'application/json' -Body $body
    } catch { throw 'No se pudo crear el usuario. Verifica conexion, proveedor activo y que el correo sea nuevo. No se modificaron cuentas existentes.' }
    $uid = $reply.localId
    if (!$uid -or $uid -eq $owner) { throw 'Identidad del agente incorrecta' }
    [IO.File]::WriteAllText($secret,$protected,$utf)
    $config = Get-Content -Raw agent/config.example.json | ConvertFrom-Json
    $config.firebase = @{apiKey=$envFile.FIREBASE_API_KEY; projectId=$project; appId=$envFile.FIREBASE_APP_ID; authDomain=$envFile.FIREBASE_AUTH_DOMAIN}
    $config.ownerUid=$owner
    $config.agentUid=$uid
    $config.secretFile=$secret
    [IO.File]::WriteAllText($configPath,($config | ConvertTo-Json -Depth 5),$utf)
} else {
    $config = Get-Content -Raw -LiteralPath $configPath | ConvertFrom-Json
    if ($config.firebase.projectId -ne $project -or $config.ownerUid -ne $owner -or $config.agentUid -eq $owner) { throw 'Configuracion no coincide' }
}
Write-Host 'En Firestore crea el documento privateCloud/agent con estos DOS campos de tipo string.'
Write-Host 'Si ya existe con otros valores, detente. No cambies privateCloud/owner.'
Write-Host "uid       $($config.agentUid)"
Write-Host "ownerUid  $owner"
Start-Process -FilePath $brave -ArgumentList "https://console.firebase.google.com/project/$project/firestore/data"
if ((Read-Host 'Con el documento guardado y Android sincronizado, escribe LISTO para publicar el catalogo') -ne 'LISTO') { return }
& node.exe agent/entregar-beneficios.mjs --force
if ($LASTEXITCODE -ne 0) { throw 'No se verifico la entrega. Revisa las reglas de reports y los dos UID. Puedes volver a abrir el asistente.' }
Write-Host 'Catalogo entregado. La revision mensual usa este mismo canal. No se activaron analisis de datos personales.'
$nodePath = (Get-Command node.exe).Source
$scriptPath = Join-Path $PSScriptRoot 'entregar-beneficios.mjs'
$action = New-ScheduledTaskAction -Execute $nodePath -Argument ('"' + $scriptPath + '"') -WorkingDirectory (Split-Path -Parent $PSScriptRoot)
$when = @((New-ScheduledTaskTrigger -Daily -At '11:00'), (New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME))
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 5)
try {
    Register-ScheduledTask -TaskName 'TrackMaster Beneficios' -Action $action -Trigger $when -Settings $settings -Description 'Solo entrega catalogos nuevos de beneficios estudiantiles.' -Force | Out-Null
    Write-Host 'Reintento de entregas pendientes configurado para el inicio de sesion y las 11:00.'
} catch { Write-Warning 'La entrega inicial funciono pero no se pudo programar el reintento de Windows.' }
