import { useCallback, useEffect, useState } from 'react';
import {
  Activity,
  BookOpen,
  Bot,
  Cable,
  Database,
  GitBranch,
  KeyRound,
  LayoutDashboard,
  Menu,
  Network,
  Play,
  Plus,
  Radio,
  RefreshCw,
  Search,
  Shield,
  Sparkles,
  Workflow,
  X,
} from 'lucide-react';
import { apiFetch, getStoredUser, type NexusUser } from './api';
import ApiFactoryWizard from './components/ApiFactoryWizard';
import StudioCanvas from './components/StudioCanvas';
import AdminLicensePanel from './components/AdminLicensePanel';
import HelpManual from './components/HelpManual';

type TabId =
  | 'dashboard'
  | 'sources'
  | 'discovery'
  | 'apis'
  | 'semantic'
  | 'studio'
  | 'events'
  | 'processes'
  | 'governance'
  | 'control'
  | 'admin'
  | 'ayuda';

const NAV_ITEMS: { id: TabId; label: string; badge?: string; icon: any }[] = [
  { id: 'dashboard', label: 'Tablero Gerencial', icon: LayoutDashboard },
  { id: 'sources', label: 'Conexiones', badge: 'M01', icon: Cable },
  { id: 'discovery', label: 'Data Explorer', badge: 'M02', icon: Search },
  { id: 'apis', label: 'API Factory', badge: 'M03', icon: Sparkles },
  { id: 'semantic', label: 'Semantic Studio', badge: 'M04', icon: BrainIcon },
  { id: 'studio', label: 'Integration Studio', badge: 'M05', icon: Workflow },
  { id: 'events', label: 'Event Hub', badge: 'M06', icon: Radio },
  { id: 'processes', label: 'Process Center', badge: 'M08', icon: GitBranch },
  { id: 'governance', label: 'Gobierno y Portal', badge: 'M10/11', icon: Network },
  { id: 'control', label: 'Control Tower', badge: 'M12', icon: Activity },
  { id: 'admin', label: 'Licencia y Config', badge: 'M00', icon: KeyRound },
  { id: 'ayuda', label: 'Manuales (/ayuda)', icon: BookOpen },
];

function BrainIcon(props: any) {
  return <Bot {...props} />;
}

export default function App() {
  const [user, setUser] = useState<NexusUser | null>(() => getStoredUser());
  const [loginEmail, setLoginEmail] = useState('admin@nexus.local');
  const [loginPass, setLoginPass] = useState('');
  const [loginErr, setLoginErr] = useState<string | null>(null);

  const [tab, setTab] = useState<TabId>(() =>
    window.location.pathname.includes('ayuda') ? 'ayuda' : 'dashboard'
  );
  const [mobileMenu, setMobileMenu] = useState(false);
  const [busy, setBusy] = useState<string | null>(null);

  const [dash, setDash] = useState<any>(null);
  const [sources, setSources] = useState<any[]>([]);
  const [assets, setAssets] = useState<any[]>([]);
  const [apis, setApis] = useState<any[]>([]);
  const [concepts, setConcepts] = useState<any[]>([]);
  const [mappings, setMappings] = useState<any[]>([]);
  const [channels, setChannels] = useState<any[]>([]);
  const [eventLogs, setEventLogs] = useState<any[]>([]);
  const [tasks, setTasks] = useState<any[]>([]);
  const [lineage, setLineage] = useState<any>({ nodes: [], edges: [] });
  const [consumers, setConsumers] = useState<any[]>([]);
  const [auditLogs, setAuditLogs] = useState<any[]>([]);

  // Expert assistant
  const [expertQ, setExpertQ] = useState('Quiero conectar PostgreSQL con Oracle y exponer expedientes sin filtrar cedulas');
  const [expertResp, setExpertResp] = useState<any>(null);

  // Modal: New Source (closes ONLY via X)
  const [showSourceModal, setShowSourceModal] = useState(false);
  const [srcForm, setSrcForm] = useState({
    name: '',
    connectorType: 'POSTGRESQL',
    environment: 'DEV',
    ownerName: 'Equipo Integracion',
    purpose: 'Interoperabilidad gobernada',
    host: 'localhost',
    port: '5432',
    database: 'nexus',
    username: '',
    password: '',
    baseUrl: '',
    useControlDb: false,
  });

  const refreshAll = useCallback(async () => {
    try {
      const [d, s, as, ap, cn, mp, ch, el, tk, ln, cs, au] = await Promise.all([
        apiFetch('/api/v1/analytics/dashboard'),
        apiFetch<{ items: any[] }>('/api/v1/sources'),
        apiFetch<{ items: any[] }>('/api/v1/discovery/assets'),
        apiFetch<{ items: any[] }>('/api/v1/apis'),
        apiFetch<{ items: any[] }>('/api/v1/semantic/concepts'),
        apiFetch<{ items: any[] }>('/api/v1/semantic/mappings'),
        apiFetch<{ items: any[] }>('/api/v1/events/channels'),
        apiFetch<{ items: any[] }>('/api/v1/events/logs'),
        apiFetch<{ items: any[] }>('/api/v1/processes/tasks'),
        apiFetch('/api/v1/analytics/lineage'),
        apiFetch<{ items: any[] }>('/api/v1/analytics/consumers'),
        apiFetch<{ items: any[] }>('/api/v1/audit?limit=80'),
      ]);
      setDash(d);
      setSources(s.items || []);
      setAssets(as.items || []);
      setApis(ap.items || []);
      setConcepts(cn.items || []);
      setMappings(mp.items || []);
      setChannels(ch.items || []);
      setEventLogs(el.items || []);
      setTasks(tk.items || []);
      setLineage(ln || { nodes: [], edges: [] });
      setConsumers(cs.items || []);
      setAuditLogs(au.items || []);
    } catch {
      // keep UI alive if core is starting
    }
  }, []);

  useEffect(() => {
    const onUnauthorized = () => {
      setUser(null);
      setLoginErr('Su sesion ha expirado. Inicie sesion nuevamente.');
    };
    window.addEventListener('nexus:unauthorized', onUnauthorized);
    return () => window.removeEventListener('nexus:unauthorized', onUnauthorized);
  }, []);

  useEffect(() => {
    if (user) refreshAll();
  }, [user, refreshAll]);

  const handleLogin = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoginErr(null);
    setBusy('Autenticando en NEXUS INTELLIGENCE...');
    try {
      const res = await apiFetch<{ token: string; user: NexusUser }>('/api/v1/auth/login', {
        method: 'POST',
        body: JSON.stringify({ email: loginEmail, password: loginPass }),
      });
      localStorage.setItem('nexus_token', res.token);
      localStorage.setItem('nexus_user', JSON.stringify(res.user));
      setUser(res.user);
    } catch (err: any) {
      setLoginErr(err.message);
    } finally {
      setBusy(null);
    }
  };

  const logout = () => {
    localStorage.removeItem('nexus_token');
    localStorage.removeItem('nexus_user');
    setUser(null);
  };

  const askExpert = async () => {
    if (!expertQ.trim()) return;
    setBusy('Consultando Sistema Experto Neuro-Simbolico...');
    try {
      const res = await apiFetch('/api/v1/analytics/expert/advise', {
        method: 'POST',
        body: JSON.stringify({ question: expertQ, environment: 'DEV' }),
      });
      setExpertResp(res);
    } finally {
      setBusy(null);
    }
  };

  const createSource = async (demoLocal = false) => {
    setBusy('Registrando fuente en M01 Universal Connector...');
    try {
      const payload = demoLocal
        ? {
            name: 'Base PostgreSQL Institucional (Demo)',
            connectorType: 'POSTGRESQL',
            environment: 'DEV',
            ownerName: user?.fullName || 'Administrador',
            purpose: 'Demo en vivo de descubrimiento y generacion automatica de APIs',
            config: { useControlDb: true, schema: 'public' },
          }
        : {
            name: srcForm.name,
            connectorType: srcForm.connectorType,
            environment: srcForm.environment,
            ownerName: srcForm.ownerName,
            purpose: srcForm.purpose,
            config: {
              host: srcForm.host,
              port: Number(srcForm.port || 5432),
              database: srcForm.database,
              username: srcForm.username,
              password: srcForm.password,
              baseUrl: srcForm.baseUrl,
              useControlDb: srcForm.useControlDb,
            },
          };
      const created = await apiFetch<{ id: string }>('/api/v1/sources', {
        method: 'POST',
        body: JSON.stringify(payload),
      });
      if (demoLocal) {
        await apiFetch(`/api/v1/sources/${created.id}/test`, { method: 'POST' });
        await apiFetch(`/api/v1/discovery/sources/${created.id}/run`, { method: 'POST' });
      }
      setShowSourceModal(false);
      await refreshAll();
    } catch (e: any) {
      alert(e.message);
    } finally {
      setBusy(null);
    }
  };

  const testSource = async (id: string) => {
    setBusy('Probando conectividad, TLS y credenciales...');
    try {
      const r = await apiFetch(`/api/v1/sources/${id}/test`, { method: 'POST' });
      await refreshAll();
      alert(`Resultado: ${r.healthStatus} (${r.latencyMs} ms) — ${r.detail}`);
    } finally {
      setBusy(null);
    }
  };

  const runDiscovery = async (id: string) => {
    setBusy('Ejecutando Smart Discovery M02 y deteccion de PII...');
    try {
      const r = await apiFetch(`/api/v1/discovery/sources/${id}/run`, { method: 'POST' });
      await refreshAll();
      alert(`Snapshot ${r.snapshotId}: ${r.assetCount} activos descubiertos, ${r.piiCount} columnas PII detectadas. ${r.diffSummary}`);
      setTab('discovery');
    } catch (e: any) {
      alert(`Error en Smart Discovery M02: ${e.message}`);
    } finally {
      setBusy(null);
    }
  };

  if (!user) {
    return (
      <div className="min-h-screen bg-slate-950 flex items-center justify-center p-4">
        <div className="w-full max-w-md bg-white rounded-2xl shadow-2xl p-8 space-y-6">
          <div className="text-center space-y-1">
            <div className="inline-flex items-center justify-center w-12 h-12 rounded-xl bg-blue-600 text-white mb-2">
              <Shield className="w-6 h-6" />
            </div>
            <h1 className="text-2xl font-extrabold text-slate-900 tracking-tight">NEXUS INTELLIGENCE</h1>
            <p className="text-xs text-slate-500">Plataforma Universal de Interoperabilidad y Sistema Experto · v3.0.0</p>
          </div>
          {loginErr && <div className="text-xs p-3 rounded-lg bg-red-50 border border-red-200 text-red-700">{loginErr}</div>}
          <form onSubmit={handleLogin} className="space-y-4">
            <div>
              <label className="block text-xs font-semibold text-slate-700 mb-1">Correo institucional</label>
              <input
                type="email"
                required
                value={loginEmail}
                onChange={(e) => setLoginEmail(e.target.value)}
                className="w-full text-sm border border-slate-300 rounded-lg px-3 py-2 focus:ring-2 focus:ring-blue-600 focus:outline-none"
              />
            </div>
            <div>
              <label className="block text-xs font-semibold text-slate-700 mb-1">Contrasena</label>
              <input
                type="password"
                required
                value={loginPass}
                onChange={(e) => setLoginPass(e.target.value)}
                className="w-full text-sm border border-slate-300 rounded-lg px-3 py-2 focus:ring-2 focus:ring-blue-600 focus:outline-none"
              />
            </div>
            <button
              type="submit"
              disabled={!!busy}
              className="w-full py-2.5 rounded-lg bg-slate-900 hover:bg-slate-800 text-white text-sm font-semibold transition"
            >
              {busy ? 'Ingresando...' : 'Iniciar sesion'}
            </button>
          </form>
          <div className="text-[11px] text-slate-500 bg-slate-50 rounded-lg p-3 border border-slate-200">
            En instalaciones nuevas, consulte la contrasena inicial generada en los logs de <code>nexus-core</code> o configure <code>NEXUS_INIT_ADMIN_PASSWORD</code>.
          </div>
        </div>
      </div>
    );
  }

  const lic = dash?.license;
  const kpis = dash?.kpis || {};

  return (
    <div className="min-h-screen flex bg-slate-50">
      {/* Progress overlay */}
      {busy && (
        <div className="fixed inset-0 z-50 bg-slate-950/50 backdrop-blur-xs flex items-center justify-center p-4">
          <div className="bg-white rounded-xl p-5 shadow-xl max-w-sm w-full space-y-3">
            <div className="text-sm font-bold text-slate-900">{busy}</div>
            <div className="w-full h-2 bg-slate-200 rounded-full overflow-hidden">
              <div className="h-full bg-blue-600 w-2/3 animate-pulse rounded-full" />
            </div>
          </div>
        </div>
      )}

      {/* Sidebar */}
      <aside className={`fixed inset-y-0 left-0 z-40 w-64 bg-slate-950 text-slate-200 flex flex-col transition-transform lg:static lg:translate-x-0 ${mobileMenu ? 'translate-x-0' : '-translate-x-full'}`}>
        <div className="p-4 border-b border-slate-800 flex items-center justify-between">
          <div>
            <div className="font-extrabold text-white tracking-tight text-base">NEXUS INTELLIGENCE</div>
            <div className="text-[11px] text-blue-400 font-medium">v{dash?.version || '3.0.0'} · {lic?.tier || 'SIN LICENCIA'}</div>
          </div>
          <button onClick={() => setMobileMenu(false)} className="lg:hidden text-slate-400 hover:text-white">
            <X className="w-5 h-5" />
          </button>
        </div>

        <nav className="flex-1 overflow-y-auto p-3 space-y-1">
          {NAV_ITEMS.map((item) => {
            const Icon = item.icon;
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                onClick={() => { setTab(item.id); setMobileMenu(false); }}
                className={`w-full flex items-center justify-between px-3 py-2 rounded-lg text-xs font-medium transition ${
                  active ? 'bg-blue-600 text-white' : 'text-slate-300 hover:bg-slate-900 hover:text-white'
                }`}
              >
                <span className="flex items-center gap-2.5 truncate">
                  <Icon className="w-4 h-4 shrink-0" />
                  <span className="truncate">{item.label}</span>
                </span>
                {item.badge && (
                  <span className={`text-[10px] px-1.5 py-0.5 rounded font-semibold ${active ? 'bg-blue-500 text-white' : 'bg-slate-800 text-slate-400'}`}>
                    {item.badge}
                  </span>
                )}
              </button>
            );
          })}
        </nav>

        <div className="p-3 border-t border-slate-800 text-xs">
          <div className="font-semibold text-white truncate">{user.fullName}</div>
          <div className="text-[11px] text-slate-400 truncate">{user.role} · {user.email}</div>
          <button onClick={logout} className="mt-2 w-full py-1.5 rounded-lg bg-slate-800 hover:bg-slate-700 text-slate-200 text-xs font-medium">
            Cerrar sesion
          </button>
        </div>
      </aside>

      {/* Main Content */}
      <div className="flex-1 flex flex-col min-w-0">
        <header className="bg-white border-b border-slate-200 px-4 py-3 flex items-center justify-between gap-3 sticky top-0 z-30">
          <div className="flex items-center gap-3 min-w-0">
            <button onClick={() => setMobileMenu(true)} className="lg:hidden p-1.5 rounded-lg hover:bg-slate-100">
              <Menu className="w-5 h-5" />
            </button>
            <h1 className="text-sm sm:text-base font-bold text-slate-900 truncate">
              {NAV_ITEMS.find((n) => n.id === tab)?.label}
            </h1>
          </div>
          <div className="flex items-center gap-2">
            <button
              onClick={() => setTab('admin')}
              className={`px-2.5 py-1 rounded-full text-[11px] font-semibold ${
                lic?.valid ? 'bg-emerald-100 text-emerald-800' : 'bg-red-100 text-red-800'
              }`}
            >
              {lic?.valid ? `Licencia ${lic.tier} (${lic.daysRemaining}d)` : 'Sin licencia activa'}
            </button>
            <button onClick={refreshAll} className="p-1.5 rounded-lg border border-slate-200 hover:bg-slate-100" title="Actualizar">
              <RefreshCw className="w-4 h-4 text-slate-600" />
            </button>
          </div>
        </header>

        <main className="p-4 sm:p-6 max-w-7xl w-full mx-auto space-y-6">
          {!lic?.valid && tab !== 'admin' && (
            <div className="bg-red-50 border border-red-200 rounded-xl p-4 flex flex-wrap items-center justify-between gap-3 text-xs text-red-900">
              <span><strong>Licencia M00 requerida:</strong> Carga tu archivo <code>.nlic</code> firmado con Ed25519 para habilitar la creacion de conectores, APIs y flujos.</span>
              <button onClick={() => setTab('admin')} className="px-3 py-1.5 bg-red-600 text-white rounded-lg font-semibold">
                Activar licencia ahora
              </button>
            </div>
          )}

          {/* DASHBOARD */}
          {tab === 'dashboard' && (
            <div className="space-y-6">
              <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
                <KpiCard label="Fuentes Conectadas" value={kpis.sourcesTotal ?? 0} sub={`${kpis.sourcesHealthy ?? 0} saludables`} />
                <KpiCard label="Activos Descubiertos" value={kpis.assetsDiscovered ?? 0} sub="Catalogo M02/M11" />
                <KpiCard label="APIs Publicadas" value={kpis.apisPublished ?? 0} sub={`${kpis.apiCallsTotal ?? 0} consultas ejecutadas`} />
                <KpiCard label="Auditoria Inmutable" value={kpis.auditEvents ?? 0} sub={`${kpis.pendingTasks ?? 0} tareas pendientes`} />
              </div>

              {/* Expert System Assistant */}
              <div className="bg-gradient-to-br from-slate-900 to-blue-950 text-white rounded-2xl p-5 shadow-md space-y-3">
                <div className="flex items-center justify-between">
                  <div className="flex items-center gap-2">
                    <Bot className="w-5 h-5 text-blue-400" />
                    <h2 className="text-sm font-bold">Sistema Experto Neuro-Simbolico — Asistente de Interoperabilidad</h2>
                  </div>
                  <span className="text-[10px] px-2 py-0.5 rounded-full bg-blue-500/20 text-blue-200 border border-blue-400/30">
                    Motor Simbolico 100% Offline
                  </span>
                </div>
                <p className="text-xs text-slate-300">Describe en lenguaje natural que sistemas deseas integrar y el sistema experto te entrega el patron, conectores, controles PII y plan paso a paso.</p>
                <div className="flex flex-col sm:flex-row gap-2">
                  <input
                    value={expertQ}
                    onChange={(e) => setExpertQ(e.target.value)}
                    className="flex-1 text-xs bg-slate-800/90 border border-slate-700 rounded-lg px-3 py-2 text-white placeholder-slate-400 focus:outline-none focus:ring-2 focus:ring-blue-500"
                    placeholder="Ej: Conectar Oracle con PostgreSQL y exponer API segura..."
                  />
                  <button onClick={askExpert} className="px-4 py-2 bg-blue-600 hover:bg-blue-500 rounded-lg text-xs font-semibold shrink-0">
                    Consultar Experto
                  </button>
                </div>
                {expertResp && (
                  <div className="bg-slate-950/60 border border-slate-800 rounded-xl p-4 text-xs space-y-2">
                    <div className="font-semibold text-blue-300">Patrones recomendados: {(expertResp.recommendedPatterns || []).join(' · ')}</div>
                    <div className="text-slate-300"><strong>Conectores:</strong> {(expertResp.recommendedConnectors || []).join(' | ')}</div>
                    <div className="text-slate-300"><strong>Controles de seguridad:</strong> {(expertResp.securityControls || []).join(' | ')}</div>
                    <ol className="list-decimal list-inside text-slate-200 space-y-1 pt-1">
                      {(expertResp.actionPlan || []).map((st: string, idx: number) => <li key={idx}>{st}</li>)}
                    </ol>
                  </div>
                )}
              </div>

              <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
                <QuickCard title="1. Conectar una fuente en segundos" desc="Registra PostgreSQL, Oracle, SQL Server, REST, SOAP o archivos." action="Ir a Conexiones M01" onClick={() => setTab('sources')} />
                <QuickCard title="2. Generar API sin programar" desc="Usa el Wizard No-Code para publicar OpenAPI 3.1 y probar en vivo." action="Abrir API Factory M03" onClick={() => setTab('apis')} />
                <QuickCard title="3. Disenar flujo visual" desc="Cruza fuentes, valida calidad y gestiona cuarentena en el editor visual." action="Abrir Integration Studio" onClick={() => setTab('studio')} />
              </div>
            </div>
          )}

          {/* M01 SOURCES */}
          {tab === 'sources' && (
            <div className="space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <p className="text-xs text-slate-600">Registra fuentes heterogeneas con cuentas de minimos privilegios y valida salud en tiempo real.</p>
                <div className="flex gap-2">
                  <button onClick={() => createSource(true)} className="inline-flex items-center gap-1.5 px-3 py-2 text-xs font-semibold bg-emerald-600 text-white hover:bg-emerald-700 rounded-lg">
                    <Database className="w-3.5 h-3.5" /> Conectar BD Demo Local (1 clic)
                  </button>
                  <button onClick={() => setShowSourceModal(true)} className="inline-flex items-center gap-1.5 px-3 py-2 text-xs font-semibold bg-blue-600 text-white hover:bg-blue-700 rounded-lg">
                    <Plus className="w-3.5 h-3.5" /> Nueva fuente
                  </button>
                </div>
              </div>

              <div className="bg-white rounded-xl border border-slate-200 overflow-x-auto shadow-xs">
                <table className="w-full text-left text-xs">
                  <thead className="bg-slate-50 border-b text-slate-600">
                    <tr>
                      <th className="py-2.5 px-3">Nombre</th>
                      <th className="py-2.5 px-3">Conector</th>
                      <th className="py-2.5 px-3">Amb.</th>
                      <th className="py-2.5 px-3">Salud</th>
                      <th className="py-2.5 px-3">Propietario</th>
                      <th className="py-2.5 px-3 text-right">Acciones</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-100">
                    {sources.map((s) => (
                      <tr key={s.id} className="hover:bg-slate-50">
                        <td className="py-2.5 px-3 font-semibold text-slate-900">{s.name}</td>
                        <td className="py-2.5 px-3"><span className="px-2 py-0.5 rounded bg-slate-100 font-mono text-[11px]">{s.connectorType}</span></td>
                        <td className="py-2.5 px-3">{s.environment}</td>
                        <td className="py-2.5 px-3">
                          <span className={`px-2 py-0.5 rounded-full text-[10px] font-bold ${
                            s.healthStatus === 'HEALTHY' ? 'bg-emerald-100 text-emerald-800'
                            : s.healthStatus === 'UNREACHABLE' ? 'bg-red-100 text-red-800'
                            : 'bg-slate-100 text-slate-600'
                          }`}>{s.healthStatus}</span>
                        </td>
                        <td className="py-2.5 px-3 text-slate-600">{s.ownerName}</td>
                        <td className="py-2.5 px-3 text-right space-x-1.5 whitespace-nowrap">
                          <button onClick={() => testSource(s.id)} className="px-2.5 py-1 bg-slate-900 text-white rounded text-[11px] font-semibold">Probar</button>
                          <button onClick={() => runDiscovery(s.id)} className="px-2.5 py-1 bg-blue-600 text-white rounded text-[11px] font-semibold">Descubrir (M02)</button>
                        </td>
                      </tr>
                    ))}
                    {sources.length === 0 && (
                      <tr><td colSpan={6} className="py-8 text-center text-slate-400">Sin fuentes registradas. Pulsa "Conectar BD Demo Local (1 clic)" para iniciar en segundos.</td></tr>
                    )}
                  </tbody>
                </table>
              </div>
            </div>
          )}

          {/* M02 DISCOVERY */}
          {tab === 'discovery' && (
            <div className="space-y-4">
              <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                {assets.map((a) => (
                  <div key={a.id} className="bg-white rounded-xl border border-slate-200 p-4 shadow-xs space-y-2">
                    <div className="flex justify-between items-start gap-2">
                      <div>
                        <div className="text-sm font-bold text-slate-900">{a.schemaName}.{a.assetName}</div>
                        <div className="text-[11px] text-slate-500">{a.sourceName} · {a.assetType}</div>
                      </div>
                      <span className={`text-[10px] px-2 py-0.5 rounded-full font-bold ${a.classification === 'CONFIDENTIAL' ? 'bg-amber-100 text-amber-800' : 'bg-slate-100 text-slate-700'}`}>
                        {a.classification}
                      </span>
                    </div>
                    <div className="flex flex-wrap gap-1.5 pt-1">
                      {(a.columns || []).slice(0, 14).map((c: any) => (
                        <span key={c.name} className={`text-[11px] px-2 py-0.5 rounded border ${c.pii ? 'bg-amber-50 border-amber-300 text-amber-900 font-semibold' : 'bg-slate-50 border-slate-200 text-slate-700'}`}>
                          {c.name} {c.pii ? '· PII' : ''}
                        </span>
                      ))}
                    </div>
                  </div>
                ))}
                {assets.length === 0 && (
                  <div className="col-span-full bg-white p-8 rounded-xl border border-slate-200 text-center text-xs text-slate-500">
                    Ejecuta "Descubrir (M02)" sobre una fuente en Conexiones para poblar el Data Explorer.
                  </div>
                )}
              </div>
            </div>
          )}

          {/* M03 API FACTORY */}
          {tab === 'apis' && (
            <ApiFactoryWizard sources={sources} assets={assets} apis={apis} onRefresh={refreshAll} onBusy={setBusy} />
          )}

          {/* M04 SEMANTIC */}
          {tab === 'semantic' && (
            <SemanticView concepts={concepts} mappings={mappings} onRefresh={refreshAll} onBusy={setBusy} />
          )}

          {/* M05 STUDIO */}
          {tab === 'studio' && <StudioCanvas onBusy={setBusy} />}

          {/* M06 EVENTS */}
          {tab === 'events' && <EventHubView channels={channels} logs={eventLogs} onRefresh={refreshAll} onBusy={setBusy} />}

          {/* M08 PROCESSES */}
          {tab === 'processes' && <ProcessView tasks={tasks} onRefresh={refreshAll} onBusy={setBusy} />}

          {/* M10/M11 GOVERNANCE */}
          {tab === 'governance' && <GovernanceView lineage={lineage} consumers={consumers} onRefresh={refreshAll} onBusy={setBusy} />}

          {/* M12 CONTROL TOWER */}
          {tab === 'control' && (
            <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs space-y-3">
              <h2 className="text-sm font-bold text-slate-900">Bitacora Inmutable de Auditoria M12 ({auditLogs.length} eventos recientes)</h2>
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead className="bg-slate-50 border-b text-slate-600">
                    <tr>
                      <th className="py-2 px-3">Fecha UTC</th>
                      <th className="py-2 px-3">Actor</th>
                      <th className="py-2 px-3">Accion</th>
                      <th className="py-2 px-3">Entidad</th>
                      <th className="py-2 px-3">Motivo</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-100">
                    {auditLogs.map((l) => (
                      <tr key={l.id}>
                        <td className="py-2 px-3 font-mono text-[11px] whitespace-nowrap">{l.createdAt?.slice(0, 19).replace('T', ' ')}</td>
                        <td className="py-2 px-3">{l.actor}</td>
                        <td className="py-2 px-3"><span className="px-2 py-0.5 bg-blue-50 text-blue-800 rounded font-semibold">{l.action}</span></td>
                        <td className="py-2 px-3">{l.entityType} ({l.entityId})</td>
                        <td className="py-2 px-3 max-w-[260px] truncate" title={l.reason}>{l.reason}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          )}

          {/* M00 ADMIN & LICENSE */}
          {tab === 'admin' && <AdminLicensePanel license={lic} onRefresh={refreshAll} onBusy={setBusy} />}

          {/* /ayuda */}
          {tab === 'ayuda' && <HelpManual />}
        </main>
      </div>

      {/* Modal New Source — closes ONLY via X */}
      {showSourceModal && (
        <div className="fixed inset-0 z-50 bg-slate-950/60 flex items-center justify-center p-4">
          <div className="bg-white rounded-2xl shadow-2xl max-w-lg w-full p-6 space-y-4">
            <div className="flex items-center justify-between border-b pb-3">
              <h3 className="text-sm font-bold text-slate-900">Registrar Nueva Fuente (M01)</h3>
              <button onClick={() => setShowSourceModal(false)} className="p-1 rounded-lg hover:bg-slate-100" aria-label="Cerrar">
                <X className="w-4 h-4" />
              </button>
            </div>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 text-xs">
              <div className="sm:col-span-2">
                <label className="font-semibold text-slate-700">Nombre de la fuente</label>
                <input value={srcForm.name} onChange={(e) => setSrcForm({ ...srcForm, name: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5" placeholder="Ej: Oracle Contratacion" />
              </div>
              <div>
                <label className="font-semibold text-slate-700">Tipo de conector</label>
                <select value={srcForm.connectorType} onChange={(e) => setSrcForm({ ...srcForm, connectorType: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5">
                  <option value="POSTGRESQL">PostgreSQL</option>
                  <option value="ORACLE">Oracle</option>
                  <option value="SQLSERVER">SQL Server</option>
                  <option value="MYSQL">MySQL</option>
                  <option value="MARIADB">MariaDB</option>
                  <option value="REST">API REST / OpenAPI</option>
                  <option value="SOAP">SOAP / WSDL</option>
                  <option value="FILE">Archivos (CSV/Excel/JSON)</option>
                  <option value="WEBHOOK">Webhook</option>
                </select>
              </div>
              <div>
                <label className="font-semibold text-slate-700">Ambiente</label>
                <select value={srcForm.environment} onChange={(e) => setSrcForm({ ...srcForm, environment: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5">
                  <option value="DEV">DEV</option>
                  <option value="QA">QA</option>
                  <option value="PROD">PROD</option>
                </select>
              </div>
              {['REST', 'SOAP', 'WEBHOOK'].includes(srcForm.connectorType) ? (
                <div className="sm:col-span-2">
                  <label className="font-semibold text-slate-700">URL base</label>
                  <input value={srcForm.baseUrl} onChange={(e) => setSrcForm({ ...srcForm, baseUrl: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5" placeholder="https://api.entidad.gov.co" />
                </div>
              ) : srcForm.connectorType !== 'FILE' ? (
                <>
                  <div>
                    <label className="font-semibold text-slate-700">Host</label>
                    <input value={srcForm.host} onChange={(e) => setSrcForm({ ...srcForm, host: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5" />
                  </div>
                  <div>
                    <label className="font-semibold text-slate-700">Puerto</label>
                    <input value={srcForm.port} onChange={(e) => setSrcForm({ ...srcForm, port: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5" />
                  </div>
                  <div>
                    <label className="font-semibold text-slate-700">Base / Servicio</label>
                    <input value={srcForm.database} onChange={(e) => setSrcForm({ ...srcForm, database: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5" />
                  </div>
                  <div>
                    <label className="font-semibold text-slate-700">Usuario lectura</label>
                    <input value={srcForm.username} onChange={(e) => setSrcForm({ ...srcForm, username: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5" />
                  </div>
                  <div className="sm:col-span-2">
                    <label className="font-semibold text-slate-700">Contrasena</label>
                    <input type="password" value={srcForm.password} onChange={(e) => setSrcForm({ ...srcForm, password: e.target.value })} className="mt-1 w-full border rounded-lg px-2.5 py-1.5" />
                  </div>
                </>
              ) : null}
            </div>
            <div className="flex justify-end gap-2 pt-2">
              <button onClick={() => createSource(false)} className="px-4 py-2 bg-blue-600 text-white rounded-lg text-xs font-semibold hover:bg-blue-700">
                Guardar fuente
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function KpiCard({ label, value, sub }: { label: string; value: number | string; sub: string }) {
  return (
    <div className="bg-white rounded-xl border border-slate-200 p-4 shadow-xs">
      <div className="text-xs font-medium text-slate-500">{label}</div>
      <div className="text-2xl font-extrabold text-slate-900 mt-1">{value}</div>
      <div className="text-[11px] text-slate-500 mt-0.5">{sub}</div>
    </div>
  );
}

function QuickCard({ title, desc, action, onClick }: { title: string; desc: string; action: string; onClick: () => void }) {
  return (
    <div className="bg-white rounded-xl border border-slate-200 p-4 shadow-xs flex flex-col justify-between gap-3">
      <div>
        <h3 className="text-sm font-bold text-slate-900">{title}</h3>
        <p className="text-xs text-slate-500 mt-1">{desc}</p>
      </div>
      <button onClick={onClick} className="self-start text-xs font-semibold text-blue-600 hover:text-blue-800">{action} →</button>
    </div>
  );
}

function SemanticView({ concepts, mappings, onRefresh, onBusy }: any) {
  const [name, setName] = useState('Expediente Institucional');
  const [attrs, setAttrs] = useState('radicado, documento, nombre_completo, estado, fecha_registro');

  const createConcept = async () => {
    onBusy('Creando concepto canonico M04...');
    try {
      await apiFetch('/api/v1/semantic/concepts', {
        method: 'POST',
        body: JSON.stringify({
          domain: 'INTEROPERABILIDAD',
          name,
          description: 'Modelo canonico versionado',
          attributes: attrs.split(',').map((s) => s.trim()).filter(Boolean),
        }),
      });
      await onRefresh();
    } finally {
      onBusy(null);
    }
  };

  return (
    <div className="space-y-4">
      <div className="bg-white rounded-xl border border-slate-200 p-4 shadow-xs flex flex-wrap gap-3 items-end">
        <div>
          <label className="block text-xs font-semibold text-slate-700">Concepto canonico</label>
          <input value={name} onChange={(e) => setName(e.target.value)} className="mt-1 text-xs border rounded-lg px-3 py-1.5 w-56" />
        </div>
        <div className="flex-1 min-w-[240px]">
          <label className="block text-xs font-semibold text-slate-700">Atributos (separados por coma)</label>
          <input value={attrs} onChange={(e) => setAttrs(e.target.value)} className="mt-1 text-xs border rounded-lg px-3 py-1.5 w-full" />
        </div>
        <button onClick={createConcept} className="px-3.5 py-2 bg-blue-600 text-white rounded-lg text-xs font-semibold">Crear concepto</button>
      </div>
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        {concepts.map((c: any) => (
          <div key={c.id} className="bg-white rounded-xl border border-slate-200 p-4 shadow-xs">
            <div className="font-bold text-sm text-slate-900">{c.name} <span className="text-xs font-normal text-slate-500">v{c.version}</span></div>
            <div className="flex flex-wrap gap-1.5 mt-2">
              {(c.attributes || []).map((a: string) => <span key={a} className="text-[11px] px-2 py-0.5 rounded bg-blue-50 text-blue-800">{a}</span>)}
            </div>
          </div>
        ))}
        {mappings.length > 0 && <div className="text-xs text-slate-500">Mapeos registrados: {mappings.length}</div>}
      </div>
    </div>
  );
}

function EventHubView({ channels, logs, onRefresh, onBusy }: any) {
  const [name, setName] = useState('expedientes.actualizados');

  const createChannel = async () => {
    onBusy('Creando canal en Event Hub M06...');
    try {
      await apiFetch('/api/v1/events/channels', { method: 'POST', body: JSON.stringify({ name, channelType: 'WEBHOOK' }) });
      await onRefresh();
    } finally {
      onBusy(null);
    }
  };

  const emitTest = async (id: string, simulateFailure: boolean) => {
    onBusy('Enviando evento CloudEvents 1.0...');
    try {
      await apiFetch(`/api/v1/events/channels/${id}/ingest`, {
        method: 'POST',
        body: JSON.stringify({ type: 'nexus.demo.event', simulateFailure, data: { radicado: 'RAD-2026-001' } }),
      });
      await onRefresh();
    } finally {
      onBusy(null);
    }
  };

  const replay = async (id: string) => {
    onBusy('Ejecutando replay autorizado desde DLQ...');
    try {
      await apiFetch(`/api/v1/events/logs/${id}/replay`, { method: 'POST' });
      await onRefresh();
    } finally {
      onBusy(null);
    }
  };

  return (
    <div className="space-y-4">
      <div className="bg-white rounded-xl border border-slate-200 p-4 flex flex-wrap gap-2 items-center">
        <input value={name} onChange={(e) => setName(e.target.value)} className="text-xs border rounded-lg px-3 py-1.5 w-64" />
        <button onClick={createChannel} className="px-3.5 py-1.5 bg-blue-600 text-white rounded-lg text-xs font-semibold">Crear canal webhook</button>
      </div>
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        {channels.map((ch: any) => (
          <div key={ch.id} className="bg-white rounded-xl border border-slate-200 p-4 shadow-xs space-y-2 text-xs">
            <div className="flex justify-between font-bold text-slate-900">
              <span>{ch.name}</span>
              <span className="text-blue-600">{ch.eventsTotal} eventos · {ch.dlqCount} DLQ</span>
            </div>
            <code className="block text-[11px] bg-slate-50 p-1.5 rounded text-slate-600">{ch.webhookUrl}</code>
            <div className="flex gap-2">
              <button onClick={() => emitTest(ch.id, false)} className="inline-flex items-center gap-1 px-2.5 py-1 bg-emerald-600 text-white rounded font-semibold"><Play className="w-3 h-3" /> Emitir OK</button>
              <button onClick={() => emitTest(ch.id, true)} className="px-2.5 py-1 bg-amber-600 text-white rounded font-semibold">Simular DLQ</button>
            </div>
          </div>
        ))}
      </div>
      {logs.length > 0 && (
        <div className="bg-white rounded-xl border border-slate-200 p-4 text-xs space-y-2">
          <div className="font-bold text-slate-900">Eventos recientes ({logs.length})</div>
          {logs.slice(0, 15).map((l: any) => (
            <div key={l.id} className="flex items-center justify-between p-2 bg-slate-50 rounded-lg">
              <span><strong>{l.eventType}</strong> · {l.status} {l.errorMessage ? `— ${l.errorMessage}` : ''}</span>
              {l.status === 'DLQ' && <button onClick={() => replay(l.id)} className="px-2 py-0.5 bg-blue-600 text-white rounded font-semibold">Replay</button>}
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

function ProcessView({ tasks, onRefresh, onBusy }: any) {
  const createSampleTask = async () => {
    onBusy('Creando tarea humana en Process Center M08...');
    try {
      await apiFetch('/api/v1/processes/tasks', {
        method: 'POST',
        body: JSON.stringify({ title: 'Aprobar intercambio interinstitucional de expedientes', description: 'Validacion de campos PII y finalidad', assignedRole: 'STEWARD', slaHours: 24 }),
      });
      await onRefresh();
    } finally {
      onBusy(null);
    }
  };

  const decide = async (id: string, decision: string) => {
    onBusy(`Registrando decision ${decision}...`);
    try {
      await apiFetch(`/api/v1/processes/tasks/${id}/decide`, { method: 'POST', body: JSON.stringify({ decision, note: 'Revisado en bandeja M08' }) });
      await onRefresh();
    } finally {
      onBusy(null);
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex justify-between items-center">
        <p className="text-xs text-slate-600">Bandeja de tareas humanas, plazos SLA y compensaciones Saga.</p>
        <button onClick={createSampleTask} className="px-3 py-1.5 bg-blue-600 text-white rounded-lg text-xs font-semibold">Nueva tarea de aprobacion</button>
      </div>
      <div className="space-y-2.5">
        {tasks.map((t: any) => (
          <div key={t.id} className="bg-white rounded-xl border border-slate-200 p-4 flex flex-wrap justify-between items-center gap-3 text-xs">
            <div>
              <div className="font-bold text-slate-900">{t.title}</div>
              <div className="text-slate-500">Rol: {t.assignedRole} · Estado: <strong>{t.status}</strong></div>
            </div>
            {t.status === 'PENDING' && (
              <div className="flex gap-2">
                <button onClick={() => decide(t.id, 'APPROVED')} className="px-3 py-1 bg-emerald-600 text-white rounded-lg font-semibold">Aprobar</button>
                <button onClick={() => decide(t.id, 'REJECTED')} className="px-3 py-1 bg-red-600 text-white rounded-lg font-semibold">Rechazar</button>
              </div>
            )}
          </div>
        ))}
        {tasks.length === 0 && <div className="bg-white p-6 rounded-xl border text-center text-xs text-slate-400">Sin tareas humanas pendientes.</div>}
      </div>
    </div>
  );
}

function GovernanceView({ lineage, consumers, onRefresh, onBusy }: any) {
  const [appName, setAppName] = useState('Portal Ciudadano');
  const [issuedKey, setIssuedKey] = useState<string | null>(null);

  const registerConsumer = async () => {
    onBusy('Registrando aplicacion consumidora en Portal M10...');
    try {
      const r = await apiFetch('/api/v1/analytics/consumers', {
        method: 'POST',
        body: JSON.stringify({ name: appName, purpose: 'Consumo autorizado de APIs NEXUS' }),
      });
      setIssuedKey(r.apiKey);
      await onRefresh();
    } finally {
      onBusy(null);
    }
  };

  return (
    <div className="space-y-5">
      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs space-y-3">
        <h3 className="text-sm font-bold text-slate-900">Linaje Bidireccional M11 ({(lineage.nodes || []).length} nodos · {(lineage.edges || []).length} vinculos)</h3>
        <div className="flex flex-wrap gap-2 text-xs">
          {(lineage.nodes || []).map((n: any) => (
            <span key={n.id} className={`px-2.5 py-1 rounded-lg border font-medium ${
              n.kind === 'SOURCE' ? 'bg-slate-900 text-white border-slate-900'
              : n.kind === 'API' ? 'bg-blue-50 text-blue-800 border-blue-200'
              : 'bg-emerald-50 text-emerald-800 border-emerald-200'
            }`}>
              [{n.kind}] {n.label}
            </span>
          ))}
        </div>
      </div>

      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs space-y-3">
        <h3 className="text-sm font-bold text-slate-900">Portal de Consumidores M10 ({consumers.length})</h3>
        <div className="flex flex-wrap gap-2">
          <input value={appName} onChange={(e) => setAppName(e.target.value)} className="text-xs border rounded-lg px-3 py-1.5 w-64" />
          <button onClick={registerConsumer} className="px-3.5 py-1.5 bg-blue-600 text-white rounded-lg text-xs font-semibold">Registrar consumidor y emitir clave</button>
        </div>
        {issuedKey && (
          <div className="p-3 rounded-lg bg-amber-50 border border-amber-300 text-xs text-amber-900">
            Clave emitida (copiala ahora, no se mostrara de nuevo): <code className="font-mono font-bold">{issuedKey}</code>
          </div>
        )}
        <div className="space-y-1.5 text-xs">
          {consumers.map((c: any) => (
            <div key={c.id} className="flex justify-between p-2 bg-slate-50 rounded-lg">
              <span><strong>{c.name}</strong> — {c.purpose}</span>
              <code className="text-slate-500">{c.apiKeyPrefix}</code>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}
