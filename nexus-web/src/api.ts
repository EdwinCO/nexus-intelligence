const API_BASE = '';

export interface NexusUser {
  id: string;
  orgId: string;
  email: string;
  fullName: string;
  role: string;
}

export function getStoredUser(): NexusUser | null {
  try {
    const raw = localStorage.getItem('nexus_user');
    return raw ? JSON.parse(raw) : null;
  } catch {
    return null;
  }
}

export async function apiFetch<T = any>(path: string, options: RequestInit = {}): Promise<T> {
  const user = getStoredUser();
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...(user?.email ? { 'X-Nexus-Actor': user.email } : { 'X-Nexus-Actor': 'admin@nexus.local' }),
    ...(options.headers as Record<string, string> | undefined),
  };
  const token = localStorage.getItem('nexus_token');
  if (token) headers['Authorization'] = `Bearer ${token}`;

  const res = await fetch(`${API_BASE}${path}`, { ...options, headers });
  const text = await res.text();
  let data: any = {};
  try {
    data = text ? JSON.parse(text) : {};
  } catch {
    data = { raw: text };
  }
  if (res.status === 401 && !path.includes('/api/v1/auth/login')) {
    localStorage.removeItem('nexus_token');
    localStorage.removeItem('nexus_user');
    window.dispatchEvent(new Event('nexus:unauthorized'));
  }
  if (!res.ok) {
    throw new Error(data.error || data.message || `Error HTTP ${res.status}`);
  }
  return data as T;
}
