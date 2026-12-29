<#
.SYNOPSIS
    Backs up the Prism Dashboard PostgreSQL database and VERIFIES the backup can be read back.

.DESCRIPTION
    Run this before any schema change (Flyway baseline/migrate, ddl-auto changes) and on a schedule.
    It only reads from the database. It never drops, truncates or restores into the source database.

    The backup contains protected health information. Store it on an encrypted volume with access limited to
    administrators, and keep it out of the repository, shared drives and email.

    Credentials are taken from the standard PostgreSQL environment variables (PGPASSWORD) or a pgpass file, never
    from command-line arguments, so they do not appear in process listings or shell history.

.PARAMETER Database      Database to back up (default: prism_dash)
.PARAMETER Host          PostgreSQL host (default: localhost)
.PARAMETER Port          PostgreSQL port (default: 5432)
.PARAMETER User          Role to connect as (default: bms)
.PARAMETER OutputDir     Directory for the backup file. Must already exist.
.PARAMETER PgBin         Directory containing pg_dump and pg_restore.

.EXAMPLE
    $env:PGPASSWORD = Read-Host "Database password"   # not saved anywhere
    .\scripts\backup-database.ps1 -OutputDir D:\encrypted\prism-backups
#>
param(
    [string]$Database = "prism_dash",
    [string]$DbHost = "localhost",
    [int]$Port = 5432,
    [string]$User = "bms",
    [Parameter(Mandatory = $true)][string]$OutputDir,
    [string]$PgBin = "C:\Program Files\PostgreSQL\18\bin"
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path -LiteralPath $OutputDir -PathType Container)) {
    throw "Output directory does not exist: $OutputDir"
}

$pgDump = Join-Path $PgBin "pg_dump.exe"
$pgRestore = Join-Path $PgBin "pg_restore.exe"

foreach ($tool in @($pgDump, $pgRestore)) {
    if (-not (Test-Path -LiteralPath $tool)) { throw "Not found: $tool (set -PgBin)" }
}

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$file = Join-Path $OutputDir "$Database-$stamp.dump"

Write-Host "Backing up '$Database' on ${DbHost}:$Port to $file"

# Custom format: compressed, selective restore, and checkable with pg_restore --list.
& $pgDump --host=$DbHost --port=$Port --username=$User --format=custom --no-password --file=$file $Database
if ($LASTEXITCODE -ne 0) { throw "pg_dump failed (exit $LASTEXITCODE)" }

# Verification 1: the archive's table of contents can be read, and the core tables are in it.
$toc = & $pgRestore --list $file
if ($LASTEXITCODE -ne 0) { throw "Backup is unreadable (pg_restore --list failed)" }

foreach ($table in @("case_record", "audit_event", "patient_file")) {
    if (-not ($toc | Select-String -Pattern "TABLE DATA public $table " -Quiet)) {
        throw "Backup is missing data for table '$table'"
    }
}

$size = (Get-Item -LiteralPath $file).Length
if ($size -lt 1024) { throw "Backup is suspiciously small ($size bytes)" }

$hash = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash
Set-Content -LiteralPath "$file.sha256" -Value "$hash  $(Split-Path -Leaf $file)"

Write-Host "OK: $([math]::Round($size / 1MB, 2)) MB, SHA-256 $hash"
Write-Host ""
Write-Host "To prove recovery (recommended after the first backup and after each major change), restore into a"
Write-Host "DISPOSABLE database - never into the source - and compare row counts:"
Write-Host "  createdb -U <admin> prism_restore_test"
Write-Host "  pg_restore --no-owner --dbname=prism_restore_test `"$file`""
Write-Host "  psql -d prism_restore_test -c `"select count(*) from case_record`""
Write-Host "  dropdb prism_restore_test"
