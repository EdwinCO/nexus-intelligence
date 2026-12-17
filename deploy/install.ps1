# NEXUS INTELLIGENCE V3 — Instalador Windows (PowerShell 5.1+)
$ErrorActionPreference = "Stop"
Write-Host "=== NEXUS INTELLIGENCE V3 - Instalador Express (Windows) ===" -ForegroundColor Cyan

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Write-Error "Docker Desktop no esta instalado o no esta en PATH. Instalo primero desde https://www.docker.com/products/docker-desktop/"
    exit 1
}

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $ScriptDir

docker compose up -d --build
Write-Host "Esperando arranque de nexus-core..." -ForegroundColor Yellow
Start-Sleep -Seconds 10
$EnvTlsPort = $null
$EnvFile = Join-Path $ScriptDir ".env"
if (Test-Path $EnvFile) {
    $line = Get-Content $EnvFile | Where-Object { $_ -match '^NEXUS_WEB_TLS_PORT=' } | Select-Object -Last 1
    if ($line) { $EnvTlsPort = ($line -split '=', 2)[1].Trim().Trim('"', "'") }
}
$TlsPort = if ($env:NEXUS_WEB_TLS_PORT) { $env:NEXUS_WEB_TLS_PORT } elseif ($EnvTlsPort) { $EnvTlsPort } else { "443" }
$PortSuffix = if ($TlsPort -eq "443") { "" } else { ":$TlsPort" }
Write-Host "Portal Web: https://localhost$PortSuffix/" -ForegroundColor Green
Write-Host "Swagger UI: https://localhost$PortSuffix/swagger-ui" -ForegroundColor Green
Write-Host "Usuario inicial: admin@nexus.local (consulte contrasena con: docker exec nexus-core cat /tmp/nexus-init-admin.pass)" -ForegroundColor Yellow
