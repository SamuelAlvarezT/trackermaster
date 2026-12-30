param([switch]$ReplaceGeminiKey, [switch]$RetryFive, [switch]$ConfirmedByLauncher)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
. (Join-Path $PSScriptRoot 'credential-io.ps1')
$config = Get-Content -Raw -LiteralPath 'agent/config.json' | ConvertFrom-Json
if (!$config.secretFile -or $config.ownerUid -eq $config.agentUid) { throw 'Configuracion no valida.' }
function Read-ProtectedCredentials([string]$ciphertext) {
    $secure = $ciphertext | ConvertTo-SecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { return ([Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) | ConvertFrom-Json) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr); $secure.Dispose() }
}
try {
    $secretPath = (Resolve-Path -LiteralPath $config.secretFile).ProviderPath
    $originalCiphertext = [IO.File]::ReadAllText($secretPath)
    $secrets = Read-ProtectedCredentials $originalCiphertext
} catch { throw 'Abre este archivo con el mismo usuario de Windows que configuro el agente. No se modificaron las credenciales.' }
function Confirm-FreeTier {
    if ($RetryFive -and $ConfirmedByLauncher) {
        Write-Host 'Confirmacion Free Tier y reintento recibida del menu S/N del lanzador.'
        return $true
    }
    Write-Host 'Este paso NO solicita ninguna clave: escribe solamente GRATIS y pulsa Enter.'
    if ($RetryFive) {
        Write-Host 'Modo REINTENTO: GRATIS tambien autoriza hasta cinco pruebas ficticias adicionales hoy, con tope total de 10 para esta validacion.'
        Write-Host 'No modifica el limite regular. Para cancelar, pulsa Enter sin escribir GRATIS.'
    }
    $confirmation = Read-Host 'Confirmacion de Free Tier (entrada oculta)' -AsSecureString
    $p = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($confirmation)
    try { return (([Runtime.InteropServices.Marshal]::PtrToStringBSTR($p)).Trim() -ieq 'GRATIS') }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($p); $confirmation.Dispose() }
}
function Test-GeminiKeyFormat($value) {
    return ($value -is [string] -and $value -cmatch '^[A-Za-z0-9._-]{20,512}$')
}
$freeTierConfirmed = $false
if (!(Test-GeminiKeyFormat $secrets.geminiKey) -or $ReplaceGeminiKey) {
    if ($secrets.geminiKey -and !(Test-GeminiKeyFormat $secrets.geminiKey)) { Write-Warning 'La clave guardada es incompleta o tiene caracteres invalidos; no se enviara.' }
    Write-Host 'Usa exclusivamente la clave del proyecto habit trackmaster con Free Tier activo.'
    Write-Host 'No pegues la clave en ChatGPT. Puedes encontrarla en https://aistudio.google.com/api-keys'
    $freeTierConfirmed = Confirm-FreeTier
    if ($freeTierConfirmed) {
        $stagedPath = $secretPath + '.new'
        $recovered = $false
        if (Test-Path -LiteralPath $stagedPath -PathType Leaf) {
            try {
                $stagedCiphertext = [IO.File]::ReadAllText($stagedPath)
                $staged = Read-ProtectedCredentials $stagedCiphertext
                if ($staged.email -ceq $secrets.email -and $staged.password -ceq $secrets.password -and
                    (Test-GeminiKeyFormat $staged.geminiKey)) {
                    Write-Host 'Se encontro una clave cifrada del intento anterior, asociada al mismo agente Firebase.'
                    $choice = Read-Host 'Pulsa ENTER para recuperar la clave si sigue vigente. Si la revocaste, escribe NUEVA' -AsSecureString
                    $choicePtr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($choice)
                    try { $answer = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($choicePtr); $recovered = ($answer -ceq '' -or $answer -ceq 'RECUPERAR') }
                    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($choicePtr); $choice.Dispose() }
                    if ($recovered) { $secrets | Add-Member -NotePropertyName geminiKey -NotePropertyValue $staged.geminiKey -Force }
                }
            } catch { Write-Warning 'No fue posible recuperar la copia anterior. Puedes introducir una clave nueva.'; $recovered = $false }
        }
        $save = $recovered
        if (!$recovered) {
            $key = Read-Host 'Clave de Gemini (entrada oculta; Enter omite)' -AsSecureString
            if ($key.Length -gt 0) {
                $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($key)
                try {
                    $candidate = ([Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)).Trim()
                    if (!(Test-GeminiKeyFormat $candidate)) { throw 'Clave incompleta o con caracteres invalidos. No se cambio el archivo cifrado. Reabre el asistente.' }
                    $secrets | Add-Member -NotePropertyName geminiKey -NotePropertyValue $candidate -Force
                    $save = $true
                } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr); $key.Dispose() }
            } elseif ($key) { $key.Dispose() }
        }
        if ($save) {
            $protected = ConvertFrom-SecureString (ConvertTo-SecureString ($secrets | ConvertTo-Json -Compress) -AsPlainText -Force)
            Set-EncryptedCredentialFile -Destination $secretPath -ExpectedContents $originalCiphertext -EncryptedContents $protected
            if ($recovered -and (Test-Path -LiteralPath $stagedPath -PathType Leaf) -and [IO.File]::ReadAllText($stagedPath) -ceq $stagedCiphertext) {
                try { [IO.File]::Delete($stagedPath) } catch { Write-Warning 'La copia de recuperacion sigue cifrada. No se pudo eliminar.' }
            }
            Write-Host 'Clave guardada y archivo cifrado verificado correctamente.'
        } elseif ($ReplaceGeminiKey) { Write-Host 'No se reemplazo la clave. Cancelado.'; exit 1 }
    } else {
        Write-Warning 'Confirmacion incorrecta. No se solicito ni guardo una clave.'
        if ($ReplaceGeminiKey) { exit 1 }
    }
} else {
    $freeTierConfirmed = Confirm-FreeTier
    if (!$freeTierConfirmed) { Write-Host 'Cancelado para evitar cargos.'; exit 1 }
}
Remove-Variable secrets,staged,key,protected,candidate,answer -ErrorAction SilentlyContinue
$argsLive = @('--experimental-strip-types','agent/cli.ts','validate-live')
if ($RetryFive -and $freeTierConfirmed) {
    Write-Host 'REINTENTO AUTORIZADO: tope de validacion 10; limite regular sin cambios.'
    $argsLive += '--retry-five'
}
& node.exe @argsLive
$resultCode = $LASTEXITCODE
$receiptPath = 'agent-state/live-validation.json'
if (Test-Path -LiteralPath $receiptPath) {
    $receipt = Get-Content -LiteralPath $receiptPath -Raw | ConvertFrom-Json
    if ($receipt.preflight.status -like 'network:*') {
        Write-Host 'Prueba adicional de conectividad Windows (sin clave ni datos personales):'
        try {
            $response = Invoke-WebRequest -Uri 'https://generativelanguage.googleapis.com/v1beta/models?pageSize=1' -Method Get -UseBasicParsing -TimeoutSec 12 -MaximumRedirection 0
            Write-Host ('Windows HTTP: ' + [int]$response.StatusCode)
        } catch {
            if ($_.Exception.Response) { Write-Host ('Windows HTTP: ' + [int]$_.Exception.Response.StatusCode) }
            elseif ($_.Exception -is [System.Net.WebException]) { Write-Host ('Windows red: ' + $_.Exception.Status) }
            else { Write-Host 'Windows red: error no clasificado' }
        }
    }
}
Write-Host 'Resultado: web/agent-state/live-validation.json (solo datos ficticios y estado del catalogo).'
exit $resultCode
