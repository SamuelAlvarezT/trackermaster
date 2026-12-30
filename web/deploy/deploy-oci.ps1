param([Parameter(Mandatory=$true)][string]$Target, [Parameter(Mandatory=$true)][string]$KeyFile)
$ErrorActionPreference='Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
if ($Target -notmatch '^[a-zA-Z0-9_.-]+@[a-zA-Z0-9.-]+$' -or !(Test-Path -LiteralPath $KeyFile -PathType Leaf)) { throw 'Indica usuario@IP y un archivo de clave SSH existente.' }
$KeyFile=(Resolve-Path -LiteralPath $KeyFile).Path
Write-Host 'Primera instalacion de solo validacion en una VM YA creada. No aprovisiona recursos, no transfiere la clave Gemini ni activa el analisis personal.'
if ((Read-Host 'Confirma que es tu VM Always Free en la region principal, y que verificaste su huella SSH. Escribe GRATIS') -ne 'GRATIS') { return }
$sshArgs=@('-i',$KeyFile,'-o','IdentitiesOnly=yes','-o','StrictHostKeyChecking=yes','-o','BatchMode=yes')
function Invoke-Remote([string]$Command) {
    & ssh.exe @sshArgs $Target $Command
    if ($LASTEXITCODE -ne 0) { throw 'Fallo de SSH o comando remoto. No se activa el temporizador.' }
}
# Refuse an existing deployment rather than replacing credentials or services.
Invoke-Remote 'sudo -n test ! -e /etc/trackmaster/agent.json && sudo -n test ! -d /opt/trackmaster && sudo -n test ! -e /etc/systemd/system/trackmaster.timer && test -r /etc/os-release && command -v systemctl >/dev/null && grep -q "^ID=ubuntu$" /etc/os-release && (test "$(uname -m)" = aarch64 || test "$(uname -m)" = x86_64)'
Write-Host "Destino: $Target. Se transferira solo la identidad dedicada de Firebase por SSH verificado. En la VM solo root podra leer las credenciales. Limite IA=0 y temporizador deshabilitado."
if ((Read-Host 'Autoriza enviar estas credenciales a ESA VM escribiendo AUTORIZO') -cne 'AUTORIZO') { throw 'Cancelado sin instalar ni transferir credenciales.' }
$config=Get-Content -Raw -LiteralPath 'agent/config.json' | ConvertFrom-Json
if ($config.agentUid -eq $config.ownerUid -or !$config.secretFile) { throw 'Configuracion incorrecta.' }
try {
    $secure=Get-Content -Raw -LiteralPath $config.secretFile | ConvertTo-SecureString
    $ptr=[Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { $secrets=[Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) | ConvertFrom-Json }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
} catch { throw 'Usa el mismo usuario de Windows que creo las credenciales DPAPI.' }
if (!$secrets.email -or !$secrets.password) { throw 'Credenciales incompletas.' }
$cloudIdentity=@{email=$secrets.email;password=$secrets.password}
Remove-Variable secrets -ErrorAction SilentlyContinue
# Do not send the Gemini key, Windows paths, or an enabled cloud budget.
$cloudConfig=[ordered]@{firebase=$config.firebase;ownerUid=$config.ownerUid;agentUid=$config.agentUid;model=$config.model;advancedModel=$config.advancedModel;fallbackModel=$config.fallbackModel;dailyLimit=0;compare=$false;memory=$false;analyst=$false}
$OutputEncoding=New-Object System.Text.UTF8Encoding($false)
& node.exe deploy/package.mjs
if ($LASTEXITCODE -ne 0) { throw 'Fallo al generar el paquete.' }
$package=(Resolve-Path 'agent-state/trackmaster-linux.tar.gz').Path
$digest=(Get-FileHash -Algorithm SHA256 -LiteralPath $package).Hash.ToLowerInvariant()
$remoteDir=Invoke-Remote 'mktemp -d /tmp/trackmaster.XXXXXXXX'
if ($remoteDir -notmatch '^/tmp/trackmaster\.[A-Za-z0-9]+$') { throw 'Directorio remoto inesperado.' }
& scp.exe @sshArgs $package "${Target}:$remoteDir/trackmaster.tar.gz"
if ($LASTEXITCODE -ne 0) { throw 'Fallo en la transferencia.' }
Invoke-Remote "cd $remoteDir && echo '$digest  trackmaster.tar.gz' | sha256sum -c - && tar -xzf trackmaster.tar.gz && sudo -n sh deploy/install.sh"
# No secrets on the command line, in a local plaintext file, or in the Linux archive.
($cloudConfig | ConvertTo-Json -Depth 8 -Compress) | & ssh.exe @sshArgs $Target "sudo -n sh -c 'umask 077; cat > /etc/trackmaster/config.json.new && chmod 644 /etc/trackmaster/config.json.new && mv /etc/trackmaster/config.json.new /etc/trackmaster/config.json'"
if ($LASTEXITCODE -ne 0) { throw 'No se pudo transferir la configuracion.' }
($cloudIdentity | ConvertTo-Json -Compress) | & ssh.exe @sshArgs $Target "sudo -n sh -c 'umask 077; cat > /etc/trackmaster/agent.json.new && chmod 600 /etc/trackmaster/agent.json.new && mv /etc/trackmaster/agent.json.new /etc/trackmaster/agent.json'"
$transferStatus=$LASTEXITCODE
Remove-Variable cloudIdentity -ErrorAction SilentlyContinue
if ($transferStatus -ne 0) { throw 'No se pudieron transferir las credenciales.' }
Invoke-Remote 'sudo -n systemctl start trackmaster-health.service && sudo -n systemctl show trackmaster-health.service -p Result -p ExecMainStatus && ! systemctl is-enabled --quiet trackmaster.timer && ! systemctl is-active --quiet trackmaster.timer'
Write-Host 'Agente instalado y comprobacion de Firebase aprobada. Sin clave Gemini, limite IA=0, temporizador deshabilitado.'
