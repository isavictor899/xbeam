// Desktop preview of the phone UI. Only active with ?devhost=1&owner=<token> on 127.0.0.1;
// the real app injects window.BeamNative from Android instead.
const q = new URLSearchParams(location.search);
if (q.get('devhost') && q.get('owner') && !window.BeamNative && location.hostname === '127.0.0.1') {
  const owner = q.get('owner');
  const fakeQr = (text) => {
    let seed = [...text].reduce((a, c) => (a * 33 + c.charCodeAt(0)) >>> 0, 5381);
    const rnd = () => ((seed = (seed * 1664525 + 1013904223) >>> 0) / 4294967296);
    const n = 29;
    let rects = '';
    const finder = (x, y) => `<rect x="${x}" y="${y}" width="7" height="7"/><rect x="${x + 1}" y="${y + 1}" width="5" height="5" fill="#fff"/><rect x="${x + 2}" y="${y + 2}" width="3" height="3"/>`;
    for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) {
      const inFinder = (x < 8 && y < 8) || (x > n - 9 && y < 8) || (x < 8 && y > n - 9);
      if (!inFinder && rnd() > 0.52) rects += `<rect x="${x}" y="${y}" width="1" height="1"/>`;
    }
    const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${n} ${n}" shape-rendering="crispEdges"><rect width="${n}" height="${n}" fill="#fff"/>${rects}${finder(0, 0)}${finder(n - 7, 0)}${finder(0, n - 7)}</svg>`;
    return `data:image/svg+xml;base64,${btoa(svg)}`;
  };
  window.BeamNative = {
    token: () => owner,
    deviceName: () => 'Met’s Pixel',
    network: () => JSON.stringify({ addresses: ['192.168.43.1'], wifi: { connected: false }, hotspot: { active: true, ssid: 'Beam-7F2A', password: 'k9m2x7q4', band: '5 GHz', address: '192.168.43.1' } }),
    qr: (text) => fakeQr(text),
    clipboardText: () => 'https://enoralabs.co.ke',
    keepScreenOn: () => '',
    setClipboard: () => '',
    stopServer: () => '',
    pickFiles: (id) => setTimeout(() => window.__beamResolve(id, '{"added":0}'), 200),
    pickFolder: (id) => setTimeout(() => window.__beamResolve(id, '{"added":0}'), 200),
    startHotspot: (id) => setTimeout(() => window.__beamResolve(id, '{"active":true,"ssid":"Beam-7F2A","password":"k9m2x7q4","band":"5 GHz"}'), 400),
    stopHotspot: (id) => setTimeout(() => window.__beamResolve(id, '{}'), 100),
  };
}
