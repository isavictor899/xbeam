// HTTP API, live events and the Android bridge.

const listeners = new Map();
export function on(evt, fn) {
  if (!listeners.has(evt)) listeners.set(evt, new Set());
  listeners.get(evt).add(fn);
  return () => listeners.get(evt).delete(fn);
}
export function emit(evt, data) {
  listeners.get(evt)?.forEach((fn) => { try { fn(data); } catch (e) { console.error(e); } });
}

export const state = {
  host: false,        // running inside the phone app
  info: null,         // /api/info
  library: null,      // /api/library payload
  connected: false,   // live event stream up
  pin: null,
  transfers: { items: [], bps: 0 },
  graph: [],
  lite: false,        // fast rendering (no live blur) on phones
};

export class ApiError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

export async function api(path, { method = 'GET', body, signal } = {}) {
  const res = await fetch(`/api/${path}`, {
    method,
    signal,
    credentials: 'same-origin',
    headers: body !== undefined ? { 'Content-Type': 'application/json' } : undefined,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  let data = null;
  try { data = await res.json(); } catch { /* empty */ }
  if (!res.ok) {
    if (res.status === 401) emit('unauthorized');
    throw new ApiError(res.status, data?.error || `Request failed (${res.status})`);
  }
  return data;
}

export const fileUrl = (id, opts = {}) => {
  const q = new URLSearchParams(opts).toString();
  return `/api/files/${encodeURIComponent(id)}${q ? `?${q}` : ''}`;
};
export const thumbUrl = (id, w = 640, h = 360) => `/api/thumb/${encodeURIComponent(id)}?w=${w}&h=${h}`;

// ---------------- library cache ----------------

let libPromise = null;
export function loadLibrary(force = false) {
  if (!force && libPromise) return libPromise;
  libPromise = api('library').then((d) => {
    d.byId = new Map(d.items.map((x) => [x.id, x]));
    state.library = d;
    emit('library', d);
    return d;
  }).catch((e) => { libPromise = null; throw e; });
  return libPromise;
}
let refreshTimer;
export function refreshLibrarySoon() {
  clearTimeout(refreshTimer);
  refreshTimer = setTimeout(() => loadLibrary(true).catch(() => {}), 350);
}

// ---------------- live events ----------------

let es;
export function connectEvents() {
  if (es) es.close();
  es = new EventSource('/api/events');
  es.addEventListener('hello', (e) => {
    const d = JSON.parse(e.data);
    state.connected = true;
    state.graph = d.graph || [];
    if (d.pin) state.pin = d.pin;
    state.transfers = { items: d.active || [], bps: 0 };
    emit('connection', true);
    emit('transfers', state.transfers);
  });
  for (const name of ['transfers', 'finished', 'received', 'library', 'clipboard', 'pin', 'devices', 'paired', 'upnext']) {
    es.addEventListener(name, (e) => {
      const d = JSON.parse(e.data);
      if (name === 'transfers') {
        state.transfers = d;
        state.graph.push(d.bps);
        if (state.graph.length > 120) state.graph.shift();
      }
      if (name === 'pin') state.pin = d.pin;
      if (name === 'library' || name === 'received' || name === 'upnext') refreshLibrarySoon();
      emit(name, d);
    });
  }
  es.onerror = () => {
    if (state.connected) { state.connected = false; emit('connection', false); }
    // EventSource reconnects by itself; if auth was lost, /api/info tells us.
  };
}

// keep the graph ticking while idle so it decays to zero smoothly
setInterval(() => {
  if (!state.connected || document.hidden) return;
  if (!state.transfers.items?.length) {
    if (state.graph.length && state.graph.every((v) => v === 0)) return; // already flat: nothing to redraw
    state.graph.push(0);
    if (state.graph.length > 120) state.graph.shift();
    emit('graphtick');
  }
}, 250);

// ---------------- Android bridge ----------------

const pending = new Map();
let seq = 0;
window.__beamResolve = (id, json) => {
  const p = pending.get(id);
  if (!p) return;
  pending.delete(id);
  try { p(typeof json === 'string' ? JSON.parse(json) : json); } catch { p(null); }
};
window.__beamEvent = (name, json) => {
  try { emit(`native:${name}`, typeof json === 'string' ? JSON.parse(json) : json); } catch { /* ignore */ }
};

/** Calls an async native method: Android gets a callback id and answers via __beamResolve. */
export function native(method, ...args) {
  const n = window.BeamNative;
  if (!n || typeof n[method] !== 'function') return Promise.resolve(null);
  return new Promise((resolve) => {
    const id = `c${++seq}`;
    pending.set(id, resolve);
    n[method](id, ...args.map((a) => (typeof a === 'object' ? JSON.stringify(a) : a)));
  });
}
/** Calls a synchronous native method that returns a string (often JSON). */
export function nativeSync(method, ...args) {
  const n = window.BeamNative;
  if (!n || typeof n[method] !== 'function') return null;
  const r = n[method](...args);
  if (typeof r !== 'string') return r;
  try { return JSON.parse(r); } catch { return r; }
}
