param(
    [string]$ContainerName = "villagov-postgres",
    [string]$DbName = "villagov",
    [string]$DbUser = "villagov",
    [int]$RetentionDays = 14
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$BackupDir = Join-Path $RepoRoot "backups"
New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null

$Stamp = (Get-Date).ToUniversalTime().ToString("yyyyMMdd_HHmmss")
$FileName = "villagov_$Stamp.dump"
$HostPath = Join-Path $BackupDir $FileName
$TmpInContainer = "/tmp/$FileName"

Write-Host "[villagov-backup] Creating compressed snapshot $FileName..."
docker exec $ContainerName pg_dump -U $DbUser -d $DbName -Fc --no-owner --no-privileges -f $TmpInContainer
if ($LASTEXITCODE -ne 0) { throw "pg_dump failed with exit code $LASTEXITCODE" }

$Toc = docker exec $ContainerName pg_restore --list $TmpInContainer
if ($LASTEXITCODE -ne 0) { throw "pg_restore --list failed" }
$TableEntries = ($Toc | Select-String "TABLE DATA").Count
if ($TableEntries -lt 5) { throw "Backup verification failed: only $TableEntries TABLE DATA entries found" }

docker cp "${ContainerName}:$TmpInContainer" $HostPath
docker exec $ContainerName rm -f $TmpInContainer

$Cutoff = (Get-Date).AddDays(-$RetentionDays)
Get-ChildItem -Path $BackupDir -Filter "villagov_*.dump" | Where-Object { $_.LastWriteTime -lt $Cutoff } | Remove-Item -Force
Write-Host "[villagov-backup] OK: $HostPath verified ($TableEntries tables)."
