// Boot, auth, router and the floating tab bar.
import { $, esc, prettyTitle } from './util.js';
import { icon } from './icons.js';
import { api, state, on, connectEvents, loadLibrary, nativeSync } from './api.js';
import { toast, avatar } from './ui.js';
import { initPlayer } from './player.js';
import { initTransfers } from './transfers.js';
import { homeView, libraryView, searchView } from './views/browse.js';
import { sendView, rememberClip } from './views/send.js';
import { activityView } from './views/activity.js';
import { connectView } from './views/connect.js';
import { pairView } from './views/pair.js';
import { filesView } from './views/files.js';
import { copyText } from './util.js';
import './devshim.js';

const view = $('#view');
const ROUTES = { home: homeView, library: libraryView, files: filesView, send: sendView, activity: activityView, search: searchView, connect: connectView };
const TABS = {
  guest: [['home', 'Home', 'home'], ['library', 'Library', 'grid'], ['files', 'Files', 'folder'], ['send', 'Send', 'send'], ['activity', 'Activity', 'activity'], ['search', 'Search', 'search']],
  host: [['home', 'Home', 'home'], ['library', 'Library', 'grid'], ['send', 'Send', 'send'], ['activity', 'Activity', 'activity'], ['connect', 'Connect', 'link']],
};

let cleanup = null;
let started = false;

// Fast mode: phones and touch screens skip live blur. Override with localStorage 'xbeam.fx' = 'full' | 'fast'.
export function applyFx() {
  const pref = localStorage.getItem('xbeam.fx');
  state.lite = pref ? pref === 'fast' : state.host || matchMedia('(hover: none)').matches;
  document.documentElement.classList.toggle('lite', state.lite);
}

// Home, Library and Search stay alive between tab switches, so going back is instant
// and keeps your scroll position. They rebuild only when the library changed.
const KEEP = new Set(['home', 'library', 'search']);
const kept = new Map(); // key -> { node, params, scroll, stale }
let currentKey = null;

async function boot() {
  state.host = typeof window.BeamNative?.token === 'function';
  applyFx();
  try {
    if (state.host) await api('auth/claim', { method: 'POST', body: { token: window.BeamNative.token() } });
    state.info = await api('info');
  } catch (e) {
    view.innerHTML = `<div class="pairing"><div class="aurora"></div><div class="pair-card glass"><h1 class="h1" style="font-size:34px">Can’t reach the phone</h1><p class="sub" style="margin:14px auto 22px">Make sure X Beam is open on the phone and both devices are on the same Wi-Fi or hotspot.</p><button class="btn btn-primary" onclick="location.reload()">Try again</button></div></div>`;
    return;
  }
  if (!state.info.authed) {
    pairView(view, async () => { state.info = await api('info'); start(); });
    return;
  }
  start();
}

function start() {
  if (started) { route(); return; }
  started = true;
  const tabs = TABS[state.host ? 'host' : 'guest'];
  const bar = $('#tabbar');
  bar.insertAdjacentHTML('beforeend', tabs.map(([k, l, ic]) => `<a class="tab" href="#/${k}" data-k="${k}">${icon(ic)}<span class="lbl">${l}</span></a>`).join(''));
  $('#topbar').hidden = false;
  const name = state.host ? (nativeSync('deviceName') || 'This phone') : state.info.name;
  $('#peerAvatar').outerHTML = avatar(state.host ? 'X Beam' : name);
  $('#peer').title = state.host ? 'Sharing' : `Connected to ${name}`;
  document.title = state.host ? 'X Beam' : `X Beam · ${name}`;

  initPlayer();
  initTransfers();
  connectEvents();
  loadLibrary().catch(() => {});

  on('connection', (up) => $('#peerDot').classList.toggle('on', up));
  on('unauthorized', () => { if (!state.host) location.reload(); });
  on('clipboard', (c) => {
    rememberClip(c);
    const mine = (c.from === 'phone') === state.host;
    if (mine) return;
    if (state.host) toast('clip', 'Copied from your laptop', c.text.slice(0, 90));
    else toast('clip', 'Clipboard from phone', c.text.slice(0, 90), [{ label: 'Copy', run: async () => { if (await copyText(c.text)) toast('ok', 'Copied'); } }]);
  });
  on('received', (d) => { if (state.host) toast('recv', 'Received from laptop', prettyTitle(d.item.name).title); });
  on('paired', (d) => toast('ok', 'Laptop paired', d.name));
  on('library', () => { for (const k of kept.values()) k.stale = true; });
  on('library', (d) => {
    if (!state.host && d?.why === 'outbox') toast('recv', 'New from your phone', 'Ready in Send → Sent from your phone', [{ label: 'Open', run: () => { location.hash = '#/send'; } }]);
  });

  window.addEventListener('hashchange', route);
  window.addEventListener('resize', moveGlow);
  window.addEventListener('scroll', () => {
    document.getElementById('topbar').style.setProperty('--topfade', Math.min(1, window.scrollY / 120));
  }, { passive: true });
  route();
}

async function route() {
  const hash = location.hash.replace(/^#\/?/, '');
  const [name, qs] = hash.split('?');
  const key = ROUTES[name] && (name !== 'connect' || state.host) && (name !== 'search' || !state.host) ? name : 'home';
  if (cleanup) { try { cleanup(); } catch { /* ignore */ } cleanup = null; }
  // remember where we were on the tab we're leaving
  if (currentKey && kept.has(currentKey)) kept.get(currentKey).scroll = window.scrollY;
  currentKey = key;
  document.querySelectorAll('.tab').forEach((t) => t.classList.toggle('active', t.dataset.k === key));
  moveGlow();
  const params = qs || '';
  const k = kept.get(key);
  if (KEEP.has(key) && k && !k.stale && k.params === params) {
    // instant: re-attach the page we already built, no animation, same scroll position
    k.node.style.animation = 'none';
    view.replaceChildren(k.node);
    window.scrollTo(0, k.scroll || 0);
    view.focus({ preventScroll: true });
    return;
  }
  window.scrollTo(0, 0);
  try {
    const r = await ROUTES[key](view, new URLSearchParams(params));
    if (typeof r === 'function') cleanup = r;
    if (KEEP.has(key) && currentKey === key && view.firstElementChild) {
      kept.set(key, { node: view.firstElementChild, params, scroll: 0, stale: false });
    }
  } catch (e) {
    console.error(e);
    view.innerHTML = `<div class="page"><div class="glass panel"><h2 class="h2">Something went wrong</h2><p class="sub">${esc(e.message)}</p><button class="btn btn-glass btn-sm" onclick="location.reload()" style="margin-top:14px">Reload</button></div></div>`;
  }
  view.focus({ preventScroll: true });
}

function moveGlow() {
  const active = document.querySelector('.tab.active');
  const glow = $('#tabGlow');
  if (!active) { glow.style.opacity = 0; return; }
  requestAnimationFrame(() => {
    glow.style.opacity = 1;
    glow.style.width = `${active.offsetWidth}px`;
    glow.style.transform = `translateX(${active.offsetLeft}px)`;
  });
}

// Android back button: close overlays first, then step back through tabs.
window.__beamBack = () => {
  const ov = document.getElementById('overlay');
  if (ov.children.length) {
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    if (ov.children.length) ov.replaceChildren();
    document.body.style.overflow = '';
    return true;
  }
  if (location.hash && !/^#\/?(home)?$/.test(location.hash)) { location.hash = '#/home'; return true; }
  return false;
};

boot();
