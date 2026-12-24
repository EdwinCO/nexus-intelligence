import { useCallback, useEffect, useState } from 'react';
import {
  ReactFlow,
  Background,
  Controls,
  MiniMap,
  addEdge,
  useNodesState,
  useEdgesState,
  type Connection,
  type Edge,
  type Node,
} from '@xyflow/react';
import { Play, Plus, Save, ShieldAlert } from 'lucide-react';
import { apiFetch } from '../api';

const INITIAL_NODES: Node[] = [
  { id: 'n1', position: { x: 40, y: 80 }, data: { label: 'Fuente: Origen Autorizado (M01)' }, style: { background: '#0f294a', color: '#fff', borderRadius: 10, padding: 10, fontWeight: 600, fontSize: 12 } },
  { id: 'n2', position: { x: 310, y: 80 }, data: { label: 'Transformar y Homologar (M04/M07)' }, style: { background: '#1d4ed8', color: '#fff', borderRadius: 10, padding: 10, fontWeight: 600, fontSize: 12 } },
  { id: 'n3', position: { x: 600, y: 40 }, data: { label: 'Validar Calidad + Mascara PII' }, style: { background: '#0f766e', color: '#fff', borderRadius: 10, padding: 10, fontWeight: 600, fontSize: 12 } },
  { id: 'n4', position: { x: 600, y: 150 }, data: { label: 'Cuarentena Cifrada (Rechazados)' }, style: { background: '#b45309', color: '#fff', borderRadius: 10, padding: 10, fontWeight: 600, fontSize: 12 } },
  { id: 'n5', position: { x: 880, y: 40 }, data: { label: 'Destino: API / Evento (M03/M06)' }, style: { background: '#1e293b', color: '#fff', borderRadius: 10, padding: 10, fontWeight: 600, fontSize: 12 } },
];

const INITIAL_EDGES: Edge[] = [
  { id: 'e1-2', source: 'n1', target: 'n2', animated: true },
  { id: 'e2-3', source: 'n2', target: 'n3', animated: true },
  { id: 'e3-4', source: 'n3', target: 'n4', label: 'Rechazo' },
  { id: 'e3-5', source: 'n3', target: 'n5', animated: true, label: 'Conforme' },
];

export default function StudioCanvas({ onBusy }: { onBusy: (msg: string | null) => void }) {
  const [nodes, setNodes, onNodesChange] = useNodesState(INITIAL_NODES);
  const [edges, setEdges, onEdgesChange] = useEdgesState(INITIAL_EDGES);
  const [flowName, setFlowName] = useState('Cruce Gobernado de Expedientes');
  const [flowId, setFlowId] = useState<string | null>(null);
  const [flows, setFlows] = useState<any[]>([]);
  const [quarantine, setQuarantine] = useState<any[]>([]);
  const [runResult, setRunResult] = useState<any>(null);
  const [msg, setMsg] = useState<string | null>(null);

  const loadData = useCallback(async () => {
    const [fl, qt] = await Promise.all([
      apiFetch<{ items: any[] }>('/api/v1/flows'),
      apiFetch<{ items: any[] }>('/api/v1/flows/quarantine'),
    ]);
    setFlows(fl.items || []);
    setQuarantine(qt.items || []);
  }, []);

  useEffect(() => {
    loadData().catch(() => {});
  }, [loadData]);

  const onConnect = useCallback(
    (params: Connection) => setEdges((eds) => addEdge({ ...params, animated: true }, eds)),
    [setEdges]
  );

  const addNode = (kind: string, bg: string) => {
    const id = `n-${Date.now().toString().slice(-4)}`;
    setNodes((nds) => [
      ...nds,
      {
        id,
        position: { x: 180 + Math.random() * 350, y: 180 + Math.random() * 140 },
        data: { label: kind },
        style: { background: bg, color: '#fff', borderRadius: 10, padding: 10, fontWeight: 600, fontSize: 12 },
      },
    ]);
  };

  const saveFlow = async () => {
    onBusy('Guardando grafo visual...');
    try {
      const res = await apiFetch<{ id: string }>('/api/v1/flows', {
        method: 'POST',
        body: JSON.stringify({
          id: flowId,
          name: flowName,
          environment: 'DEV',
          status: 'PUBLISHED',
          graph: { nodes, edges },
        }),
      });
      setFlowId(res.id);
      setMsg(`Flujo guardado y versionado (${res.id})`);
      await loadData();
    } catch (e: any) {
      setMsg(`Error: ${e.message}`);
    } finally {
      onBusy(null);
    }
  };

  const runSimulation = async () => {
    onBusy('Ejecutando simulacion deterministica y reglas de calidad...');
    try {
      let id = flowId;
      if (!id) {
        const saved = await apiFetch<{ id: string }>('/api/v1/flows', {
          method: 'POST',
          body: JSON.stringify({ name: flowName, environment: 'DEV', status: 'DRAFT', graph: { nodes, edges } }),
        });
        id = saved.id;
        setFlowId(id);
      }
      const res = await apiFetch(`/api/v1/flows/${id}/run`, {
        method: 'POST',
        body: JSON.stringify({ mode: 'SIMULATION' }),
      });
      setRunResult(res);
      await loadData();
    } catch (e: any) {
      setMsg(`Error: ${e.message}`);
    } finally {
      onBusy(null);
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3 bg-white p-4 rounded-xl border border-slate-200 shadow-xs">
        <div className="flex flex-wrap items-center gap-2">
          <input
            value={flowName}
            onChange={(e) => setFlowName(e.target.value)}
            className="px-3 py-1.5 text-sm font-semibold border border-slate-300 rounded-lg focus:outline-none focus:ring-2 focus:ring-blue-600 w-64"
            placeholder="Nombre del flujo"
          />
          <button onClick={() => addNode('Filtro / Regla', '#334155')} className="inline-flex items-center gap-1 px-2.5 py-1.5 text-xs font-medium bg-slate-100 hover:bg-slate-200 rounded-lg">
            <Plus className="w-3.5 h-3.5" /> Filtro
          </button>
          <button onClick={() => addNode('Union / Enriquecer', '#1d4ed8')} className="inline-flex items-center gap-1 px-2.5 py-1.5 text-xs font-medium bg-blue-50 text-blue-700 hover:bg-blue-100 rounded-lg">
            <Plus className="w-3.5 h-3.5" /> Union
          </button>
          <button onClick={() => addNode('Mascara PII', '#0f766e')} className="inline-flex items-center gap-1 px-2.5 py-1.5 text-xs font-medium bg-teal-50 text-teal-700 hover:bg-teal-100 rounded-lg">
            <Plus className="w-3.5 h-3.5" /> PII
          </button>
        </div>
        <div className="flex items-center gap-2">
          <button onClick={saveFlow} className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-semibold bg-slate-900 text-white hover:bg-slate-800 rounded-lg">
            <Save className="w-3.5 h-3.5" /> Guardar flujo
          </button>
          <button onClick={runSimulation} className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-semibold bg-blue-600 text-white hover:bg-blue-700 rounded-lg">
            <Play className="w-3.5 h-3.5" /> Simular y validar
          </button>
        </div>
      </div>

      {msg && <div className="text-xs px-3 py-2 rounded-lg bg-blue-50 text-blue-800 border border-blue-200">{msg}</div>}

      <div className="h-[420px] bg-white rounded-xl border border-slate-200 overflow-hidden shadow-xs">
        <ReactFlow
          nodes={nodes}
          edges={edges}
          onNodesChange={onNodesChange}
          onEdgesChange={onEdgesChange}
          onConnect={onConnect}
          fitView
        >
          <Background />
          <Controls />
          <MiniMap />
        </ReactFlow>
      </div>

      {runResult && (
        <div className="bg-emerald-50 border border-emerald-200 rounded-xl p-4 text-sm">
          <div className="font-semibold text-emerald-900 mb-1">
            Simulacion completada ({runResult.runId}) — {runResult.durationMs} ms
          </div>
          <div className="text-emerald-800 text-xs">
            Entrada: <strong>{runResult.recordsIn}</strong> registros | Conformes: <strong>{runResult.recordsOut}</strong> | Cuarentena M07: <strong>{runResult.recordsQuarantined}</strong>
          </div>
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        <div className="bg-white rounded-xl border border-slate-200 p-4">
          <h3 className="text-sm font-bold text-slate-900 mb-3">Flujos guardados ({flows.length})</h3>
          <div className="space-y-2 max-h-56 overflow-y-auto">
            {flows.map((f) => (
              <div key={f.id} className="flex items-center justify-between p-2.5 bg-slate-50 rounded-lg border border-slate-100 text-xs">
                <div>
                  <div className="font-semibold text-slate-800">{f.name}</div>
                  <div className="text-slate-500">{f.id} · v{f.version} · {f.environment}</div>
                </div>
                <span className="px-2 py-0.5 rounded-full bg-blue-100 text-blue-800 font-medium">{f.status}</span>
              </div>
            ))}
            {flows.length === 0 && <p className="text-xs text-slate-500">Aun no hay flujos guardados. Guarda el grafo actual para empezar.</p>}
          </div>
        </div>

        <div className="bg-white rounded-xl border border-slate-200 p-4">
          <h3 className="text-sm font-bold text-slate-900 mb-3 flex items-center gap-1.5">
            <ShieldAlert className="w-4 h-4 text-amber-600" /> Cuarentena de Calidad M07 ({quarantine.length})
          </h3>
          <div className="space-y-2 max-h-56 overflow-y-auto">
            {quarantine.map((q) => (
              <div key={q.id} className="p-2.5 bg-amber-50/70 rounded-lg border border-amber-200 text-xs">
                <div className="flex justify-between font-semibold text-amber-900">
                  <span>{q.errorCode} — {q.sourceName}</span>
                  <span>{q.status}</span>
                </div>
                <p className="text-amber-800 mt-0.5">{q.errorMessage}</p>
                <code className="block mt-1 text-[11px] bg-white/80 p-1 rounded text-slate-700 truncate">{q.payloadMasked}</code>
              </div>
            ))}
            {quarantine.length === 0 && <p className="text-xs text-slate-500">Sin registros rechazados en cuarentena.</p>}
          </div>
        </div>
      </div>
    </div>
  );
}
