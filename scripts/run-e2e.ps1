# ==============================================================================
# STOCKGUARD — Disposable M8-D Playwright E2E Runner (PowerShell)
# ==============================================================================
# Safely boots an isolated disposable stockguard-e2e Docker Compose stack on
# ports 8089/8444 (leaving production and staging untouched), runs Playwright E2E
# acceptance tests, and tears down ephemeral containers and volumes cleanly.
# ==============================================================================

param(
    [switch]$KeepStack,
    [switch]$NoBuild,
    [string[]]$PlaywrightArgs = @()
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $RepoRoot

function New-RandomSecret([int]$ByteCount) {
    $bytes = New-Object byte[] $ByteCount
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return [Convert]::ToBase64String($bytes)
}

$EnvFile = Join-Path $RepoRoot ".env.e2e"
if (-not (Test-Path $EnvFile)) {
    Write-Host "Generating gitignored ephemeral .env.e2e..." -ForegroundColor Cyan
    $template = Get-Content (Join-Path $RepoRoot ".env.e2e.example") -Raw
    $pgPass = New-RandomSecret 24
    $appPass = New-RandomSecret 24
    $ownerPass = New-RandomSecret 24
    $jwtSecret = New-RandomSecret 48
    $adminPass = "SgE2eBoot!" + ((New-RandomSecret 12) -replace '[^a-zA-Z0-9]', 'A')
    $scraperPass = New-RandomSecret 24

    $generated = $template `
        -replace "replace-with-ephemeral-e2e-postgres-password", $pgPass `
        -replace "replace-with-ephemeral-e2e-app-password", $appPass `
        -replace "replace-with-ephemeral-e2e-owner-password", $ownerPass `
        -replace "replace-with-ephemeral-base64-jwt-secret-min-32-bytes", $jwtSecret `
        -replace "replace-with-ephemeral-e2e-admin-password", $adminPass `
        -replace "replace-with-ephemeral-e2e-scraper-secret", $scraperPass

    Set-Content -Path $EnvFile -Value $generated -Encoding Ascii
}

$SslDir = Join-Path $RepoRoot "nginx\ssl-e2e"
if (-not (Test-Path (Join-Path $SslDir "cert.pem")) -or -not (Test-Path (Join-Path $SslDir "key.pem"))) {
    Write-Host "Generating ephemeral E2E self-signed TLS certificates in nginx/ssl-e2e..." -ForegroundColor Cyan
    & (Join-Path $RepoRoot "scripts\generate-dev-certs.ps1") -Force -TargetDir $SslDir
}

$ComposeArgs = @(
    "-p", "stockguard-e2e",
    "-f", "docker-compose.prod.yml",
    "-f", "docker-compose.e2e.yml",
    "--env-file", $EnvFile
)

$testExit = 1
try {
    $upArgs = @("compose") + $ComposeArgs + @("up", "-d", "--wait")
    if (-not $NoBuild) {
        $upArgs += "--build"
    }
    Write-Host "Starting disposable stockguard-e2e stack..." -ForegroundColor Cyan
    & docker @upArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to start disposable stockguard-e2e Docker Compose stack (exit $LASTEXITCODE)."
    }

    Write-Host "Running Playwright M8-D E2E Acceptance Suite against https://localhost:8444..." -ForegroundColor Cyan
    Push-Location (Join-Path $RepoRoot "frontend")
    try {
        $pwCmd = @("npx", "playwright", "test", "--config=playwright.config.ts") + $PlaywrightArgs
        & cmd /c ($pwCmd -join " ")
        $testExit = $LASTEXITCODE
        if (Test-Path "test-results\e2e-results.json") {
            & node "e2e\support\sanitize-e2e-report.mjs" "test-results\e2e-results.json" "test-results\e2e-summary.json"
        }
    } finally {
        Pop-Location
    }
} finally {
    if (-not $KeepStack) {
        Write-Host "Tearing down disposable stockguard-e2e containers and volumes..." -ForegroundColor Yellow
        $downArgs = @("compose") + $ComposeArgs + @("down", "-v", "--remove-orphans")
        & docker @downArgs
    } else {
        Write-Host "Keeping stockguard-e2e stack running (-KeepStack specified)." -ForegroundColor Yellow
    }
}

exit $testExit
