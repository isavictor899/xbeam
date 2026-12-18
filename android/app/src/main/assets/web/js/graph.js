// Live speed graph: smooth lime line with glow and a gradient fill.
// Draws only when new data arrives (4×/s) or the size changes, so an idle Activity tab costs ~nothing.
import { fmtSpeed } from './util.js';
import { on, state } from './api.js';

export function speedGraph(canvas, getData) {
  const ctx = canvas.getContext('2d');
  let queued = false;

  function draw() {
    queued = false;
    if (!canvas.isConnected) return;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    const w = canvas.clientWidth, hgt = canvas.clientHeight;
    if (!w || !hgt) return;
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(hgt * dpr)) {
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(hgt * dpr);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, hgt);

    const data = getData();
    const peak = nice(Math.max(1024 * 1024, ...data) * 1.15);
    const top = 14, bottom = 26, left = 0, right = 70;
    const gh = hgt - top - bottom, gw = w - left - right;

    ctx.font = '600 11px Inter, system-ui, sans-serif';
    ctx.textBaseline = 'middle';
    for (let i = 0; i <= 3; i++) {
      const y = top + gh - (gh * i) / 3;
      ctx.strokeStyle = 'rgba(255,255,255,0.07)';
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(left, Math.round(y) + 0.5);
      ctx.lineTo(left + gw, Math.round(y) + 0.5);
      ctx.stroke();
      ctx.fillStyle = 'rgba(255,255,255,0.4)';
      ctx.fillText(fmtSpeed((peak * i) / 3), left + gw + 12, y);
    }
    ctx.fillStyle = 'rgba(255,255,255,0.35)';
    ctx.fillText('30s ago', left, hgt - 9);
    ctx.textAlign = 'right';
    ctx.fillText('now', left + gw, hgt - 9);
    ctx.textAlign = 'left';

    if (data.length > 1) {
      const pts = data.map((v, i) => [left + (gw * i) / (data.length - 1), top + gh - Math.min(1, v / peak) * gh]);
      const path = new Path2D();
      path.moveTo(pts[0][0], pts[0][1]);
      for (let i = 1; i < pts.length; i++) {
        const [x0, y0] = pts[i - 1], [x1, y1] = pts[i];
        const mx = (x0 + x1) / 2;
        path.bezierCurveTo(mx, y0, mx, y1, x1, y1);
      }
      const fill = new Path2D(path);
      fill.lineTo(pts[pts.length - 1][0], top + gh);
      fill.lineTo(pts[0][0], top + gh);
      fill.closePath();
      const g = ctx.createLinearGradient(0, top, 0, top + gh);
      g.addColorStop(0, 'rgba(200,255,0,0.32)');
      g.addColorStop(1, 'rgba(46,229,157,0.0)');
      ctx.fillStyle = g;
      ctx.fill(fill);

      ctx.save();
      if (!state.lite) { ctx.shadowColor = 'rgba(200,255,0,0.8)'; ctx.shadowBlur = 16; }
      ctx.strokeStyle = '#c8ff00';
      ctx.lineWidth = 2.5;
      ctx.lineJoin = 'round';
      ctx.stroke(path);
      ctx.restore();

      const [lx, ly] = pts[pts.length - 1];
      ctx.fillStyle = 'rgba(200,255,0,0.25)';
      ctx.beginPath();
      ctx.arc(lx, ly, 10, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = '#fff';
      ctx.beginPath();
      ctx.arc(lx, ly, 4, 0, Math.PI * 2);
      ctx.fill();
    }
  }

  const request = () => {
    if (queued) return;
    queued = true;
    requestAnimationFrame(draw);
  };
  const offs = [on('transfers', request), on('graphtick', request)];
  const ro = new ResizeObserver(request);
  ro.observe(canvas);
  request();
  return () => { offs.forEach((f) => f()); ro.disconnect(); };
}

function nice(v) {
  const mb = 1024 * 1024;
  const steps = [1, 2, 5, 10, 20, 30, 50, 80, 100, 150, 200, 300, 500, 1000].map((x) => x * mb);
  return steps.find((s) => s >= v) || v;
}
