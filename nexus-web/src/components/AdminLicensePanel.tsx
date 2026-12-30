import { useEffect, useState } from 'react';
import { KeyRound, Lock, Plus, Save, ShieldCheck, Upload, UserPlus } from 'lucide-react';
import { apiFetch } from '../api';

export default function AdminLicensePanel({
  license,
  onRefresh,
  onBusy,
}: {
  license: any;
  onRefresh: () => Promise<void>;
  onBusy: (msg: string | null) => void;
}) {
  const [nlicText, setNlicText] = useState('');
  const [configs, setConfigs] = useState<any[]>([]);
  const [users, setUsers] = useState<any[]>([]);
  const [msg, setMsg] = useState<string | null>(null);
  const [curPass, setCurPass] = useState('');
  const [newPass, setNewPass] = useState('');
  const [confirmPass, setConfirmPass] = useState('');
  const [newCfgKey, setNewCfgKey] = useState('');
  const [newCfgVal, setNewCfgVal] = useState('');
  const [newCfgCat, setNewCfgCat] = useState('SECURITY');
  const [newCfgDesc, setNewCfgDesc] = useState('');
  const [uName, setUName] = useState('');
  const [uEmail, setUEmail] = useState('');
  const [uRole, setURole] = useState('ARCHITECT');
  const [uPass, setUPass] = useState('');

  const loadAll = async () => {
    const [cfg, usr] = await Promise.all([
      apiFetch<{ items: any[] }>('/api/v1/config'),
      apiFetch<{ items: any[] }>('/api/v1/auth/users'),
    ]);
    setConfigs(cfg.items || []);
    setUsers(usr.items || []);
  };

  useEffect(() => {
    loadAll().catch(() => {});
  }, []);

  const handleFile = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    const text = await file.text();
    setNlicText(text);
  };

  const activate = async () => {
    if (!nlicText.trim()) return;
    onBusy('Verificando firma criptografica Ed25519 y activando licencia...');
    try {
      const res = await apiFetch('/api/v1/license/activate', {
        method: 'POST',
        body: JSON.stringify({ licenseContent: nlicText }),
      });
      setMsg(`Licencia activada: ${res.customerName} (${res.tier}) — ${res.message}`);
      setNlicText('');
      await onRefresh();
    } catch (e: any) {
      setMsg(`Error de licencia: ${e.message}`);
    } finally {
      onBusy(null);
    }
  };

  const saveConfig = async (item: any, value: string): Promise<boolean> => {
    onBusy(`Guardando parametro ${item.key}...`);
    try {
      await apiFetch(`/api/v1/config/${encodeURIComponent(item.key)}`, {
        method: 'PUT',
        body: JSON.stringify({ value, category: item.category, description: item.description }),
      });
      setMsg(`Parametro "${item.key}" actualizado y registrado en auditoria.`);
      await loadAll();
      return true;
    } catch (e: any) {
      setMsg(`Error: ${e.message}`);
      return false;
    } finally {
      onBusy(null);
    }
  };

  const addConfig = async () => {
    const key = newCfgKey.trim();
    if (!key) return;
    if (key.length > 80) {
      setMsg('Error: la clave del parametro no puede superar 80 caracteres.');
      return;
    }
    if (configs.some((c) => c.key === key)) {
      setMsg(`Error: el parametro "${key}" ya existe. Editelo en la lista inferior.`);
      return;
    }
    const ok = await saveConfig(
      { key, category: newCfgCat, description: newCfgDesc.trim() || 'Parametro configurado por Super Admin' },
      newCfgVal,
    );
    if (ok) {
      setNewCfgKey('');
      setNewCfgVal('');
      setNewCfgDesc('');
    }
  };

  const changePassword = async () => {
    if (newPass.length < 10) {
      setMsg('Error: la nueva contrasena debe tener al menos 10 caracteres.');
      return;
    }
    if (newPass !== confirmPass) {
      setMsg('Error: la confirmacion de contrasena no coincide.');
      return;
    }
    onBusy('Actualizando contrasena y registrando en auditoria...');
    try {
      const res = await apiFetch<{ token?: string }>('/api/v1/auth/change-password', {
        method: 'POST',
        body: JSON.stringify({ currentPassword: curPass, newPassword: newPass }),
      });
      if (res?.token) {
        localStorage.setItem('nexus_token', res.token);
      }
      setCurPass('');
      setNewPass('');
      setConfirmPass('');
      setMsg('Contrasena actualizada correctamente y sesiones previas revocadas.');
    } catch (e: any) {
      setMsg(`Error cambiando contrasena: ${e.message}`);
    } finally {
      onBusy(null);
    }
  };

  const createUser = async () => {
    if (!uEmail.trim() || !uName.trim() || uPass.length < 10) {
      setMsg('Error: indique nombre, correo y contrasena de al menos 10 caracteres.');
      return;
    }
    onBusy(`Creando usuario ${uEmail}...`);
    try {
      await apiFetch('/api/v1/auth/users', {
        method: 'POST',
        body: JSON.stringify({ fullName: uName.trim(), email: uEmail.trim(), role: uRole, password: uPass }),
      });
      setUName('');
      setUEmail('');
      setUPass('');
      setMsg(`Usuario ${uEmail} (${uRole}) creado y auditado.`);
      await loadAll();
    } catch (e: any) {
      setMsg(`Error creando usuario: ${e.message}`);
    } finally {
      onBusy(null);
    }
  };

  return (
    <div className="space-y-6">
      {msg && <div className="px-4 py-2.5 text-xs rounded-xl bg-blue-50 border border-blue-200 text-blue-900">{msg}</div>}

      {/* M00 Licensing */}
      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-base font-bold text-slate-900 flex items-center gap-2">
              <KeyRound className="w-4 h-4 text-blue-600" /> Modulo M00 — Control de Licenciamiento (Ed25519)
            </h2>
            <p className="text-xs text-slate-500">Verificacion criptografica 100% offline. Controla cliente autorizado, modulos, cuotas y vigencia.</p>
          </div>
          <span className={`px-3 py-1 rounded-full text-xs font-bold ${license?.valid ? 'bg-emerald-100 text-emerald-800' : 'bg-red-100 text-red-800'}`}>
            {license?.state || 'UNLICENSED'}
          </span>
        </div>

        <div className="grid grid-cols-1 md:grid-cols-3 gap-3 text-xs bg-slate-50 p-3.5 rounded-lg border border-slate-200">
          <div><span className="text-slate-500">Cliente:</span> <strong className="block text-slate-900">{license?.customerName || 'Sin activar'}</strong></div>
          <div><span className="text-slate-500">Edicion / Vigencia:</span> <strong className="block text-slate-900">{license?.tier || '-'} · {license?.daysRemaining ?? '-'} dias</strong></div>
          <div><span className="text-slate-500">Fingerprint del servidor:</span> <code className="block font-mono text-blue-700 font-semibold">{license?.hostFingerprint || '-'}</code></div>
        </div>

        <div className="space-y-2">
          <div className="flex items-center gap-3">
            <label className="inline-flex items-center gap-1.5 px-3 py-1.5 text-xs font-semibold bg-slate-100 hover:bg-slate-200 rounded-lg cursor-pointer">
              <Upload className="w-3.5 h-3.5" /> Cargar archivo .nlic
              <input type="file" accept=".nlic,.json" onChange={handleFile} className="hidden" />
            </label>
            <span className="text-xs text-slate-500">o pega el contenido JSON firmado de tu licencia abajo:</span>
          </div>
          <textarea
            rows={4}
            value={nlicText}
            onChange={(e) => setNlicText(e.target.value)}
            placeholder='{"version":1,"algorithm":"Ed25519","payload":"...","signature":"..."}'
            className="w-full text-xs font-mono border border-slate-300 rounded-lg p-2.5"
          />
          <button onClick={activate} className="inline-flex items-center gap-1.5 px-4 py-2 text-xs font-semibold bg-blue-600 text-white hover:bg-blue-700 rounded-lg">
            <ShieldCheck className="w-4 h-4" /> Activar / Renovar Licencia
          </button>
        </div>
      </div>

      {/* 100% Configurable Parameters */}
      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs space-y-4">
        <div>
          <h3 className="text-sm font-bold text-slate-900 mb-1">Configuracion Integral en Tiempo de Ejecucion</h3>
          <p className="text-xs text-slate-500">Todos los parametros de gobierno, IA, limites, correo y seguridad se administran aqui sin reiniciar ni tocar archivos .env.</p>
        </div>
        <div className="flex flex-wrap items-center gap-2 p-3 bg-blue-50/60 rounded-lg border border-blue-200 text-xs">
          <input value={newCfgKey} onChange={(e) => setNewCfgKey(e.target.value)} placeholder="clave.parametro" className="border border-slate-300 bg-white rounded-lg px-2.5 py-1.5 w-44 font-mono" />
          <input value={newCfgVal} onChange={(e) => setNewCfgVal(e.target.value)} placeholder="Valor" className="border border-slate-300 bg-white rounded-lg px-2.5 py-1.5 w-40" />
          <select value={newCfgCat} onChange={(e) => setNewCfgCat(e.target.value)} className="border border-slate-300 bg-white rounded-lg px-2 py-1.5">
            <option value="SECURITY">SECURITY</option>
            <option value="GOVERNANCE">GOVERNANCE</option>
            <option value="AI">AI</option>
            <option value="GATEWAY">GATEWAY</option>
            <option value="LICENSING">LICENSING</option>
          </select>
          <input value={newCfgDesc} onChange={(e) => setNewCfgDesc(e.target.value)} placeholder="Descripcion" className="border border-slate-300 bg-white rounded-lg px-2.5 py-1.5 flex-1 min-w-[160px]" />
          <button onClick={addConfig} className="inline-flex items-center gap-1 px-3 py-1.5 bg-blue-600 text-white hover:bg-blue-700 rounded-lg font-semibold">
            <Plus className="w-3.5 h-3.5" /> Agregar parametro
          </button>
        </div>
        <div className="space-y-2.5">
          {configs.map((c) => (
            <ConfigRow key={c.key} item={c} onSave={saveConfig} />
          ))}
        </div>
      </div>

      {/* Super Admin Password */}
      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs space-y-3">
        <h3 className="text-sm font-bold text-slate-900 flex items-center gap-2">
          <Lock className="w-4 h-4 text-slate-700" /> Seguridad de Cuenta (Cambio de Contrasena Super Admin)
        </h3>
        <div className="flex flex-wrap gap-2 text-xs">
          <input type="password" value={curPass} onChange={(e) => setCurPass(e.target.value)} placeholder="Contrasena actual" className="border border-slate-300 rounded-lg px-3 py-1.5 w-48" />
          <input type="password" value={newPass} onChange={(e) => setNewPass(e.target.value)} placeholder="Nueva (min. 10 caracteres)" className="border border-slate-300 rounded-lg px-3 py-1.5 w-52" />
          <input type="password" value={confirmPass} onChange={(e) => setConfirmPass(e.target.value)} placeholder="Confirmar nueva" className="border border-slate-300 rounded-lg px-3 py-1.5 w-48" />
          <button onClick={changePassword} className="px-3.5 py-1.5 bg-slate-900 text-white hover:bg-slate-800 rounded-lg font-semibold">
            Actualizar contrasena
          </button>
        </div>
      </div>

      {/* Users */}
      <div className="bg-white rounded-xl border border-slate-200 p-5 shadow-xs space-y-3">
        <h3 className="text-sm font-bold text-slate-900">Usuarios y Roles ({users.length})</h3>
        <div className="flex flex-wrap gap-2 p-3 bg-slate-50 rounded-lg border border-slate-200 text-xs">
          <input value={uName} onChange={(e) => setUName(e.target.value)} placeholder="Nombre completo" className="border border-slate-300 bg-white rounded-lg px-2.5 py-1.5 w-44" />
          <input value={uEmail} onChange={(e) => setUEmail(e.target.value)} placeholder="correo@entidad.gov.co" className="border border-slate-300 bg-white rounded-lg px-2.5 py-1.5 w-48" />
          <select value={uRole} onChange={(e) => setURole(e.target.value)} className="border border-slate-300 bg-white rounded-lg px-2 py-1.5">
            <option value="ADMIN">ADMIN</option>
            <option value="STEWARD">STEWARD</option>
            <option value="ARCHITECT">ARCHITECT</option>
            <option value="OPERATOR">OPERATOR</option>
            <option value="AUDITOR">AUDITOR</option>
          </select>
          <input type="password" value={uPass} onChange={(e) => setUPass(e.target.value)} placeholder="Contrasena (min. 10)" className="border border-slate-300 bg-white rounded-lg px-2.5 py-1.5 w-44" />
          <button onClick={createUser} className="inline-flex items-center gap-1 px-3 py-1.5 bg-blue-600 text-white hover:bg-blue-700 rounded-lg font-semibold">
            <UserPlus className="w-3.5 h-3.5" /> Crear usuario
          </button>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-slate-50 text-slate-600 border-b">
              <tr>
                <th className="py-2 px-3">Nombre</th>
                <th className="py-2 px-3">Correo</th>
                <th className="py-2 px-3">Rol</th>
                <th className="py-2 px-3">Estado</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {users.map((u) => (
                <tr key={u.id}>
                  <td className="py-2 px-3 font-medium">{u.fullName}</td>
                  <td className="py-2 px-3">{u.email}</td>
                  <td className="py-2 px-3"><span className="px-2 py-0.5 bg-slate-100 rounded font-semibold">{u.role}</span></td>
                  <td className="py-2 px-3 text-emerald-700 font-semibold">{u.active ? 'ACTIVO' : 'INACTIVO'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}

function ConfigRow({ item, onSave }: { item: any; onSave: (item: any, val: string) => Promise<boolean> }) {
  const [val, setVal] = useState(item.value || '');
  useEffect(() => {
    setVal(item.value || '');
  }, [item.value]);
  return (
    <div className="flex flex-wrap items-center gap-3 p-2.5 bg-slate-50 rounded-lg border border-slate-200 text-xs">
      <div className="min-w-[230px] flex-1">
        <div className="font-mono font-semibold text-slate-800">{item.key}</div>
        <div className="text-[11px] text-slate-500">{item.description}</div>
      </div>
      <span className="text-[10px] px-2 py-0.5 rounded bg-slate-200 text-slate-700 font-semibold">{item.category}</span>
      <input
        value={val}
        onChange={(e) => setVal(e.target.value)}
        className="border border-slate-300 bg-white rounded-lg px-2.5 py-1.5 w-56 text-xs"
      />
      <button
        onClick={() => onSave(item, val)}
        className="inline-flex items-center gap-1 px-2.5 py-1.5 bg-slate-900 text-white hover:bg-slate-800 rounded-lg text-xs font-semibold"
      >
        <Save className="w-3.5 h-3.5" /> Guardar
      </button>
    </div>
  );
}
