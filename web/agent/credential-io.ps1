# Windows PowerShell 5.1 coerces a null File.Replace backup argument into an
# invalid path. An explicit sibling backup makes the replacement atomic.
function Set-EncryptedCredentialFile {
    param(
        [Parameter(Mandatory=$true)][string]$Destination,
        [Parameter(Mandatory=$true)][string]$ExpectedContents,
        [Parameter(Mandatory=$true)][string]$EncryptedContents
    )
    $destinationPath = (Resolve-Path -LiteralPath $Destination).ProviderPath
    $suffix = [Guid]::NewGuid().ToString('N')
    $temporaryPath = $destinationPath + '.pending-' + $suffix
    $backupPath = $destinationPath + '.backup-' + $suffix
    if ([IO.File]::ReadAllText($destinationPath) -cne $ExpectedContents) {
        throw 'El archivo protegido cambio desde que se abrio. Vuelve a iniciar la validacion.'
    }
    [IO.File]::WriteAllText($temporaryPath, $EncryptedContents, (New-Object System.Text.UTF8Encoding($false)))
    try {
        [IO.File]::Replace($temporaryPath, $destinationPath, $backupPath)
        if ([IO.File]::ReadAllText($destinationPath) -cne $EncryptedContents) {
            throw 'No se pudo verificar el archivo actualizado. La copia anterior cifrada se conserva.'
        }
    } catch {
        # Do not destroy either recovery copy on error.
        throw 'No se pudo completar el reemplazo atomico. Se conservaron los archivos cifrados para recuperacion.'
    }
    try { [IO.File]::Delete($backupPath) }
    catch { Write-Warning 'La actualizacion fue correcta. No fue posible eliminar la copia de respaldo cifrada.' }
}
