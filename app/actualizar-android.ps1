$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$tools = Join-Path $sdk 'build-tools\35.0.0'
$aapt = Join-Path $tools 'aapt.exe'
$signer = Join-Path $tools 'apksigner.bat'
$appId = 'com.trackermaster.app'
$apk = Join-Path (Get-Location) 'app\build\outputs\apk\debug\app-debug.apk'

function Invoke-Checked([string]$program, [string[]]$arguments) {
    $result = & $program @arguments
    if ($LASTEXITCODE -ne 0) { throw "Fallo al ejecutar $program (codigo $LASTEXITCODE)." }
    $result
}
function Get-APKCertificate([string]$path) {
    $lines = Invoke-Checked $signer @('verify','--print-certs',$path)
    $matches = @($lines | Select-String 'certificate SHA-256 digest:\s*([a-fA-F0-9]{64})')
    if ($matches.Count -ne 1) { throw 'No se pudo comprobar el certificado de firma.' }
    $matches[0].Matches[0].Groups[1].Value.ToLowerInvariant()
}

$devices = @(Invoke-Checked $adb @('devices') | Where-Object { $_ -match '^\S+\s+device\s*$' })
if ($devices.Count -ne 1) { throw 'Conecta un solo telefono y autoriza la depuracion USB.' }
$device = ($devices[0] -split '\s+')[0]
$packagePath = @(Invoke-Checked $adb @('-s',$device,'shell','pm','path',$appId) | Where-Object { $_ -match '^package:' })
if ($packagePath.Count -eq 0) { throw 'No se encontro la aplicacion principal instalada.' }
$base = ($packagePath[0] -replace '^package:','').Trim()
$backupApk = Join-Path $env:TEMP ('trackmaster-current-' + [guid]::NewGuid() + '.apk')
try {
    Invoke-Checked $adb @('-s',$device,'pull',$base,$backupApk) | Out-Null
    $oldCertificate = Get-APKCertificate $backupApk
    Write-Host 'Compilando la variante principal. Se conservaran tus datos.'
    $env:ORG_GRADLE_PROJECT_validationApplicationId = $null
    $workers = & (Join-Path $PSScriptRoot 'gradle-workers.ps1')
    Write-Host "Gradle: $workers worker(s), segun RAM disponible."
    & .\gradlew.bat --offline :app:assembleDebug "--max-workers=$workers"
    if ($LASTEXITCODE -ne 0) { throw 'No se genero la APK. La app del telefono no fue modificada.' }
    $badging = Invoke-Checked $aapt @('dump','badging',$apk)
    if (!($badging | Where-Object { $_ -match "^package: name='com\.trackermaster\.app' " })) {
        throw 'La APK es una variante distinta. No se instalara.'
    }
    if ((Get-APKCertificate $apk) -ne $oldCertificate) { throw 'La firma no coincide. No se instalara ni desinstalara nada.' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($apk)
    try {
        $entry = $zip.GetEntry('assets/beneficios.json')
        if (!$entry) { throw 'La APK no contiene el catalogo.' }
        $sha = [Security.Cryptography.SHA256]::Create()
        $stream = $entry.Open()
        try {
            $embedded = ([BitConverter]::ToString($sha.ComputeHash($stream))).Replace('-','')
        } finally { $stream.Dispose(); $sha.Dispose() }
        if ($embedded -ne (Get-FileHash 'web/src/beneficios.json' -Algorithm SHA256).Hash) {
            throw 'El catalogo de la APK no coincide con la version web.'
        }
    } finally { $zip.Dispose() }
    Invoke-Checked $adb @('-s',$device,'install','-r',$apk)
    $remote = @(Invoke-Checked $adb @('-s',$device,'shell','pm','path',$appId) | Where-Object { $_ -match '^package:' })
    $installed = ($remote[0] -replace '^package:','').Trim()
    $actual = ((Invoke-Checked $adb @('-s',$device,'shell','sha256sum',$installed)) -split '\s+')[0]
    if ($actual -ne (Get-FileHash $apk -Algorithm SHA256).Hash) { throw 'No se pudo verificar la APK instalada.' }
    Write-Host 'Actualizacion de la aplicacion principal verificada.'
    Invoke-Checked $adb @('-s',$device,'shell','am','start','-n',"$appId/.MainActivity")
} finally {
    if (Test-Path -LiteralPath $backupApk) { Remove-Item -LiteralPath $backupApk }
}
