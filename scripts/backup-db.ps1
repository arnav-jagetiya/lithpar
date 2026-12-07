# ==============================================================================
# STOCKGUARD — Automated PostgreSQL Database Backup Script (PowerShell / Windows)
# ==============================================================================
# Performs a consistent custom-format backup (pg_dump -Fc), validates the archive
# TOC + full stream payload before promotion, emits SHA-256 checksum & JSON
# metadata sidecars, enforces atomic staging cleanup on errors, and prunes
# backups (plus sidecars) older than RetentionDays.
# ==============================================================================

param(
    [string]$ContainerName = $(if ($env:PG_CONTAINER_NAME) { $env:PG_CONTAINER_NAME } else { "stockguard-postgres" }),
    [string]$Database = $(if ($env:POSTGRES_DB) { $env:POSTGRES_DB } else { "stockguard" }),
    [string]$User = $(if ($env:POSTGRES_USER) { $env:POSTGRES_USER } else { "postgres" }),
    [string]$BackupDir = $(if ($env:BACKUP_DIR) { $env:BACKUP_DIR } else { "./backups" }),
    [int]$RetentionDays = $(if ($env:BACKUP_RETENTION_DAYS -and ($env:BACKUP_RETENTION_DAYS -as [int]) -ne $null) { [int]$env:BACKUP_RETENTION_DAYS } else { 7 }),
    [string]$BackupPrefix = $(if ($env:BACKUP_PREFIX) { $env:BACKUP_PREFIX } else { "stockguard_backup" }),
    [switch]$SkipVerify
)

$ErrorActionPreference = "Stop"

function Assert-SqlIdentifier {
    param([string]$Value, [string]$Label)
    if ([string]::IsNullOrWhiteSpace($Value) -or $Value -notmatch '^[a-zA-Z_][a-zA-Z0-9_]*$') {
        throw "Invalid $Label '$Value'. Only letters, digits, and underscores starting with a letter/underscore are allowed."
    }
}

function Invoke-DockerChecked {
    param(
        [string[]]$Arguments,
        [string]$FailureContext
    )
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & docker @Arguments 2>&1
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($code -ne 0) {
        $detail = ($output | Out-String).Trim()
        throw "$FailureContext (exit code $code): $detail"
    }
    return ($output | Out-String).Trim()
}

Assert-SqlIdentifier -Value $Database -Label "Database"
Assert-SqlIdentifier -Value $User -Label "User"
if ([string]::IsNullOrWhiteSpace($BackupPrefix) -or $BackupPrefix -notmatch '^[a-zA-Z0-9_-]+$') {
    throw "Invalid BackupPrefix '$BackupPrefix'."
}

if (-not (Test-Path $BackupDir)) {
    New-Item -ItemType Directory -Path $BackupDir -Force | Out-Null
}
$ResolvedBackupDir = (Resolve-Path $BackupDir).Path

$Timestamp = (Get-Date).ToUniversalTime().ToString("yyyyMMdd_HHmmss")
$BaseName = "${BackupPrefix}_${Timestamp}"
$CandidatePath = Join-Path $ResolvedBackupDir "${BaseName}.dump"
$Suffix = 1
while ((Test-Path $CandidatePath) -or (Test-Path "${CandidatePath}.tmp")) {
    $BaseName = "${BackupPrefix}_${Timestamp}_$Suffix"
    $CandidatePath = Join-Path $ResolvedBackupDir "${BaseName}.dump"
    $Suffix++
}

$TargetPath = $CandidatePath
$StagingPath = "${TargetPath}.tmp"
$ShaPath = "${TargetPath}.sha256"
$MetaPath = "${TargetPath}.meta.json"
$ContainerTemp = "/tmp/${BaseName}.dump.tmp"
$Stopwatch = [System.Diagnostics.Stopwatch]::StartNew()

Write-Host "[$([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'))] Starting StockGuard database backup..." -ForegroundColor Cyan
Write-Host "  Database   : $Database"
Write-Host "  Container  : $ContainerName"
Write-Host "  Destination: $TargetPath"

$runningContainers = @(& docker ps --format '{{.Names}}' 2>$null)
if ($LASTEXITCODE -ne 0) {
    Write-Error "Docker daemon is unavailable or returned exit code $LASTEXITCODE."
    exit 1
}
if ($runningContainers -notcontains $ContainerName) {
    Write-Error "Docker container '$ContainerName' is not running."
    exit 1
}

try {
    # Verify DB accessibility before dumping
    $null = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "pg_isready", "-U", $User, "-d", $Database) -FailureContext "PostgreSQL readiness check failed for container '$ContainerName'"

    $dbExists = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", "postgres", "-tAc", "SELECT 1 FROM pg_database WHERE datname = '$Database'") -FailureContext "Database existence check failed"
    if ($dbExists -ne "1") {
        throw "Source database '$Database' does not exist inside container '$ContainerName'."
    }

    Write-Host "  Executing pg_dump (-Fc) inside container $ContainerName..."
    $null = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "pg_dump", "-U", $User, "-d", $Database, "-Fc", "--no-password", "-f", $ContainerTemp) -FailureContext "pg_dump failed"

    if (-not $SkipVerify) {
        Write-Host "  Verifying archive integrity inside container (TOC + stream payload decompression)..."
        $null = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "sh", "-c", "pg_restore -l ""$ContainerTemp"" >/dev/null && pg_restore -f /dev/null ""$ContainerTemp""") -FailureContext "Backup archive integrity verification failed"
    }

    $null = Invoke-DockerChecked -Arguments @("cp", "${ContainerName}:${ContainerTemp}", $StagingPath) -FailureContext "Failed to copy backup archive from container '$ContainerName'"

    if (-not (Test-Path $StagingPath) -or ((Get-Item $StagingPath).Length -eq 0)) {
        throw "Staged backup archive is missing or empty: $StagingPath"
    }

    $hashHex = (Get-FileHash -Path $StagingPath -Algorithm SHA256).Hash.ToLowerInvariant()

    # Collect safe non-sensitive DB metadata
    $pgVersion = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", $Database, "-tAc", "SELECT current_setting('server_version');") -FailureContext "Failed to query PostgreSQL version"
    $hasFlyway = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", $Database, "-tAc", "SELECT COALESCE(to_regclass('public.flyway_schema_history')::text, '');") -FailureContext "Failed to inspect Flyway table existence"
    if ($hasFlyway -eq "flyway_schema_history") {
        $flywayVersion = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", $Database, "-tAc", "SELECT COALESCE((SELECT version FROM flyway_schema_history WHERE success = TRUE ORDER BY installed_rank DESC LIMIT 1), 'none');") -FailureContext "Failed to inspect Flyway version"
        $flywayCount = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", $Database, "-tAc", "SELECT COUNT(*)::text FROM flyway_schema_history WHERE success = TRUE;") -FailureContext "Failed to query Flyway count"
    } else {
        $flywayVersion = "unmanaged"
        $flywayCount = "0"
    }

    Move-Item -Path $StagingPath -Destination $TargetPath -Force
    $Stopwatch.Stop()
    $sizeBytes = (Get-Item $TargetPath).Length
    $durationSec = [Math]::Round($Stopwatch.Elapsed.TotalSeconds, 3)

    "${hashHex}  $([System.IO.Path]::GetFileName($TargetPath))" | Set-Content -Path $ShaPath -Encoding ascii

    $meta = [ordered]@{
        archive           = [System.IO.Path]::GetFileName($TargetPath)
        format            = "pg_dump_custom"
        createdAtUtc      = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
        container         = $ContainerName
        database          = $Database
        dumpRole          = $User
        pgVersion         = $pgVersion
        flywayLatest      = $flywayVersion
        flywayAppliedCount = [int]$flywayCount
        sizeBytes         = $sizeBytes
        sha256            = $hashHex
        integrityVerified = (-not $SkipVerify.IsPresent)
        durationSeconds   = $durationSec
    }
    $meta | ConvertTo-Json -Depth 4 | Set-Content -Path $MetaPath -Encoding utf8

    $sizeKb = [Math]::Round(($sizeBytes / 1KB), 2)
    Write-Host "[$([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'))] Backup completed successfully in ${durationSec}s ($sizeKb KB, sha256: $($hashHex.Substring(0, 12))...)" -ForegroundColor Green
    Write-Host "  Archive  : $TargetPath"
    Write-Host "  Checksum : $ShaPath"
    Write-Host "  Metadata : $MetaPath"
} catch {
    if (Test-Path $StagingPath) {
        Remove-Item -Path $StagingPath -Force -ErrorAction SilentlyContinue
    }
    if (Test-Path $TargetPath) {
        Remove-Item -Path $TargetPath -Force -ErrorAction SilentlyContinue
    }
    if (Test-Path $ShaPath) {
        Remove-Item -Path $ShaPath -Force -ErrorAction SilentlyContinue
    }
    if (Test-Path $MetaPath) {
        Remove-Item -Path $MetaPath -Force -ErrorAction SilentlyContinue
    }
    Write-Error "[$([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'))] ERROR: $($_.Exception.Message)"
    exit 1
} finally {
    $ErrorActionPreference = "Continue"
    & docker exec $ContainerName rm -f $ContainerTemp 2>$null | Out-Null
}

# Retention cleanup (archive + companion sidecars)
if ($RetentionDays -gt 0) {
    $cutoff = (Get-Date).AddDays(-$RetentionDays)
    $nameRegex = "^$([regex]::Escape($BackupPrefix))_\d{8}_\d{6}(_\d+)?\.dump$"
    Get-ChildItem -Path $ResolvedBackupDir -Filter "${BackupPrefix}_*.dump" | Where-Object { $_.Name -match $nameRegex -and $_.LastWriteTime -lt $cutoff } | ForEach-Object {
        Write-Host "  Pruning expired backup: $($_.Name)" -ForegroundColor Yellow
        Remove-Item $_.FullName -Force -ErrorAction SilentlyContinue
        Remove-Item "$($_.FullName).sha256" -Force -ErrorAction SilentlyContinue
        Remove-Item "$($_.FullName).meta.json" -Force -ErrorAction SilentlyContinue
    }
}
