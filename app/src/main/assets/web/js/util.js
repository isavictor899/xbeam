// Small helpers shared by every view.

export const $ = (sel, root = document) => root.querySelector(sel);
export const $$ = (sel, root = document) => [...root.querySelectorAll(sel)];

/** html`...` → DocumentFragment. Values are escaped unless wrapped with raw(). */
export function h(strings, ...vals) {
  let out = '';
  strings.forEach((s, i) => {
    out += s;
    if (i < vals.length) out += render(vals[i]);
  });
  const t = document.createElement('template');
  t.innerHTML = out.trim();
  return t.content;
}
function render(v) {
  if (v == null || v === false) return '';
  if (Array.isArray(v)) return v.map(render).join('');
  if (typeof v === 'object' && typeof v.__raw === 'string') return v.__raw;
  return esc(String(v));
}
export const raw = (s) => ({ __raw: s });
export function esc(s) {
  return String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

export function fmtBytes(n, digits = 1) {
  if (!n || n < 0) return '0 B';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0;
  while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
  return `${n.toFixed(i === 0 ? 0 : n >= 100 ? 0 : digits)} ${u[i]}`;
}
export function fmtSpeed(bps) {
  return `${fmtBytes(bps)}/s`;
}
export function speedParts(bps) {
  const mb = bps / (1024 * 1024);
  if (mb >= 1) return [mb >= 100 ? mb.toFixed(0) : mb.toFixed(1), 'MB/s'];
  return [(bps / 1024).toFixed(0), 'KB/s'];
}
export function fmtDuration(ms) {
  if (!ms || ms < 0) return '';
  const s = Math.round(ms / 1000);
  const hh = Math.floor(s / 3600), mm = Math.floor((s % 3600) / 60);
  if (hh) return `${hh}h ${mm}m`;
  if (mm) return `${mm} min`;
  return `${s}s`;
}
export function fmtEta(sec) {
  if (!isFinite(sec) || sec <= 0) return '';
  if (sec < 60) return `${Math.ceil(sec)}s left`;
  const m = Math.floor(sec / 60), s = Math.round(sec % 60);
  if (m < 60) return `${m}:${String(s).padStart(2, '0')} left`;
  return `${Math.floor(m / 60)}h ${m % 60}m left`;
}
export function fmtAgo(t) {
  const d = (Date.now() - t) / 1000;
  if (d < 60) return 'just now';
  if (d < 3600) return `${Math.floor(d / 60)} min ago`;
  if (d < 86400) return `${Math.floor(d / 3600)} h ago`;
  const days = Math.floor(d / 86400);
  if (days < 30) return `${days} day${days > 1 ? 's' : ''} ago`;
  return new Date(t).toLocaleDateString();
}

const JUNK = /\b(2160p|1080p|720p|480p|4k|uhd|hdr10\+?|hdr|dv|dovi|dolby ?vision|atmos|ddp?5\.1|dd\+?|aac(2\.0)?|ac3|dts(-hd)?|truehd|x26[45]|h\.?26[45]|hevc|avc|10bit|8bit|web-?dl|webrip|bluray|blu-ray|brrip|bdrip|hdrip|dvdrip|remux|proper|repack|extended|yify|yts|rarbg|amzn|nf|dsnp|hmax|atvp|multi|subs?|esub)\b.*$/i;

/** "The.Matrix.1999.1080p.BluRay.x264.mkv" → { title: "The Matrix", year: "1999" } */
export function prettyTitle(name) {
  // camera clips: VID_20241105_183022, PXL_20241105_..., 20241105_183022 → "5 Nov 2024, 18:30"
  const cam = name.match(/^(?:VID|PXL|IMG|MOV|MVIMG|video|Screenrecorder|Screen_Recording)?[_-]?(20\d{2})(\d{2})(\d{2})[_-]?(\d{2})?(\d{2})?/i);
  if (cam && +cam[2] >= 1 && +cam[2] <= 12) {
    const d = new Date(+cam[1], +cam[2] - 1, +cam[3], +(cam[4] || 0), +(cam[5] || 0));
    const day = d.toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });
    return { title: cam[4] ? `${day}, ${cam[4]}:${cam[5] || '00'}` : day, year: '' };
  }
  let base = name.replace(/\.[a-z0-9]{2,5}$/i, '');
  base = base.replace(/[._]+/g, ' ').replace(/\s*\[[^\]]*\]\s*/g, ' ').replace(/\s+/g, ' ').trim();
  // The release year is the LAST year-like token ("Blade Runner 2049 (2017)" → 2017), not one inside the title.
  let year = '';
  const years = [...base.matchAll(/(?:^|[\s(])((?:19|20)\d{2})(?=[\s)]|$)/g)];
  const ym = years[years.length - 1];
  if (ym && ym.index > 0) {
    year = ym[1];
    base = base.slice(0, ym.index);
  }
  base = base.replace(JUNK, '').replace(/[-\s(]+$/, '').trim();
  return { title: base || name, year };
}

/** Badges from file name + metadata: 4K, HDR, Dolby Vision, Atmos, HEVC… */
export function mediaPills(item) {
  const n = (item.name || '').toLowerCase();
  const pills = [];
  const w = item.width || 0, hgt = item.height || 0;
  if (w >= 3800 || /2160p|\b4k\b|uhd/.test(n)) pills.push('4K');
  else if (w >= 1900 || /1080p/.test(n)) pills.push('HD');
  else if (w >= 1200 || /720p/.test(n)) pills.push('720p');
  if (/\b(dv|dovi|dolby.?vision)\b/.test(n)) pills.push('Dolby Vision');
  else if (/hdr/.test(n)) pills.push('HDR');
  if (/atmos/.test(n)) pills.push('Dolby Atmos');
  else if (/(^|[^0-9])5\.1([^0-9]|$)|ddp|dts|truehd/.test(n)) pills.push('5.1');
  if (/x265|hevc|h\.?265/.test(n)) pills.push('HEVC');
  if (!pills.length && hgt) pills.push(`${hgt}p`);
  return pills;
}

export function hue(str) {
  let x = 0;
  for (const c of str || '') x = (x * 31 + c.charCodeAt(0)) >>> 0;
  return 60 + (x % 120); // lime → emerald family
}
export function initials(name) {
  const parts = (name || '?').replace(/[^\p{L}\p{N} ]/gu, ' ').trim().split(/\s+/);
  return ((parts[0] || '?')[0] + (parts[1] ? parts[1][0] : '')).toUpperCase();
}

/** Average colour of an image URL, used to tint the ambient glow. */
export function averageColor(url) {
  return new Promise((resolve) => {
    const img = new Image();
    img.onload = () => {
      try {
        const c = document.createElement('canvas');
        c.width = 24; c.height = 14;
        const g = c.getContext('2d', { willReadFrequently: true });
        g.drawImage(img, 0, 0, 24, 14);
        const d = g.getImageData(0, 0, 24, 14).data;
        let r = 0, gg = 0, b = 0, n = 0;
        for (let i = 0; i < d.length; i += 4) {
          const mx = Math.max(d[i], d[i + 1], d[i + 2]), mn = Math.min(d[i], d[i + 1], d[i + 2]);
          const wgt = 1 + (mx - mn) / 40; // favour saturated pixels
          r += d[i] * wgt; gg += d[i + 1] * wgt; b += d[i + 2] * wgt; n += wgt;
        }
        resolve([r / n, gg / n, b / n].map(Math.round));
      } catch { resolve(null); }
    };
    img.onerror = () => resolve(null);
    img.src = url;
  });
}

// CRC-32 (IEEE), slicing-by-4. Must match java.util.zip.CRC32.
const T = (() => {
  const t = new Uint32Array(4 * 256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[i] = c >>> 0;
  }
  for (let i = 0; i < 256; i++) {
    t[256 + i] = (t[i] >>> 8) ^ t[t[i] & 0xff];
    t[512 + i] = (t[256 + i] >>> 8) ^ t[t[256 + i] & 0xff];
    t[768 + i] = (t[512 + i] >>> 8) ^ t[t[512 + i] & 0xff];
  }
  return t;
})();
export function crc32(u8) {
  let c = 0xffffffff, i = 0;
  const n = u8.length, end4 = n - (n % 4);
  for (; i < end4; i += 4) {
    c ^= u8[i] | (u8[i + 1] << 8) | (u8[i + 2] << 16) | (u8[i + 3] << 24);
    c = T[768 + (c & 0xff)] ^ T[512 + ((c >>> 8) & 0xff)] ^ T[256 + ((c >>> 16) & 0xff)] ^ T[(c >>> 24) & 0xff];
  }
  for (; i < n; i++) c = T[(c ^ u8[i]) & 0xff] ^ (c >>> 8);
  return ((c ^ 0xffffffff) >>> 0).toString(16);
}

export function debounce(fn, ms) {
  let t;
  return (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), ms); };
}

/** Copies text; works on plain-http LAN pages where navigator.clipboard is unavailable. */
export async function copyText(text) {
  if (window.BeamNative?.setClipboard) { window.BeamNative.setClipboard(text); return true; }
  try {
    if (window.isSecureContext && navigator.clipboard) { await navigator.clipboard.writeText(text); return true; }
  } catch { /* fall through */ }
  const ta = document.createElement('textarea');
  ta.value = text;
  ta.style.cssText = 'position:fixed;opacity:0;top:0;left:0';
  document.body.appendChild(ta);
  ta.select();
  let ok = false;
  try { ok = document.execCommand('copy'); } catch { ok = false; }
  ta.remove();
  return ok;
}
