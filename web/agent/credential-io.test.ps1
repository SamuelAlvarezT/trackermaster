# No actual TrackMaster credentials are read or modified by this test.
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'credential-io.ps1')
$dir = Join-Path ([IO.Path]::GetTempPath()) ('trackmaster-atomic-test-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $dir | Out-Null
$file = Join-Path $dir 'dummy.dpapi'
try {
    [IO.File]::WriteAllText($file, 'dummy-old')
    Set-EncryptedCredentialFile -Destination $file -ExpectedContents 'dummy-old' -EncryptedContents 'dummy-new'
    if ([IO.File]::ReadAllText($file) -cne 'dummy-new') { throw 'Atomic replacement failed' }
    if (@(Get-ChildItem -LiteralPath $dir -File).Count -ne 1) { throw 'Temporary backup not cleaned' }
    $stopped = $false
    try { Set-EncryptedCredentialFile -Destination $file -ExpectedContents 'stale-value' -EncryptedContents 'must-not-replace' }
    catch { $stopped = $true }
    if (!$stopped -or [IO.File]::ReadAllText($file) -cne 'dummy-new') { throw 'Concurrent change protection failed' }
    Write-Host ('PASS: atomic replacement and stale-write protection, PowerShell ' + $PSVersionTable.PSVersion)
} finally {
    # Only test data in this uniquely named directory.
    Get-ChildItem -LiteralPath $dir -File | ForEach-Object { Remove-Item -LiteralPath $_.FullName -Force }
    Remove-Item -LiteralPath $dir
}
