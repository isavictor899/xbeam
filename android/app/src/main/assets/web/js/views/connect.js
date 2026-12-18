// Connect (phone only): address + QR, pairing PIN, Beam hotspot, trusted laptops.
import { h, raw, esc, $, fmtAgo } from '../util.js';
import { icon } from '../icons.js';
import { api, state, on, native, nativeSync, emit } from '../api.js';
import { pageHead, toast, avatar } from '../ui.js';
import { applyFx } from '../main.js';

export async function connectView(root) {
  const page = document.createElement('div');
  page.className = 'page';
  page.appendChild(pageHead('Connect', 'Connect a laptop', ''));
  const body = h`<div class="cols">
    <div class="span-7 stack">
      <div class="glass panel" id="addr"></div>
      <div class="glass panel" id="hot"></div>
    </div>
    <div class="span-5 stack">
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Pairing PIN</h2><button class="icon-btn" id="rot" aria-label="New PIN">${raw(icon('refresh'))}</button></div>
        <div class="pin mono" id="pin"></div>
        <p class="sub" style="font-size:13.5px">A laptop needs this once. After that it's trusted until you remove it below. The PIN changes after every pairing.</p>
      </div>
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Trusted laptops</h2></div>
        <div class="list" id="devs"></div>
      </div>
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">Look &amp; speed</h2></div>
        <div class="segmented glass" id="fx"><button data-fx="fast">Fast</button><button data-fx="full">Full glass</button></div>
        <p class="sub" style="font-size:13.5px">Fast keeps the look but skips live background blur, which is heavy on phone GPUs. Full glass is smoother on flagship phones.</p>
      </div>
      <div class="glass panel">
        <div class="section-title"><h2 class="h2">X Beam service</h2></div>
        <p class="sub" style="margin-top:0;font-size:14px">X Beam keeps running in the background with a notification while it's sharing. Stop it when you're done to save battery.</p>
        <button class="btn btn-glass btn-sm btn-danger" id="stop" style="margin-top:12px">${raw(icon('stop'))}Stop sharing</button>
      </div>
    </div>
  </div>`.firstElementChild;
  page.appendChild(body);
  root.replaceChildren(page);

  const drawPin = () => {
    const p = state.pin || '------';
    $('#pin', body).innerHTML = [...p].map((d) => `<span>${esc(d)}</span>`).join('');
    drawAddr();
  };
  const drawAddr = () => {
    const n = nativeSync('network') || {};
    const port = state.info?.port || 8080;
    const ips = n.addresses || [];
    const best = (n.hotspot?.active && n.hotspot.address) || ips[0];
    const url = best ? `http://${best}:${port}` : null;
    const el = $('#addr', body);
    if (!url) {
      el.innerHTML = `<div class="section-title"><h2 class="h2">Not on a network yet</h2></div>
        <div class="warn">${icon('wifi')}<span>Join a Wi-Fi network, or start the X Beam hotspot below, so your laptop can reach this phone.</span></div>`;
      return;
    }
    const qr = nativeSync('qr', `${url}/#pin=${state.pin || ''}`, 400);
    el.innerHTML = `<div style="display:flex;gap:clamp(18px,3vw,34px);align-items:center;flex-wrap:wrap">
      ${qr ? `<div class="qr"><img alt="QR code for ${esc(url)}" src="${qr}"></div>` : ''}
      <div style="flex:1;min-width:220px">
        <div class="eyebrow"><span class="pulse"></span>&nbsp;Ready</div>
        <p class="muted" style="margin:14px 0 6px">On your laptop, open this in a browser</p>
        <div class="url mono">${esc(url.replace('http://', ''))}</div>
        ${ips.length > 1 ? `<p class="faint" style="font-size:13px;margin:8px 0 0">Also: ${ips.filter((x) => x !== best).map((x) => `${esc(x)}:${port}`).join(', ')}</p>` : ''}
        <ol class="muted" style="padding-left:18px;line-height:1.8;font-size:14px;margin:16px 0 0">
          <li>Put the laptop on ${n.hotspot?.active ? `the <b style="color:#fff">${esc(n.hotspot.ssid || 'X Beam')}</b> hotspot` : n.wifi?.ssid ? `<b style="color:#fff">${esc(n.wifi.ssid)}</b>` : 'the same Wi-Fi'}.</li>
          <li>Open the address above, or scan the code with the laptop's camera.</li>
          <li>Enter the PIN shown here.</li>
        </ol>
      </div>
    </div>`;
  };
  const drawHot = (info) => {
    const n = info || (nativeSync('network') || {}).hotspot || {};
    const el = $('#hot', body);
    if (n.active) {
      const wifiQr = nativeSync('qr', `WIFI:T:WPA;S:${escWifi(n.ssid)};P:${escWifi(n.password)};;`, 360);
      el.innerHTML = `<div class="section-title"><h2 class="h2">X Beam hotspot is on</h2><span class="pill lime">${esc(n.band || 'Wi-Fi')}</span></div>
        <div style="display:flex;gap:24px;align-items:center;flex-wrap:wrap">
          ${wifiQr ? `<div class="qr" style="width:150px;height:150px;padding:10px"><img alt="Wi-Fi QR" src="${wifiQr}"></div>` : ''}
          <dl class="kv" style="flex:1;min-width:200px"><dt>Network</dt><dd class="mono">${esc(n.ssid || '')}</dd><dt>Password</dt><dd class="mono">${esc(n.password || '')}</dd><dt>Internet</dt><dd>Not shared. Files only.</dd></dl>
        </div>
        ${n.band === '2.4 GHz' ? `<div class="warn" style="margin-top:16px">${icon('alert')}<span>This phone opened the hotspot on 2.4 GHz. For top speed, use your normal hotspot set to 5 GHz in Settings, or a 5 GHz router.</span></div>` : ''}
        <button class="btn btn-glass btn-sm" id="hoff" style="margin-top:16px">${icon('x')}Turn off</button>`;
      $('#hoff', el).onclick = async () => { await native('stopHotspot'); setTimeout(() => { drawHot(); drawAddr(); }, 400); };
    } else {
      el.innerHTML = `<div class="section-title"><h2 class="h2">No Wi-Fi? Make one.</h2></div>
        <p class="sub" style="margin-top:0;font-size:14.5px">X Beam can open a private hotspot just for this transfer. The laptop joins it and files go directly phone ⇄ laptop. No router hop and no mobile data.</p>
        <button class="btn btn-lime btn-sm" id="hon" style="margin-top:14px">${icon('wifi')}Start X Beam hotspot</button>
        ${n.error ? `<div class="warn" style="margin-top:14px">${icon('alert')}<span>${esc(n.error)}</span></div>` : ''}`;
      $('#hon', el).onclick = async (e) => {
        e.currentTarget.disabled = true;
        e.currentTarget.textContent = 'Starting…';
        const r = await native('startHotspot');
        if (r?.active) toast('ok', 'Hotspot on', `Join “${r.ssid}” from your laptop`);
        drawHot(r || { error: 'The phone didn’t answer. Try again.' });
        drawAddr();
      };
    }
  };
  const drawDevs = async (list) => {
    const devs = list || (await api('devices').catch(() => ({ devices: [] }))).devices;
    const el = $('#devs', body);
    if (!document.body.contains(el)) return;
    if (!devs.length) { el.innerHTML = '<div class="empty-note">None yet.</div>'; return; }
    el.replaceChildren(...devs.map((d) => {
      const row = h`<div class="li">${raw(avatar(d.name))}
        <div class="grow"><div class="t">${d.name}</div><div class="s">Paired ${fmtAgo(d.addedAt)} · seen ${fmtAgo(d.lastSeen)}</div></div>
        <button class="icon-btn" aria-label="Remove ${d.name}">${raw(icon('trash'))}</button></div>`.firstElementChild;
      row.querySelector('button').onclick = async () => {
        await api(`devices/${d.id}`, { method: 'DELETE' });
        toast('info', 'Removed', `${d.name} needs the PIN again to connect.`);
        drawDevs();
      };
      return row;
    }));
  };

  if (!state.pin) { try { state.pin = (await api('pin')).pin; } catch { /* ignore */ } }
  drawPin();
  drawHot();
  drawDevs();
  $('#rot', body).onclick = async () => { state.pin = (await api('pin', { method: 'POST' })).pin; drawPin(); };
  $('#stop', body).onclick = () => nativeSync('stopServer');
  const fx = $('#fx', body);
  const paintFx = () => [...fx.children].forEach((b) => b.classList.toggle('on', (b.dataset.fx === 'fast') === state.lite));
  fx.onclick = (e) => {
    const b = e.target.closest('[data-fx]');
    if (!b) return;
    localStorage.setItem('xbeam.fx', b.dataset.fx);
    applyFx();
    paintFx();
  };
  paintFx();

  const offs = [
    on('pin', drawPin),
    on('devices', (d) => drawDevs(d.devices)),
    on('native:network', () => { drawAddr(); drawHot(); }),
    on('native:hotspot', (d) => { drawHot(d); drawAddr(); }),
  ];
  return () => offs.forEach((f) => f());
}

function escWifi(s) {
  return String(s || '').replace(/([\\;,:"])/g, '\\$1');
}
