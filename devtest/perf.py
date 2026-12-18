"""Phone-like UI benchmark: 412x915, CPU throttled 4x. Measures tab switches and scroll smoothness."""
import asyncio, json, sys
from playwright.async_api import async_playwright
B = 'http://127.0.0.1:8080'
FPS_JS = """async (ms) => {
  const frames = []; let last = performance.now(); let run = true;
  const tick = (t) => { frames.push(t - last); last = t; if (run) requestAnimationFrame(tick); };
  requestAnimationFrame(tick);
  const start = performance.now();
  while (performance.now() - start < ms) { window.scrollBy(0, 14); await new Promise(r => setTimeout(r, 16)); }
  run = false; await new Promise(r => setTimeout(r, 50));
  frames.shift();
  const avg = frames.reduce((a, b) => a + b, 0) / frames.length;
  return { fps: +(1000 / avg).toFixed(1), janky: frames.filter(f => f > 50).length, worst: Math.round(Math.max(...frames)) };
}"""
async def main(label):
    async with async_playwright() as p:
        br = await p.chromium.launch()
        ctx = await br.new_context(viewport={'width': 412, 'height': 915}, device_scale_factor=2, is_mobile=True, has_touch=True)
        pg = await ctx.new_page()
        cdp = await ctx.new_cdp_session(pg)
        await cdp.send('Emulation.setCPUThrottlingRate', {'rate': 4})
        t0 = await pg.evaluate('performance.now()')
        await pg.goto(B + '/?devhost=1&owner=owner-dev-token#/home')
        await pg.wait_for_selector('.hero-title')
        boot = await pg.evaluate('performance.now()')
        await pg.wait_for_timeout(2500)
        res = {'boot_ms': round(boot)}
        for tab, sel in [('library', '.grid .card'), ('send', '#outbox .li, #outbox .empty-note'), ('activity', '#stats .stat'), ('connect', '#pin span'), ('home', '.hero-title')]:
            await pg.wait_for_timeout(600)
            ms = await pg.evaluate("""async ([tab, sel]) => {
              const t = performance.now();
              document.querySelector(`.tab[data-k="${tab}"]`).click();
              await new Promise(r => { const c = () => document.querySelector('#view ' + sel) ? r() : requestAnimationFrame(c); c(); });
              await new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)));
              return Math.round(performance.now() - t);
            }""", [tab, sel])
            res[f'tab_{tab}_ms'] = ms
        await pg.wait_for_timeout(2500)
        await pg.evaluate('window.scrollTo(0,0)')
        res['scroll_home'] = await pg.evaluate(FPS_JS, 3000)
        await pg.evaluate("document.querySelector('.tab[data-k=activity]').click()")
        await pg.wait_for_timeout(1500)
        m1 = await cdp.send('Performance.enable'); m = {x['name']: x['value'] for x in (await cdp.send('Performance.getMetrics'))['metrics']}
        await pg.wait_for_timeout(3000)
        m2 = {x['name']: x['value'] for x in (await cdp.send('Performance.getMetrics'))['metrics']}
        res['activity_idle_cpu_pct'] = round((m2['TaskDuration'] - m['TaskDuration']) / 3 * 100, 1)
        print(label, json.dumps(res))
        await br.close()
asyncio.run(main(sys.argv[1] if len(sys.argv) > 1 else 'run'))
