// Full-screen video/audio player and photo viewer. Streams straight from the phone (no copy).
import { h, raw, esc, $, prettyTitle } from './util.js';
import { icon } from './icons.js';
import { api, state, fileUrl, emit, nativeSync } from './api.js';
import { setOpener, toast, toggleUpNext } from './ui.js';

let current = null;

export function initPlayer() {
  setOpener(open);
}

function close() {
  if (!current) return;
  current.cleanup?.();
  current.el.remove();
  current = null;
  document.body.style.overflow = '';
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
}

function shell(item, extraButtons = '') {
  const el = h`<div class="player" role="dialog" aria-label="${prettyTitle(item.name).title}">
    <div class="bar-top">
      <button class="btn btn-glass btn-icon btn-sm" data-act="close" aria-label="Close">${raw(icon('left'))}</button>
      <div class="t">${prettyTitle(item.name).title}</div>
      ${raw(extraButtons)}
      ${!state.host ? raw(`<button class="btn btn-glass btn-icon btn-sm" data-act="save" aria-label="Save to this computer" title="Save to this computer">${icon('download')}</button>`) : ''}
      <button class="btn btn-glass btn-icon btn-sm" data-act="fs" aria-label="Full screen">${raw(icon('expand'))}</button>
    </div>
  </div>`.firstElementChild;
  $('[data-act=close]', el).onclick = close;
  const save = $('[data-act=save]', el);
  if (save) save.onclick = () => emit('download', item);
  $('[data-act=fs]', el).onclick = () => {
    if (document.fullscreenElement) document.exitFullscreen();
    else el.requestFullscreen?.().catch(() => {});
  };
  // hide chrome when idle
  let idle;
  const wake = () => {
    el.classList.remove('idle');
    clearTimeout(idle);
    idle = setTimeout(() => el.classList.add('idle'), 2600);
  };
  el.addEventListener('pointermove', wake);
  el.addEventListener('click', wake);
  wake();
  return el;
}

function open(item) {
  close();
  if (item.kind === 'video') return playVideo(item);
  if (item.kind === 'audio') return playAudio(item);
  if (item.kind === 'image') return viewImage(item);
  if (!state.host) emit('download', item);
  else toast('info', prettyTitle(item.name).title, 'Open it from the Files app on your phone.');
}

function mount(item, el, cleanup) {
  document.getElementById('overlay').appendChild(el);
  document.body.style.overflow = 'hidden';
  const onKey = (e) => { if (e.key === 'Escape' && !document.fullscreenElement) close(); };
  document.addEventListener('keydown', onKey);
  current = { item, el, cleanup: () => { cleanup?.(); document.removeEventListener('keydown', onKey); } };
}

function playVideo(item) {
  const inUp = state.library?.upNext?.includes(item.id);
  const el = shell(item, `<button class="btn btn-glass btn-sm" data-act="upnext">${icon(inUp ? 'check' : 'plus')}${inUp ? 'In Up Next' : 'Up Next'}</button>`);
  $('[data-act=upnext]', el).onclick = (e) => toggleUpNext(item, e.currentTarget);
  const v = document.createElement('video');
  v.controls = true;
  v.autoplay = true;
  v.playsInline = true;
  v.preload = 'auto';
  v.src = fileUrl(item.id);
  el.prepend(v);

  const saved = state.library?.progress?.[item.id];
  let counted = false, lastSave = 0;
  v.addEventListener('loadedmetadata', () => {
    if (saved?.pos && saved.pos < v.duration - 10) v.currentTime = saved.pos;
  });
  v.addEventListener('play', () => {
    if (!counted) { counted = true; api(`plays/${encodeURIComponent(item.id)}`, { method: 'POST' }).catch(() => {}); }
  });
  const save = () => {
    if (!v.duration || !isFinite(v.duration)) return;
    const body = { pos: v.currentTime, dur: v.duration };
    if (state.library) {
      if (body.pos / body.dur > 0.95) delete state.library.progress[item.id];
      else if (body.pos > 5) state.library.progress[item.id] = { ...body, at: Date.now() };
    }
    api(`progress/${encodeURIComponent(item.id)}`, { method: 'PUT', body }).catch(() => {});
  };
  v.addEventListener('timeupdate', () => {
    if (Date.now() - lastSave > 5000) { lastSave = Date.now(); save(); }
  });
  v.addEventListener('pause', save);
  v.addEventListener('ended', () => {
    save();
    const next = (state.library?.upNext || []).map((id) => state.library.byId.get(id)).find((x) => x && x.id !== item.id && x.kind === 'video');
    if (next) {
      toast('info', 'Up Next', prettyTitle(next.name).title);
      setTimeout(() => { if (current?.item === item) open(next); }, 2500);
    }
  });
  v.addEventListener('error', () => {
    toast('err', 'This video can’t play in the browser', 'The format or codec isn’t supported here. Save it and open it in VLC instead.');
  });
  mount(item, el, () => { save(); v.pause(); v.removeAttribute('src'); v.load(); nativeSync('keepScreenOn', false); });
  nativeSync('keepScreenOn', true);
}

function playAudio(item) {
  const el = shell(item);
  const stage = h`<div class="audio-stage">
    <div class="audio-art">${raw(icon('music'))}</div>
    <div><div class="h2">${prettyTitle(item.name).title}</div><div class="muted" style="margin-top:6px">${esc(item.relPath || 'On your phone')}</div></div>
    <audio controls autoplay src="${fileUrl(item.id)}"></audio>
  </div>`.firstElementChild;
  el.prepend(stage);
  mount(item, el, () => $('audio', stage).pause());
}

function viewImage(item) {
  let images = (state.library?.items || []).filter((x) => x.kind === 'image');
  if (!images.some((x) => x.id === item.id)) images = [item]; // opened from Files: not in the library
  let idx = Math.max(0, images.findIndex((x) => x.id === item.id));
  const el = shell(item);
  const img = document.createElement('img');
  img.className = 'viewer-img';
  img.alt = '';
  el.prepend(img);
  const nav = h`<div class="nav">
    <button class="btn btn-glass btn-icon" data-d="-1" aria-label="Previous">${raw(icon('left'))}</button>
    <button class="btn btn-glass btn-icon" data-d="1" aria-label="Next">${raw(icon('right'))}</button>
  </div>`.firstElementChild;
  el.appendChild(nav);
  const show = () => {
    const it = images[idx] || item;
    img.src = fileUrl(it.id);
    $('.t', el).textContent = prettyTitle(it.name).title;
    current && (current.item = it);
  };
  nav.addEventListener('click', (e) => {
    const b = e.target.closest('[data-d]');
    if (!b) return;
    idx = (idx + +b.dataset.d + images.length) % images.length;
    show();
  });
  const onKey = (e) => {
    if (e.key === 'ArrowRight') { idx = (idx + 1) % images.length; show(); }
    if (e.key === 'ArrowLeft') { idx = (idx - 1 + images.length) % images.length; show(); }
  };
  document.addEventListener('keydown', onKey);
  // swipe on touch screens
  let sx = null;
  el.addEventListener('touchstart', (e) => { sx = e.touches[0].clientX; }, { passive: true });
  el.addEventListener('touchend', (e) => {
    if (sx == null) return;
    const dx = e.changedTouches[0].clientX - sx;
    if (Math.abs(dx) > 50) { idx = (idx + (dx < 0 ? 1 : -1) + images.length) % images.length; show(); }
    sx = null;
  });
  if (images.length < 2) nav.remove();
  mount(item, el, () => document.removeEventListener('keydown', onKey));
  show();
}
