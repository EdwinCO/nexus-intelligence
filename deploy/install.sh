#!/usr/bin/env bash
set -euo pipefail

echo "============================================================"
echo "  NEXUS INTELLIGENCE V3 — Instalador Perfil Express (Linux)"
echo "============================================================"

if [ "${EUID:-$(id -u)}" -ne 0 ]; then
  echo "Ejecute este instalador como root o con sudo."
  exit 1
fi

# 1. Instalar Docker Engine y Docker Compose si no estan presentes
if ! command -v docker >/dev/null 2>&1; then
  echo "[1/4] Instalando Docker Engine y Docker Compose..."
  curl -fsSL https://get.docker.com | sh
  systemctl enable --now docker
else
  echo "[1/4] Docker ya instalado: $(docker --version)"
fi

# 2. Preparar directorios persistentes
echo "[2/4] Preparando /var/lib/nexus..."
mkdir -p /var/lib/nexus/backups /var/lib/nexus/licenses

# 3. Verificar licencia
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [ ! -f "${SCRIPT_DIR}/demo-license.nlic" ]; then
  echo "AVISO: No se encontro archivo de licencia local; podra cargar su .nlic desde la UI en /."
fi

# 4. Construir y levantar la plataforma
echo "[3/4] Construyendo e iniciando contenedores NEXUS INTELLIGENCE..."
cd "${SCRIPT_DIR}"
docker compose up -d --build

echo "[4/4] Verificando salud de nexus-core..."
for i in $(seq 1 30); do
  if curl -fsS http://localhost:8080/q/health >/dev/null 2>&1; then
    HOST_IP="$(hostname -I | awk '{print $1}')"
    ENV_TLS_PORT=""
    if [ -f "${SCRIPT_DIR}/.env" ]; then
      ENV_TLS_PORT="$( (grep -E '^NEXUS_WEB_TLS_PORT=' "${SCRIPT_DIR}/.env" || true) | tail -n1 | cut -d= -f2- | tr -d "\"'\r " )"
    fi
    TLS_PORT="${NEXUS_WEB_TLS_PORT:-${ENV_TLS_PORT:-443}}"
    PORT_SUFFIX=""
    if [ "${TLS_PORT}" != "443" ]; then PORT_SUFFIX=":${TLS_PORT}"; fi
    echo "NEXUS INTELLIGENCE esta UP y listo!"
    echo "  Portal Web:  https://${HOST_IP}${PORT_SUFFIX}/"
    echo "  Swagger UI:  https://${HOST_IP}${PORT_SUFFIX}/swagger-ui"
    echo "  Acceso init: admin@nexus.local (consulte contrasena inicial: docker exec nexus-core cat /tmp/nexus-init-admin.pass)"
    exit 0
  fi
  sleep 2
done

echo "AVISO: El contenedor aun esta iniciando. Revise con: docker compose logs -f nexus-core"
