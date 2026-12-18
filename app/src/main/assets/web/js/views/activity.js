// Activity: live speed graph, active transfers, lifetime stats, speed test, history.
import { h, raw, $, fmtBytes, fmtAgo, speedParts, prettyTitle, fmtEta } from '../util.js';
import { icon, kindIcon } from '../icons.js';
import { api, state, on, nativeSync } from '../api.js';
import { pageHead, ring, toast } from '../ui.js';
import { speedGraph } from '../graph.js';

export async function activityView(root) {
  const page = document.createElement('div');
  page.className = 'page';
  page.appendChild(pageHead('Activity', 'Transfers', ''));
  const body = h`<div class="stack" style="gap:clamp(16px,2vw,26px)">
    <div class="glass panel">
      <div class="between" style="align-items:flex-end;flex-wrap:wrap">
        <div><div class="eyebrow">Right now</div><div class="big-speed mono" id="now" style="margin-top:12px">0<small>MB/s</small></div></div>
        <div style="text-align:right"><div class="muted" style="font-size:13px">Session peak</div><div class="h2 mono" id="peak" style="margin-top:4px">–</div></div>
      </div>
      <div class="graph-wrap"><canvas id="g"></canvas></div>
      <div class="list" id="active" style="margin-top:10px"></div>
    </div>
    <div class="stats" id="stats"></div>
    <div class="cols">
      <div class="span-7 glass panel">
        <div class="section-title"><h2 class="h2">History</h2></div>
        <div class="list" id="hist"></div>
      </div>
      <div class="span-5 stack" id="side"></div>
    </div>
  </div>`.firstElementChild;
  page.appendChild(body);
  root.replaceChildren(page);

  const stopGraph = speedGraph($('#g', body), () => state.graph.length ? state.graph : [0, 0]);
  let peak = Math.max(0, ...state.graph);

  const drawLive = () => {
    if (!document.body.contains(body)) return;
    const t = state.transfers;
    const [n, u] = speedParts(t.bps || 0);
    $('#now', body).innerHTML = `${n}<small>${u}</small>`;
    peak = Math.max(peak, t.bps || 0);
    $('#peak', body).textContent = peak ? speedParts(peak).join(' ') : '–';
    const items = t.items || [];
    $('#active', body).innerHTML = items.length ? items.map((x) => `
      <div class="li">${ring(x.size ? x.done / x.size : 0)}
        <div class="grow"><div class="t">${x.dir === 'in' ? '↑ To phone' : '↓ To laptop'} · ${prettyTitle(x.name).title.replace(/</g, '&lt;')}</div>
        <div class="s mono">${fmtBytes(x.done)} of ${fmtBytes(x.size)} · <span style="color:var(--lime)">${speedParts(x.bps).join(' ')}</span> · ${x.bps > 0 ? fmtEta((x.size - x.done) / x.bps) : ''}</div></div>
      </div>`).join('') : '<div class="empty-note">Nothing moving right now.</div>';
  };
  drawLive();

  const drawStats = async () => {
    const s = await api('stats');
    if (!document.body.contains(body)) return;
    const tiles = [
      ['01', fmtBytes(s.totalIn + s.totalOut), 'Moved in total'],
      ['02', s.fastestBps ? speedParts(s.fastestBps).join(' ') : '–', 'Fastest transfer'],
      ['03', String(s.transfers), 'Files beamed'],
      ['04', `${fmtBytes(s.totalIn, 0)} / ${fmtBytes(s.totalOut, 0)}`, 'To phone / to laptop'],
    ];
    $('#stats', body).innerHTML = tiles.map(([n, v, l]) => `<div class="stat glass"><div class="n">${n}</div><div class="v mono">${v}</div><div class="l">${l}</div></div>`).join('');
    const hist = s.history || [];
    $('#hist', body).innerHTML = hist.length ? hist.slice(0, 40).map((x) => `
      <div class="li"><div class="ic">${kindIcon(x.kind)}</div>
        <div class="grow"><div class="t">${prettyTitle(x.name).title.replace(/</g, '&lt;')}</div>
        <div class="s">${x.dir === 'in' ? 'Laptop → phone' : 'Phone → laptop'} · ${fmtBytes(x.size)} · ${speedParts(x.bps).join(' ')} · ${fmtAgo(x.at)}</div></div>
      </div>`).join('') : '<div class="empty-note">Your transfers will be listed here.</div>';
  };
  drawStats();

  // side: network info (phone) or speed test (laptop)
  const side = $('#side', body);
  if (state.host) side.appendChild(networkCard());
  else side.appendChild(speedTestCard());
  side.appendChild(tipsCard());

  const offs = [on('transfers', drawLive), on('graphtick', () => {}), on('finished', () => setTimeout(drawStats, 300))];
  return () => { stopGraph(); offs.forEach((f) => f()); };
}

function verdict(bps) {
  const mb = bps / 1048576;
  if (mb >= 25) return ['good', 'Excellent. This is a fast 5 GHz-class link; a 1 GB movie takes well under a minute.'];
  if (mb >= 9) return ['good', 'Good. A 1 GB movie takes about a minute or two. Moving closer to the router or hotspot can push it higher.'];
  return ['warn', 'Slow link. This looks like 2.4 GHz Wi-Fi or a weak signal. Switch the hotspot or router to 5 GHz, or move the devices closer.'];
}

function speedTestCard() {
  const el = h`<div class="glass panel">
    <div class="section-title"><h2 class="h2">Link speed test</h2></div>
    <p class="sub" style="margin-top:0;font-size:14px">Measures the real Wi-Fi speed between this computer and the phone. Nothing is saved.</p>
    <div class="kv" id="res" style="margin:14px 0"></div>
    <div id="verdict"></div>
    <button class="btn btn-lime btn-sm" id="run" style="margin-top:14px">${raw(icon('zap'))}Run test</button>
  </div>`.firstElementChild;
  $('#run', el).onclick = async () => {
    const btn = $('#run', el);
    btn.disabled = true;
    const res = $('#res', el);
    try {
      res.innerHTML = '<dt>Phone → laptop</dt><dd>testing…</dd>';
      const t0 = performance.now();
      const r = await fetch('/api/speedtest?mb=64', { cache: 'no-store' });
      const b = await r.arrayBuffer();
      const down = b.byteLength / ((performance.now() - t0) / 1000);
      res.innerHTML = `<dt>Phone → laptop</dt><dd class="mono">${speedParts(down).join(' ')}</dd><dt>Laptop → phone</dt><dd>testing…</dd>`;
      const payload = new Uint8Array(32 * 1048576);
      const t1 = performance.now();
      await fetch('/api/speedtest', { method: 'POST', body: payload });
      const up = payload.byteLength / ((performance.now() - t1) / 1000);
      res.innerHTML = `<dt>Phone → laptop</dt><dd class="mono">${speedParts(down).join(' ')}</dd><dt>Laptop → phone</dt><dd class="mono">${speedParts(up).join(' ')}</dd>`;
      const [kind, text] = verdict(Math.min(down, up));
      $('#verdict', el).innerHTML = `<div class="warn ${kind === 'good' ? 'good' : ''}">${icon(kind === 'good' ? 'check' : 'alert')}<span>${text}</span></div>`;
    } catch (e) {
      toast('err', 'Speed test failed', e.message);
    }
    btn.disabled = false;
  };
  return el;
}

function networkCard() {
  const el = h`<div class="glass panel"><div class="section-title"><h2 class="h2">Network</h2></div><div id="n"></div></div>`.firstElementChild;
  const n = nativeSync('network') || {};
  const band = n.hotspot?.active ? n.hotspot.band : n.wifi?.band;
  const via = n.hotspot?.active ? 'Phone hotspot' : n.wifi?.connected ? 'Wi-Fi' : 'Not on Wi-Fi';
  let note = '';
  if (band === '2.4 GHz') note = `<div class="warn">${icon('alert')}<span>You're on 2.4 GHz, which tops out around 5–10 MB/s. Switch your hotspot (Settings → Hotspot → AP band) or router to 5 GHz for 3–6× faster transfers.</span></div>`;
  else if (band && band !== 'unknown') note = `<div class="warn good">${icon('check')}<span>${band} link. You're set up for full speed.</span></div>`;
  else if (!n.wifi?.connected && !n.hotspot?.active) note = `<div class="warn">${icon('alert')}<span>Connect to Wi-Fi or start the X Beam hotspot on the Connect tab so the laptop can reach this phone.</span></div>`;
  $('#n', el).innerHTML = `<dl class="kv" style="margin:0 0 14px"><dt>Connection</dt><dd>${via}</dd><dt>Band</dt><dd>${band || '–'}</dd>${n.wifi?.linkMbps ? `<dt>Link rate</dt><dd>${n.wifi.linkMbps} Mbps</dd>` : ''}</dl>${note}`;
  return el;
}

function tipsCard() {
  return h`<div class="glass panel">
    <div class="section-title"><h2 class="h2">Faster transfers</h2></div>
    <div class="list">
      <div class="li"><div class="ic">${raw(icon('wifi'))}</div><div class="grow"><div class="t">Use the phone's hotspot</div><div class="s">A direct link skips the router hop, often doubling speed.</div></div></div>
      <div class="li"><div class="ic">${raw(icon('zap'))}</div><div class="grow"><div class="t">Pick 5 GHz</div><div class="s">2.4 GHz caps out around 5–10 MB/s; 5 GHz does 30–80 MB/s.</div></div></div>
      <div class="li"><div class="ic">${raw(icon('shield'))}</div><div class="grow"><div class="t">No data used</div><div class="s">Files never touch the internet, even on hotspot.</div></div></div>
    </div>
  </div>`.firstElementChild;
}
