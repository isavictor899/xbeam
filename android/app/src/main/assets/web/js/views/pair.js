// First visit from a laptop: enter the 6-digit PIN shown on the phone.
import { h, raw, $, $$ } from '../util.js';
import { icon } from '../icons.js';
import { api, state } from '../api.js';
import { avatar } from '../ui.js';

function guessName() {
  const ua = navigator.userAgent;
  if (/Windows/.test(ua)) return 'Windows laptop';
  if (/Macintosh/.test(ua)) return 'Mac';
  if (/CrOS/.test(ua)) return 'Chromebook';
  if (/Android/.test(ua)) return 'Android device';
  if (/iPhone|iPad/.test(ua)) return 'iPhone';
  if (/Linux/.test(ua)) return 'Linux laptop';
  return 'Laptop';
}

export function pairView(root, onDone) {
  document.getElementById('topbar').hidden = true;
  const phone = state.info?.name || 'your phone';
  const el = h`<div class="pairing">
    <div class="aurora"></div>
    <form class="pair-card glass" autocomplete="off">
      ${raw(avatar(phone, 'lg'))}
      <div class="eyebrow" style="justify-content:center">X Beam</div>
      <h1 class="h1" style="font-size:clamp(30px,5vw,44px)">Pair with ${phone}</h1>
      <p class="sub" style="margin:12px auto 0">Enter the PIN shown in X Beam on the phone, under <b>Connect</b>. You only do this once on this computer.</p>
      <div class="pin-inputs">${[0, 1, 2, 3, 4, 5].map(() => raw('<input inputmode="numeric" maxlength="1" pattern="[0-9]" aria-label="PIN digit">'))}</div>
      <input class="field" name="dev" aria-label="Name for this computer" style="text-align:center;margin-bottom:18px">
      <button class="btn btn-lime" type="submit" style="width:100%">${raw(icon('shield'))}Pair securely</button>
      <p class="faint" id="err" style="min-height:22px;margin:14px 0 0;font-size:14px"></p>
    </form>
  </div>`.firstElementChild;
  root.replaceChildren(el);
  const form = $('form', el);
  const inputs = $$('.pin-inputs input', el);
  form.dev.value = localStorage.getItem('beam.devname') || guessName();

  inputs.forEach((inp, i) => {
    inp.addEventListener('input', () => {
      inp.value = inp.value.replace(/\D/g, '').slice(-1);
      if (inp.value && i < 5) inputs[i + 1].focus();
      if (inputs.every((x) => x.value)) form.requestSubmit();
    });
    inp.addEventListener('keydown', (e) => {
      if (e.key === 'Backspace' && !inp.value && i > 0) inputs[i - 1].focus();
    });
    inp.addEventListener('paste', (e) => {
      const d = (e.clipboardData.getData('text') || '').replace(/\D/g, '').slice(0, 6);
      if (d.length) {
        e.preventDefault();
        [...d].forEach((c, k) => { inputs[k].value = c; });
        inputs[Math.min(5, d.length)].focus();
        if (d.length === 6) form.requestSubmit();
      }
    });
  });

  let busy = false;
  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    if (busy) return;
    const pin = inputs.map((x) => x.value).join('');
    if (pin.length < 6) { inputs.find((x) => !x.value)?.focus(); return; }
    busy = true;
    $('#err', el).textContent = '';
    try {
      localStorage.setItem('beam.devname', form.dev.value.trim());
      await api('pair', { method: 'POST', body: { pin, name: form.dev.value.trim() || guessName() } });
      history.replaceState(null, '', '#/home');
      onDone();
    } catch (err) {
      $('#err', el).textContent = err.message;
      $('#err', el).style.color = 'var(--danger)';
      form.classList.remove('shake');
      void form.offsetWidth;
      form.classList.add('shake');
      inputs.forEach((x) => { x.value = ''; });
      inputs[0].focus();
    }
    busy = false;
  });

  // PIN from the QR code: http://phone:8080/#pin=123456
  const m = location.hash.match(/pin=(\d{6})/);
  if (m) {
    [...m[1]].forEach((c, k) => { inputs[k].value = c; });
    setTimeout(() => form.requestSubmit(), 300);
  } else setTimeout(() => inputs[0].focus(), 100);
}
