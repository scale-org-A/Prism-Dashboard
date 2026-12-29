<#
.SYNOPSIS
    READ-ONLY report of whether the volumes holding Prism data are BitLocker-protected.

.DESCRIPTION
    Reports status only. It does not enable, disable, suspend or change encryption, does not touch
    disks, and does not read or print recovery keys.

    "Encryption at rest is enabled" may be claimed for a deployment only if this reports
    ProtectionStatus=On and VolumeStatus=FullyEncrypted for the volumes that hold:
      * the PostgreSQL data directory
      * the patient file storage path (prism.files.storage-path / PRISM_FILES_PATH)
      * database backups
    Run from an elevated PowerShell; BitLocker queries require administrator rights.

.EXAMPLE
    .\scripts\check-encryption-windows.ps1 -Path "C:\ProgramData\PostgreSQL\18\data","D:\prism-data","D:\prism-backups"
#>
param(
    [Parameter(Mandatory = $true)][string[]]$Path
)

$ErrorActionPreference = "Stop"

$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Write-Warning "Not elevated: BitLocker status cannot be read. Re-run from an administrator PowerShell."
    exit 2
}

$exit = 0

foreach ($p in $Path) {
    if (-not (Test-Path -LiteralPath $p)) {
        Write-Host ("{0,-50} NOT FOUND" -f $p) -ForegroundColor Yellow
        $exit = 1
        continue
    }

    $drive = (Resolve-Path -LiteralPath $p).Drive.Name + ":"

    try {
        $volume = Get-BitLockerVolume -MountPoint $drive
    } catch {
        Write-Host ("{0,-50} UNKNOWN ({1}): BitLocker status unavailable" -f $p, $drive) -ForegroundColor Red
        $exit = 1
        continue
    }

    $protected = ($volume.ProtectionStatus -eq "On") -and ($volume.VolumeStatus -eq "FullyEncrypted")
    $line = "{0,-50} {1} protection={2} status={3} method={4}" -f $p, $drive, $volume.ProtectionStatus, $volume.VolumeStatus, $volume.EncryptionMethod

    if ($protected) {
        Write-Host $line -ForegroundColor Green
    } else {
        Write-Host $line -ForegroundColor Red
        $exit = 1
    }
}

if ($exit -ne 0) {
    Write-Host ""
    Write-Host "NOT all paths are on fully encrypted volumes. Do not describe this deployment as encrypted at rest." -ForegroundColor Red
}

exit $exit
