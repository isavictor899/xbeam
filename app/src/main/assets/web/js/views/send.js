// Send: laptop → phone queue (guest) or phone → laptop outbox (host), plus clipboard.
import { h, raw, esc, $, fmtBytes, fmtEta, speedParts, prettyTitle, fmtAgo, copyText } from '../util.js';
import { icon, kindIcon } from '../icons.js';
import { api, state, on, loadLibrary, native, nativeSync, thumbUrl } from '../api.js';
import { pageHead, toast, openItem } from '../ui.js';
import { queue, pickFiles, filesFromDrop, addFiles, pause, resume, cancel, pauseAll, resumeAll, clearDone, settings, download, downloadAll } from '../transfers.js';

// clipboard history shared by both modes
export const clips = JSON.parse(sessionStorage.getItem('beam.clips') || '[]');
export function rememberClip(c) {
  clips.unshift(c);
  clips.splice(20);
  sessionStorage.setItem('beam.clips', JSON.stringify(clips));
}

export async function sendView(root) {
  const page = document.createElement('div');
  page.className = 'page';
  root.replaceChildren(page);
  if (state.host) return hostSend(page);
  return guestSend(page);
}

// ---------------------------------------------------------------- laptop side

function guestSend(page) {
  const phone = state.info?.name || 'your phone';
  page.appendChild(pageHead('Send', `Beam to ${phone}`, 'Movies, photos and whole folders. Big files are split into parallel streams and checked as they land, so a dropped connection just resumes.'));
  const cols = h`<div class="cols">
    <div class="span-7 stack">
      <div class="drop glass" id="drop">
        <div class="drop-icon">${raw(icon('upload'))}</div>
        <h2>Drop files or folders</h2>
        <p>Videos go to <b>Movies/X Beam</b>, photos to <b>Pictures/X Beam</b>, music to <b>Music/X Beam</b> and everything else to <b>Download/X Beam</b>.</p>
        <div class="row-actions">
          <button class="btn btn-primary" id="pf">${raw(icon('plus'))}Choose files</button>
          <button class="btn btn-glass" id="pd">${raw(icon('folder'))}Choose folder</button>
        </div>
      </div>
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Queue</h2>
          <div class="row-actions" id="qacts">
            <button class="btn btn-glass btn-sm" id="pa">${raw(icon('pause'))}Pause all</button>
            <button class="btn btn-glass btn-sm" id="ra">${raw(icon('resume'))}Resume</button>
            <button class="btn btn-glass btn-sm" id="cd">Clear done</button>
          </div>
        </div>
        <div class="list" id="q"></div>
      </div>
    </div>
    <div class="span-5 stack">
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Sent from your phone</h2><button class="btn btn-glass btn-sm" id="getall">${raw(icon('download'))}Save all</button></div>
        <div class="list" id="outbox"></div>
      </div>
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Clipboard</h2></div>
        <textarea class="field" id="clip" placeholder="Paste a link, a note or a code to send it to the phone's clipboard"></textarea>
        <div class="row-actions" style="margin-top:12px"><button class="btn btn-lime btn-sm" id="sendclip">${raw(icon('send'))}Send to phone</button></div>
        <div class="list" id="clips" style="margin-top:14px"></div>
      </div>
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Parallel streams</h2><span class="muted" id="sv"></span></div>
        <div class="segmented glass" id="streams">${[1, 2, 4, 6, 8].map((n) => raw(`<button data-n="${n}">${n}</button>`))}</div>
        <p class="sub" style="font-size:13.5px">4 is the sweet spot on most Wi-Fi. More streams help on a weak or busy link, fewer on an old phone.</p>
      </div>
    </div>
  </div>`.firstElementChild;
  page.appendChild(cols);

  $('#pf', cols).onclick = () => pickFiles(false);
  $('#pd', cols).onclick = () => pickFiles(true);
  $('#pa', cols).onclick = pauseAll;
  $('#ra', cols).onclick = resumeAll;
  $('#cd', cols).onclick = clearDone;
  const drop = $('#drop', cols);
  drop.addEventListener('dragover', (e) => { e.preventDefault(); drop.classList.add('over'); });
  drop.addEventListener('dragleave', () => drop.classList.remove('over'));
  drop.addEventListener('drop', async (e) => {
    e.preventDefault();
    e.stopPropagation();
    drop.classList.remove('over');
    document.getElementById('dropOverlay').hidden = true;
    addFiles(await filesFromDrop(e.dataTransfer));
  });

  // streams setting
  const st = $('#streams', cols);
  const paintStreams = () => {
    [...st.children].forEach((b) => b.classList.toggle('on', +b.dataset.n === settings.streams));
    $('#sv', cols).textContent = `${settings.streams} at once`;
  };
  st.onclick = (e) => { const b = e.target.closest('[data-n]'); if (b) { settings.streams = +b.dataset.n; paintStreams(); } };
  paintStreams();

  // queue rows (keyed, updated in place)
  const qEl = $('#q', cols);
  const rows = new Map();
  const drawQueue = () => {
    if (!document.body.contains(qEl)) return;
    if (!queue.length) { qEl.innerHTML = '<div class="empty-note">Nothing queued. Drop something above.</div>'; rows.clear(); return; }
    if (qEl.querySelector('.empty-note')) qEl.innerHTML = '';
    for (const [k, el] of rows) if (!queue.some((j) => j.key === k)) { el.remove(); rows.delete(k); }
    for (const j of queue) {
      let el = rows.get(j.key);
      if (!el) {
        el = h`<div class="xfer">
          <div class="thumb">${raw(kindIcon(j.file.type.split('/')[0] === 'video' ? 'video' : j.file.type.split('/')[0] === 'image' ? 'image' : j.file.type.split('/')[0] === 'audio' ? 'audio' : 'file'))}</div>
          <div style="min-width:0"><div class="name"></div><div class="line"></div><div class="bar"><i></i></div></div>
          <div class="acts"></div>
        </div>`.firstElementChild;
        el.querySelector('.name').textContent = (j.relPath ? `${j.relPath}/` : '') + j.name;
        qEl.appendChild(el);
        rows.set(j.key, el);
      }
      if (j.thumb && !el.dataset.thumb) {
        el.dataset.thumb = '1';
        const t = el.querySelector('.thumb');
        t.style.backgroundImage = `url('${j.thumb}')`;
        t.innerHTML = '';
      }
      const p = j.size ? j.done / j.size : 1;
      el.className = `xfer ${j.state === 'done' ? 'done' : j.state === 'error' ? 'error' : j.state === 'paused' ? 'paused' : ''}`;
      el.querySelector('.bar i').style.width = `${(j.state === 'done' ? 1 : p) * 100}%`;
      const [n, u] = speedParts(j.bps);
      const line = {
        queued: `<span>${fmtBytes(j.size)}</span><span>Waiting</span>`,
        starting: `<span>${fmtBytes(j.size)}</span><span>Connecting…</span>`,
        running: `<span class="mono">${fmtBytes(j.done)} of ${fmtBytes(j.size)}</span><span class="mono" style="color:var(--lime)">${n} ${u}</span><span class="mono">${j.bps > 0 ? fmtEta((j.size - j.done) / j.bps) : ''}</span>`,
        finishing: `<span>${fmtBytes(j.size)}</span><span>Saving on phone…</span>`,
        paused: `<span class="mono">${fmtBytes(j.done)} of ${fmtBytes(j.size)}</span><span>Paused</span>`,
        done: `<span>${fmtBytes(j.size)}</span><span class="state ok">On your phone</span><span class="mono">avg ${speedParts(j.bps).join(' ')}</span>`,
        error: `<span class="state err">${esc(j.error || 'Failed')}</span>`,
      }[j.state] || '';
      el.querySelector('.line').innerHTML = line;
      const acts = el.querySelector('.acts');
      const want = j.state === 'done' ? 'done' : ['paused', 'error'].includes(j.state) ? 'resume' : 'pause';
      if (acts.dataset.mode !== want) {
        acts.dataset.mode = want;
        acts.innerHTML = want === 'done' ? '' : `<button class="icon-btn" data-a="${want}" aria-label="${want}">${icon(want)}</button><button class="icon-btn" data-a="cancel" aria-label="Cancel">${icon('x')}</button>`;
        acts.onclick = (e) => {
          const a = e.target.closest('[data-a]')?.dataset.a;
          if (a === 'pause') pause(j);
          if (a === 'resume') resume(j);
          if (a === 'cancel') cancel(j);
        };
      }
    }
  };
  drawQueue();
  const offs = [on('queue', drawQueue), on('queuetick', drawQueue)];

  // outbox
  const ob = $('#outbox', cols);
  const drawOutbox = async () => {
    const lib = await loadLibrary();
    const items = lib.items.filter((x) => x.source === 'outbox');
    $('#getall', cols).hidden = items.length < 2;
    $('#getall', cols).onclick = () => downloadAll(items);
    if (!items.length) { ob.innerHTML = '<div class="empty-note">Nothing yet. On the phone, open X Beam → Send, or share any file to X Beam.</div>'; return; }
    ob.replaceChildren(...items.map((x) => {
      const el = h`<div class="li"><div class="ic">${raw(kindIcon(x.kind))}</div>
        <div class="grow"><div class="t">${x.relPath ? `${x.relPath}/` : ''}${x.name}</div><div class="s">${fmtBytes(x.size)} · ${fmtAgo(x.addedAt)}</div></div>
        <button class="btn btn-lime btn-sm" data-a="save">${raw(icon('download'))}Save</button></div>`.firstElementChild;
      if (x.kind === 'video' || x.kind === 'image') {
        const ic = el.querySelector('.ic');
        ic.style.background = `#161a12 center/cover url('${thumbUrl(x.id, 120, 120)}')`;
      }
      el.querySelector('[data-a=save]').onclick = () => download(x);
      return el;
    }));
  };
  drawOutbox();
  offs.push(on('library', () => { if (document.body.contains(ob)) drawOutbox(); }));

  // clipboard
  const clipList = $('#clips', cols);
  const drawClips = () => drawClipList(clipList);
  drawClips();
  offs.push(on('clipboard', () => setTimeout(drawClips, 0)));
  $('#sendclip', cols).onclick = async () => {
    const t = $('#clip', cols).value;
    if (!t.trim()) return;
    try {
      await api('clipboard', { method: 'POST', body: { text: t } });
      $('#clip', cols).value = '';
      toast('clip', 'Copied on your phone', t.slice(0, 80));
    } catch (e) { toast('err', 'Couldn’t send', e.message); }
  };
  return () => offs.forEach((f) => f());
}

export function drawClipList(el) {
  if (!document.body.contains(el)) return;
  if (!clips.length) { el.innerHTML = ''; return; }
  el.replaceChildren(...clips.slice(0, 8).map((c) => {
    const row = h`<div class="li"><div class="ic">${raw(icon(c.from === 'phone' ? 'phone' : 'laptop'))}</div>
      <div class="grow"><div class="t"></div><div class="s">From ${c.from} · ${fmtAgo(c.at)}</div></div>
      <button class="icon-btn" aria-label="Copy">${raw(icon('copy'))}</button></div>`.firstElementChild;
    row.querySelector('.t').textContent = c.text;
    row.querySelector('button').onclick = async () => toast((await copyText(c.text)) ? 'ok' : 'err', 'Copied', c.text.slice(0, 60));
    return row;
  }));
}

// ---------------------------------------------------------------- phone side

function hostSend(page) {
  page.appendChild(pageHead('Send', 'Beam to your laptop', 'Files you add here appear on the laptop instantly, ready to save or stream. Nothing is copied until the laptop asks for it.'));
  const cols = h`<div class="cols">
    <div class="span-7 stack">
      <div class="drop glass">
        <div class="drop-icon">${raw(icon('send'))}</div>
        <h2>Pick what to send</h2>
        <p>Tip: in any app, tap <b>Share → X Beam</b> to send straight to the laptop.</p>
        <div class="row-actions">
          <button class="btn btn-primary" id="pf">${raw(icon('plus'))}Pick files</button>
          <button class="btn btn-glass" id="pd">${raw(icon('folder'))}Pick folder</button>
          <button class="btn btn-glass" id="pc">${raw(icon('clipboard'))}Send clipboard</button>
        </div>
      </div>
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Outbox</h2><span class="muted" id="obc"></span></div>
        <div class="list" id="outbox"></div>
      </div>
    </div>
    <div class="span-5 stack">
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">From your laptop</h2><a class="muted" href="#/library?kind=received">See all</a></div>
        <div class="list" id="recv"></div>
      </div>
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Clipboard</h2></div>
        <div class="list" id="clips"></div>
      </div>
    </div>
  </div>`.firstElementChild;
  page.appendChild(cols);

  const added = (r) => {
    if (r?.added) toast('ok', `${r.added} ${r.added === 1 ? 'file' : 'files'} ready`, 'Your laptop can save them now.');
    else if (r?.error) toast('err', 'Couldn’t add', r.error);
  };
  $('#pf', cols).onclick = async () => added(await native('pickFiles'));
  $('#pd', cols).onclick = async () => added(await native('pickFolder'));
  $('#pc', cols).onclick = async () => {
    const text = nativeSync('clipboardText');
    if (!text) { toast('info', 'Clipboard is empty', 'Copy something first, then tap again.'); return; }
    await api('clipboard', { method: 'POST', body: { text } });
    toast('clip', 'Sent to laptop', text.slice(0, 80));
  };

  const ob = $('#outbox', cols), rv = $('#recv', cols);
  const draw = async () => {
    const lib = await loadLibrary();
    const out = lib.items.filter((x) => x.source === 'outbox');
    $('#obc', cols).textContent = out.length ? `${out.length} · ${fmtBytes(out.reduce((s, x) => s + x.size, 0))}` : '';
    if (!out.length) ob.innerHTML = '<div class="empty-note">Empty. Pick files above or share to X Beam from any app.</div>';
    else ob.replaceChildren(...out.map((x) => {
      const el = h`<div class="li"><div class="ic">${raw(kindIcon(x.kind))}</div>
        <div class="grow"><div class="t">${x.relPath ? `${x.relPath}/` : ''}${x.name}</div><div class="s">${fmtBytes(x.size)}</div></div>
        <button class="icon-btn" aria-label="Remove from outbox">${raw(icon('x'))}</button></div>`.firstElementChild;
      el.querySelector('button').onclick = async () => {
        await api(`outbox/${encodeURIComponent(x.id)}`, { method: 'DELETE' }).catch(() => {});
        loadLibrary(true);
      };
      return el;
    }));
    const recv = (lib.received || []).map((id) => lib.byId.get(id)).filter(Boolean).slice(0, 8);
    if (!recv.length) rv.innerHTML = '<div class="empty-note">Files your laptop sends land here, sorted into Movies, Pictures, Music and Download.</div>';
    else rv.replaceChildren(...recv.map((x) => {
      const el = h`<button class="li" style="text-align:left;width:100%"><div class="ic">${raw(kindIcon(x.kind))}</div>
        <div class="grow"><div class="t">${prettyTitle(x.name).title}</div><div class="s">${fmtBytes(x.size)} · ${x.relPath || ''}</div></div></button>`.firstElementChild;
      el.onclick = () => openItem(x);
      return el;
    }));
  };
  draw();
  const offs = [on('library', () => { if (document.body.contains(ob)) draw(); })];
  drawClipList($('#clips', cols));
  offs.push(on('clipboard', () => setTimeout(() => drawClipList($('#clips', cols)), 0)));
  return () => offs.forEach((f) => f());
}
