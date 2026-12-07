# ==============================================================================
# STOCKGUARD — PostgreSQL Database Restore Script (PowerShell / M8-E Hardened)
# ==============================================================================
# Safely restores a pg_dump -Fc archive into a designated target database:
# - Requires SHA-256 sidecar verification by default (rejects missing .sha256
#   for M8-E+ archives; pre-M8-E legacy archives without sidecars require
#   explicit -AllowLegacyNoChecksum), plus TOC and full stream decompression check
#   before creating or mutating any database.
# - Validates real container identity via docker inspect (volume mounts, Docker
#   networks, Compose project labels, and container POSTGRES_DB) so protected
#   production/staging DBs cannot be targeted in -DrTest mode via alias names.
# - Executes inside --single-transaction --exit-on-error and drops newly created
#   target DBs cleanly on failure.
# - Restores ADR-002 dual-role ownership (stockguard_owner) and DML-only grants
#   (stockguard_app).
# ==============================================================================

param(
    [string]$BackupFile,
    [string]$TargetDatabase,
    [switch]$Force,
    [string]$ContainerName = $(if ($env:PG_CONTAINER_NAME) { $env:PG_CONTAINER_NAME } else { "stockguard-postgres" }),
    [string]$User = $(if ($env:POSTGRES_USER) { $env:POSTGRES_USER } else { "postgres" }),
    [string]$OwnerUser = $(if ($env:OWNER_DB_USER) { $env:OWNER_DB_USER } else { "stockguard_owner" }),
    [string]$AppUser = $(if ($env:APP_DB_USER) { $env:APP_DB_USER } else { "stockguard_app" }),
    [switch]$Clean,
    [switch]$DrTest,
    [switch]$VerifyOnly,
    [switch]$AllowLegacyNoChecksum
)

$ErrorActionPreference = "Stop"

function Assert-SqlIdentifier {
    param([string]$Value, [string]$Label)
    if ([string]::IsNullOrWhiteSpace($Value) -or $Value -notmatch '^[a-zA-Z_][a-zA-Z0-9_]*$') {
        throw "Invalid $Label '$Value'. Only letters, digits, and underscores starting with a letter/underscore are permitted."
    }
}

function Invoke-DockerChecked {
    param(
        [string[]]$Arguments,
        [string]$FailureContext,
        [string]$StdinText = $null
    )
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        if ($null -ne $StdinText) {
            $output = $StdinText | & docker @Arguments 2>&1
        } else {
            $output = & docker @Arguments 2>&1
        }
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

if (-not $BackupFile -or (-not $TargetDatabase -and -not $VerifyOnly)) {
    Write-Host "ERROR: BackupFile and TargetDatabase are mandatory." -ForegroundColor Red
    Write-Host "Usage: .\scripts\restore-db.ps1 -BackupFile <backup.dump> -TargetDatabase <db> [-Force] [-Clean] [-DrTest] [-VerifyOnly] [-AllowLegacyNoChecksum]"
    exit 1
}

if (-not (Test-Path $BackupFile -PathType Leaf)) {
    Write-Error "Backup file does not exist: $BackupFile"
    exit 1
}
$ResolvedBackupFile = (Resolve-Path $BackupFile).Path
if ((Get-Item $ResolvedBackupFile).Length -le 0) {
    Write-Error "Backup file is empty (0 bytes): $ResolvedBackupFile"
    exit 1
}

if ($TargetDatabase) {
    Assert-SqlIdentifier -Value $TargetDatabase -Label "TargetDatabase"
}
Assert-SqlIdentifier -Value $User -Label "User"
Assert-SqlIdentifier -Value $OwnerUser -Label "OwnerUser"
Assert-SqlIdentifier -Value $AppUser -Label "AppUser"

if ($OwnerUser -eq $AppUser -or $OwnerUser -eq $User -or $AppUser -eq $User) {
    Write-Error "ADR-002 violation: User ('$User'), OwnerUser ('$OwnerUser'), and AppUser ('$AppUser') must be distinct roles."
    exit 1
}

# 1. Explicit SHA-256 Checksum Policy BEFORE touching Docker/PostgreSQL
$shaSidecar = "${ResolvedBackupFile}.sha256"
$metaSidecar = "${ResolvedBackupFile}.meta.json"
if (Test-Path $shaSidecar -PathType Leaf) {
    $expectedRaw = (Get-Content -Path $shaSidecar -TotalCount 1).Trim()
    if ($expectedRaw -notmatch '^([0-9a-fA-F]{64})\b') {
        Write-Error "Invalid SHA-256 sidecar format in: $shaSidecar"
        exit 1
    }
    $expectedHash = $Matches[1].ToLowerInvariant()
    $actualHash = (Get-FileHash -Path $ResolvedBackupFile -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($expectedHash -ne $actualHash) {
        Write-Error "Backup checksum mismatch for '$ResolvedBackupFile'! Expected $expectedHash, got $actualHash."
        exit 1
    }
    Write-Host "  SHA-256 sidecar verified ($($actualHash.Substring(0, 12))...)." -ForegroundColor Gray
} elseif (Test-Path $metaSidecar -PathType Leaf) {
    Write-Error "Incomplete backup artifact set: found metadata '$metaSidecar' without required SHA-256 sidecar '$shaSidecar'."
    exit 1
} elseif ($AllowLegacyNoChecksum) {
    Write-Host "  WARNING: No .sha256 or .meta.json sidecar found; proceeding under explicit -AllowLegacyNoChecksum legacy compatibility override." -ForegroundColor Yellow
} else {
    Write-Error "Missing required SHA-256 checksum sidecar '$shaSidecar'. Refusing unverified restore by default (pass -AllowLegacyNoChecksum only for pre-M8-E legacy archives without sidecars)."
    exit 1
}

# 2. Container Existence & Real Identity Verification (anti-bypass across mounts, networks, labels & env)
$runningContainers = @(& docker ps --format '{{.Names}}' 2>$null)
if ($LASTEXITCODE -ne 0) {
    Write-Error "Docker daemon is unavailable or returned exit code $LASTEXITCODE."
    exit 1
}
if ($runningContainers -notcontains $ContainerName) {
    Write-Error "Target Docker container '$ContainerName' is not running."
    exit 1
}

$inspectJson = Invoke-DockerChecked -Arguments @("inspect", $ContainerName) -FailureContext "Failed to inspect container '$ContainerName'"
$containerMeta = ($inspectJson | ConvertFrom-Json)[0]
$composeProject = if ($containerMeta.Config.Labels."com.docker.compose.project") { [string]$containerMeta.Config.Labels."com.docker.compose.project" } else { "" }
$mountNames = @($containerMeta.Mounts | ForEach-Object { if ($_.Name) { $_.Name }; if ($_.Source) { $_.Source } })
$networkNames = @($containerMeta.NetworkSettings.Networks.PSObject.Properties.Name)
$containerPgDb = ""
foreach ($envEntry in @($containerMeta.Config.Env)) {
    if ($envEntry -match '^POSTGRES_DB=(.+)$') {
        $containerPgDb = $Matches[1].Trim()
    }
}

$isPersistentEnv = ($ContainerName -in @("stockguard-postgres", "stockguard-staging-postgres")) -or
    ($composeProject -in @("stockguard", "stockguard-prod", "stockguard-staging")) -or
    (@($mountNames | Where-Object { $_ -match 'stockguard-postgres-data|stockguard-staging-postgres-data|stockguard_postgres_data' }).Count -gt 0) -or
    (@($networkNames | Where-Object { $_ -match '^stockguard-(app-db|public|monitoring)$|^stockguard-staging-' }).Count -gt 0)

# DR / E2E protection guard: strict container allowlist + persistent environment rejection
$isDrGuard = $DrTest.IsPresent -or ($env:DR_TEST_ONLY -eq "1") -or ($env:E2E_MODE -eq "1")
if ($isDrGuard) {
    if ($ContainerName -notmatch '^stockguard-(e2e|dr|restore|test)-[a-zA-Z0-9_-]+$') {
        Write-Error "Refusing restore in DR/E2E test mode against non-disposable container '$ContainerName'. Container name must match '^stockguard-(e2e|dr|restore|test)-...'."
        exit 1
    }
    if ($isPersistentEnv) {
        Write-Error "Refusing restore in DR/E2E test mode: container '$ContainerName' is linked to persistent production/staging volumes, networks, or Compose project ('$composeProject')."
        exit 1
    }
}

# Active database overwrite protection (checks canonical name, caller env, container POSTGRES_DB, and persistent container identity)
if (-not $VerifyOnly) {
    $protectedDbNames = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
    $null = $protectedDbNames.Add("stockguard")
    if ($env:POSTGRES_DB) { $null = $protectedDbNames.Add($env:POSTGRES_DB.Trim()) }
    if ($containerPgDb) { $null = $protectedDbNames.Add($containerPgDb) }

    $requiresForce = $protectedDbNames.Contains($TargetDatabase) -or $isPersistentEnv
    if ($requiresForce) {
        if (-not $Force) {
            $isInteractive = [Environment]::UserInteractive -and -not [Console]::IsInputRedirected
            if ($isInteractive) {
                Write-Host "WARNING: Target database '$TargetDatabase' on '$ContainerName' is a protected active/persistent target!" -ForegroundColor Yellow
                $confirmation = Read-Host "Type 'OVERWRITE' to proceed with restoring into '$TargetDatabase'"
                if ($confirmation -ne "OVERWRITE") {
                    Write-Host "Restoration aborted by operator." -ForegroundColor Red
                    exit 1
                }
            } else {
                Write-Error "Refusing non-interactive restore into protected active/persistent database '$TargetDatabase' on '$ContainerName' without '-Force'."
                exit 1
            }
        } else {
            Write-Host "WARNING: Restoring directly into active database '$TargetDatabase' on '$ContainerName' with explicit -Force." -ForegroundColor Yellow
        }
    }
}

$Stopwatch = [System.Diagnostics.Stopwatch]::StartNew()
$runSuffix = [Guid]::NewGuid().ToString("N").Substring(0, 8)
$containerTemp = "/tmp/restore_${runSuffix}_" + [System.IO.Path]::GetFileName($ResolvedBackupFile)
$createdNewDb = $false

Write-Host "[$([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'))] Initiating StockGuard database restore..." -ForegroundColor Cyan
Write-Host "  Source   : $ResolvedBackupFile"
Write-Host "  Target DB: $(if ($VerifyOnly) { '<verify-only>' } else { $TargetDatabase })"
Write-Host "  Container: $ContainerName"

try {
    # Readiness check
    $null = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "pg_isready", "-U", $User, "-d", "postgres") -FailureContext "PostgreSQL is not ready inside container '$ContainerName'"

    # Copy archive and verify BOTH TOC and full compressed stream payload before touching target DB
    $null = Invoke-DockerChecked -Arguments @("cp", $ResolvedBackupFile, "${ContainerName}:${containerTemp}") -FailureContext "Failed to copy backup file into container '$ContainerName'"
    Write-Host "  Validating backup archive integrity (TOC + compressed stream decompression)..."
    $null = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "sh", "-c", "pg_restore -l ""$containerTemp"" >/dev/null && pg_restore -f /dev/null ""$containerTemp""") -FailureContext "Backup archive validation failed (corrupted, truncated, or invalid pg_dump custom format)"

    if ($VerifyOnly) {
        $Stopwatch.Stop()
        Write-Host "[$([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'))] Backup integrity verified cleanly in $([Math]::Round($Stopwatch.Elapsed.TotalSeconds, 3))s (no database changes made)." -ForegroundColor Green
        exit 0
    }

    # Prerequisite checks: verify restore role privileges and required StockGuard dual roles
    $isSuper = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", "postgres", "-tAc", "SELECT rolsuper::text FROM pg_roles WHERE rolname = '$User'") -FailureContext "Insufficient privileges or invalid connection for restore role '$User'"
    if ($isSuper -ne "true" -and $isSuper -ne "t") {
        throw "Insufficient privileges: restore role '$User' must be a superuser (or hold equivalent cluster restore/extension/ownership privileges) to restore cleanly and assign '$OwnerUser'/'$AppUser' ownership."
    }

    $ownerRoleExists = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", "postgres", "-tAc", "SELECT 1 FROM pg_roles WHERE rolname = '$OwnerUser'") -FailureContext "Failed checking role '$OwnerUser'"
    $appRoleExists = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", "postgres", "-tAc", "SELECT 1 FROM pg_roles WHERE rolname = '$AppUser'") -FailureContext "Failed checking role '$AppUser'"
    if ($ownerRoleExists -ne "1" -or $appRoleExists -ne "1") {
        throw "Missing required StockGuard database roles ('$OwnerUser' exists=$ownerRoleExists, '$AppUser' exists=$appRoleExists). Initialize the cluster with backend/init-db/01-init-roles.sh first."
    }

    # Inspect target database existence, active sessions, and pre-existing user tables
    $dbExists = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", "postgres", "-tAc", "SELECT 1 FROM pg_database WHERE datname = '$TargetDatabase'") -FailureContext "Failed querying target database existence"
    $useClean = $false

    if ($dbExists -ne "1") {
        Write-Host "  Creating fresh target database '$TargetDatabase'..." -ForegroundColor Yellow
        $null = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "createdb", "-U", $User, $TargetDatabase) -FailureContext "Failed to create target database '$TargetDatabase'"
        $createdNewDb = $true
    } else {
        $activeSessions = [int](Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", "postgres", "-tAc", "SELECT COUNT(*) FROM pg_stat_activity WHERE datname = '$TargetDatabase' AND pid <> pg_backend_pid()") -FailureContext "Failed checking active sessions on '$TargetDatabase'")
        if ($activeSessions -gt 0) {
            throw "Target database '$TargetDatabase' has $activeSessions active session(s). Stop application containers connected to '$TargetDatabase' before restoring."
        }

        $existingTableCount = [int](Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", $TargetDatabase, "-tAc", "SELECT COUNT(*) FROM pg_tables WHERE schemaname = 'public'") -FailureContext "Failed inspecting existing tables in '$TargetDatabase'")
        if ($existingTableCount -gt 0) {
            if (-not ($Clean -or $Force)) {
                throw "Target database '$TargetDatabase' already contains $existingTableCount table(s) in schema 'public'. Pass -Clean or -Force to replace existing objects atomically."
            }
            $useClean = $true
        }
    }

    # Pre-grant database & schema access for owner (without nonexistent roles or DDL escalation for app role)
    $preGrantSql = @"
\set ON_ERROR_STOP 1
\getenv db_name TARGET_DB
\getenv owner_user OWNER_USER
GRANT ALL PRIVILEGES ON DATABASE :"db_name" TO :"owner_user";
GRANT ALL ON SCHEMA public TO :"owner_user";
"@
    $null = Invoke-DockerChecked -Arguments @("exec", "-i", "-e", "TARGET_DB=$TargetDatabase", "-e", "OWNER_USER=$OwnerUser", $ContainerName, "psql", "-U", $User, "-d", $TargetDatabase) -StdinText $preGrantSql -FailureContext "Failed to apply pre-restore owner schema permissions on '$TargetDatabase'"

    # Execute atomic pg_restore inside a single transaction
    Write-Host "  Executing atomic pg_restore into '$TargetDatabase' (--single-transaction --exit-on-error --no-owner$(if ($useClean) { ' --clean --if-exists' }))..." -ForegroundColor Cyan
    $restoreArgs = @("exec", $ContainerName, "pg_restore", "-U", $User, "-d", $TargetDatabase, "--single-transaction", "--exit-on-error", "--no-owner")
    if ($useClean) {
        $restoreArgs += @("--clean", "--if-exists")
    }
    $restoreArgs += $containerTemp
    $null = Invoke-DockerChecked -Arguments $restoreArgs -FailureContext "pg_restore failed on '$TargetDatabase' (transaction rolled back)"

    # Post-restore ADR-002 ownership & least-privilege normalization
    Write-Host "  Normalizing ADR-002 dual-role ownership ($OwnerUser) and least-privilege DML grants ($AppUser)..."
    $normalizeSql = @'
\set ON_ERROR_STOP 1
\set QUIET 1
\getenv db_name TARGET_DB
\getenv admin_user ADMIN_USER
\getenv owner_user OWNER_USER
\getenv app_user APP_USER

BEGIN;
SELECT set_config('stockguard.owner_user', :'owner_user', true) \g /dev/null

DO $stockguard_restore_roles$
DECLARE
    v_owner TEXT := current_setting('stockguard.owner_user');
    rec RECORD;
BEGIN
    -- Transfer tables, partitioned tables, views, materialized views, and sequences to owner_user
    FOR rec IN
        SELECT c.relname, c.relkind
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public'
          AND c.relkind IN ('r', 'p', 'v', 'm', 'S')
          AND NOT EXISTS (
              SELECT 1 FROM pg_depend d
              WHERE d.objid = c.oid AND d.deptype = 'e'
          )
    LOOP
        IF rec.relkind IN ('r', 'p') THEN
            EXECUTE format('ALTER TABLE public.%I OWNER TO %I', rec.relname, v_owner);
        ELSIF rec.relkind = 'v' THEN
            EXECUTE format('ALTER VIEW public.%I OWNER TO %I', rec.relname, v_owner);
        ELSIF rec.relkind = 'm' THEN
            EXECUTE format('ALTER MATERIALIZED VIEW public.%I OWNER TO %I', rec.relname, v_owner);
        ELSIF rec.relkind = 'S' THEN
            EXECUTE format('ALTER SEQUENCE public.%I OWNER TO %I', rec.relname, v_owner);
        END IF;
    END LOOP;

    -- Transfer non-extension user functions/procedures in public schema to owner_user
    FOR rec IN
        SELECT p.oid::regprocedure AS fn_sig
        FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public'
          AND NOT EXISTS (
              SELECT 1 FROM pg_depend d
              WHERE d.objid = p.oid AND d.deptype = 'e'
          )
    LOOP
        EXECUTE format('ALTER FUNCTION %s OWNER TO %I', rec.fn_sig, v_owner);
    END LOOP;
END $stockguard_restore_roles$;

GRANT ALL PRIVILEGES ON DATABASE :"db_name" TO :"owner_user";
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
REVOKE CREATE ON SCHEMA public FROM :"app_user";
GRANT ALL ON SCHEMA public TO :"owner_user";
GRANT USAGE ON SCHEMA public TO :"app_user";
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO :"app_user";
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA public TO :"app_user";
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO :"app_user";

ALTER DEFAULT PRIVILEGES FOR ROLE :"owner_user" IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner_user" IN SCHEMA public
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO :"app_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"admin_user" IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app_user";
ALTER DEFAULT PRIVILEGES FOR ROLE :"admin_user" IN SCHEMA public
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO :"app_user";
COMMIT;
'@
    $null = Invoke-DockerChecked -Arguments @("exec", "-i", "-e", "TARGET_DB=$TargetDatabase", "-e", "ADMIN_USER=$User", "-e", "OWNER_USER=$OwnerUser", "-e", "APP_USER=$AppUser", $ContainerName, "psql", "-v", "ON_ERROR_STOP=1", "-U", $User, "-d", $TargetDatabase) -StdinText $normalizeSql -FailureContext "Post-restore role/privilege normalization failed"

    $tableCount = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", $TargetDatabase, "-tAc", "SELECT COUNT(*) FROM pg_tables WHERE schemaname = 'public'") -FailureContext "Failed counting restored tables"
    $triggerCount = Invoke-DockerChecked -Arguments @("exec", $ContainerName, "psql", "-U", $User, "-d", $TargetDatabase, "-tAc", "SELECT COUNT(*) FROM pg_trigger t JOIN pg_class c ON c.oid = t.tgrelid JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND NOT t.tgisinternal") -FailureContext "Failed counting restored triggers"
    $Stopwatch.Stop()
    $durationSec = [Math]::Round($Stopwatch.Elapsed.TotalSeconds, 3)

    Write-Host "[$([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'))] Database restore completed successfully for '$TargetDatabase' in ${durationSec}s (tables=$tableCount, triggers=$triggerCount)!" -ForegroundColor Green
} catch {
    $errMsg = $_.Exception.Message
    if ($createdNewDb) {
        Write-Host "  Cleaning up failed newly created database '$TargetDatabase'..." -ForegroundColor Yellow
        $ErrorActionPreference = "Continue"
        & docker exec $ContainerName dropdb -U $User --if-exists $TargetDatabase 2>$null | Out-Null
    }
    Write-Error "[$([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'))] ERROR: $errMsg"
    exit 1
} finally {
    $ErrorActionPreference = "Continue"
    & docker exec $ContainerName rm -f $containerTemp 2>$null | Out-Null
}
