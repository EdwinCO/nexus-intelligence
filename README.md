# NEXUS INTELLIGENCE — V3.0

Plataforma universal de interoperabilidad inteligente, sistema experto neuro-simbolico, automatizacion y gestion de informacion.

**Autor y Responsable Tecnico:** Edwin Castillo Ortiz (`edwincaor@yahoo.es`)

## Estructura del Repositorio

- `docs/`: Documentos maestros de arquitectura (`V2` y `V3`).
- `nexus-license-cli/`: Herramienta privada del fabricante para generar llaves Ed25519 y emitir licencias `.nlic` (Modulo M00).
- `nexus-core/`: Nucleo Java 25 LTS + Quarkus 4.0.2 (M00-M12, Gateway, Motor AST deterministico, Conectores JDBC/REST/SOAP/Archivos, Auditoria Inmutable).
- `nexus-ai/`: Sistema Experto Neuro-Simbolico en Python 3.12 + FastAPI 0.168.1 (motor deterministico 100% offline + capa LLM configurable).
- `nexus-web/`: Portal Gerencial y Estudios Visuales en React 19.3 + TypeScript + Tailwind CSS 4 + React Flow 13.
- `deploy/`: Instalador Perfil Express (`install.sh`, `install.ps1`, `docker-compose.yml`) y base Helm Chart Perfil Enterprise (`deploy/helm/`).

## Instalacion Rapida (Perfil Express — 1 comando en Linux)

```bash
chmod +x deploy/install.sh
sudo ./deploy/install.sh
```

## Emision de Licencias M00 (Ed25519)

```bash
cd nexus-license-cli
java NexusLicenseCli.java keygen --out ./keys
java NexusLicenseCli.java issue --private-key ./keys/nexus-issuer.priv --customer "Entidad Cliente" --tier GOBIERNO --days 365 --out ./cliente.nlic
```
