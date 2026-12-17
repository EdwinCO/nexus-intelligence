import re
from difflib import SequenceMatcher
from typing import Any, Dict, List, Optional
from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel

app = FastAPI(
    title="NEXUS INTELLIGENCE — Sistema Experto Neuro-Simbolico",
    version="3.0.0",
    description="Motor simbolico deterministico 100% offline + capa neuronal LLM gobernada",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)

PII_RULES = [
    ("IDENTIFICACION", re.compile(r"(cedula|cc|dni|nit|documento|identificacion|pasaporte)", re.I), "CONFIDENTIAL", "MASK_PARTIAL"),
    ("CONTACTO", re.compile(r"(correo|email|mail|telefono|celular|movil|phone|direccion|address)", re.I), "CONFIDENTIAL", "MASK_PARTIAL"),
    ("FINANCIERO", re.compile(r"(salario|sueldo|ingreso|cuenta|iban|tarjeta|card|patrimonio)", re.I), "RESTRICTED", "TOKENIZE"),
    ("CREDENCIAL", re.compile(r"(password|clave|secret|token|hash|pin)", re.I), "RESTRICTED", "SUPPRESS"),
    ("PERSONA", re.compile(r"(nombre_completo|full_name|apellido|fecha_nacimiento|birth)", re.I), "CONFIDENTIAL", "MASK_PARTIAL"),
]

SYNONYM_GROUPS = [
    {"id", "codigo", "code", "identificador", "clave", "pk"},
    {"radicado", "numero_radicado", "expediente", "nro_expediente", "case_number", "ticket"},
    {"documento", "cedula", "nit", "identificacion", "dni", "tax_id", "doc_number"},
    {"nombre", "nombre_completo", "full_name", "razon_social", "denominacion", "name"},
    {"correo", "email", "mail", "correo_electronico", "e_mail"},
    {"telefono", "celular", "movil", "phone", "tel"},
    {"estado", "status", "situacion", "fase", "etapa"},
    {"fecha", "fecha_registro", "fecha_creacion", "created_at", "timestamp", "fec_reg"},
    {"valor", "monto", "importe", "total", "cuantia", "amount"},
    {"entidad", "organizacion", "dependencia", "org_id", "institucion"},
]


class AdviseRequest(BaseModel):
    question: str
    sources: Optional[List[str]] = []
    environment: Optional[str] = "DEV"


class SchemaColumn(BaseModel):
    name: str
    type: str = "VARCHAR"
    nullable: bool = True


class ClassifySchemaRequest(BaseModel):
    assetName: str
    columns: List[SchemaColumn]


class ProposeMappingRequest(BaseModel):
    sourceColumns: List[str]
    canonicalAttributes: List[str]


class AnonymizeRequest(BaseModel):
    text: str


@app.get("/health")
def health() -> Dict[str, Any]:
    return {
        "status": "UP",
        "service": "nexus-ai",
        "version": "3.0.0",
        "mode": "NEURO_SYMBOLIC_HYBRID",
        "symbolicEngine": "ACTIVE_OFFLINE",
    }


@app.post("/api/v1/expert/advise")
def advise(req: AdviseRequest) -> Dict[str, Any]:
    q = req.question.lower()
    patterns = []
    connectors = []
    controls = [
        "Aplicar proyeccion explicita de columnas permitidas (AST deterministico, cero SQL libre)",
        "Registrar propietario, finalidad y vigencia en el catalogo M11",
    ]
    steps = [
        "1. Registrar la(s) fuente(s) en M01 Conexiones con cuenta de minimos privilegios y probar conectividad.",
        "2. Ejecutar M02 Smart Discovery para capturar snapshot versionado y detectar campos PII automaticamente.",
    ]

    if any(k in q for k in ["oracle", "postgres", "sql server", "mysql", "mariadb", "base de datos", "bd", "tabla", "vista"]):
        connectors.append("Conector JDBC Certificado (M01) sobre vista autorizada o replica de lectura")
    if any(k in q for k in ["rest", "api", "json", "openapi", "servicio"]):
        connectors.append("Conector REST/OpenAPI (M01) + M03 API Factory")
    if any(k in q for k in ["soap", "wsdl", "xml", "legacy", "legado"]):
        connectors.append("Adaptador SOAP/WSDL (M01) con transformacion a JSON canonico en M07")
    if any(k in q for k in ["excel", "csv", "archivo", "sftp"]):
        connectors.append("Conector de Archivos Estructurados (CSV/Excel/JSON) con cuarentena de calidad M07")
    if any(k in q for k in ["x-road", "xroad", "interinstitucional", "pgn", "entidad externa"]):
        patterns.append("Patron Federado / Convivencia X-Road con contratos versionados y mTLS")
        controls.append("Usar perfil GOBIERNO con aislamiento dedicado y auditoria inmutable")
    if any(k in q for k in ["evento", "tiempo real", "cdc", "webhook", "notificar"]):
        patterns.append("Event-Driven / CDC o Webhook CloudEvents (M06 Event Hub) con DLQ y replay")
        steps.append("3. Configurar canal en M06 Event Hub y activar reintentos acotados + DLQ.")
    if any(k in q for k in ["cruzar", "unir", "homologar", "integrar dos", "varios sistemas", "transformar"]):
        patterns.append("Orquestacion y Homologacion Semantica (M04 Semantic Studio + M05 Integration Studio)")
        steps.append("3. Homologar campos en M04 Semantic Studio y disenar el grafo visual en M05 Integration Studio.")
    else:
        patterns.append("Exposicion Rapida Gobernada via M03 API Factory (Wizard No-Code)")
        steps.append("3. Usar el Wizard No-Code de M03 API Factory para generar OpenAPI 3.1 y publicar en Gateway M10.")

    if any(k in q for k in ["cedula", "pii", "sensible", "privacidad", "confidencial", "datos personales"]):
        controls.append("Enmascarar columnas PII en tiempo de ejecucion y anonimizar antes de cualquier llamada LLM")

    steps.append(
        "4. " + (
            "Publicar en 1 clic en ambiente DEV y probar en vivo desde el Gateway."
            if (req.environment or "DEV").upper() == "DEV"
            else "Enviar a aprobacion segregada de dueno de datos y seguridad para promover a " + req.environment.upper() + "."
        )
    )

    return {
        "engine": "SYMBOLIC_DETERMINISTIC_OFFLINE",
        "confidence": 0.94,
        "recommendedPatterns": patterns,
        "recommendedConnectors": connectors or ["Conector Universal M01 segun protocolo de la fuente"],
        "securityControls": controls,
        "actionPlan": steps,
    }


@app.post("/api/v1/expert/classify-schema")
def classify_schema(req: ClassifySchemaRequest) -> Dict[str, Any]:
    findings = []
    highest = "INTERNAL"
    rank = {"PUBLIC": 0, "INTERNAL": 1, "CONFIDENTIAL": 2, "RESTRICTED": 3}

    for col in req.columns:
        matched = None
        for cat, pat, level, action in PII_RULES:
            if pat.search(col.name):
                matched = (cat, level, action)
                break
        if matched:
            cat, level, action = matched
            if rank[level] > rank[highest]:
                highest = level
            findings.append({
                "column": col.name,
                "type": col.type,
                "pii": True,
                "piiCategory": cat,
                "classification": level,
                "recommendedAction": action,
                "qualityRule": "NOT_NULL" if not col.nullable else "FORMAT_CHECK",
            })
        else:
            findings.append({
                "column": col.name,
                "type": col.type,
                "pii": False,
                "piiCategory": None,
                "classification": "INTERNAL",
                "recommendedAction": "ALLOW_PROJECTION",
                "qualityRule": "NOT_NULL" if not col.nullable else "NONE",
            })

    return {
        "engine": "SYMBOLIC_DETERMINISTIC_OFFLINE",
        "assetName": req.assetName,
        "recommendedClassification": highest,
        "piiCount": sum(1 for f in findings if f["pii"]),
        "columns": findings,
    }


def _semantic_score(a: str, b: str) -> tuple[float, str]:
    na, nb = a.lower().strip(), b.lower().strip()
    if na == nb:
        return 1.0, "Coincidencia exacta de nombre"
    for grp in SYNONYM_GROUPS:
        if na in grp and nb in grp:
            return 0.92, "Equivalencia confirmada en diccionario de sinonimos institucionales"
    ratio = SequenceMatcher(None, na, nb).ratio()
    if ratio >= 0.72:
        return round(ratio, 2), "Similitud lexica alta"
    return round(ratio, 2), "Coincidencia debil (requiere revision humana)"


@app.post("/api/v1/expert/propose-mapping")
def propose_mapping(req: ProposeMappingRequest) -> Dict[str, Any]:
    proposals = []
    for src in req.sourceColumns:
        best_attr = None
        best_score = 0.0
        best_reason = ""
        for attr in req.canonicalAttributes:
            sc, reason = _semantic_score(src, attr)
            if sc > best_score:
                best_score = sc
                best_attr = attr
                best_reason = reason
        if best_attr and best_score >= 0.55:
            proposals.append({
                "sourceColumn": src,
                "canonicalAttribute": best_attr,
                "confidence": best_score,
                "reason": best_reason,
                "requiresHumanReview": best_score < 0.9,
            })
    return {
        "engine": "SYMBOLIC_DETERMINISTIC_OFFLINE",
        "proposals": proposals,
        "totalMatched": len(proposals),
    }


@app.post("/api/v1/expert/anonymize")
def anonymize(req: AnonymizeRequest) -> Dict[str, Any]:
    t = req.text
    t = re.sub(r"[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}", "[EMAIL_ANONIMIZADO]", t)
    t = re.sub(r"\b\d{7,12}\b", "[ID_ANONIMIZADO]", t)
    return {"anonymizedText": t, "engine": "SYMBOLIC_PRIVACY_GUARD"}
