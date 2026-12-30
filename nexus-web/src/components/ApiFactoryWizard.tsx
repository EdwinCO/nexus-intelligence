import { useEffect, useState } from 'react';
import { CheckCircle2, Database, Play, Rocket, Send, ShieldCheck, Wand2 } from 'lucide-react';
import { apiFetch } from '../api';

type WizardMode = 'TABLE' | 'SQL_QUERY' | 'DELIVERY_POST';

const SIM_FLUJO1_SQL = `SELECT
  e.NUM_IUS,
  e.NUM_IUC,
  e.TIPO_PROCESO,
  e.ID_EXPEDIENTE,
  d.NOM_DEPENDENCIA,
  e.OPERADOR_DISCIPLINARIO,
  e.INSTANCIA,
  e.ETAPA_PROCESAL,
  e.FECHA_HECHOS,
  e.FECHA_VENC_ETAPA,
  e.FECHA_VENC_PROCESO,
  e.DESCRIPCION_HECHOS,
  i.ID_INSTRUMENTO,
  i.DOCUMENTOS_ASOCIADOS,
  e.DATOS_ORIGEN,
  e.TRAZABILIDAD
FROM SIM_EXPEDIENTE e
LEFT JOIN SIM_DEPENDENCIA d ON d.ID_DEPENDENCIA = e.ID_DEPENDENCIA
LEFT JOIN SIM_INSTRUMENTO i ON i.ID_EXPEDIENTE = e.ID_EXPEDIENTE
WHERE (:ius IS NOT NULL AND e.NUM_IUS = :ius)
   OR (:iuc IS NOT NULL AND e.NUM_IUC = :iuc)`;

const SIM_FLUJO1_CONTRACT = JSON.stringify(
  {
    identificacion: {
      ius: 'NUM_IUS',
      iuc: 'NUM_IUC',
      tipoProceso: 'TIPO_PROCESO',
      identificacionExpediente: 'ID_EXPEDIENTE',
    },
    origenDependencia: {
      dependenciaSolicitante: 'NOM_DEPENDENCIA',
      operadorDisciplinario: 'OPERADOR_DISCIPLINARIO',
      instancia: 'INSTANCIA',
      etapaProcesal: 'ETAPA_PROCESAL',
    },
    informacionProcesal: {
      fechaHechos: 'FECHA_HECHOS',
      fechaVencimientoEtapa: 'FECHA_VENC_ETAPA',
      fechaVencimientoProceso: 'FECHA_VENC_PROCESO',
      descripcionHechos: 'DESCRIPCION_HECHOS',
    },
    instrumentosTrazabilidad: {
      instrumentoOrdenaApoyo: 'ID_INSTRUMENTO',
      documentosAsociados: 'DOCUMENTOS_ASOCIADOS',
      datosOrigen: 'DATOS_ORIGEN',
      trazabilidad: 'TRAZABILIDAD',
    },
  },
  null,
  2,
);

const SIM_SCOPE_RULE = JSON.stringify(
  {
    param: 'origen',
    required: true,
    allowedValues: ['INTERNA_PGN'],
    allowedConsumers: ['cons-sis-dnie'],
    rejectCode: 'SOLICITUD_EXTERNA_EXCLUIDA',
    rejectMessage: 'Solo se permiten solicitudes internas de operadores disciplinarios de la PGN (RT-02)',
  },
  null,
  2,
);

const SIM_FLUJO3_DELIVERY_CFG = JSON.stringify(
  {
    mode: 'UNCONFIGURED',
    eventStage: 'APOYO_TECNICO_ENTREGADO',
    allowedConsumers: ['cons-sis-dnie'],
    schemaName: 'SIM',
    procedureName: 'SP_INCORPORAR_PRODUCTO_DNIE',
    paramOrder: ['ius', 'iuc', 'instrumentoId', 'nombreDocumento', 'documentoBase64', 'idempotencyKey'],
  },
  null,
  2,
);

export default function ApiFactoryWizard({
  sources,
  assets,
  apis,
  onRefresh,
  onBusy,
}: {
  sources: any[];
  assets: any[];
  apis: any[];
  onRefresh: () => Promise<void>;
  onBusy: (msg: string | null) => void;
}) {
  const [mode, setMode] = useState<WizardMode>('TABLE');
  const [step, setStep] = useState(1);
  const [sourceId, setSourceId] = useState('');
  const [assetId, setAssetId] = useState('');
  const [selectedCols, setSelectedCols] = useState<string[]>([]);
  const [maskedCols, setMaskedCols] = useState<string[]>([]);
  const [apiName, setApiName] = useState('');
  const [routePath, setRoutePath] = useState('');
  const [environment, setEnvironment] = useState('DEV');
  const [purpose, setPurpose] = useState('Consulta gobernada de interoperabilidad');

  // SQL_QUERY & DELIVERY_POST configurable fields
  const [querySql, setQuerySql] = useState('');
  const [requireAnyOf, setRequireAnyOf] = useState('ius,iuc');
  const [outputContractText, setOutputContractText] = useState('');
  const [scopeRuleText, setScopeRuleText] = useState('');
  const [deliveryConfigText, setDeliveryConfigText] = useState(SIM_FLUJO3_DELIVERY_CFG);
  const [testQueryString, setTestQueryString] = useState('limit=10');

  const [liveResult, setLiveResult] = useState<any>(null);
  const [notice, setNotice] = useState<string | null>(null);

  // Restore partial draft
  useEffect(() => {
    try {
      const saved = localStorage.getItem('nexus_api_wizard_draft');
      if (saved) {
        const d = JSON.parse(saved);
        if (d.apiName) setApiName(d.apiName);
        if (d.routePath) setRoutePath(d.routePath);
        if (d.purpose) setPurpose(d.purpose);
      }
    } catch {}
  }, []);

  useEffect(() => {
    localStorage.setItem('nexus_api_wizard_draft', JSON.stringify({ apiName, routePath, purpose }));
  }, [apiName, routePath, purpose]);

  const filteredAssets = assets.filter((a) => !sourceId || a.sourceId === sourceId);
  const currentAsset = assets.find((a) => a.id === assetId);

  const selectAsset = (a: any) => {
    setAssetId(a.id);
    setSourceId(a.sourceId);
    const cols = (a.columns || []).map((c: any) => c.name);
    const pii = (a.columns || []).filter((c: any) => c.pii).map((c: any) => c.name);
    setSelectedCols(cols);
    setMaskedCols(pii);
    setApiName(`Consulta ${a.assetName}`);
    setRoutePath(`/v1/${a.assetName.replace(/[^a-zA-Z0-9_]/g, '-')}`);
    setStep(2);
  };

  const applySimFlujo1Template = () => {
    setMode('SQL_QUERY');
    setApiName('Consulta Expediente SIM -> SIS-DNIE (Flujo 1)');
    setRoutePath('/v1/sim/expedientes');
    setPurpose('Flujo 1: Recuperacion automatica de expediente SIM por IUS/IUC para radicado en SIS-DNIE');
    setQuerySql(SIM_FLUJO1_SQL);
    setRequireAnyOf('ius,iuc');
    setOutputContractText(SIM_FLUJO1_CONTRACT);
    setScopeRuleText(SIM_SCOPE_RULE);
    setNotice('Plantilla editable de Flujo 1 cargada. Ajusta los nombres reales de tablas y columnas tras ejecutar Discovery M02 en prbsim.');
  };

  const applySimFlujo3Template = () => {
    setMode('DELIVERY_POST');
    setApiName('Entrega Producto Tecnico SIS-DNIE -> SIM (Flujo 3)');
    setRoutePath('/v1/sim/entregas');
    setPurpose('Flujo 3: Entrega idempotente de producto tecnico aprobado hacia SIM (RT-05, RT-06, RT-12)');
    setDeliveryConfigText(SIM_FLUJO3_DELIVERY_CFG);
    setScopeRuleText(SIM_SCOPE_RULE);
    setNotice('Plantilla editable de Flujo 3 cargada (modo UNCONFIGURED hasta que GASI autorice el procedimiento o tabla puente en SIM).');
  };

  const parseOptionalJson = (label: string, text: string) => {
    const trimmed = text.trim();
    if (!trimmed) return undefined;
    try {
      return JSON.parse(trimmed);
    } catch {
      throw new Error(`JSON invalido en ${label}`);
    }
  };

  const publishApi = async () => {
    setNotice(null);
    if (mode === 'TABLE' && (!currentAsset || selectedCols.length === 0)) return;
    if (mode !== 'TABLE' && !sourceId) {
      setNotice('Error: seleccione la fuente de datos origen/destino.');
      return;
    }

    onBusy('Compilando AST seguro, generando OpenAPI 3.1 y publicando...');
    try {
      let bodyPayload: any;
      const scopeRule = parseOptionalJson('Regla de alcance (RT-02)', scopeRuleText);

      if (mode === 'TABLE') {
        bodyPayload = {
          sourceId: currentAsset.sourceId,
          assetId: currentAsset.id,
          environment,
          name: apiName,
          routePath,
          httpMethod: 'GET',
          purpose,
          classification: currentAsset.classification || 'INTERNAL',
          descriptor: {
            queryMode: 'TABLE',
            schemaName: currentAsset.schemaName,
            assetName: currentAsset.assetName,
            projection: selectedCols,
            maskedColumns: maskedCols,
            ...(scopeRule ? { scopeRule } : {}),
          },
        };
      } else if (mode === 'SQL_QUERY') {
        const outputContract = parseOptionalJson('Contrato de salida', outputContractText);
        const reqAny = requireAnyOf
          .split(',')
          .map((s) => s.trim())
          .filter(Boolean);
        bodyPayload = {
          sourceId,
          environment,
          name: apiName,
          routePath,
          httpMethod: 'GET',
          purpose,
          classification: 'CONFIDENTIAL',
          descriptor: {
            queryMode: 'SQL_QUERY',
            querySql,
            requireAnyOf: reqAny,
            requiresHumanValidation: true,
            ...(outputContract ? { outputContract } : {}),
            ...(scopeRule ? { scopeRule } : {}),
          },
        };
      } else {
        const deliveryConfig = parseOptionalJson('Configuracion de entrega', deliveryConfigText);
        bodyPayload = {
          sourceId,
          environment,
          name: apiName,
          routePath,
          httpMethod: 'POST',
          purpose,
          classification: 'CONFIDENTIAL',
          descriptor: {
            deliveryConfig: deliveryConfig || { mode: 'UNCONFIGURED' },
            ...(scopeRule ? { scopeRule } : {}),
          },
        };
      }

      const res = await apiFetch('/api/v1/apis', {
        method: 'POST',
        body: JSON.stringify(bodyPayload),
      });
      localStorage.removeItem('nexus_api_wizard_draft');
      setNotice(`API creada (${bodyPayload.httpMethod}) con estado ${res.status}. Ruta Gateway: ${res.gatewayUrl}`);
      setStep(4);
      await onRefresh();
    } catch (e: any) {
      setNotice(`Error: ${e.message}`);
    } finally {
      onBusy(null);
    }
  };

  const testGateway = async (api: any) => {
    if (api.httpMethod === 'POST' && api.environment !== 'DEV') {
      setLiveResult({
        error: `Prueba sintetica POST bloqueada en ambiente ${api.environment}. Las entregas en QA/PROD deben invocarse desde el consumidor autorizado con su X-Idempotency-Key real.`,
      });
      return;
    }
    onBusy('Ejecutando invocacion en vivo sobre NEXUS Gateway...');
    try {
      if (api.httpMethod === 'POST') {
        const res = await apiFetch(api.gatewayUrl, {
          method: 'POST',
          headers: {
            'X-Idempotency-Key': `dev-test-${api.id}`,
            'X-Nexus-Environment': 'DEV',
          },
          body: JSON.stringify({
            origen: 'INTERNA_PGN',
            ius: 'E-2026-PRUEBA',
            instrumentoId: 'INST-001',
            nombreDocumento: 'informe-tecnico-prueba.pdf',
          }),
        });
        setLiveResult(res);
      } else {
        const qs = testQueryString.trim().replace(/^\?/, '');
        const url = qs ? `${api.gatewayUrl}?${qs}` : `${api.gatewayUrl}?limit=10`;
        const res = await apiFetch(url);
        setLiveResult(res);
      }
    } catch (e: any) {
      setLiveResult({ error: e.message });
    } finally {
      onBusy(null);
    }
  };

  const approveApi = async (id: string, status: string) => {
    onBusy(`Actualizando estado a ${status}...`);
    try {
      await apiFetch(`/api/v1/apis/${id}/transition`, {
        method: 'POST',
        body: JSON.stringify({ status, reason: `Transicion a ${status} desde API Factory` }),
      });
      await onRefresh();
    } finally {
      onBusy(null);
    }
  };

  return (
    <div className="space-y-6">
      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs">
        <div className="flex flex-wrap items-center justify-between gap-2 mb-4">
          <div>
            <h2 className="text-base font-bold text-slate-900 flex items-center gap-2">
              <Wand2 className="w-4 h-4 text-blue-600" /> Wizard — Fabrica Automatica de APIs (M03)
            </h2>
            <p className="text-xs text-slate-500">Publica tablas/vistas, consultas SQL multi-tabla (JOIN) con contrato canonico o entregas POST idempotentes.</p>
          </div>
          <div className="flex flex-wrap gap-1.5 text-xs font-semibold">
            <button
              onClick={() => { setMode('TABLE'); setStep(1); }}
              className={`px-2.5 py-1 rounded-lg ${mode === 'TABLE' ? 'bg-blue-600 text-white' : 'bg-slate-100 text-slate-600'}`}
            >
              Tabla / Vista
            </button>
            <button
              onClick={() => setMode('SQL_QUERY')}
              className={`inline-flex items-center gap-1 px-2.5 py-1 rounded-lg ${mode === 'SQL_QUERY' ? 'bg-indigo-600 text-white' : 'bg-slate-100 text-slate-600'}`}
            >
              <Database className="w-3.5 h-3.5" /> SQL JOIN (GET)
            </button>
            <button
              onClick={() => setMode('DELIVERY_POST')}
              className={`inline-flex items-center gap-1 px-2.5 py-1 rounded-lg ${mode === 'DELIVERY_POST' ? 'bg-emerald-600 text-white' : 'bg-slate-100 text-slate-600'}`}
            >
              <Send className="w-3.5 h-3.5" /> Entrega Idempotente (POST)
            </button>
          </div>
        </div>

        {/* Editable quick templates for SIM <-> SIS-DNIE */}
        <div className="flex flex-wrap items-center gap-2 mb-4 p-2.5 bg-slate-50 rounded-lg border border-slate-200 text-xs">
          <span className="font-semibold text-slate-600">Plantillas editables:</span>
          <button onClick={applySimFlujo1Template} className="px-2.5 py-1 rounded bg-indigo-50 text-indigo-700 border border-indigo-200 hover:bg-indigo-100 font-medium">
            Flujo 1: Consulta SIM → SIS-DNIE
          </button>
          <button onClick={applySimFlujo3Template} className="px-2.5 py-1 rounded bg-emerald-50 text-emerald-700 border border-emerald-200 hover:bg-emerald-100 font-medium">
            Flujo 3: Entrega SIS-DNIE → SIM (RT-05/06)
          </button>
        </div>

        {notice && <div className="mb-4 px-3 py-2 text-xs rounded-lg bg-blue-50 border border-blue-200 text-blue-800">{notice}</div>}

        {mode === 'TABLE' && (
          <>
            <div className="flex gap-1.5 text-xs font-semibold mb-4">
              {[1, 2, 3, 4].map((s) => (
                <button
                  key={s}
                  onClick={() => setStep(s)}
                  className={`px-2.5 py-1 rounded-full ${step === s ? 'bg-blue-600 text-white' : 'bg-slate-100 text-slate-600'}`}
                >
                  Paso {s}
                </button>
              ))}
            </div>

            {step === 1 && (
              <div className="space-y-3">
                <div className="flex flex-wrap gap-3 items-center">
                  <label className="text-xs font-semibold text-slate-700">Filtrar por fuente:</label>
                  <select
                    value={sourceId}
                    onChange={(e) => {
                      setSourceId(e.target.value);
                      setAssetId('');
                      setSelectedCols([]);
                      setMaskedCols([]);
                    }}
                    className="text-xs border border-slate-300 rounded-lg px-2.5 py-1.5"
                  >
                    <option value="">Todas las fuentes ({sources.length})</option>
                    {sources.map((s) => (
                      <option key={s.id} value={s.id}>{s.name} ({s.connectorType})</option>
                    ))}
                  </select>
                </div>
                <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-3 max-h-64 overflow-y-auto">
                  {filteredAssets.map((a) => (
                    <button
                      key={a.id}
                      onClick={() => selectAsset(a)}
                      className="text-left p-3 rounded-lg border border-slate-200 hover:border-blue-500 hover:bg-blue-50/40 transition"
                    >
                      <div className="flex justify-between items-center">
                        <span className="text-xs font-bold text-slate-900 truncate">{a.assetName}</span>
                        <span className={`text-[10px] px-1.5 py-0.5 rounded font-semibold ${a.classification === 'CONFIDENTIAL' ? 'bg-amber-100 text-amber-800' : 'bg-slate-100 text-slate-700'}`}>
                          {a.classification}
                        </span>
                      </div>
                      <div className="text-[11px] text-slate-500 mt-1">{a.sourceName} · {(a.columns || []).length} columnas</div>
                    </button>
                  ))}
                  {filteredAssets.length === 0 && (
                    <div className="col-span-full text-xs text-slate-500 p-4 bg-slate-50 rounded-lg">
                      No hay activos descubiertos aun. Ve a "Conexiones M01", conecta una fuente y pulsa "Descubrir (M02)".
                    </div>
                  )}
                </div>
              </div>
            )}

            {step === 2 && currentAsset && (
              <div className="space-y-3">
                <div className="text-xs text-slate-600">
                  Activo seleccionado: <strong>{currentAsset.schemaName}.{currentAsset.assetName}</strong>. El Sistema Experto marco automaticamente los campos PII para enmascaramiento.
                </div>
                <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-2 max-h-60 overflow-y-auto">
                  {(currentAsset.columns || []).map((col: any) => {
                    const included = selectedCols.includes(col.name);
                    const masked = maskedCols.includes(col.name);
                    return (
                      <div key={col.name} className="flex items-center justify-between p-2 rounded-lg border border-slate-200 text-xs">
                        <label className="flex items-center gap-2 cursor-pointer truncate">
                          <input
                            type="checkbox"
                            checked={included}
                            onChange={(e) =>
                              setSelectedCols((prev) =>
                                e.target.checked ? [...prev, col.name] : prev.filter((c) => c !== col.name)
                              )
                            }
                          />
                          <span className="font-medium truncate" title={col.name}>{col.name}</span>
                        </label>
                        <button
                          onClick={() =>
                            setMaskedCols((prev) =>
                              prev.includes(col.name) ? prev.filter((c) => c !== col.name) : [...prev, col.name]
                            )
                          }
                          className={`text-[10px] px-1.5 py-0.5 rounded font-semibold ${masked ? 'bg-amber-100 text-amber-800' : 'bg-slate-100 text-slate-500'}`}
                        >
                          {masked ? 'PII Enmascarado' : 'Visible'}
                        </button>
                      </div>
                    );
                  })}
                </div>
                <div className="flex justify-end gap-2">
                  <button onClick={() => setStep(1)} className="px-3 py-1.5 text-xs bg-slate-100 rounded-lg">Atras</button>
                  <button
                    disabled={selectedCols.length === 0}
                    onClick={() => setStep(3)}
                    className="px-3 py-1.5 text-xs font-semibold bg-blue-600 text-white rounded-lg disabled:opacity-40"
                  >
                    Siguiente: Contrato y Gobierno
                  </button>
                </div>
              </div>
            )}

            {step === 3 && (
              <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                <div>
                  <label className="block text-xs font-semibold text-slate-700 mb-1">Nombre del servicio</label>
                  <input value={apiName} onChange={(e) => setApiName(e.target.value)} className="w-full text-xs border border-slate-300 rounded-lg px-3 py-2" />
                </div>
                <div>
                  <label className="block text-xs font-semibold text-slate-700 mb-1">Ruta logica en Gateway</label>
                  <input value={routePath} onChange={(e) => setRoutePath(e.target.value)} className="w-full text-xs border border-slate-300 rounded-lg px-3 py-2 font-mono" />
                </div>
                <div>
                  <label className="block text-xs font-semibold text-slate-700 mb-1">Ambiente de despliegue</label>
                  <select value={environment} onChange={(e) => setEnvironment(e.target.value)} className="w-full text-xs border border-slate-300 rounded-lg px-3 py-2">
                    <option value="DEV">DEV / SANDBOX (Publicacion en 1 clic si esta habilitado)</option>
                    <option value="QA">QA (Requiere aprobacion de gobierno)</option>
                    <option value="PROD">PROD (Requiere aprobacion segregada)</option>
                  </select>
                </div>
                <div>
                  <label className="block text-xs font-semibold text-slate-700 mb-1">Finalidad institucional</label>
                  <input value={purpose} onChange={(e) => setPurpose(e.target.value)} className="w-full text-xs border border-slate-300 rounded-lg px-3 py-2" />
                </div>
                <div className="md:col-span-2 flex justify-end gap-2">
                  <button onClick={() => setStep(2)} className="px-3 py-1.5 text-xs bg-slate-100 rounded-lg">Atras</button>
                  <button onClick={publishApi} className="inline-flex items-center gap-1.5 px-4 py-2 text-xs font-semibold bg-emerald-600 text-white hover:bg-emerald-700 rounded-lg">
                    <Rocket className="w-3.5 h-3.5" /> Compilar y Publicar API
                  </button>
                </div>
              </div>
            )}

            {step === 4 && (
              <div className="flex items-center justify-between bg-emerald-50 border border-emerald-200 p-4 rounded-lg text-xs">
                <div className="flex items-center gap-2 text-emerald-900">
                  <CheckCircle2 className="w-5 h-5 text-emerald-600" />
                  <span>Servicio compilado con contrato OpenAPI 3.1 y proteccion AST. Pruebalo en vivo en la tabla inferior.</span>
                </div>
                <button onClick={() => setStep(1)} className="px-3 py-1.5 bg-white border border-emerald-300 rounded-lg font-semibold text-emerald-800">
                  Crear otra API
                </button>
              </div>
            )}
          </>
        )}

        {mode === 'SQL_QUERY' && (
          <div className="grid grid-cols-1 md:grid-cols-2 gap-4 text-xs">
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Fuente JDBC (Oracle / PostgreSQL / SQL Server)</label>
              <select value={sourceId} onChange={(e) => setSourceId(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2">
                <option value="">Seleccione una fuente JDBC...</option>
                {sources.filter((s) => ['ORACLE', 'POSTGRESQL', 'SQLSERVER', 'MYSQL', 'MARIADB'].includes(s.connectorType)).map((s) => (
                  <option key={s.id} value={s.id}>{s.name} ({s.connectorType})</option>
                ))}
              </select>
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Ambiente</label>
              <select value={environment} onChange={(e) => setEnvironment(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2">
                <option value="DEV">DEV / SANDBOX</option>
                <option value="QA">QA (Requiere aprobacion)</option>
                <option value="PROD">PROD (Aprobacion segregada)</option>
              </select>
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Nombre del servicio</label>
              <input value={apiName} onChange={(e) => setApiName(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2" />
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Ruta Gateway</label>
              <input value={routePath} onChange={(e) => setRoutePath(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2 font-mono" />
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Exigir al menos uno de estos parametros (coma)</label>
              <input value={requireAnyOf} onChange={(e) => setRequireAnyOf(e.target.value)} placeholder="ius,iuc" className="w-full border border-slate-300 rounded-lg px-3 py-2 font-mono" />
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Finalidad institucional</label>
              <input value={purpose} onChange={(e) => setPurpose(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2" />
            </div>
            <div className="md:col-span-2">
              <label className="block font-semibold text-slate-700 mb-1">Consulta SQL de solo lectura (SELECT / WITH y parametros :nombre)</label>
              <textarea
                rows={7}
                value={querySql}
                onChange={(e) => setQuerySql(e.target.value)}
                placeholder="SELECT e.NUM_IUS, ... FROM ... WHERE (:ius IS NOT NULL AND e.NUM_IUS = :ius)"
                className="w-full border border-slate-300 rounded-lg px-3 py-2 font-mono text-[11px]"
              />
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Contrato canonico JSON de salida (PV-11, opcional)</label>
              <textarea
                rows={7}
                value={outputContractText}
                onChange={(e) => setOutputContractText(e.target.value)}
                placeholder='{"identificacion":{"ius":"NUM_IUS"}}'
                className="w-full border border-slate-300 rounded-lg px-3 py-2 font-mono text-[11px]"
              />
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Regla de alcance JSON (RT-02, opcional)</label>
              <textarea
                rows={7}
                value={scopeRuleText}
                onChange={(e) => setScopeRuleText(e.target.value)}
                placeholder='{"param":"origen","allowedValues":["INTERNA_PGN"]}'
                className="w-full border border-slate-300 rounded-lg px-3 py-2 font-mono text-[11px]"
              />
            </div>
            <div className="md:col-span-2 flex justify-end">
              <button onClick={publishApi} className="inline-flex items-center gap-1.5 px-4 py-2 text-xs font-semibold bg-indigo-600 text-white hover:bg-indigo-700 rounded-lg">
                <Rocket className="w-3.5 h-3.5" /> Compilar y Publicar Consulta SQL (GET)
              </button>
            </div>
          </div>
        )}

        {mode === 'DELIVERY_POST' && (
          <div className="grid grid-cols-1 md:grid-cols-2 gap-4 text-xs">
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Fuente destino (Oracle / REST)</label>
              <select value={sourceId} onChange={(e) => setSourceId(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2">
                <option value="">Seleccione la fuente destino...</option>
                {sources.map((s) => (
                  <option key={s.id} value={s.id}>{s.name} ({s.connectorType})</option>
                ))}
              </select>
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Ambiente</label>
              <select value={environment} onChange={(e) => setEnvironment(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2">
                <option value="DEV">DEV / SANDBOX</option>
                <option value="QA">QA (Requiere aprobacion)</option>
                <option value="PROD">PROD (Aprobacion segregada)</option>
              </select>
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Nombre del servicio de entrega</label>
              <input value={apiName} onChange={(e) => setApiName(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2" />
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Ruta Gateway POST</label>
              <input value={routePath} onChange={(e) => setRoutePath(e.target.value)} className="w-full border border-slate-300 rounded-lg px-3 py-2 font-mono" />
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Configuracion destino JSON (UNCONFIGURED | JDBC_INSERT | JDBC_PROCEDURE | REST_POST)</label>
              <textarea
                rows={7}
                value={deliveryConfigText}
                onChange={(e) => setDeliveryConfigText(e.target.value)}
                className="w-full border border-slate-300 rounded-lg px-3 py-2 font-mono text-[11px]"
              />
            </div>
            <div>
              <label className="block font-semibold text-slate-700 mb-1">Regla de alcance JSON (RT-02, opcional)</label>
              <textarea
                rows={7}
                value={scopeRuleText}
                onChange={(e) => setScopeRuleText(e.target.value)}
                className="w-full border border-slate-300 rounded-lg px-3 py-2 font-mono text-[11px]"
              />
            </div>
            <div className="md:col-span-2 flex justify-end">
              <button onClick={publishApi} className="inline-flex items-center gap-1.5 px-4 py-2 text-xs font-semibold bg-emerald-600 text-white hover:bg-emerald-700 rounded-lg">
                <Send className="w-3.5 h-3.5" /> Publicar Servicio de Entrega Idempotente (POST)
              </button>
            </div>
          </div>
        )}
      </div>

      {/* Published APIs table */}
      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs">
        <div className="flex flex-wrap items-center justify-between gap-2 mb-3">
          <h3 className="text-sm font-bold text-slate-900">Servicios API Generados ({apis.length})</h3>
          <div className="flex items-center gap-2 text-xs">
            <label className="text-slate-600">Parametros prueba GET:</label>
            <input
              value={testQueryString}
              onChange={(e) => setTestQueryString(e.target.value)}
              placeholder="ius=E-2026-001&origen=INTERNA_PGN"
              className="border border-slate-300 rounded-lg px-2.5 py-1 font-mono text-[11px] w-60"
            />
          </div>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-slate-50 text-slate-600 border-b border-slate-200">
              <tr>
                <th className="py-2 px-3">Servicio</th>
                <th className="py-2 px-3">Metodo</th>
                <th className="py-2 px-3">Ruta Gateway</th>
                <th className="py-2 px-3">Amb.</th>
                <th className="py-2 px-3">Estado</th>
                <th className="py-2 px-3">Llamadas / Latencia</th>
                <th className="py-2 px-3 text-right">Acciones</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {apis.map((a) => (
                <tr key={a.id} className="hover:bg-slate-50">
                  <td className="py-2.5 px-3 font-semibold text-slate-900 max-w-[180px] truncate" title={a.name}>{a.name}</td>
                  <td className="py-2.5 px-3">
                    <span className={`px-1.5 py-0.5 rounded font-mono text-[10px] font-bold ${a.httpMethod === 'POST' ? 'bg-emerald-100 text-emerald-800' : 'bg-blue-100 text-blue-800'}`}>
                      {a.httpMethod}
                    </span>
                  </td>
                  <td className="py-2.5 px-3 font-mono text-[11px] text-blue-700 max-w-[200px] truncate" title={a.gatewayUrl}>{a.gatewayUrl}</td>
                  <td className="py-2.5 px-3">{a.environment}</td>
                  <td className="py-2.5 px-3">
                    <span className={`px-2 py-0.5 rounded-full text-[10px] font-semibold ${
                      a.status === 'PUBLISHED' ? 'bg-emerald-100 text-emerald-800'
                      : a.status === 'PENDING_APPROVAL' ? 'bg-amber-100 text-amber-800'
                      : 'bg-slate-200 text-slate-700'
                    }`}>{a.status}</span>
                  </td>
                  <td className="py-2.5 px-3 text-slate-600">{a.callCount} req · {a.avgLatencyMs} ms</td>
                  <td className="py-2.5 px-3 text-right space-x-1.5 whitespace-nowrap">
                    {a.status === 'PENDING_APPROVAL' && (
                      <button onClick={() => approveApi(a.id, 'PUBLISHED')} className="inline-flex items-center gap-1 px-2 py-1 bg-emerald-600 text-white rounded text-[11px] font-semibold">
                        <ShieldCheck className="w-3 h-3" /> Aprobar
                      </button>
                    )}
                    {a.status === 'PUBLISHED' && (a.httpMethod !== 'POST' || a.environment === 'DEV') && (
                      <button onClick={() => testGateway(a)} className="inline-flex items-center gap-1 px-2 py-1 bg-blue-600 text-white rounded text-[11px] font-semibold">
                        <Play className="w-3 h-3" /> Probar en vivo
                      </button>
                    )}
                    {a.status === 'PUBLISHED' && a.httpMethod === 'POST' && a.environment !== 'DEV' && (
                      <span className="text-[10px] text-slate-400" title="Las entregas POST en QA/PROD solo se invocan desde el consumidor autorizado">
                        Solo consumidor
                      </span>
                    )}
                  </td>
                </tr>
              ))}
              {apis.length === 0 && (
                <tr><td colSpan={7} className="py-6 text-center text-slate-400">Aun no hay servicios API creados.</td></tr>
              )}
            </tbody>
          </table>
        </div>

        {liveResult && (
          <div className="mt-4 bg-slate-900 text-slate-100 rounded-xl p-4">
            <div className="flex justify-between items-center mb-2 text-xs">
              <span className="font-semibold text-emerald-400">Respuesta en vivo del Motor Deterministico NEXUS Gateway</span>
              <button onClick={() => setLiveResult(null)} className="text-slate-400 hover:text-white">Cerrar X</button>
            </div>
            <pre className="text-[11px] overflow-x-auto max-h-64">{JSON.stringify(liveResult, null, 2)}</pre>
          </div>
        )}
      </div>
    </div>
  );
}
