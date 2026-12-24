#!/usr/bin/env bash
set -euo pipefail

echo "============================================================"
echo "  NEXUS INTELLIGENCE V3 — Instalador Perfil Express (Linux)"
echo "============================================================"

if [ "${EUID:-$(id -u)}" -ne 0 ]; then
  echo "Ejecute este instalador como root o con sudo."
  exit 1
fi

CUSTOM_PUB_KEY="${NEXUS_LICENSE_PUBLIC_KEY:-}"
while [ $# -gt 0 ]; do
  case "$1" in
    --public-key)
      CUSTOM_PUB_KEY="${2:-}"
      shift 2
      ;;
    *)
      shift
      ;;
  esac
done

port_in_use() {
  local p="$1"
  if command -v ss >/dev/null 2>&1; then
    ss -tlnH 2>/dev/null | awk '{print $4}' | grep -qE "(:|\\.)${p}$"
  else
    return 1
  fi
}

pick_port() {
  local preferred="$1"
  local fallback="$2"
  if ! port_in_use "${preferred}"; then
    echo "${preferred}"
    return
  fi
  local p="${fallback}"
  while port_in_use "${p}"; do
    p=$((p + 1))
  done
  echo "${p}"
}

# 1. Instalar Docker Engine y Docker Compose si no estan presentes
if ! command -v docker >/dev/null 2>&1; then
  echo "[1/4] Instalando Docker Engine y Docker Compose..."
  curl -fsSL https://get.docker.com | sh
  systemctl enable --now docker
else
  echo "[1/4] Docker ya instalado: $(docker --version)"
fi

# 2. Preparar directorios persistentes y bootstrap automatico (sin editar .env manualmente)
echo "[2/4] Preparando /var/lib/nexus y parametros de arranque automaticos..."
mkdir -p /var/lib/nexus/backups /var/lib/nexus/licenses

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="${SCRIPT_DIR}/.env"

if [ ! -f "${ENV_FILE}" ]; then
  WEB_PORT="$(pick_port 80 8088)"
  TLS_PORT="$(pick_port 443 8443)"
  CORE_PORT="$(pick_port 8080 18080)"
  AI_PORT="$(pick_port 8090 18090)"
  DB_PASS="$(od -An -N18 -tx1 /dev/urandom | tr -d ' \n')"
  umask 077
  {
    echo "NEXUS_DB_NAME=nexus"
    echo "NEXUS_DB_USER=nexus"
    echo "NEXUS_DB_PASSWORD=${DB_PASS}"
    echo "NEXUS_WEB_PORT=${WEB_PORT}"
    echo "NEXUS_WEB_TLS_PORT=${TLS_PORT}"
    echo "NEXUS_CORE_PORT=${CORE_PORT}"
    echo "NEXUS_AI_PORT=${AI_PORT}"
    if [ -n "${CUSTOM_PUB_KEY}" ]; then
      echo "NEXUS_LICENSE_PUBLIC_KEY=${CUSTOM_PUB_KEY}"
    fi
  } > "${ENV_FILE}"
  chmod 600 "${ENV_FILE}"
  echo "  Puertos detectados automaticamente: HTTPS=${TLS_PORT}, HTTP=${WEB_PORT}, Core=${CORE_PORT}, AI=${AI_PORT}"
elif [ -n "${CUSTOM_PUB_KEY}" ]; then
  umask 077
  grep -v '^NEXUS_LICENSE_PUBLIC_KEY=' "${ENV_FILE}" > "${ENV_FILE}.tmp" || true
  echo "NEXUS_LICENSE_PUBLIC_KEY=${CUSTOM_PUB_KEY}" >> "${ENV_FILE}.tmp"
  mv "${ENV_FILE}.tmp" "${ENV_FILE}"
  chmod 600 "${ENV_FILE}"
fi
if [ -n "${CUSTOM_PUB_KEY}" ]; then
  export NEXUS_LICENSE_PUBLIC_KEY="${CUSTOM_PUB_KEY}"
fi

if [ ! -f "${SCRIPT_DIR}/demo-license.nlic" ]; then
  echo "AVISO: No se encontro archivo de licencia local; podra cargar su .nlic desde la UI en /."
fi

# 3. Construir y levantar la plataforma
echo "[3/4] Construyendo e iniciando contenedores NEXUS INTELLIGENCE..."
cd "${SCRIPT_DIR}"
docker compose --env-file "${ENV_FILE}" up -d --build

ENV_TLS_PORT="$( (grep -E '^NEXUS_WEB_TLS_PORT=' "${ENV_FILE}" || true) | tail -n1 | cut -d= -f2- | tr -d "\"'\r " )"
ENV_CORE_PORT="$( (grep -E '^NEXUS_CORE_PORT=' "${ENV_FILE}" || true) | tail -n1 | cut -d= -f2- | tr -d "\"'\r " )"
TLS_PORT="${NEXUS_WEB_TLS_PORT:-${ENV_TLS_PORT:-443}}"
CORE_PORT="${NEXUS_CORE_PORT:-${ENV_CORE_PORT:-8080}}"

echo "[4/4] Verificando salud de nexus-core en 127.0.0.1:${CORE_PORT}..."
for i in $(seq 1 30); do
  if curl -fsS "http://127.0.0.1:${CORE_PORT}/q/health" >/dev/null 2>&1; then
    HOST_IP="$(hostname -I | awk '{print $1}')"
    PORT_SUFFIX=""
    if [ "${TLS_PORT}" != "443" ]; then PORT_SUFFIX=":${TLS_PORT}"; fi
    echo "NEXUS INTELLIGENCE esta UP y listo!"
    echo "  Portal Web:  https://${HOST_IP}${PORT_SUFFIX}/"
    echo "  Swagger UI:  https://${HOST_IP}${PORT_SUFFIX}/swagger-ui"
    echo "  Huella M00:  $(curl -fsS "http://127.0.0.1:${CORE_PORT}/api/v1/license/fingerprint" || true)"
    echo "  Acceso init: admin@nexus.local (consulte contrasena inicial: docker exec nexus-core cat /tmp/nexus-init-admin.pass)"
    echo "  Nota: cambie la contrasena inicial y administre toda la configuracion desde la consola web (Licencia y Configuracion)."
    exit 0
  fi
  sleep 2
done

echo "AVISO: El contenedor aun esta iniciando. Revise con: docker compose logs -f nexus-core"
