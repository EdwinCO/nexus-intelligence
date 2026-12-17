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
Write-Host "Portal Web: http://localhost/" -ForegroundColor Green
Write-Host "API Core:   http://localhost:8080/swagger-ui" -ForegroundColor Green
Write-Host "Usuario inicial: admin@nexus.local / NexusAdmin2026!" -ForegroundColor Yellow
