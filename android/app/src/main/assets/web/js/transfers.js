// Upload engine (laptop → phone): parallel 8 MB chunks, CRC-checked, pausable, resumable.
// Downloads (phone → laptop): native browser download, or parallel ranged "turbo" download when
// the browser allows writing to disk (File System Access API needs https or a flag).
import { $, h, raw, crc32, fmtBytes, fmtEta, speedParts, prettyTitle } from './util.js';
import { icon } from './icons.js';
import { api, on, emit, state, fileUrl } from './api.js';
import { toast, burst, ring } from './ui.js';

const CHUNK = 8 * 1024 * 1024;
export const settings = {
  get streams() { return +(localStorage.getItem('beam.streams') || 4); },
  set streams(v) { localStorage.setItem('beam.streams', String(Math.max(1, Math.min(8, v)))); },
};

export const queue = [];
let uid = 0;

class Job {
  constructor(file, relPath = '', dest = null) {
    this.dest = dest; // { id, name } of a phone folder, or null for auto-sorting
    this.key = `j${++uid}`;
    this.file = file;
    this.relPath = relPath;
    this.name = file.name;
    this.size = file.size;
    this.state = 'queued'; // queued | starting | running | finishing | paused | done | error
    this.session = null;
    this.received = new Set();
    this.inflight = new Map(); // idx -> { xhr, loaded }
    this.retries = new Map();
    this.bps = 0;
    this.lastDone = 0;
    this.error = '';
    this.thumb = null;
    this.startedAt = 0;
  }
  get chunkSize() { return this.session?.chunkSize || CHUNK; }
  get chunks() { return Math.ceil(this.size / this.chunkSize); }
  chunkLen(i) { return Math.min(this.chunkSize, this.size - i * this.chunkSize); }
  get done() {
    let b = 0;
    for (const i of this.received) b += this.chunkLen(i);
    for (const v of this.inflight.values()) b += v.loaded;
    return Math.min(b, this.size);
  }
  nextChunk() {
    for (let i = 0; i < this.chunks; i++) if (!this.received.has(i) && !this.inflight.has(i)) return i;
    return null;
  }
}

function changed() { emit('queue', queue); }

/** dest: { id, name } to drop into a specific phone folder (Files tab); omit to auto-sort. */
export function addFiles(entries, dest = null) {
  const added = [];
  for (const { file, relPath } of entries) {
    if (queue.some((j) => j.file === file && j.state !== 'done')) continue;
    const j = new Job(file, relPath || '', dest);
    queue.push(j);
    added.push(j);
  }
  if (!added.length) return;
  const total = added.reduce((s, j) => s + j.size, 0);
  toast('info', `Beaming ${added.length} ${added.length === 1 ? 'file' : 'files'}`, `${fmtBytes(total)} to ${dest ? dest.name : state.info?.name || 'your phone'}`);
  changed();
  schedule();
  makeThumbs(added);
}

function inflightCount() {
  return queue.reduce((n, j) => n + j.inflight.size, 0);
}

function schedule() {
  const max = settings.streams;
  for (const j of queue) {
    if (j.state !== 'running') continue;
    while (inflightCount() < max) {
      const i = j.nextChunk();
      if (i == null) break;
      sendChunk(j, i);
    }
    if (j.nextChunk() == null && j.inflight.size === 0) finish(j);
  }
  if (inflightCount() < max && !queue.some((j) => j.state === 'starting')) {
    const next = queue.find((j) => j.state === 'queued');
    if (next) start(next);
  }
}

async function start(j) {
  j.state = 'starting';
  j.error = '';
  changed();
  try {
    let s = null;
    if (j.session) {
      try { s = await api(`uploads/${j.session.id}`); } catch { s = null; }
    }
    if (!s) {
      s = await api('uploads', {
        method: 'POST',
        body: { name: j.name, size: j.size, mime: j.file.type, relPath: j.relPath, lastModified: j.file.lastModified, chunkSize: CHUNK, destDir: j.dest?.id || '' },
      });
    }
    if (j.state !== 'starting') return; // paused/cancelled meanwhile
    j.session = s;
    j.received = new Set(s.received || []);
    j.state = 'running';
    if (!j.startedAt) j.startedAt = Date.now();
    j.lastDone = j.done;
    if (j.received.size) toast('info', 'Resuming', `${prettyTitle(j.name).title}: ${fmtBytes(j.done)} already on the phone`);
  } catch (e) {
    j.state = 'error';
    j.error = e.message;
    toast('err', 'Couldn’t start upload', e.message);
  }
  changed();
  schedule();
}

async function sendChunk(j, idx) {
  const entry = { xhr: null, loaded: 0 };
  j.inflight.set(idx, entry);
  let body, crc;
  try {
    const startByte = idx * j.chunkSize;
    const buf = new Uint8Array(await j.file.slice(startByte, startByte + j.chunkLen(idx)).arrayBuffer());
    crc = crc32(buf);
    body = buf;
  } catch (e) {
    j.inflight.delete(idx);
    fail(j, `Couldn’t read the file: ${e.message}`);
    return;
  }
  if (j.state !== 'running' || j.inflight.get(idx) !== entry) return;
  const xhr = new XMLHttpRequest();
  entry.xhr = xhr;
  xhr.open('PUT', `/api/uploads/${j.session.id}/${idx}`);
  xhr.setRequestHeader('X-Chunk-Crc', crc);
  xhr.upload.onprogress = (e) => { entry.loaded = e.loaded; };
  xhr.onload = () => {
    if (j.inflight.get(idx) !== entry) return;
    j.inflight.delete(idx);
    if (xhr.status === 200) {
      j.received.add(idx);
      j.retries.delete(idx);
    } else if (xhr.status === 404) {
      // phone forgot the session (app restarted and file expired) → start over cleanly
      abortAll(j);
      j.session = null;
      j.received.clear();
      j.state = 'queued';
    } else if (!retry(j, idx, `Phone answered ${xhr.status}`)) return;
    schedule();
  };
  xhr.onerror = xhr.ontimeout = () => {
    if (j.inflight.get(idx) !== entry) return;
    j.inflight.delete(idx);
    if (!retry(j, idx, 'Connection dropped')) return;
    setTimeout(schedule, 1200); // give Wi-Fi a moment
  };
  xhr.send(body);
}

function retry(j, idx, why) {
  const n = (j.retries.get(idx) || 0) + 1;
  j.retries.set(idx, n);
  if (n > 40) { fail(j, `${why}. Press resume to try again.`); return false; }
  return true;
}

function fail(j, msg) {
  abortAll(j);
  j.state = 'error';
  j.error = msg;
  changed();
  toast('err', prettyTitle(j.name).title, msg);
}

async function finish(j) {
  if (j.state !== 'running') return;
  j.state = 'finishing';
  changed();
  try {
    await api(`uploads/${j.session.id}/complete`, { method: 'POST' });
    j.state = 'done';
    j.bps = j.size / Math.max(0.001, (Date.now() - j.startedAt) / 1000);
    const left = queue.filter((x) => !['done', 'error'].includes(x.state)).length;
    if (!left) burst();
    toast('ok', 'On your phone', prettyTitle(j.name).title);
  } catch (e) {
    if (e.status === 409) { j.state = 'queued'; } // a chunk went missing: re-sync and resend
    else { j.state = 'error'; j.error = e.message; }
  }
  changed();
  schedule();
}

function abortAll(j) {
  for (const v of j.inflight.values()) v.xhr?.abort();
  j.inflight.clear();
}

export function pause(j) {
  if (!['running', 'starting', 'queued'].includes(j.state)) return;
  abortAll(j);
  j.state = 'paused';
  changed();
  schedule();
}
export function resume(j) {
  if (!['paused', 'error'].includes(j.state)) return;
  j.retries.clear();
  j.state = 'queued';
  changed();
  schedule();
}
export async function cancel(j) {
  abortAll(j);
  const i = queue.indexOf(j);
  if (i >= 0) queue.splice(i, 1);
  if (j.session && j.state !== 'done') api(`uploads/${j.session.id}`, { method: 'DELETE' }).catch(() => {});
  j.state = 'cancelled';
  changed();
  schedule();
}
export function clearDone() {
  for (let i = queue.length - 1; i >= 0; i--) if (queue[i].state === 'done') queue.splice(i, 1);
  changed();
}
export const pauseAll = () => queue.forEach(pause);
export const resumeAll = () => queue.forEach(resume);

// speed sampling for queue rows
setInterval(() => {
  let any = false;
  for (const j of queue) {
    if (j.state !== 'running') continue;
    const d = j.done;
    const inst = (d - j.lastDone) * 2;
    j.lastDone = d;
    j.bps = j.bps ? j.bps * 0.65 + inst * 0.35 : inst;
    any = true;
  }
  if (any) emit('queuetick', queue);
}, 500);

window.addEventListener('beforeunload', (e) => {
  if (queue.some((j) => ['running', 'starting', 'finishing'].includes(j.state))) {
    e.preventDefault();
    e.returnValue = 'Uploads are still running';
  }
});

// ---------------- thumbnails for the queue ----------------

async function makeThumbs(jobs) {
  for (const j of jobs) {
    const type = j.file.type || '';
    if (type.startsWith('image/') && j.size < 40 * 1024 * 1024) {
      j.thumb = URL.createObjectURL(j.file);
      changed();
    } else if (type.startsWith('video/')) {
      j.thumb = await videoFrame(j.file);
      if (j.thumb) changed();
    }
  }
}

function videoFrame(file) {
  return new Promise((resolve) => {
    const url = URL.createObjectURL(file);
    const v = document.createElement('video');
    v.muted = true;
    v.preload = 'metadata';
    const done = (r) => { URL.revokeObjectURL(url); v.removeAttribute('src'); resolve(r); };
    const t = setTimeout(() => done(null), 6000);
    v.onloadedmetadata = () => { v.currentTime = Math.min(30, (v.duration || 2) * 0.1); };
    v.onseeked = () => {
      try {
        const c = document.createElement('canvas');
        c.width = 192; c.height = 108;
        c.getContext('2d').drawImage(v, 0, 0, 192, 108);
        clearTimeout(t);
        done(c.toDataURL('image/jpeg', 0.7));
      } catch { clearTimeout(t); done(null); }
    };
    v.onerror = () => { clearTimeout(t); done(null); };
    v.src = url;
  });
}

// ---------------- picking & dropping ----------------

export function pickFiles(folder = false, dest = null) {
  const inp = document.createElement('input');
  inp.type = 'file';
  inp.multiple = true;
  if (folder) inp.webkitdirectory = true;
  inp.onchange = () => {
    addFiles([...inp.files].map((f) => {
      const rp = f.webkitRelativePath || '';
      return { file: f, relPath: rp.includes('/') ? rp.slice(0, rp.lastIndexOf('/')) : '' };
    }), dest);
  };
  inp.click();
}

export async function filesFromDrop(dt) {
  const out = [];
  const items = [...(dt.items || [])].map((i) => i.webkitGetAsEntry?.()).filter(Boolean);
  if (!items.length) return [...dt.files].map((file) => ({ file, relPath: '' }));
  const walk = async (entry, path) => {
    if (entry.isFile) {
      const file = await new Promise((res, rej) => entry.file(res, rej)).catch(() => null);
      if (file) out.push({ file, relPath: path });
    } else if (entry.isDirectory) {
      const reader = entry.createReader();
      const sub = path ? `${path}/${entry.name}` : entry.name;
      for (;;) {
        const batch = await new Promise((res) => reader.readEntries(res, () => res([])));
        if (!batch.length) break;
        for (const e of batch) await walk(e, sub);
      }
    }
  };
  for (const e of items) await walk(e, '');
  return out;
}

function initDropOverlay() {
  const ov = $('#dropOverlay');
  $('#dropIcon').innerHTML = icon('upload');
  let depth = 0;
  const hasFiles = (e) => [...(e.dataTransfer?.types || [])].includes('Files');
  window.addEventListener('dragenter', (e) => {
    if (!hasFiles(e) || !state.info?.authed) return;
    depth++;
    $('#dropTarget').textContent = state.dropDest ? `Into ${state.dropDest.name} on ${state.info?.name || 'your phone'}` : `Files and folders go straight to ${state.info?.name || 'your phone'}`;
    ov.hidden = false;
  });
  window.addEventListener('dragover', (e) => { if (hasFiles(e)) e.preventDefault(); });
  window.addEventListener('dragleave', () => { if (--depth <= 0) { depth = 0; ov.hidden = true; } });
  window.addEventListener('drop', async (e) => {
    if (!hasFiles(e)) return;
    e.preventDefault();
    depth = 0;
    ov.hidden = true;
    if (!state.info?.authed) return;
    const files = await filesFromDrop(e.dataTransfer);
    if (state.dropDest) { addFiles(files, state.dropDest); return; } // Files tab: into the open folder
    addFiles(files);
    if (!location.hash.startsWith('#/send')) location.hash = '#/send';
  });
}

// ---------------- downloads (phone → laptop) ----------------

export async function download(item) {
  const big = item.size > 64 * 1024 * 1024;
  if (big && window.showSaveFilePicker && settings.streams > 1) {
    try { await turbo(item); return; } catch (e) { if (e.name === 'AbortError') return; }
  }
  const a = document.createElement('a');
  a.href = fileUrl(item.id, { dl: 1 });
  a.download = item.name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  toast('recv', 'Saving to Downloads', prettyTitle(item.name).title);
}

export async function downloadAll(items) {
  for (const it of items) {
    const a = document.createElement('a');
    a.href = fileUrl(it.id, { dl: 1 });
    a.download = it.name;
    document.body.appendChild(a);
    a.click();
    a.remove();
    await new Promise((r) => setTimeout(r, 450));
  }
  toast('recv', `Saving ${items.length} files`, 'Allow multiple downloads if the browser asks.');
}

async function turbo(item) {
  const handle = await window.showSaveFilePicker({ suggestedName: item.name });
  const w = await handle.createWritable();
  const x = Math.random().toString(36).slice(2, 10);
  const part = 16 * 1024 * 1024;
  let next = 0;
  const parts = Math.ceil(item.size / part);
  toast('recv', 'Turbo download', `${prettyTitle(item.name).title} over ${settings.streams} streams`);
  const worker = async () => {
    while (next < parts) {
      const i = next++;
      const from = i * part, to = Math.min(item.size, from + part) - 1;
      for (let attempt = 0; ; attempt++) {
        try {
          const r = await fetch(fileUrl(item.id, { x }), { headers: { Range: `bytes=${from}-${to}` } });
          if (r.status !== 206) throw new Error(`HTTP ${r.status}`);
          await w.write({ type: 'write', position: from, data: await r.arrayBuffer() });
          break;
        } catch (e) {
          if (attempt > 8) throw e;
          await new Promise((res) => setTimeout(res, 800 * (attempt + 1)));
        }
      }
    }
  };
  try {
    await Promise.all(Array.from({ length: Math.min(settings.streams, parts) }, worker));
    await w.close();
    burst();
    toast('ok', 'Saved', prettyTitle(item.name).title);
  } catch (e) {
    await w.abort?.();
    toast('err', 'Download failed', e.message);
  }
}

// ---------------- dock ----------------

function renderDock() {
  const dock = $('#dock');
  const items = state.transfers.items || [];
  const local = queue.filter((j) => j.state === 'starting' || j.state === 'finishing');
  if (!items.length && !local.length) { dock.hidden = true; return; }
  const size = items.reduce((s, t) => s + t.size, 0) || 1;
  const done = items.reduce((s, t) => s + t.done, 0);
  const bps = state.transfers.bps || 0;
  const p = items.length ? done / size : 0;
  const label = items.length === 1 ? prettyTitle(items[0].name).title : items.length ? `${items.length} files` : 'Preparing…';
  const dirIn = items.some((t) => t.dir === 'in'), dirOut = items.some((t) => t.dir === 'out');
  const arrow = dirIn && dirOut ? '⇅' : dirOut ? '↓' : '↑';
  const [num, unit] = speedParts(bps);
  dock.innerHTML = `${ring(p, 'sm')}<span class="name">${arrow} ${label.replace(/</g, '&lt;')}</span><span class="speed mono">${num} ${unit}</span><span class="eta mono">${bps > 0 ? fmtEta((size - done) / bps) : ''}</span>`;
  dock.hidden = false;
}

export function initTransfers() {
  on('download', download);
  on('transfers', renderDock);
  on('queue', renderDock);
  $('#dock').onclick = () => { location.hash = '#/activity'; };
  if (!state.host) initDropOverlay();
}
