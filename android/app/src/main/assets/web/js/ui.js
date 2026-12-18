// Shared cinematic components: cards with tilt, swimlanes, hero carousel, toasts, sheets.
import { h, raw, esc, $, $$, fmtBytes, fmtDuration, fmtAgo, prettyTitle, mediaPills, averageColor, hue, initials } from './util.js';
import { icon, kindIcon } from './icons.js';
import { api, state, thumbUrl, fileUrl, emit } from './api.js';

// ---------------- 3D tilt + specular highlight (mouse only) ----------------

let tiltCard = null;
document.addEventListener('pointermove', (e) => {
  if (e.pointerType !== 'mouse') return;
  const card = e.target.closest?.('.card');
  if (card !== tiltCard) {
    if (tiltCard) resetTilt(tiltCard);
    tiltCard = card;
  }
  if (!card) return;
  const r = card.getBoundingClientRect();
  const x = (e.clientX - r.left) / r.width, y = (e.clientY - r.top) / r.height;
  card.style.setProperty('--ry', `${(x - 0.5) * 9}deg`);
  card.style.setProperty('--rx', `${(0.5 - y) * 7}deg`);
  card.style.setProperty('--mx', `${x * 100}%`);
  card.style.setProperty('--my', `${y * 100}%`);
}, { passive: true });
document.addEventListener('pointerleave', () => { if (tiltCard) resetTilt(tiltCard); tiltCard = null; });
function resetTilt(c) {
  c.style.setProperty('--rx', '0deg');
  c.style.setProperty('--ry', '0deg');
}

// ---------------- cards ----------------

export function itemInfo(item) {
  const parts = [];
  if (item.kind === 'video' && item.durationMs) parts.push(fmtDuration(item.durationMs));
  parts.push(fmtBytes(item.size));
  return parts.join(' · ');
}

function artFor(item, w, hgt) {
  if (item.kind === 'video' || item.kind === 'image') {
    return `<img class="art" loading="lazy" decoding="async" alt="" data-kind="${item.kind}" data-name="${esc(item.name)}" src="${thumbUrl(item.id, w, hgt)}">`;
  }
  return emptyArt(item.kind, item.name);
}
function emptyArt(kind, name) {
  return `<div class="art empty" style="--art-bg:linear-gradient(135deg,hsl(${hue(name)} 40% 14%),#0b0d0a)">${kindIcon(kind)}</div>`;
}
// Broken thumbnails become a tinted placeholder.
document.addEventListener('error', (e) => {
  const t = e.target;
  if (t instanceof HTMLImageElement && t.classList.contains('art') && t.dataset.kind) {
    t.outerHTML = t.dataset.poster ? typoPoster(t.dataset.name || '') : emptyArt(t.dataset.kind, t.dataset.name || '');
  }
}, true);

// ---------------- video poster template ----------------

// The film's own colour, sampled once from its frame and remembered.
const TONES_KEY = 'xbeam.tones';
let tones = {};
try { tones = JSON.parse(localStorage.getItem(TONES_KEY) || '{}'); } catch { tones = {}; }
let toneSave;
const sampler = document.createElement('canvas');
sampler.width = 16; sampler.height = 9;
const sctx = sampler.getContext('2d', { willReadFrequently: true });
function sampleTone(img) {
  try {
    sctx.drawImage(img, 0, 0, 16, 9);
    const d = sctx.getImageData(0, 0, 16, 9).data;
    let r = 0, g = 0, b = 0, n = 0;
    for (let i = 0; i < d.length; i += 4) {
      const mx = Math.max(d[i], d[i + 1], d[i + 2]), mn = Math.min(d[i], d[i + 1], d[i + 2]);
      const w = 0.2 + (mx - mn) / 255 * 3 + (mx > 30 ? 0.5 : 0); // favour vivid, non-black pixels
      r += d[i] * w; g += d[i + 1] * w; b += d[i + 2] * w; n += w;
    }
    // lift to a usable grading colour
    let c = [r / n, g / n, b / n];
    const m = Math.max(...c, 1);
    c = c.map((x) => Math.round(Math.min(255, (x / m) * 200)));
    return c.join(', ');
  } catch { return null; }
}
document.addEventListener('load', (e) => {
  const img = e.target;
  if (!(img instanceof HTMLImageElement) || !img.dataset.tone) return;
  const id = img.dataset.tone;
  if (tones[id]) return;
  const t = sampleTone(img);
  if (!t) return;
  tones[id] = t;
  img.closest('.vcard')?.style.setProperty('--tone', t);
  clearTimeout(toneSave);
  toneSave = setTimeout(() => {
    const keys = Object.keys(tones);
    if (keys.length > 600) keys.slice(0, keys.length - 600).forEach((k) => delete tones[k]);
    try { localStorage.setItem(TONES_KEY, JSON.stringify(tones)); } catch { /* full */ }
  }, 800);
}, true);

function hashTone(name) {
  const hh = hue(name);
  // HSL → RGB in the lime/emerald/teal family
  const s = 0.75, l = 0.42, k = (n) => (n + hh / 30) % 12, a = s * Math.min(l, 1 - l);
  const f = (n) => Math.round(255 * (l - a * Math.max(-1, Math.min(k(n) - 3, 9 - k(n), 1))));
  return `${f(0)}, ${f(8)}, ${f(4)}`;
}

function videoCard(item, { variant, progress, sub, badge, onOpen }) {
  const { title, year } = prettyTitle(item.name);
  const pills = mediaPills(item);
  const tone = tones[item.id] || hashTone(item.name);
  const dims = state.lite ? { wide: [480, 270], poster: [300, 450], square: [320, 320] }[variant] : { wide: [640, 360], poster: [360, 540], square: [400, 400] }[variant];
  // posters: shrink for long titles and for single long words so they never break mid-word
  const longest = Math.max(...title.split(/\s+/).map((w) => w.length));
  const size = title.length <= 9 && longest <= 8 ? 's' : title.length > 26 || longest > 9 ? 'l' : '';
  const initial = (title.match(/[\p{L}\p{N}]/u) || ['X'])[0].toUpperCase();
  const kicker = [year, variant === 'wide' && item.durationMs ? fmtDuration(item.durationMs) : ''].filter(Boolean).join(' · ');
  const info = sub ?? (variant === 'wide' ? fmtBytes(item.size) : item.durationMs ? fmtDuration(item.durationMs) : '');
  const el = h`<button class="card vcard ${variant} ${progress != null ? 'has-progress' : ''}" data-id="${item.id}" aria-label="${title}" style="--tone:${tone}">
    <img class="art" loading="lazy" decoding="async" alt="" data-kind="video" data-poster="1" data-tone="${item.id}" data-name="${item.name}" src="${thumbUrl(item.id, dims[0], dims[1])}">
    <div class="tone"></div>
    <div class="grade"></div>
    ${badge ? raw(`<div class="badge">${badge}</div>`) : ''}
    <div class="play-glyph">${raw(icon('play'))}</div>
    <div class="vmeta">
      ${kicker ? raw(`<div class="vkicker"><i></i>${esc(kicker)}</div>`) : ''}
      <div class="vtitle ${size}">${title}</div>
      <div class="vpills">${pills.slice(0, variant === 'poster' ? 2 : 3).map((p, i) => raw(`<b class="${i === 0 && p === '4K' ? 'hl' : ''}">${esc(p)}</b>`))}${info ? raw(`<span>${esc(info)}</span>`) : ''}</div>
    </div>
    ${progress != null ? raw(`<div class="progress"><i style="width:${Math.max(3, Math.min(100, progress * 100))}%"></i></div>`) : ''}
  </button>`.firstElementChild;
  el.dataset.initial = initial;
  el.addEventListener('click', () => (onOpen ? onOpen(item) : openItem(item)));
  return el;
}

function typoPoster(name) {
  const t = prettyTitle(name).title;
  const initial = (t.match(/[\p{L}\p{N}]/u) || ['X'])[0].toUpperCase();
  return `<div class="art typo"><span class="glyph">${esc(initial)}</span></div>`;
}

/** variant: wide (16:9), poster (2:3), square */
export function card(item, { variant = 'wide', progress, label, sub, badge, onOpen } = {}) {
  if (item.kind === 'video' && variant !== 'square' && label == null) return videoCard(item, { variant, progress, sub, badge, onOpen });
  const dims = state.lite
    ? { wide: [480, 270], poster: [300, 450], square: [320, 320] }[variant]
    : { wide: [640, 360], poster: [360, 540], square: [400, 400] }[variant];
  const title = label ?? prettyTitle(item.name).title;
  const frag = h`<button class="card ${variant} ${progress != null ? 'has-progress' : ''}" data-id="${item.id}" aria-label="${title}">
    ${raw(artFor(item, dims[0], dims[1]))}
    <div class="shade"></div>
    ${badge ? raw(`<div class="badge">${badge}</div>`) : ''}
    ${item.kind === 'video' || item.kind === 'audio' ? raw(`<div class="play-glyph">${icon('play')}</div>`) : ''}
    ${variant !== 'poster' ? raw(`<div class="meta"><div class="title">${esc(title)}</div><div class="info">${esc(sub ?? itemInfo(item))}</div></div>`) : ''}
    ${progress != null ? raw(`<div class="progress"><i style="width:${Math.max(3, Math.min(100, progress * 100))}%"></i></div>`) : ''}
  </button>`;
  const el = frag.firstElementChild;
  el.addEventListener('click', () => (onOpen ? onOpen(item) : openItem(item)));
  return el;
}

export function rankCard(item, n) {
  const wrap = document.createElement('div');
  wrap.className = 'rank';
  wrap.innerHTML = `<span class="rank-num">${n}</span>`;
  wrap.appendChild(card(item, { variant: 'poster' }));
  return wrap;
}

export function collectionCard({ title, kicker, cover, tint, href, count }) {
  const el = h`<a class="card collection" href="${href}">
    ${cover ? raw(`<img class="art" loading="lazy" alt="" src="${thumbUrl(cover.id, 800, 450)}" onerror="this.remove()">`) : ''}
    <div class="art empty" style="z-index:-1;--art-bg:${tint}"></div>
    <div class="tint" style="--tint:${tint}"></div>
    <div class="shade"></div>
    <div class="meta"><div class="kicker">${kicker}</div><div class="title">${title}</div><div class="info">${count}</div></div>
  </a>`.firstElementChild;
  return el;
}

export function lane(title, nodes, { link, linkText = 'See all' } = {}) {
  if (!nodes.length) return document.createDocumentFragment();
  const sec = h`<section class="lane">
    <div class="lane-head"><h2 class="h2">${title}</h2>${link ? raw(`<a href="${link}">${esc(linkText)}</a>`) : ''}</div>
    <button class="lane-arrow l glass" aria-label="Scroll left">${raw(icon('left'))}</button>
    <div class="lane-scroller"></div>
    <button class="lane-arrow r glass" aria-label="Scroll right">${raw(icon('right'))}</button>
  </section>`.firstElementChild;
  const sc = $('.lane-scroller', sec);
  nodes.forEach((n) => sc.appendChild(n));
  $('.lane-arrow.l', sec).onclick = () => sc.scrollBy({ left: -sc.clientWidth * 0.8, behavior: 'smooth' });
  $('.lane-arrow.r', sec).onclick = () => sc.scrollBy({ left: sc.clientWidth * 0.8, behavior: 'smooth' });
  return sec;
}

// ---------------- hero carousel ----------------

let heroTimer = null;
export function hero(items, { emptyCta } = {}) {
  clearInterval(heroTimer);
  const el = document.createElement('section');
  el.className = 'hero';
  if (!items.length) {
    el.innerHTML = `<div class="hero-slide on"><div class="hero-art placeholder"></div></div>
      <div class="hero-content">
        <div class="eyebrow hero-eyebrow">Phone ⇄ laptop · no cable</div>
        <h1 class="hero-title">Beam anything.<br><em>Instantly.</em></h1>
        <p class="hero-synopsis">Movies, photos, folders and clipboard fly across your Wi-Fi or the phone's own hotspot. No internet, no data bundle, no size limit.</p>
        <div class="row-actions" id="heroCta"></div>
      </div>`;
    if (emptyCta) $('#heroCta', el).appendChild(emptyCta);
    setAmbient(null);
    return el;
  }
  items.forEach((item, i) => {
    const { title, year } = prettyTitle(item.name);
    const pills = mediaPills(item);
    const prog = state.library?.progress?.[item.id];
    const inUpNext = state.library?.upNext?.includes(item.id);
    const synopsis = [
      item.source === 'received' || state.library?.received?.includes(item.id) ? 'Beamed from your laptop' : 'On your phone',
      item.relPath ? item.relPath : '',
      `added ${fmtAgo(item.addedAt)}`,
    ].filter(Boolean).join(' · ');
    const slide = h`<div class="hero-slide ${i === 0 ? 'on' : ''}" data-i="${i}">
      <div class="hero-art" style="background-image:url('${state.lite ? thumbUrl(item.id, 1280, 720) : thumbUrl(item.id, 1600, 900)}'),var(--ph)"></div>
      <div class="hero-content">
        <div class="eyebrow hero-eyebrow">${prog ? 'Continue watching' : i === 0 ? 'Newest on your phone' : 'Featured'}</div>
        <h1 class="hero-title">${title}</h1>
        <p class="hero-synopsis">${synopsis}.</p>
        <div class="pills">
          ${pills.map((p) => raw(`<span class="pill">${esc(p)}</span>`))}
          ${year ? raw(`<span class="pill outline">${year}</span>`) : ''}
          ${item.durationMs ? raw(`<span class="pill outline">${fmtDuration(item.durationMs)}</span>`) : ''}
          <span class="pill outline">${fmtBytes(item.size)}</span>
        </div>
        <div class="row-actions">
          <button class="btn btn-primary" data-act="play">${raw(icon('play'))}${prog ? 'Resume' : 'Play'}</button>
          <button class="btn btn-glass" data-act="upnext">${raw(icon(inUpNext ? 'check' : 'plus'))}${inUpNext ? 'In Up Next' : 'Up Next'}</button>
          ${!state.host ? raw(`<button class="btn btn-glass btn-icon" data-act="save" title="Save to this computer" aria-label="Save to this computer">${icon('download')}</button>`) : ''}
        </div>
      </div>
    </div>`.firstElementChild;
    $('[data-act=play]', slide).onclick = () => openItem(item);
    $('[data-act=upnext]', slide).onclick = (e) => toggleUpNext(item, e.currentTarget);
    const save = $('[data-act=save]', slide);
    if (save) save.onclick = () => emit('download', item);
    el.appendChild(slide);
  });
  if (items.length > 1) {
    const dots = h`<div class="hero-dots glass">${items.map((_, i) => raw(`<button class="hero-dot ${i === 0 ? 'on' : ''}" data-i="${i}" aria-label="Slide ${i + 1}"></button>`))}</div>`.firstElementChild;
    el.appendChild(dots);
    let cur = 0, paused = false;
    const show = (n) => {
      cur = (n + items.length) % items.length;
      $$('.hero-slide', el).forEach((s, i) => s.classList.toggle('on', i === cur));
      $$('.hero-dot', el).forEach((d, i) => d.classList.toggle('on', i === cur));
      setAmbient(items[cur]);
    };
    dots.addEventListener('click', (e) => { const b = e.target.closest('.hero-dot'); if (b) show(+b.dataset.i); });
    el.addEventListener('pointerenter', () => { paused = true; });
    el.addEventListener('pointerleave', () => { paused = false; });
    heroTimer = setInterval(() => { if (!paused && document.body.contains(el) && !document.hidden) show(cur + 1); }, 8000);
  }
  setAmbient(items[0]);
  return el;
}

/** The artwork provides the colour: tint the page glow from the current hero image. */
export async function setAmbient(item) {
  const amb = document.getElementById('ambient');
  if (!item) { amb.style.setProperty('--ambient', 'rgba(200,255,0,0.10)'); return; }
  const c = await averageColor(thumbUrl(item.id, 160, 90));
  if (c) amb.style.setProperty('--ambient', `rgba(${c[0]},${c[1]},${c[2]},0.32)`);
}

export async function toggleUpNext(item, btn) {
  const on = !state.library?.upNext?.includes(item.id);
  try {
    const r = await api('upnext', { method: 'POST', body: { id: item.id, on } });
    if (state.library) state.library.upNext = r.upNext;
    if (btn) btn.innerHTML = `${icon(on ? 'check' : 'plus')}${on ? 'In Up Next' : 'Up Next'}`;
    toast(on ? 'ok' : 'info', on ? 'Added to Up Next' : 'Removed from Up Next', prettyTitle(item.name).title);
  } catch (e) {
    toast('err', 'Couldn’t update Up Next', e.message);
  }
}

// opened by player.js; set lazily to avoid an import cycle
let opener = null;
export function setOpener(fn) { opener = fn; }
export function openItem(item) {
  if (opener) opener(item);
}

// ---------------- toasts, burst, sheet ----------------

export function toast(type, title, body = '', actions = []) {
  const box = document.getElementById('toasts');
  const ic = { ok: 'check', err: 'alert', info: 'info', clip: 'clipboard', recv: 'download' }[type] || 'info';
  const el = h`<div class="toast glass ${type}" role="status">
    <div class="ticon">${raw(icon(ic))}</div>
    <div class="tbody"><b>${title}</b>${body ? raw(`<span>${esc(body)}</span>`) : ''}</div>
  </div>`.firstElementChild;
  for (const a of actions) {
    const b = document.createElement('button');
    b.className = 'btn btn-sm btn-glass';
    b.textContent = a.label;
    b.onclick = () => { a.run(); close(); };
    el.appendChild(b);
  }
  box.appendChild(el);
  const close = () => { el.classList.add('out'); setTimeout(() => el.remove(), 350); };
  setTimeout(close, actions.length ? 9000 : 4200);
  while (box.children.length > 4) box.firstElementChild.remove();
  return close;
}

export function burst() {
  const el = document.createElement('div');
  el.className = 'burst';
  let sparks = '';
  for (let i = 0; i < 14; i++) {
    const a = (i / 14) * Math.PI * 2, d = 110 + Math.random() * 70;
    sparks += `<i class="spark" style="--dx:${Math.cos(a) * d}px;--dy:${Math.sin(a) * d}px;animation-delay:${0.12 + Math.random() * 0.1}s;${i % 3 === 0 ? 'background:#2ee59d' : ''}"></i>`;
  }
  el.innerHTML = `<div class="ripple"></div>${sparks}<div class="core">${icon('check')}</div>`;
  document.body.appendChild(el);
  setTimeout(() => el.remove(), 1500);
}

export function sheet(content) {
  const wrap = document.createElement('div');
  wrap.className = 'sheet-wrap';
  const box = document.createElement('div');
  box.className = 'sheet glass';
  box.appendChild(content);
  wrap.appendChild(box);
  const close = () => { wrap.remove(); document.removeEventListener('keydown', onKey); };
  const onKey = (e) => { if (e.key === 'Escape') close(); };
  wrap.addEventListener('click', (e) => { if (e.target === wrap) close(); });
  document.addEventListener('keydown', onKey);
  document.getElementById('overlay').appendChild(wrap);
  return close;
}

export function ring(p, cls = '') {
  return `<div class="ring ${cls}" style="--p:${Math.round(p * 100)}">${cls ? '' : `<span>${Math.round(p * 100)}</span>`}</div>`;
}

export function avatar(name, cls = '') {
  return `<span class="avatar ${cls}" style="--h:${hue(name)}">${esc(initials(name))}</span>`;
}

export function pageHead(eyebrow, title, sub = '', right = '') {
  return h`<div class="page-head"><div><div class="eyebrow">${eyebrow}</div><h1 class="h1">${title}</h1>${sub ? raw(`<p class="sub">${esc(sub)}</p>`) : ''}</div>${raw(right)}</div>`;
}

export { fileUrl };
