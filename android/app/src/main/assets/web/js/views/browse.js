// Home, Library and Search.
import { h, raw, $, $$, prettyTitle, fmtDuration, debounce } from '../util.js';
import { icon } from '../icons.js';
import { state, loadLibrary, on } from '../api.js';
import { hero, lane, card, rankCard, collectionCard, pageHead } from '../ui.js';
import { downloadAll } from '../transfers.js';

const KINDS = [
  ['all', 'All'], ['video', 'Movies'], ['image', 'Photos'], ['audio', 'Music'],
  ['received', 'From laptop'], ['outbox', 'Outbox'], ['file', 'Files'],
];

function filterKind(lib, kind) {
  const items = lib.items;
  if (kind === 'all') return items.filter((x) => x.source !== 'outbox' || !state.host);
  if (kind === 'received') {
    const set = new Set(lib.received || []);
    return items.filter((x) => set.has(x.id));
  }
  if (kind === 'outbox') return items.filter((x) => x.source === 'outbox');
  return items.filter((x) => x.kind === kind);
}

// ---------------------------------------------------------------- Home

export async function homeView(root) {
  const lib = await loadLibrary();
  const page = document.createElement('div');
  page.className = 'page flush';
  const items = lib.items;
  const videos = items.filter((x) => x.kind === 'video');

  // hero: in-progress first, then newest
  const progIds = Object.entries(lib.progress || {}).sort((a, b) => b[1].at - a[1].at).map(([id]) => id);
  const heroItems = [...progIds.map((id) => lib.byId.get(id)).filter((x) => x?.kind === 'video'), ...videos]
    .filter((x, i, a) => a.indexOf(x) === i).slice(0, 5);
  const cta = h`<div class="row-actions">
    ${state.host
      ? raw(`<a class="btn btn-primary" href="#/connect">${icon('link')}Connect a laptop</a><a class="btn btn-glass" href="#/send">${icon('send')}Send to laptop</a>`)
      : raw(`<a class="btn btn-primary" href="#/send">${icon('upload')}Send files</a><a class="btn btn-glass" href="#/library">${icon('grid')}Browse phone</a>`)}
  </div>`;
  page.appendChild(hero(heroItems, { emptyCta: cta }));

  // Continue Watching
  const cont = progIds.map((id) => [lib.byId.get(id), lib.progress[id]]).filter(([x]) => x)
    .map(([x, p]) => card(x, { progress: p.pos / p.dur, sub: `${fmtDuration((p.dur - p.pos) * 1000)} left` }));
  page.appendChild(lane('Continue Watching', cont));

  // Up Next
  const up = (lib.upNext || []).map((id) => lib.byId.get(id)).filter(Boolean).map((x) => card(x));
  page.appendChild(lane('Up Next', up));

  // Outbox
  const outbox = items.filter((x) => x.source === 'outbox');
  if (outbox.length) {
    page.appendChild(lane(state.host ? 'Waiting for your laptop' : 'Sent from your phone',
      outbox.map((x) => card(x, { badge: `<span class="pill lime">${state.host ? 'Outbox' : 'New'}</span>` })),
      { link: '#/library?kind=outbox' }));
  }

  // Top Charts: most played, then biggest
  const plays = lib.plays || {};
  const top = [...videos].sort((a, b) => (plays[b.id] || 0) - (plays[a.id] || 0) || b.size - a.size).slice(0, 10);
  page.appendChild(lane('Top Charts', top.map((x, i) => rankCard(x, i + 1)), { link: '#/library?kind=video&sort=plays' }));

  // From laptop
  const recv = (lib.received || []).map((id) => lib.byId.get(id)).filter(Boolean).slice(0, 20);
  page.appendChild(lane(state.host ? 'Beamed from your laptop' : 'Recently beamed to phone', recv.map((x) => card(x)), { link: '#/library?kind=received' }));

  // Featured Collections
  const by = (k) => filterKind(lib, k);
  const coll = [
    ['video', 'Collection', 'Movies & Videos', 'linear-gradient(135deg,rgba(200,255,0,.55),rgba(46,229,157,.25))'],
    ['image', 'Collection', 'Photos', 'linear-gradient(135deg,rgba(46,229,157,.55),rgba(0,0,0,.2))'],
    ['received', 'Beamed', 'From your laptop', 'linear-gradient(135deg,rgba(228,255,107,.5),rgba(20,20,20,.3))'],
    ['audio', 'Collection', 'Music', 'linear-gradient(135deg,rgba(120,255,180,.45),rgba(0,0,0,.2))'],
    ['outbox', 'Ready to send', 'Outbox', 'linear-gradient(135deg,rgba(255,255,255,.3),rgba(200,255,0,.25))'],
  ].map(([k, kicker, title, tint]) => {
    const list = by(k);
    if (!list.length) return null;
    const cover = list.find((x) => x.kind === 'video' || x.kind === 'image');
    return collectionCard({ title, kicker, tint, cover, href: `#/library?kind=${k}`, count: `${list.length} item${list.length > 1 ? 's' : ''}` });
  }).filter(Boolean);
  page.appendChild(lane('Featured Collections', coll));

  const photos = items.filter((x) => x.kind === 'image').slice(0, 24);
  page.appendChild(lane('Photos', photos.map((x) => card(x, { variant: 'square' })), { link: '#/library?kind=image' }));

  root.replaceChildren(page);
  const sig = signature(lib);
  const off = on('library', (d) => {
    if (!document.body.contains(page)) { off(); return; }
    if (signature(d) === sig) return; // nothing visible changed: don't rebuild under the user's finger
    off();
    const y = window.scrollY;
    homeView(root).then(() => window.scrollTo(0, y));
  });
}

function signature(lib) {
  return [lib.items.length, lib.items[0]?.id, (lib.upNext || []).join(), Object.keys(lib.progress || {}).join(), (lib.received || []).slice(0, 5).join()].join('|');
}

// ---------------------------------------------------------------- Library

export async function libraryView(root, params) {
  const lib = await loadLibrary();
  let kind = params.get('kind') || 'all';
  let sort = params.get('sort') || 'new';
  let q = '';
  const page = document.createElement('div');
  page.className = 'page';
  page.appendChild(pageHead('Library', 'Everything on your phone', '', ''));
  const bar = h`<div class="between" style="flex-wrap:wrap;margin-bottom:22px">
    <div class="segmented glass">${KINDS.map(([k, l]) => raw(`<button data-k="${k}" class="${k === kind ? 'on' : ''}">${l}</button>`))}</div>
    <div class="row-actions">
      ${state.host ? raw(`<input class="field" id="libq" placeholder="Search" style="width:200px;height:42px;border-radius:999px">`) : ''}
      <select class="field" id="sort" style="width:auto;height:42px;border-radius:999px">
        <option value="new">Newest</option><option value="size">Largest</option><option value="name">Name</option><option value="plays">Most played</option>
      </select>
      ${!state.host ? raw(`<button class="btn btn-glass btn-sm" id="dlall">${icon('download')}Save all</button>`) : ''}
    </div>
  </div>`.firstElementChild;
  page.appendChild(bar);
  const grid = document.createElement('div');
  page.appendChild(grid);
  $('#sort', bar).value = sort;

  const list = () => {
    let l = filterKind(state.library, kind);
    if (q) l = l.filter((x) => x.name.toLowerCase().includes(q));
    const plays = state.library.plays || {};
    const cmp = {
      new: (a, b) => b.addedAt - a.addedAt,
      size: (a, b) => b.size - a.size,
      name: (a, b) => prettyTitle(a.name).title.localeCompare(prettyTitle(b.name).title),
      plays: (a, b) => (plays[b.id] || 0) - (plays[a.id] || 0),
    }[sort];
    return [...l].sort(cmp);
  };
  const draw = () => {
    const l = list();
    grid.className = `grid ${kind === 'image' ? 'squares' : ''}`;
    grid.replaceChildren(...l.slice(0, 400).map((x) => card(x, { variant: kind === 'image' ? 'square' : 'wide' })));
    if (!l.length) grid.innerHTML = `<div class="empty-note">Nothing here yet.${kind === 'outbox' && !state.host ? ' Send something from the phone app and it shows up here.' : ''}</div>`;
    const dl = $('#dlall', bar);
    if (dl) dl.hidden = !l.length || l.length > 60;
  };
  bar.addEventListener('click', (e) => {
    const b = e.target.closest('[data-k]');
    if (!b) return;
    kind = b.dataset.k;
    $$('[data-k]', bar).forEach((x) => x.classList.toggle('on', x === b));
    history.replaceState(null, '', `#/library?kind=${kind}&sort=${sort}`);
    draw();
  });
  $('#sort', bar).onchange = (e) => { sort = e.target.value; draw(); };
  const lq = $('#libq', bar);
  if (lq) lq.oninput = debounce(() => { q = lq.value.trim().toLowerCase(); draw(); }, 120);
  const dl = $('#dlall', bar);
  if (dl) dl.onclick = () => downloadAll(list());
  draw();
  root.replaceChildren(page);
  const off = on('library', () => { if (document.body.contains(page)) draw(); else off(); });
}

// ---------------------------------------------------------------- Search

export async function searchView(root) {
  await loadLibrary();
  const page = document.createElement('div');
  page.className = 'page';
  page.appendChild(pageHead('Search', 'Find anything on your phone'));
  const box = h`<div class="search-hero">${raw(icon('search'))}<input class="field glass" id="sq" placeholder="Movies, photos, files…" autocomplete="off"></div>`.firstElementChild;
  page.appendChild(box);
  const chips = h`<div class="segmented glass" style="margin:18px 0 8px">${KINDS.slice(0, 4).map(([k, l], i) => raw(`<button data-k="${k}" class="${i === 0 ? 'on' : ''}">${l}</button>`))}</div>`.firstElementChild;
  page.appendChild(chips);
  const grid = document.createElement('div');
  grid.className = 'grid';
  grid.style.marginTop = '18px';
  page.appendChild(grid);
  let kind = 'all';
  const input = $('#sq', box);
  const draw = () => {
    const q = input.value.trim().toLowerCase();
    let l = filterKind(state.library, kind);
    if (q) {
      const words = q.split(/\s+/);
      l = l.filter((x) => { const n = `${prettyTitle(x.name).title} ${x.name} ${x.relPath}`.toLowerCase(); return words.every((w) => n.includes(w)); });
    }
    const shown = l.slice(0, q ? 200 : 24);
    grid.replaceChildren(...shown.map((x) => card(x)));
    if (!shown.length) grid.innerHTML = `<div class="empty-note">No matches for “${input.value.replace(/</g, '&lt;')}”.</div>`;
  };
  input.oninput = debounce(draw, 90);
  chips.addEventListener('click', (e) => {
    const b = e.target.closest('[data-k]');
    if (!b) return;
    kind = b.dataset.k;
    $$('[data-k]', chips).forEach((x) => x.classList.toggle('on', x === b));
    draw();
  });
  draw();
  root.replaceChildren(page);
  setTimeout(() => input.focus(), 50);
}
