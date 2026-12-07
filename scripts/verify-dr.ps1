# ==============================================================================
# STOCKGUARD — Disposable Disaster Recovery (DR) Roundtrip & Verification Suite
# ==============================================================================
# Executes a complete, isolated PostgreSQL 16 backup -> fresh restore -> app
# startup -> source-vs-restored integrity comparison -> live mutation smoke test
# -> failure-path verification suite without touching production or staging.
# ==============================================================================

param(
    [switch]$KeepArtifacts
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $RepoRoot

[System.Net.ServicePointManager]::SecurityProtocol = [System.Net.SecurityProtocolType]::Tls12
$OriginalCertCallback = [System.Net.ServicePointManager]::ServerCertificateValidationCallback
[System.Net.ServicePointManager]::ServerCertificateValidationCallback = { $true }

function New-RandomSecret([int]$ByteCount) {
    $bytes = New-Object byte[] $ByteCount
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return [Convert]::ToBase64String($bytes)
}

function Invoke-Checked {
    param([string]$File, [string[]]$Arguments, [string]$Context)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = & $File @Arguments 2>&1
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($code -ne 0) {
        throw "$Context (exit $code): $(($out | Out-String).Trim())"
    }
    return ($out | Out-String).Trim()
}

function Invoke-PsqlScalar([string]$Container, [string]$User, [string]$Db, [string]$Sql) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = $Sql | & docker exec -i $Container psql -v ON_ERROR_STOP=1 -U $User -d $Db -t -A -F "|" 2>&1
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($code -ne 0) {
        throw "psql query failed on ${Container}/${Db} as ${User} (exit $code): $(($out | Out-String).Trim())"
    }
    return ($out | Out-String).Trim()
}

function Wait-PgHealthy([string]$Container, [string]$User, [string]$Db) {
    $deadline = (Get-Date).AddSeconds(60)
    $prev = $ErrorActionPreference
    while ((Get-Date) -lt $deadline) {
        $ErrorActionPreference = "Continue"
        # Use TCP loopback (-h 127.0.0.1) because official postgres entrypoint temporary initdb server listens only on Unix socket.
        & docker exec $Container pg_isready -h 127.0.0.1 -U $User -d $Db 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) {
            & docker exec $Container psql -U $User -d $Db -tAc "SELECT 1;" 2>$null | Out-Null
            if ($LASTEXITCODE -eq 0) {
                $ErrorActionPreference = $prev
                return
            }
        }
        $ErrorActionPreference = $prev
        Start-Sleep -Seconds 1
    }
    throw "Timed out waiting for PostgreSQL container '$Container' readiness."
}

function Wait-AppContainerHealthy([string]$Container) {
    $deadline = (Get-Date).AddSeconds(90)
    $prev = $ErrorActionPreference
    while ((Get-Date) -lt $deadline) {
        $ErrorActionPreference = "Continue"
        $state = (& docker inspect -f '{{.State.Running}}' $Container 2>$null | Out-String).Trim()
        if ($state -eq "false") {
            $logs = (& docker logs --tail 50 $Container 2>&1 | Out-String).Trim()
            $ErrorActionPreference = $prev
            throw "App container '$Container' exited unexpectedly during startup:`n$logs"
        }
        $health = (& docker exec $Container wget -q -O- "http://127.0.0.1:8081/actuator/health/readiness" 2>$null | Out-String).Trim()
        $code = $LASTEXITCODE
        $ErrorActionPreference = $prev
        if ($code -eq 0 -and $health -match '"status"\s*:\s*"UP"') { return }
        Start-Sleep -Seconds 2
    }
    $logs = (& docker logs --tail 60 $Container 2>&1 | Out-String).Trim()
    throw "Timed out waiting for app container '$Container' readiness:`n$logs"
}

function Wait-AppHttpsReady([string]$BaseUrl) {
    $deadline = (Get-Date).AddSeconds(60)
    $prev = $ErrorActionPreference
    while ((Get-Date) -lt $deadline) {
        $ErrorActionPreference = "Continue"
        $healthCode = (& curl.exe -k -s -o NUL -w "%{http_code}" --max-time 4 "$BaseUrl/healthz" 2>$null | Out-String).Trim()
        if ($LASTEXITCODE -eq 0 -and $healthCode -eq "200") {
            $meCode = (& curl.exe -k -s -o NUL -w "%{http_code}" --max-time 4 "$BaseUrl/api/auth/me" 2>$null | Out-String).Trim()
            if ($LASTEXITCODE -eq 0 -and ($meCode -eq "401" -or $meCode -eq "403" -or $meCode -eq "200")) {
                $ErrorActionPreference = $prev
                return
            }
        }
        $ErrorActionPreference = $prev
        Start-Sleep -Seconds 1
    }
    throw "Timed out waiting for HTTPS endpoint $BaseUrl"
}

function Invoke-ApiJson {
    param(
        [string]$BaseUrl,
        [string]$Method,
        [string]$Path,
        [hashtable]$Headers = @{},
        [object]$Body = $null,
        [string]$CookieJar = $null,
        [int]$ExpectedStatus = 200
    )
    $uri = "$BaseUrl$Path"
    $respFile = [System.IO.Path]::GetTempFileName()
    $bodyFile = $null
    try {
        $args = @("-k", "-sS", "--max-time", "20", "-X", $Method.ToUpperInvariant(), "-o", $respFile, "-w", "%{http_code}", "-H", "Accept: application/json")
        if ($CookieJar) {
            $args += @("-c", $CookieJar, "-b", $CookieJar)
        }
        foreach ($key in $Headers.Keys) {
            $args += @("-H", "$($key): $($Headers[$key])")
        }
        if ($null -ne $Body) {
            $bodyFile = [System.IO.Path]::GetTempFileName()
            $json = $Body | ConvertTo-Json -Depth 8 -Compress
            [System.IO.File]::WriteAllText($bodyFile, $json, [System.Text.UTF8Encoding]::new($false))
            $args += @("-H", "Content-Type: application/json", "--data-binary", "@$bodyFile")
        }
        $args += $uri

        $prev = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        $statusText = (& curl.exe @args 2>&1 | Out-String).Trim()
        $exitCode = $LASTEXITCODE
        $ErrorActionPreference = $prev
        if ($exitCode -ne 0) {
            throw "curl.exe failed for $Method $Path (exit $exitCode): $statusText"
        }
        $statusCode = [int]$statusText
        $content = if (Test-Path $respFile) { [System.IO.File]::ReadAllText($respFile) } else { "" }
        if ($statusCode -ne $ExpectedStatus) {
            throw "Unexpected HTTP $statusCode for $Method $Path (expected $ExpectedStatus): $content"
        }
        if ([string]::IsNullOrWhiteSpace($content)) { return $null }
        return ($content | ConvertFrom-Json)
    } finally {
        Remove-Item -Path $respFile -Force -ErrorAction SilentlyContinue
        if ($bodyFile) { Remove-Item -Path $bodyFile -Force -ErrorAction SilentlyContinue }
    }
}

function Invoke-ExpectFailure {
    param([string]$Label, [scriptblock]$Action)
    $failed = $false
    $diag = ""
    try {
        & $Action
    } catch {
        $failed = $true
        $diag = $_.Exception.Message
    }
    if (-not $failed) {
        throw "Failure-path '$Label' unexpectedly succeeded!"
    }
    Write-Host "  [PASS] Failure-path '$Label': $diag" -ForegroundColor Green
    return $diag
}

$RunId = (Get-Date).ToUniversalTime().ToString("yyyyMMddHHmmss")
$TempRoot = Join-Path $RepoRoot "backups\.dr-verify-$RunId"
$SslDir = Join-Path $TempRoot "ssl"
$DrBackupsDir = Join-Path $TempRoot "archives"
$EmptyBackupsDir = Join-Path $TempRoot "fail-backup-dir"

$SrcNet = "stockguard-dr-src-net-$RunId"
$TgtNet = "stockguard-dr-tgt-net-$RunId"
$SrcPg = "stockguard-dr-src-postgres"
$SrcApp = "stockguard-dr-src-app"
$SrcWeb = "stockguard-dr-src-web"
$TgtPg = "stockguard-dr-tgt-postgres"
$TgtApp = "stockguard-dr-tgt-app"
$TgtWeb = "stockguard-dr-tgt-web"
$NoRolesPg = "stockguard-dr-noroles-postgres"
$AliasBypassPg = "stockguard-dr-alias-probe"

$SrcVol = "stockguard-dr-src-pgdata-$RunId"
$TgtVol = "stockguard-dr-tgt-pgdata-$RunId"
$SrcPort = 18445
$TgtPort = 18446
$SrcUrl = "https://127.0.0.1:$SrcPort"
$TgtUrl = "https://127.0.0.1:$TgtPort"

$PgPass = (New-RandomSecret 18) -replace '[^a-zA-Z0-9]', 'P'
$OwnerPass = (New-RandomSecret 18) -replace '[^a-zA-Z0-9]', 'O'
$AppPass = (New-RandomSecret 18) -replace '[^a-zA-Z0-9]', 'A'
$JwtSecret = New-RandomSecret 48
$ScraperPass = (New-RandomSecret 18) -replace '[^a-zA-Z0-9]', 'S'
$AdminEmail = "dr-admin@stockguard-dr.local"
$AdminPass = "SgDrBoot!" + ((New-RandomSecret 12) -replace '[^a-zA-Z0-9]', 'Z')

try {
    New-Item -ItemType Directory -Path $SslDir, $DrBackupsDir, $EmptyBackupsDir -Force | Out-Null
    Write-Host "=== [M8-E DR] Generating ephemeral TLS certs for disposable source/target ingress ===" -ForegroundColor Cyan
    & (Join-Path $RepoRoot "scripts\generate-dev-certs.ps1") -Force -TargetDir $SslDir | Out-Null

    # Clean up any leftover DR containers from prior aborted runs first
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    foreach ($c in @($SrcWeb, $SrcApp, $SrcPg, $TgtWeb, $TgtApp, $TgtPg, $NoRolesPg, $AliasBypassPg)) {
        & docker rm -f $c 2>$null | Out-Null
    }
    foreach ($n in @($SrcNet, $TgtNet)) {
        & docker network rm $n 2>$null | Out-Null
    }
    $ErrorActionPreference = $prevEap

    Write-Host "=== [M8-E DR] Step 1-2: Provisioning disposable source PostgreSQL 16 + App stack ===" -ForegroundColor Cyan
    $null = Invoke-Checked docker @("network", "create", $SrcNet) "Create source DR network"
    $null = Invoke-Checked docker @("volume", "create", $SrcVol) "Create source DR volume"
    $null = Invoke-Checked docker @(
        "run", "-d", "--name", $SrcPg, "--network", $SrcNet, "--network-alias", "postgres",
        "-e", "POSTGRES_DB=stockguard", "-e", "POSTGRES_USER=postgres", "-e", "POSTGRES_PASSWORD=$PgPass",
        "-e", "APP_DB_USER=stockguard_app", "-e", "APP_DB_PASSWORD=$AppPass",
        "-e", "OWNER_DB_USER=stockguard_owner", "-e", "OWNER_DB_PASSWORD=$OwnerPass",
        "-v", "${SrcVol}:/var/lib/postgresql/data",
        "-v", "${RepoRoot}\backend\init-db:/docker-entrypoint-initdb.d:ro",
        "postgres:16-alpine"
    ) "Start source DR PostgreSQL container"
    Wait-PgHealthy $SrcPg "postgres" "stockguard"

    $null = Invoke-Checked docker @(
        "run", "-d", "--name", $SrcApp, "--network", $SrcNet, "--network-alias", "stockguard-app",
        "-e", "SPRING_PROFILES_ACTIVE=prod",
        "-e", "SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/stockguard?sslmode=disable",
        "-e", "SPRING_DATASOURCE_USERNAME=stockguard_app", "-e", "SPRING_DATASOURCE_PASSWORD=$AppPass",
        "-e", "FLYWAY_URL=jdbc:postgresql://postgres:5432/stockguard?sslmode=disable",
        "-e", "FLYWAY_USER=stockguard_owner", "-e", "FLYWAY_PASSWORD=$OwnerPass",
        "-e", "STOCKGUARD_JWT_ACTIVE_SECRET=$JwtSecret",
        "-e", "STOCKGUARD_JWT_ACTIVE_KEY_ID=sg-dr-2026-v1",
        "-e", "STOCKGUARD_CORS_ALLOWED_ORIGINS=$SrcUrl,$TgtUrl",
        "-e", "STOCKGUARD_TRUSTED_PROXIES=0.0.0.0/0",
        "-e", "MANAGEMENT_PORT=8081", "-e", "MANAGEMENT_ADDRESS=127.0.0.1",
        "-e", "STOCKGUARD_MONITORING_SCRAPER_USERNAME=stockguard-prometheus",
        "-e", "STOCKGUARD_MONITORING_SCRAPER_PASSWORD=$ScraperPass",
        "-e", "PROMETHEUS_SCRAPER_SECRET=$ScraperPass",
        "-e", "STOCKGUARD_BOOTSTRAP_ADMIN_ENABLED=true",
        "-e", "STOCKGUARD_BOOTSTRAP_ADMIN_EMAIL=$AdminEmail",
        "-e", "STOCKGUARD_BOOTSTRAP_ADMIN_PASSWORD=$AdminPass",
        "-e", "STOCKGUARD_BOOTSTRAP_ADMIN_FULL_NAME=DR Administrator",
        "-e", "STOCKGUARD_BOOTSTRAP_ORG_NAME=StockGuard DR Primary",
        "-e", "STOCKGUARD_REGISTRATION_ENABLED=false",
        "-e", "STOCKGUARD_PUBLIC_DEMO_ENABLED=false",
        "-e", "STOCKGUARD_RATE_LIMIT_LOGIN=120", "-e", "STOCKGUARD_RATE_LIMIT_REFRESH=120",
        "stockguard/backend:latest"
    ) "Start source DR backend app"
    Wait-AppContainerHealthy $SrcApp

    $null = Invoke-Checked docker @(
        "run", "-d", "--name", $SrcWeb, "--network", $SrcNet,
        "-p", "127.0.0.1:${SrcPort}:443",
        "-v", "${SslDir}:/etc/nginx/ssl:ro",
        "stockguard/frontend:latest"
    ) "Start source DR Nginx TLS ingress"
    Wait-AppHttpsReady $SrcUrl

    Write-Host "=== [M8-E DR] Step 3-6: Populating multi-org, fractional decimal, transfer, order, reservation & reconciliation data ===" -ForegroundColor Cyan
    $srcCookieJar = Join-Path $TempRoot "src-cookies.txt"
    $loginRes = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/auth/login" -CookieJar $srcCookieJar -Body @{
        email    = $AdminEmail
        password = $AdminPass
    } -ExpectedStatus 200
    $token = $loginRes.accessToken
    $orgList = if ($loginRes.availableOrganizations) { $loginRes.availableOrganizations } else { $loginRes.organizations }
    $primaryOrgId = $orgList[0].id
    $apiHeaders = @{
        "Authorization"      = "Bearer $token"
        "X-Organization-Id"  = $primaryOrgId
        "X-StockGuard-CSRF"  = "1"
    }

    # Provision secondary tenant org + product via SQL to verify cross-tenant data recovery
    $secOrgId = Invoke-PsqlScalar $SrcPg "postgres" "stockguard" @"
CREATE EXTENSION IF NOT EXISTS pgcrypto;
WITH org_ins AS (
    INSERT INTO organizations (id, name, default_currency, timezone)
    VALUES (gen_random_uuid(), 'DR Tenant Beta $RunId', 'EUR', 'Europe/Berlin')
    RETURNING id
),
usr_ins AS (
    INSERT INTO users (id, email, normalized_email, password_hash, active)
    VALUES (gen_random_uuid(), 'beta-admin-$RunId@stockguard-dr.local', lower('beta-admin-$RunId@stockguard-dr.local'), crypt('BetaDrPass!$RunId', gen_salt('bf', 10)), TRUE)
    RETURNING id
),
mem_ins AS (
    INSERT INTO organization_memberships (id, organization_id, user_id, role, active)
    SELECT gen_random_uuid(), org_ins.id, usr_ins.id, 'ADMIN', TRUE FROM org_ins, usr_ins
)
INSERT INTO products (id, organization_id, sku, normalized_sku, name, base_uom, allow_fractional, reorder_threshold, active)
SELECT gen_random_uuid(), org_ins.id, 'DR-BETA-SKU', 'DR-BETA-SKU', 'Beta Tenant Alloy', 'KG', TRUE, 3.2500, TRUE FROM org_ins
RETURNING organization_id::text;
"@

    $wh1 = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/warehouses" -Headers $apiHeaders -Body @{
        code = "DR-WH1"; name = "DR Hub Alpha"; location = "Zone A"; priority = 1
    } -ExpectedStatus 201
    $wh2 = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/warehouses" -Headers $apiHeaders -Body @{
        code = "DR-WH2"; name = "DR Hub Beta"; location = "Zone B"; priority = 2
    } -ExpectedStatus 201

    $fracProd = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/products" -Headers $apiHeaders -Body @{
        sku = "DR-FRAC-$RunId"; name = "Resin Composite"; description = "Fractional DR SKU"; baseUom = "KG"; allowFractional = $true; reorderThreshold = "5.5000"
    } -ExpectedStatus 201
    $discProd = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/products" -Headers $apiHeaders -Body @{
        sku = "DR-DISC-$RunId"; name = "Valve Assembly"; description = "Discrete DR SKU"; baseUom = "PCS"; allowFractional = $false; reorderThreshold = "4"
    } -ExpectedStatus 201
    $reconProd = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/products" -Headers $apiHeaders -Body @{
        sku = "DR-RECON-$RunId"; name = "Calibration Weight"; description = "Reconciliation DR SKU"; baseUom = "UNIT"; allowFractional = $false; reorderThreshold = "2"
    } -ExpectedStatus 201

    # Fractional inventory movements: opening 25.1250 + receipt 7.3750 - adjust 1.1250 = 31.3750 KG at WH1
    $h1 = $apiHeaders.Clone(); $h1["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/inventory/opening-balances" -Headers $h1 -Body @{
        productId = $fracProd.id; warehouseId = $wh1.id; quantity = "25.1250"; notes = "DR Opening"
    } -ExpectedStatus 201

    $h2 = $apiHeaders.Clone(); $h2["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/inventory/receipts" -Headers $h2 -Body @{
        productId = $fracProd.id; warehouseId = $wh1.id; quantity = "7.3750"; notes = "DR Receipt"
    } -ExpectedStatus 201

    $h3 = $apiHeaders.Clone(); $h3["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/inventory/adjustments" -Headers $h3 -Body @{
        productId = $fracProd.id; warehouseId = $wh1.id; delta = "-1.1250"; reason = "DR cycle variance"
    } -ExpectedStatus 201

    # Transfer 4.2500 KG from WH1 -> WH2 (WH1 becomes 27.1250, WH2 becomes 4.2500)
    $h4 = $apiHeaders.Clone(); $h4["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/transfers" -Headers $h4 -Body @{
        sourceWarehouseId      = $wh1.id
        destinationWarehouseId = $wh2.id
        notes                  = "DR inter-site balance"
        items                  = @(@{ productId = $fracProd.id; quantity = "4.2500" })
    } -ExpectedStatus 201

    # Discrete stock: WH1=5, WH2=5 + Order 1 split fulfill (qty 7 -> WH1 5 + WH2 2 -> WH1=0, WH2=3)
    $h5 = $apiHeaders.Clone(); $h5["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/inventory/opening-balances" -Headers $h5 -Body @{
        productId = $discProd.id; warehouseId = $wh1.id; quantity = "5"; notes = "Discrete WH1"
    } -ExpectedStatus 201
    $h6 = $apiHeaders.Clone(); $h6["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/inventory/opening-balances" -Headers $h6 -Body @{
        productId = $discProd.id; warehouseId = $wh2.id; quantity = "5"; notes = "Discrete WH2"
    } -ExpectedStatus 201

    $h7 = $apiHeaders.Clone(); $h7["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $orderFulfilled = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/orders" -Headers $h7 -Body @{
        customerReference = "DR-ORD-FUL-$RunId"
        items             = @(@{ productId = $discProd.id; quantity = "7"; unitPrice = "125.50" })
    } -ExpectedStatus 201
    foreach ($step in @("reserve", "confirm", "fulfill")) {
        $hs = $apiHeaders.Clone(); $hs["Idempotency-Key"] = [Guid]::NewGuid().ToString()
        $expectedCode = 200
        $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/orders/$($orderFulfilled.id)/$step" -Headers $hs -ExpectedStatus $expectedCode
    }

    # Order 2 active reservation (remains RESERVED/ACTIVE across backup/restore)
    $h8 = $apiHeaders.Clone(); $h8["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $orderActive = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/orders" -Headers $h8 -Body @{
        customerReference = "DR-ORD-RES-$RunId"
        items             = @(@{ productId = $fracProd.id; quantity = "3.1250"; unitPrice = "42.75" })
    } -ExpectedStatus 201
    $h9 = $apiHeaders.Clone(); $h9["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/orders/$($orderActive.id)/reserve" -Headers $h9 -ExpectedStatus 200

    # Dedicated Reconciliation SKU: receive 10 -> inject +2 balance drift -> Trigger Sweep -> Triage RESOLVED
    $h10 = $apiHeaders.Clone(); $h10["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/inventory/receipts" -Headers $h10 -Body @{
        productId = $reconProd.id; warehouseId = $wh1.id; quantity = "10"; notes = "Recon seed"
    } -ExpectedStatus 201
    $null = Invoke-PsqlScalar $SrcPg "postgres" "stockguard" @"
UPDATE inventory_balances
SET on_hand = on_hand + 2, updated_at = NOW()
WHERE organization_id = '$primaryOrgId'::uuid AND product_id = '$($reconProd.id)'::uuid AND warehouse_id = '$($wh1.id)'::uuid;
"@
    $h11 = $apiHeaders.Clone(); $h11["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/inventory/reconciliation/trigger" -Headers $h11 -ExpectedStatus 200
    $discPage = Invoke-ApiJson -BaseUrl $SrcUrl -Method Get -Path "/api/inventory/reconciliation/discrepancies?status=OPEN" -Headers $apiHeaders -ExpectedStatus 200
    $discArr = if ($discPage.items) { $discPage.items } else { $discPage.content }
    $discItem = $discArr | Where-Object { $_.productId -eq $reconProd.id } | Select-Object -First 1
    if (-not $discItem) { throw "Expected OPEN discrepancy for $reconProd.id after reconciliation sweep" }
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Patch -Path "/api/inventory/reconciliation/discrepancies/$($discItem.id)" -Headers $apiHeaders -Body @{
        status = "RESOLVED"; version = $discItem.version; resolutionReason = "Verified during M8-E DR pre-backup seeding"
    } -ExpectedStatus 200

    # Verify src refresh endpoint works before stopping src writes
    $null = Invoke-ApiJson -BaseUrl $SrcUrl -Method Post -Path "/api/auth/refresh" -CookieJar $srcCookieJar -Headers @{ "X-StockGuard-CSRF" = "1" } -ExpectedStatus 200

    Write-Host "=== [M8-E DR] Step 7-8: Running backup-db.ps1 and validating backup metadata ===" -ForegroundColor Cyan
    $backupSw = [System.Diagnostics.Stopwatch]::StartNew()
    & (Join-Path $RepoRoot "scripts\backup-db.ps1") -ContainerName $SrcPg -Database "stockguard" -User "postgres" -BackupDir $DrBackupsDir -RetentionDays 0 -BackupPrefix "stockguard_dr"
    if ($LASTEXITCODE -ne 0) { throw "backup-db.ps1 exited with $LASTEXITCODE" }
    $backupSw.Stop()

    $dumpFile = (Get-ChildItem -Path $DrBackupsDir -Filter "stockguard_dr_*.dump" | Select-Object -First 1).FullName
    if (-not $dumpFile) { throw "No .dump file produced in $DrBackupsDir" }
    $metaObj = Get-Content "${dumpFile}.meta.json" -Raw | ConvertFrom-Json
    if (-not $metaObj.integrityVerified -or [int]$metaObj.flywayAppliedCount -lt 6) {
        throw "Unexpected backup metadata: $(Get-Content "${dumpFile}.meta.json" -Raw)"
    }
    Write-Host "  Backup size: $($metaObj.sizeBytes) bytes | Duration: $($backupSw.ElapsedMilliseconds) ms | Flyway latest: $($metaObj.flywayLatest)" -ForegroundColor Green

    Write-Host "=== [M8-E DR] Step 9-10: Booting separate fresh target PostgreSQL 16 and restoring backup ===" -ForegroundColor Cyan
    $tgtProvSw = [System.Diagnostics.Stopwatch]::StartNew()
    $null = Invoke-Checked docker @("network", "create", $TgtNet) "Create target DR network"
    $null = Invoke-Checked docker @("volume", "create", $TgtVol) "Create target DR volume"
    $null = Invoke-Checked docker @(
        "run", "-d", "--name", $TgtPg, "--network", $TgtNet, "--network-alias", "postgres",
        "-e", "POSTGRES_DB=stockguard", "-e", "POSTGRES_USER=postgres", "-e", "POSTGRES_PASSWORD=$PgPass",
        "-e", "APP_DB_USER=stockguard_app", "-e", "APP_DB_PASSWORD=$AppPass",
        "-e", "OWNER_DB_USER=stockguard_owner", "-e", "OWNER_DB_PASSWORD=$OwnerPass",
        "-v", "${TgtVol}:/var/lib/postgresql/data",
        "-v", "${RepoRoot}\backend\init-db:/docker-entrypoint-initdb.d:ro",
        "postgres:16-alpine"
    ) "Start fresh target DR PostgreSQL container"
    Wait-PgHealthy $TgtPg "postgres" "stockguard"
    $tgtProvSw.Stop()

    $preRestoreTables = [int](Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT COUNT(*) FROM pg_tables WHERE schemaname = 'public';")
    if ($preRestoreTables -ne 0) { throw "Expected fresh target DB to have 0 public tables before restore, found $preRestoreTables" }

    $restoreSw = [System.Diagnostics.Stopwatch]::StartNew()
    & (Join-Path $RepoRoot "scripts\restore-db.ps1") -BackupFile $dumpFile -TargetDatabase "stockguard" -Force -ContainerName $TgtPg -DrTest
    if ($LASTEXITCODE -ne 0) { throw "restore-db.ps1 exited with $LASTEXITCODE" }
    $restoreSw.Stop()

    # Also verify atomic --clean re-restore on an already-populated database + fresh custom DB creation
    & (Join-Path $RepoRoot "scripts\restore-db.ps1") -BackupFile $dumpFile -TargetDatabase "stockguard_dr_alt" -ContainerName $TgtPg -DrTest
    if ($LASTEXITCODE -ne 0) { throw "Custom target DB restore failed with $LASTEXITCODE" }
    & (Join-Path $RepoRoot "scripts\restore-db.ps1") -BackupFile $dumpFile -TargetDatabase "stockguard_dr_alt" -Clean -ContainerName $TgtPg -DrTest
    if ($LASTEXITCODE -ne 0) { throw "Atomic --clean re-restore failed with $LASTEXITCODE" }
    $null = Invoke-Checked docker @("exec", $TgtPg, "dropdb", "-U", "postgres", "--if-exists", "stockguard_dr_alt") "Drop temp alt DB"

    Write-Host "=== [M8-E DR] Step 11 & Sec 5: Source-vs-Restored Database Integrity Verification ===" -ForegroundColor Cyan
    $verifySw = [System.Diagnostics.Stopwatch]::StartNew()
    $integrityQueries = @(
        @{ Name = "flyway_history"; Sql = "SELECT string_agg(version || ':' || COALESCE(checksum::text,'null') || ':' || success::text, ',' ORDER BY installed_rank) FROM flyway_schema_history;" },
        @{ Name = "schema_tables"; Sql = "SELECT string_agg(tablename, ',' ORDER BY tablename) FROM pg_tables WHERE schemaname='public';" },
        @{ Name = "constraints_count"; Sql = "SELECT COUNT(*)::text || '|' || string_agg(DISTINCT contype::text, ',' ORDER BY contype::text) FROM pg_constraint con JOIN pg_namespace n ON n.oid=con.connamespace WHERE n.nspname='public';" },
        @{ Name = "indexes_count"; Sql = "SELECT COUNT(*)::text FROM pg_indexes WHERE schemaname='public';" },
        @{ Name = "triggers_list"; Sql = "SELECT COUNT(*)::text || '|' || string_agg(t.tgname, ',' ORDER BY t.tgname) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND NOT t.tgisinternal;" },
        @{ Name = "row_counts"; Sql = "SELECT string_agg(c, '|' ORDER BY c) FROM (VALUES ('org:'||(SELECT COUNT(*) FROM organizations)),('usr:'||(SELECT COUNT(*) FROM users)),('mem:'||(SELECT COUNT(*) FROM organization_memberships)),('prod:'||(SELECT COUNT(*) FROM products)),('wh:'||(SELECT COUNT(*) FROM warehouses)),('bal:'||(SELECT COUNT(*) FROM inventory_balances)),('tx:'||(SELECT COUNT(*) FROM inventory_transactions)),('led:'||(SELECT COUNT(*) FROM inventory_ledger_entries)),('ord:'||(SELECT COUNT(*) FROM orders)),('oi:'||(SELECT COUNT(*) FROM order_items)),('res:'||(SELECT COUNT(*) FROM reservations)),('ra:'||(SELECT COUNT(*) FROM reservation_allocations)),('trf:'||(SELECT COUNT(*) FROM transfers)),('ti:'||(SELECT COUNT(*) FROM transfer_items)),('disc:'||(SELECT COUNT(*) FROM reconciliation_discrepancies)),('aud:'||(SELECT COUNT(*) FROM audit_logs)),('sess:'||(SELECT COUNT(*) FROM auth_sessions)),('rtok:'||(SELECT COUNT(*) FROM refresh_tokens)),('idem:'||(SELECT COUNT(*) FROM idempotency_records))) AS t(c);" },
        @{ Name = "numeric_sums"; Sql = "SELECT COALESCE(SUM(on_hand),0)::text || '|' || COALESCE(SUM(reserved),0)::text || '|' || (SELECT COALESCE(SUM(on_hand_delta),0)::text || '|' || COALESCE(SUM(reserved_delta),0)::text FROM inventory_ledger_entries) || '|' || (SELECT COALESCE(SUM(quantity),0)::text FROM transfer_items) || '|' || (SELECT COALESCE(SUM(total_amount),0)::text FROM orders) FROM inventory_balances;" },
        @{ Name = "numeric_scales"; Sql = "SELECT string_agg(ib.on_hand::text || '/' || ib.reserved::text, ',' ORDER BY p.sku, w.code) FROM inventory_balances ib JOIN products p ON p.id=ib.product_id JOIN warehouses w ON w.id=ib.warehouse_id;" }
    )
    $integrityReport = @()
    foreach ($q in $integrityQueries) {
        $srcVal = Invoke-PsqlScalar $SrcPg "postgres" "stockguard" $q.Sql
        $tgtVal = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" $q.Sql
        if ($srcVal -ne $tgtVal) {
            throw "Source vs Restored mismatch on '$($q.Name)':`n  SRC: $srcVal`n  TGT: $tgtVal"
        }
        $integrityReport += [pscustomobject]@{ Check = $q.Name; Status = "MATCH"; Value = $tgtVal }
        Write-Host "  [MATCH] $($q.Name)" -ForegroundColor Green
    }

    # Verify ADR-002 ownership & least privilege on restored DB
    $nonOwnerCount = [int](Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT COUNT(*) FROM pg_tables WHERE schemaname='public' AND tableowner <> 'stockguard_owner';")
    if ($nonOwnerCount -ne 0) { throw "ADR-002 violation: $nonOwnerCount table(s) not owned by stockguard_owner" }
    $appHasCreate = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT has_schema_privilege('stockguard_app', 'public', 'CREATE')::text;"
    $appHasUsage = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT has_schema_privilege('stockguard_app', 'public', 'USAGE')::text;"
    $appHasDml = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT (has_table_privilege('stockguard_app', 'inventory_balances', 'SELECT,INSERT,UPDATE,DELETE') AND has_table_privilege('stockguard_app', 'inventory_ledger_entries', 'SELECT,INSERT'))::text;"
    if ($appHasCreate -ne "false" -or $appHasUsage -ne "true" -or $appHasDml -ne "true") {
        throw "ADR-002 privilege mismatch: appHasCreate=$appHasCreate appHasUsage=$appHasUsage appHasDml=$appHasDml"
    }

    # Verify balance-to-ledger mathematical consistency on non-drifted SKUs
    $unexplainedDrift = [int](Invoke-PsqlScalar $TgtPg "postgres" "stockguard" @"
SELECT COUNT(*)
FROM inventory_balances b
JOIN products p ON p.id = b.product_id
LEFT JOIN (
    SELECT organization_id, product_id, warehouse_id,
           SUM(on_hand_delta) AS led_on_hand, SUM(reserved_delta) AS led_reserved
    FROM inventory_ledger_entries
    GROUP BY organization_id, product_id, warehouse_id
) l ON l.organization_id = b.organization_id AND l.product_id = b.product_id AND l.warehouse_id = b.warehouse_id
WHERE p.id <> '$($reconProd.id)'::uuid
  AND (b.on_hand <> COALESCE(l.led_on_hand, 0) OR b.reserved <> COALESCE(l.led_reserved, 0));
"@)
    if ($unexplainedDrift -ne 0) { throw "Restored ledger-to-balance mismatch count=$unexplainedDrift" }

    # Verify V2 append-only & V5.1 fractional triggers actively enforce constraints as stockguard_app
    $ledgerDelBlocked = $false
    try {
        $null = Invoke-PsqlScalar $TgtPg "stockguard_app" "stockguard" "DELETE FROM inventory_ledger_entries WHERE id = (SELECT id FROM inventory_ledger_entries LIMIT 1);"
    } catch {
        if ($_.Exception.Message -match "append-only") { $ledgerDelBlocked = $true }
    }
    if (-not $ledgerDelBlocked) { throw "V2 append-only trigger did NOT block DELETE after restore!" }

    $fracDiscreteBlocked = $false
    try {
        $null = Invoke-PsqlScalar $TgtPg "stockguard_app" "stockguard" "UPDATE inventory_balances SET on_hand = 1.5000 WHERE product_id = '$($discProd.id)'::uuid AND warehouse_id = '$($wh2.id)'::uuid;"
    } catch {
        if ($_.Exception.Message -match "Fractional quantity") { $fracDiscreteBlocked = $true }
    }
    if (-not $fracDiscreteBlocked) { throw "V5.1 discrete quantity trigger did NOT block 1.5000 on discrete SKU after restore!" }
    $verifySw.Stop()

    Write-Host "=== [M8-E DR] Step 12-14: Booting Spring Boot + Nginx against restored DB and executing smoke tests ===" -ForegroundColor Cyan
    $appBootSw = [System.Diagnostics.Stopwatch]::StartNew()
    $null = Invoke-Checked docker @(
        "run", "-d", "--name", $TgtApp, "--network", $TgtNet, "--network-alias", "stockguard-app",
        "-e", "SPRING_PROFILES_ACTIVE=prod",
        "-e", "SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/stockguard?sslmode=disable",
        "-e", "SPRING_DATASOURCE_USERNAME=stockguard_app", "-e", "SPRING_DATASOURCE_PASSWORD=$AppPass",
        "-e", "FLYWAY_URL=jdbc:postgresql://postgres:5432/stockguard?sslmode=disable",
        "-e", "FLYWAY_USER=stockguard_owner", "-e", "FLYWAY_PASSWORD=$OwnerPass",
        "-e", "STOCKGUARD_JWT_ACTIVE_SECRET=$JwtSecret",
        "-e", "STOCKGUARD_JWT_ACTIVE_KEY_ID=sg-dr-2026-v1",
        "-e", "STOCKGUARD_CORS_ALLOWED_ORIGINS=$SrcUrl,$TgtUrl",
        "-e", "STOCKGUARD_TRUSTED_PROXIES=0.0.0.0/0",
        "-e", "MANAGEMENT_PORT=8081", "-e", "MANAGEMENT_ADDRESS=127.0.0.1",
        "-e", "STOCKGUARD_MONITORING_SCRAPER_USERNAME=stockguard-prometheus",
        "-e", "STOCKGUARD_MONITORING_SCRAPER_PASSWORD=$ScraperPass",
        "-e", "PROMETHEUS_SCRAPER_SECRET=$ScraperPass",
        "-e", "STOCKGUARD_BOOTSTRAP_ADMIN_ENABLED=false",
        "-e", "STOCKGUARD_REGISTRATION_ENABLED=false",
        "-e", "STOCKGUARD_PUBLIC_DEMO_ENABLED=false",
        "-e", "STOCKGUARD_RATE_LIMIT_LOGIN=120", "-e", "STOCKGUARD_RATE_LIMIT_REFRESH=120",
        "stockguard/backend:latest"
    ) "Start target DR backend app against restored DB"
    Wait-AppContainerHealthy $TgtApp

    $null = Invoke-Checked docker @(
        "run", "-d", "--name", $TgtWeb, "--network", $TgtNet,
        "-p", "127.0.0.1:${TgtPort}:443",
        "-v", "${SslDir}:/etc/nginx/ssl:ro",
        "stockguard/frontend:latest"
    ) "Start target DR Nginx TLS ingress"
    Wait-AppHttpsReady $TgtUrl
    $appBootSw.Stop()

    # App compatibility & read/write smoke tests against RESTORED stack
    $smokeSw = [System.Diagnostics.Stopwatch]::StartNew()
    $tgtCookieJar = Join-Path $TempRoot "tgt-cookies.txt"
    $tgtLogin = Invoke-ApiJson -BaseUrl $TgtUrl -Method Post -Path "/api/auth/login" -CookieJar $tgtCookieJar -Body @{
        email    = $AdminEmail
        password = $AdminPass
    } -ExpectedStatus 200
    $tgtRefresh = Invoke-ApiJson -BaseUrl $TgtUrl -Method Post -Path "/api/auth/refresh" -CookieJar $tgtCookieJar -Headers @{ "X-StockGuard-CSRF" = "1" } -ExpectedStatus 200
    $tgtHeaders = @{
        "Authorization"     = "Bearer $($tgtRefresh.accessToken)"
        "X-Organization-Id" = $primaryOrgId
        "X-StockGuard-CSRF" = "1"
    }

    $tgtBalances = Invoke-ApiJson -BaseUrl $TgtUrl -Method Get -Path "/api/inventory/balances?productId=$($fracProd.id)" -Headers $tgtHeaders -ExpectedStatus 200
    $wh1Bal = $tgtBalances | Where-Object { $_.warehouseId -eq $wh1.id }
    $wh2Bal = $tgtBalances | Where-Object { $_.warehouseId -eq $wh2.id }
    if ([decimal]$wh1Bal.onHand -ne 27.1250 -or [decimal]$wh1Bal.reserved -ne 3.1250 -or [decimal]$wh2Bal.onHand -ne 4.2500) {
        throw "Restored balance JSON mismatch: wh1=$($wh1Bal | ConvertTo-Json -Compress) wh2=$($wh2Bal | ConvertTo-Json -Compress)"
    }
    $tgtOrders = @(Invoke-ApiJson -BaseUrl $TgtUrl -Method Get -Path "/api/orders" -Headers $tgtHeaders -ExpectedStatus 200)
    $tgtTransfers = @(Invoke-ApiJson -BaseUrl $TgtUrl -Method Get -Path "/api/transfers" -Headers $tgtHeaders -ExpectedStatus 200)
    $tgtDiscs = Invoke-ApiJson -BaseUrl $TgtUrl -Method Get -Path "/api/inventory/reconciliation/discrepancies?status=RESOLVED" -Headers $tgtHeaders -ExpectedStatus 200
    $tgtDiscArr = if ($tgtDiscs.items) { @($tgtDiscs.items) } else { @($tgtDiscs.content) }
    $matchedDiscs = @($tgtDiscArr | Where-Object { $_.id -eq $discItem.id })
    if ($tgtOrders.Count -lt 2 -or $tgtTransfers.Count -lt 1 -or $matchedDiscs.Count -ne 1) {
        throw "Restored domain lists incomplete on target app (orders=$($tgtOrders.Count), transfers=$($tgtTransfers.Count), matchedDiscs=$($matchedDiscs.Count))!"
    }

    # Live post-restore write smoke test (+2.6250 KG receipt -> WH1 27.1250 + 2.6250 = 29.7500)
    $hm = $tgtHeaders.Clone(); $hm["Idempotency-Key"] = [Guid]::NewGuid().ToString()
    $null = Invoke-ApiJson -BaseUrl $TgtUrl -Method Post -Path "/api/inventory/receipts" -Headers $hm -Body @{
        productId = $fracProd.id; warehouseId = $wh1.id; quantity = "2.6250"; notes = "Post-restore write verification"
    } -ExpectedStatus 201
    $afterBal = Invoke-ApiJson -BaseUrl $TgtUrl -Method Get -Path "/api/inventory/balances?productId=$($fracProd.id)&warehouseId=$($wh1.id)" -Headers $tgtHeaders -ExpectedStatus 200
    if ([decimal]$afterBal[0].onHand -ne 29.7500) {
        throw "Post-restore mutation expected 29.7500, got $($afterBal[0].onHand)"
    }
    $smokeSw.Stop()
    Write-Host "  [PASS] Restored Spring Boot 4 + Flyway + JWT Refresh + Read/Write NUMERIC(19,4) verified cleanly!" -ForegroundColor Green

    Write-Host "=== [M8-E DR] Sec 6: Running Failure-Path Verification (disposable targets only) ===" -ForegroundColor Cyan
    # Disconnect target app so target DB has 0 active sessions for failure-path probes
    $null = Invoke-Checked docker @("stop", $TgtApp) "Stop target DR app before DB failure-path probes"
    $tgtRowsBeforeFail = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT COUNT(*)::text || '|' || (SELECT COUNT(*)::text FROM inventory_ledger_entries) FROM inventory_balances;"

    function Invoke-ScriptSubprocess([string]$ScriptRelPath, [string[]]$ScriptArgs) {
        $scriptFull = Join-Path $RepoRoot $ScriptRelPath
        $prev = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        $out = & powershell -NoProfile -ExecutionPolicy Bypass -File $scriptFull @ScriptArgs 2>&1
        $code = $LASTEXITCODE
        $ErrorActionPreference = $prev
        $msg = (($out | Out-String) -replace '\r?\n\s*', ' ').Trim()
        if ($code -ne 0) {
            throw "exit=$code | $msg"
        }
        return $msg
    }

    # Failure 1: Missing backup file
    Invoke-ExpectFailure "Missing backup file" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", (Join-Path $TempRoot "missing.dump"), "-TargetDatabase", "stockguard_fail", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null

    # Failure 2a: Truncated/corrupted backup archive WITH matching SHA-256 (forces real pg_restore archive rejection + no orphaned DB)
    $corruptDump = Join-Path $TempRoot "corrupt.dump"
    $bytes = [System.IO.File]::ReadAllBytes($dumpFile)
    [System.IO.File]::WriteAllBytes($corruptDump, $bytes[0..([Math]::Min(128, $bytes.Length - 1))])
    $corruptSha = (Get-FileHash -Path $corruptDump -Algorithm SHA256).Hash.ToLowerInvariant()
    "$corruptSha  corrupt.dump" | Set-Content "${corruptDump}.sha256" -Encoding ascii
    Invoke-ExpectFailure "Corrupted/truncated backup file" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $corruptDump, "-TargetDatabase", "stockguard_corrupt_probe", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null
    $orphanCheck = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT COUNT(*) FROM pg_database WHERE datname = 'stockguard_corrupt_probe';"
    if ([int]$orphanCheck -ne 0) { throw "Orphaned DB stockguard_corrupt_probe left behind after corrupt restore!" }

    # Failure 2b: Tampered SHA-256 sidecar
    $tamperedDump = Join-Path $TempRoot "tampered.dump"
    Copy-Item $dumpFile $tamperedDump
    "0000000000000000000000000000000000000000000000000000000000000000  tampered.dump" | Set-Content "${tamperedDump}.sha256" -Encoding ascii
    Invoke-ExpectFailure "SHA-256 mismatch detection" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $tamperedDump, "-TargetDatabase", "stockguard_sha_probe", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null

    # Failure 2c: Missing SHA-256 sidecar policy checks (reject by default; allow only legacy w/ explicit override; reject meta-without-sha even with override)
    $noShaDump = Join-Path $TempRoot "legacy_no_sha.dump"
    Copy-Item $dumpFile $noShaDump
    Invoke-ExpectFailure "Reject missing .sha256 sidecar by default" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $noShaDump, "-TargetDatabase", "stockguard_noshacheck", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null
    & (Join-Path $RepoRoot "scripts\restore-db.ps1") -BackupFile $noShaDump -VerifyOnly -AllowLegacyNoChecksum -ContainerName $TgtPg -DrTest
    if ($LASTEXITCODE -ne 0) { throw "Explicit -AllowLegacyNoChecksum legacy verify failed with $LASTEXITCODE" }
    Write-Host "  [PASS] Explicit -AllowLegacyNoChecksum allows legacy archive verify-only." -ForegroundColor Green

    Copy-Item "${dumpFile}.meta.json" "${noShaDump}.meta.json"
    Invoke-ExpectFailure "Reject .meta.json present without .sha256 even with -AllowLegacyNoChecksum" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $noShaDump, "-VerifyOnly", "-AllowLegacyNoChecksum", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null

    # Failure 3: Invalid target DB name & missing container
    Invoke-ExpectFailure "Invalid SQL target database identifier" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "bad-db;drop", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null
    Invoke-ExpectFailure "Non-existent target container" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard_missing_pg", "-ContainerName", "stockguard-nonexistent-pg", "-DrTest")
    } | Out-Null

    # Failure 4a: Protected production & staging container guard + alias-container label bypass attempt + caller POSTGRES_DB spoof
    Invoke-ExpectFailure "Protected production container guard (-DrTest -Force)" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard_test", "-ContainerName", "stockguard-postgres", "-DrTest", "-Force")
    } | Out-Null
    Invoke-ExpectFailure "Protected staging container guard (-DrTest -Force)" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard_test", "-ContainerName", "stockguard-staging-postgres", "-DrTest", "-Force")
    } | Out-Null
    Invoke-ExpectFailure "Non-allowlisted container name rejected in -DrTest mode" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard_test", "-ContainerName", "arbitrary-postgres", "-DrTest", "-Force")
    } | Out-Null

    # Alias container carrying persistent compose label must be rejected even with DR container name & -Force
    $null = Invoke-Checked docker @("run", "-d", "--name", $AliasBypassPg, "--label", "com.docker.compose.project=stockguard-staging", "-e", "POSTGRES_PASSWORD=$PgPass", "postgres:16-alpine") "Start alias-label bypass probe"
    Wait-PgHealthy $AliasBypassPg "postgres" "postgres"
    Invoke-ExpectFailure "Alias container carrying persistent compose label blocked under -DrTest -Force" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard_test", "-ContainerName", $AliasBypassPg, "-DrTest", "-Force")
    } | Out-Null
    $prevEnvPgDb = $env:POSTGRES_DB
    try {
        $env:POSTGRES_DB = "spoofed_dummy_db"
        Invoke-ExpectFailure "Spoofing caller POSTGRES_DB cannot bypass container POSTGRES_DB='stockguard' -Force requirement" {
            $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard", "-ContainerName", $TgtPg, "-DrTest", "-Clean")
        } | Out-Null
    } finally {
        if ($null -eq $prevEnvPgDb) { Remove-Item Env:\POSTGRES_DB -ErrorAction SilentlyContinue } else { $env:POSTGRES_DB = $prevEnvPgDb }
    }

    # Failure 4b: Insufficient role permissions (-User stockguard_app) + Missing cluster roles on uninitialized container
    Invoke-ExpectFailure "Insufficient restore role privileges (-User stockguard_app)" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard_priv_probe", "-ContainerName", $TgtPg, "-User", "stockguard_app", "-OwnerUser", "stockguard_owner", "-AppUser", "postgres", "-DrTest")
    } | Out-Null

    $null = Invoke-Checked docker @("run", "-d", "--name", $NoRolesPg, "-e", "POSTGRES_PASSWORD=$PgPass", "postgres:16-alpine") "Start plain uninitialized postgres container"
    Wait-PgHealthy $NoRolesPg "postgres" "postgres"
    Invoke-ExpectFailure "Missing dual roles (uninitialized Postgres cluster)" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard", "-Force", "-ContainerName", $NoRolesPg, "-DrTest")
    } | Out-Null

    # Failure 5a: Overwriting populated target DB without -Clean/-Force rejected cleanly + existing state unchanged
    Invoke-ExpectFailure "Refuse overwriting populated DB without -Clean or -Force" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $dumpFile, "-TargetDatabase", "stockguard", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null
    $tgtRowsAfterFail = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT COUNT(*)::text || '|' || (SELECT COUNT(*)::text FROM inventory_ledger_entries) FROM inventory_balances;"
    if ($tgtRowsBeforeFail -ne $tgtRowsAfterFail) {
        throw "Failed restore altered target database counts ($tgtRowsBeforeFail -> $tgtRowsAfterFail)!"
    }

    # Failure 5b: True mid-restore SQL execution failure rolls back --single-transaction & drops auto-created DB
    $null = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" @"
CREATE ROLE dr_temp_missing_role;
CREATE DATABASE sg_bad_tx_src;
"@
    $null = Invoke-PsqlScalar $TgtPg "postgres" "sg_bad_tx_src" @"
CREATE TABLE public.t_aaa_copied (id INT);
INSERT INTO public.t_aaa_copied VALUES (101);
GRANT SELECT ON TABLE public.t_aaa_copied TO dr_temp_missing_role;
"@
    $null = Invoke-ScriptSubprocess "scripts\backup-db.ps1" @("-ContainerName", $TgtPg, "-Database", "sg_bad_tx_src", "-BackupDir", $DrBackupsDir, "-RetentionDays", "0", "-BackupPrefix", "stockguard_badtx")
    $badTxDump = (Get-ChildItem -Path $DrBackupsDir -Filter "stockguard_badtx_*.dump" | Select-Object -First 1).FullName
    $null = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "DROP DATABASE sg_bad_tx_src; DROP ROLE dr_temp_missing_role;"

    # Create pre-existing populated DB with sentinel row
    $null = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "CREATE DATABASE stockguard_tx_existing;"
    $null = Invoke-PsqlScalar $TgtPg "postgres" "stockguard_tx_existing" "CREATE TABLE public.t_keep_sentinel (val TEXT); INSERT INTO public.t_keep_sentinel VALUES ('intact');"

    Invoke-ExpectFailure "Mid-restore SQL failure rolls back populated target via --single-transaction" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $badTxDump, "-TargetDatabase", "stockguard_tx_existing", "-Clean", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null
    $keepVal = Invoke-PsqlScalar $TgtPg "postgres" "stockguard_tx_existing" "SELECT val FROM public.t_keep_sentinel;"
    $partialTable = [int](Invoke-PsqlScalar $TgtPg "postgres" "stockguard_tx_existing" "SELECT COUNT(*) FROM pg_tables WHERE schemaname='public' AND tablename='t_aaa_copied';")
    if ($keepVal -ne "intact" -or $partialTable -ne 0) {
        throw "Transaction rollback failed: keepVal=$keepVal, partialTable=$partialTable"
    }

    Invoke-ExpectFailure "Mid-restore SQL failure drops automatically created target DB" {
        $null = Invoke-ScriptSubprocess "scripts\restore-db.ps1" @("-BackupFile", $badTxDump, "-TargetDatabase", "stockguard_tx_newdb", "-ContainerName", $TgtPg, "-DrTest")
    } | Out-Null
    $orphanNewDb = [int](Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "SELECT COUNT(*) FROM pg_database WHERE datname = 'stockguard_tx_newdb';")
    if ($orphanNewDb -ne 0) {
        throw "Orphaned auto-created database stockguard_tx_newdb remained after failed restore!"
    }
    $null = Invoke-PsqlScalar $TgtPg "postgres" "stockguard" "DROP DATABASE IF EXISTS stockguard_tx_existing;"
    Write-Host "  [PASS] Mid-restore --single-transaction rollback and auto-created DB cleanup verified." -ForegroundColor Green

    # Failure 6: Failed backup leaves zero partial/empty .dump files
    Invoke-ExpectFailure "Failed backup against nonexistent DB leaves zero dump artifacts" {
        $null = Invoke-ScriptSubprocess "scripts\backup-db.ps1" @("-ContainerName", $SrcPg, "-Database", "nonexistent_db", "-BackupDir", $EmptyBackupsDir)
    } | Out-Null
    $leftoverFiles = @(Get-ChildItem -Path $EmptyBackupsDir -Force)
    if ($leftoverFiles.Count -ne 0) {
        throw "Failed backup left leftover file(s): $($leftoverFiles.Name -join ', ')"
    }
    Write-Host "  [PASS] Failed backup left 0 orphaned files and target DB remained completely untouched." -ForegroundColor Green

    $coreRecoveryMs = $restoreSw.ElapsedMilliseconds + $verifySw.ElapsedMilliseconds + $appBootSw.ElapsedMilliseconds
    $endToEndWithProvMs = $tgtProvSw.ElapsedMilliseconds + $coreRecoveryMs + $smokeSw.ElapsedMilliseconds
    Write-Host ""
    Write-Host "=== [M8-E DR] MEASURED RECOVERY TELEMETRY ===" -ForegroundColor Cyan
    Write-Host "  Backup Duration         : $($backupSw.ElapsedMilliseconds) ms ($([Math]::Round($backupSw.Elapsed.TotalSeconds, 3)) s)"
    Write-Host "  Backup Archive Size     : $($metaObj.sizeBytes) bytes"
    Write-Host "  Target PG Provisioning  : $($tgtProvSw.ElapsedMilliseconds) ms ($([Math]::Round($tgtProvSw.Elapsed.TotalSeconds, 3)) s)"
    Write-Host "  Primary Restore         : $($restoreSw.ElapsedMilliseconds) ms ($([Math]::Round($restoreSw.Elapsed.TotalSeconds, 3)) s)"
    Write-Host "  DB Integrity Verify     : $($verifySw.ElapsedMilliseconds) ms ($([Math]::Round($verifySw.Elapsed.TotalSeconds, 3)) s)"
    Write-Host "  App Boot & Flyway       : $($appBootSw.ElapsedMilliseconds) ms ($([Math]::Round($appBootSw.Elapsed.TotalSeconds, 3)) s)"
    Write-Host "  App Smoke & Write Test  : $($smokeSw.ElapsedMilliseconds) ms ($([Math]::Round($smokeSw.Elapsed.TotalSeconds, 3)) s)"
    Write-Host "  Recovery Time (R+V+App) : $coreRecoveryMs ms ($([Math]::Round($coreRecoveryMs / 1000.0, 3)) s)"
    Write-Host "  End-to-End w/ Prov+Smoke: $endToEndWithProvMs ms ($([Math]::Round($endToEndWithProvMs / 1000.0, 3)) s)"
    Write-Host "  DR Suite Result         : ALL CHECKS PASSED" -ForegroundColor Green
} catch {
    Write-Host "DR VERIFICATION FAILED: $($_.Exception.Message)" -ForegroundColor Red
    $ErrorActionPreference = "Continue"
    foreach ($dbg in @($SrcApp, $SrcWeb, $TgtApp, $TgtWeb)) {
        $exists = (& docker ps -a --filter "name=^/$dbg$" --format '{{.Names}}' 2>$null | Out-String).Trim()
        if ($exists -eq $dbg) {
            Write-Host "--- tail logs: $dbg ---" -ForegroundColor Yellow
            & docker logs --tail 25 $dbg 2>&1
        }
    }
    Write-Host $_.ScriptStackTrace -ForegroundColor DarkRed
    exit 1
} finally {
    [System.Net.ServicePointManager]::ServerCertificateValidationCallback = $OriginalCertCallback
    if (-not $KeepArtifacts) {
        Write-Host "=== [M8-E DR] Cleaning up disposable DR containers, volumes, networks & temp artifacts ===" -ForegroundColor Yellow
        $ErrorActionPreference = "Continue"
        foreach ($c in @($SrcWeb, $SrcApp, $SrcPg, $TgtWeb, $TgtApp, $TgtPg, $NoRolesPg, $AliasBypassPg)) {
            & docker rm -f $c 2>$null | Out-Null
        }
        foreach ($n in @($SrcNet, $TgtNet)) {
            & docker network rm $n 2>$null | Out-Null
        }
        foreach ($v in @($SrcVol, $TgtVol)) {
            & docker volume rm $v 2>$null | Out-Null
        }
        if (Test-Path $TempRoot) {
            Remove-Item -Path $TempRoot -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
}
