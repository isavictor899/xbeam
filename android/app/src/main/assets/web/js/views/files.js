// Files: browse the phone's whole storage (any file type), save files or whole folders as ZIP,
// drop files from the laptop into any folder, and grab installed apps as APKs.
import { h, raw, esc, $, fmtBytes, fmtAgo, debounce } from '../util.js';
import { icon } from '../icons.js';
import { api, state, fileUrl, thumbUrl } from '../api.js';
import { pageHead, toast, openItem } from '../ui.js';
import { download, pickFiles } from '../transfers.js';

const EXT = {
  pdf: ['PDF', 'doc'], doc: ['DOC', 'doc'], docx: ['DOC', 'doc'], txt: ['TXT', 'doc'], rtf: ['RTF', 'doc'], odt: ['ODT', 'doc'], epub: ['EPUB', 'doc'], md: ['MD', 'doc'],
  xls: ['XLS', 'sheet'], xlsx: ['XLS', 'sheet'], csv: ['CSV', 'sheet'], ods: ['ODS', 'sheet'],
  ppt: ['PPT', 'slide'], pptx: ['PPT', 'slide'], key: ['KEY', 'slide'],
  zip: ['ZIP', 'archive'], rar: ['RAR', 'archive'], '7z': ['7Z', 'archive'], tar: ['TAR', 'archive'], gz: ['GZ', 'archive'],
  apk: ['APK', 'apk'], apks: ['APKS', 'apk'], xapk: ['XAPK', 'apk'],
};

function typeOf(e) {
  if (e.dir) return { label: '', cls: 'folder', ic: 'folder' };
  const ext = (e.name.split('.').pop() || '').toLowerCase();
  if (e.kind === 'video') return { label: ext.toUpperCase(), cls: 'media', ic: 'film' };
  if (e.kind === 'image') return { label: ext.toUpperCase(), cls: 'media', ic: 'image' };
  if (e.kind === 'audio') return { label: ext.toUpperCase(), cls: 'media', ic: 'music' };
  const [label, cls] = EXT[ext] || [ext.slice(0, 4).toUpperCase(), 'other'];
  return { label, cls, ic: 'file' };
}

/** Starts a ZIP download (folders, selections, split apps). Streams straight from the phone. */
function saveZip(ids, name) {
  const a = document.createElement('a');
  a.href = `/api/zip?ids=${ids.map(encodeURIComponent).join(',')}&name=${encodeURIComponent(name)}`;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  toast('recv', 'Saving as ZIP', `${name}. The download starts right away; the size shows when it's done.`);
}

function permissionPanel() {
  return h`<div class="glass panel" style="max-width:640px">
    <div class="drop-icon" style="margin:0 0 18px">${raw(icon('shield'))}</div>
    <h2 class="h2">Allow X Beam to see all files</h2>
    <p class="sub">Android keeps documents, downloads and WhatsApp files private until you allow it once.
    ${state.host ? '' : 'On your phone, open <b>X Beam → Files</b> and tap <b>Allow access</b>, then refresh this page.'}</p>
    <button class="btn btn-glass btn-sm" style="margin-top:16px" onclick="location.reload()">${raw(icon('refresh'))}Refresh</button>
  </div>`;
}

export async function filesView(root, params) {
  const page = document.createElement('div');
  page.className = 'page';
  root.replaceChildren(page);
  if (params.get('apps')) return appsView(page);

  const id = params.get('id') || '';
  let data;
  try {
    data = await api(`fs?id=${encodeURIComponent(id)}`);
  } catch (e) {
    page.appendChild(pageHead('Files', 'Phone storage'));
    if (e.status === 403) page.appendChild(permissionPanel());
    else page.appendChild(h`<div class="glass panel"><h2 class="h2">Can’t open this folder</h2><p class="sub">${e.message}</p><a class="btn btn-glass btn-sm" href="#/files" style="margin-top:14px">Back to storage</a></div>`);
    return;
  }

  // dropping files anywhere on the page now puts them in this folder
  state.dropDest = { id: data.id, name: data.name };
  const atRoot = !data.id;
  const sub = atRoot && data.total > 0 ? `${fmtBytes(data.free)} free of ${fmtBytes(data.total)}. Every file type, every folder.` : '';
  page.appendChild(pageHead('Files', data.name, sub));

  const crumbs = h`<nav class="crumbs glass" aria-label="Folder path">${data.crumbs.map((c, i) => raw(
    `${i ? `<span class="sep">${icon('right')}</span>` : ''}<a href="#/files${c.id ? `?id=${encodeURIComponent(c.id)}` : ''}" class="${i === data.crumbs.length - 1 ? 'on' : ''}">${esc(c.name)}</a>`,
  ))}</nav>`.firstElementChild;
  if (!atRoot) page.appendChild(crumbs);

  if (atRoot) {
    const shortcuts = [...data.shortcuts.map((s) => ({ ...s, href: `#/files?id=${encodeURIComponent(s.id)}` })), { name: 'Apps', icon: 'apps', href: '#/files?apps=1' }];
    const icons = { download: 'download', documents: 'file', dcim: 'image', camera: 'image', pictures: 'image', movies: 'film', music: 'music', whatsapp: 'clipboard', apps: 'grid', outbox: 'send' };
    page.appendChild(h`<div class="shortcuts">${shortcuts.map((s) => raw(`<a class="shortcut glass" href="${s.href}"><span class="ic">${icon(icons[s.icon] || 'folder')}</span><span>${esc(s.name)}</span></a>`))}</div>`);
  }

  const bar = h`<div class="between files-bar">
    <input class="field" id="ff" placeholder="Filter this folder" autocomplete="off" style="max-width:320px;height:44px;border-radius:999px">
    <div class="row-actions">
      <button class="btn btn-glass btn-sm" id="up">${raw(icon('upload'))}Upload here</button>
      ${!atRoot ? raw(`<button class="btn btn-glass btn-sm" id="zipall">${icon('download')}Save folder (ZIP)</button>`) : ''}
    </div>
  </div>`.firstElementChild;
  page.appendChild(bar);

  const sel = new Set();
  const selBar = h`<div class="selbar glass" hidden>
    <span id="selc"></span>
    <button class="btn btn-lime btn-sm" id="selsave">${raw(icon('download'))}Save as ZIP</button>
    <button class="btn btn-glass btn-sm" id="selclear">Clear</button>
  </div>`.firstElementChild;
  page.appendChild(selBar);

  const list = document.createElement('div');
  list.className = 'list frows';
  page.appendChild(list);

  const byId = new Map(data.entries.map((e) => [e.id, e]));
  const paintSel = () => {
    selBar.hidden = sel.size === 0;
    const bytes = [...sel].reduce((s, k) => s + (byId.get(k)?.size || 0), 0);
    $('#selc', selBar).textContent = `${sel.size} selected${bytes ? ` · ${fmtBytes(bytes)}` : ''}`;
  };

  const draw = (q = '') => {
    const words = q.toLowerCase().split(/\s+/).filter(Boolean);
    const shown = data.entries.filter((e) => words.every((w) => e.name.toLowerCase().includes(w))).slice(0, 1500);
    if (!shown.length) {
      list.innerHTML = `<div class="empty-note">${data.entries.length ? 'No matches in this folder.' : 'This folder is empty. Drop files here to put them in it.'}</div>`;
      return;
    }
    list.replaceChildren(...shown.map((e) => {
      const t = typeOf(e);
      const thumb = (e.kind === 'image' || e.kind === 'video') && !e.dir;
      const meta = e.dir ? `${e.count >= 0 ? `${e.count} item${e.count === 1 ? '' : 's'}` : 'Folder'}` : `${fmtBytes(e.size)} · ${fmtAgo(e.addedAt)}`;
      const row = h`<div class="li frow ${sel.has(e.id) ? 'sel' : ''}" data-id="${e.id}">
        <button class="check" aria-label="Select ${e.name}">${raw(icon('check'))}</button>
        <div class="fic ${t.cls}">${thumb ? raw(`<img alt="" loading="lazy" src="${thumbUrl(e.id, 96, 96)}" onerror="this.remove()">`) : ''}${raw(icon(t.ic))}${t.label && !thumb ? raw(`<b>${esc(t.label)}</b>`) : ''}</div>
        <div class="grow"><div class="t">${e.name}</div><div class="s">${meta}</div></div>
        <button class="btn btn-glass btn-sm save">${raw(icon('download'))}${e.dir ? 'ZIP' : 'Save'}</button>
      </div>`.firstElementChild;
      row.querySelector('.check').onclick = (ev) => {
        ev.stopPropagation();
        if (sel.has(e.id)) sel.delete(e.id); else sel.add(e.id);
        row.classList.toggle('sel', sel.has(e.id));
        paintSel();
      };
      row.querySelector('.save').onclick = (ev) => {
        ev.stopPropagation();
        if (e.dir) saveZip([e.id], `${e.name}.zip`);
        else download(e);
      };
      row.onclick = () => {
        if (e.dir) location.hash = `#/files?id=${encodeURIComponent(e.id)}`;
        else if (['video', 'audio', 'image'].includes(e.kind)) openItem(e);
        else download(e);
      };
      return row;
    }));
  };
  draw();
  $('#ff', bar).oninput = debounce((ev) => draw(ev.target.value), 100);
  $('#up', bar).onclick = () => pickFiles(false, state.dropDest);
  const za = $('#zipall', bar);
  if (za) za.onclick = () => saveZip([data.id], `${data.name}.zip`);
  $('#selsave', selBar).onclick = () => saveZip([...sel], sel.size === 1 && byId.get([...sel][0])?.dir ? `${byId.get([...sel][0]).name}.zip` : `${data.name} (${sel.size} items).zip`);
  $('#selclear', selBar).onclick = () => { sel.clear(); list.querySelectorAll('.frow.sel').forEach((r) => r.classList.remove('sel')); paintSel(); };

  return () => { state.dropDest = null; };
}

// ---------------------------------------------------------------- apps

async function appsView(page) {
  page.appendChild(pageHead('Files', 'Apps on your phone', 'Save any installed app as an APK. Apps split into several parts save as .apks, which installs with an app like SAI.'));
  page.appendChild(h`<nav class="crumbs glass"><a href="#/files">Internal storage</a><span class="sep">${raw(icon('right'))}</span><a class="on">Apps</a></nav>`);
  let apps = [];
  try {
    apps = (await api('apps')).apps;
  } catch (e) {
    page.appendChild(h`<div class="glass panel"><p class="sub">${e.message}</p></div>`);
    return;
  }
  const bar = h`<div class="files-bar"><input class="field" placeholder="Search apps" autocomplete="off" style="max-width:320px;height:44px;border-radius:999px"></div>`.firstElementChild;
  page.appendChild(bar);
  const grid = document.createElement('div');
  grid.className = 'appgrid';
  page.appendChild(grid);
  const draw = (q = '') => {
    const l = apps.filter((a) => `${a.name} ${a.pkg}`.toLowerCase().includes(q.toLowerCase()));
    if (!l.length) { grid.innerHTML = '<div class="empty-note">No apps found.</div>'; return; }
    grid.replaceChildren(...l.map((a) => {
      const split = a.count > 1;
      const card = h`<div class="app glass">
        <img alt="" loading="lazy" src="/api/appicon/${encodeURIComponent(a.pkg)}" onerror="this.replaceWith(Object.assign(document.createElement('div'),{className:'noicon',textContent:'${esc(a.name[0] || '?')}'}))">
        <div class="an">${a.name}</div>
        <div class="s">${a.version ? `v${a.version} · ` : ''}${fmtBytes(a.size)}${split ? ' · split' : ''}</div>
        <button class="btn btn-glass btn-sm">${raw(icon('download'))}${split ? 'Save .apks' : 'Save APK'}</button>
      </div>`.firstElementChild;
      card.querySelector('button').onclick = () => {
        if (split) saveZip([a.id], `${a.name} ${a.version || ''}.apks`.replace(/\s+\./, '.'));
        else download({ ...a, name: `${a.name} ${a.version || ''}.apk`.replace(/\s+\./, '.') });
      };
      return card;
    }));
  };
  draw();
  bar.querySelector('input').oninput = debounce((e) => draw(e.target.value), 100);
}

