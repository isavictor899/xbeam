import asyncio, re, sys
from playwright.async_api import async_playwright
B='http://127.0.0.1:8080'
async def main():
    async with async_playwright() as p:
        br = await p.chromium.launch()
        ctx = await br.new_context(viewport={'width':1440,'height':900}, device_scale_factor=1)
        pg = await ctx.new_page()
        errs=[]
        pg.on('console', lambda m: errs.append(m.text) if m.type=='error' else None)
        pg.on('pageerror', lambda e: errs.append(str(e)))
        await pg.goto(B+'/#/home'); await pg.wait_for_timeout(900)
        await pg.screenshot(path='/tmp/shots/01_pair.png')
        pin = re.findall(r'PIN (\d+)', open('/tmp/beam.log').read())[-1]
        # current pin may have rotated: read from server owner endpoint
        import urllib.request, json
        r = urllib.request.Request(B+'/api/pin', headers={'x-beam-token':'owner-dev-token'})
        pin = json.load(urllib.request.urlopen(r))['pin']
        await pg.locator('.pin-inputs input').first.click()
        await pg.keyboard.type(pin)
        await pg.wait_for_timeout(1800)
        await pg.screenshot(path='/tmp/shots/02_home.png')
        # hover a card in Top Charts
        await pg.mouse.wheel(0, 900); await pg.wait_for_timeout(800)
        cards = pg.locator('.lane .card')
        n = await cards.count()
        if n>2:
            b = await cards.nth(2).bounding_box()
            await pg.mouse.move(b['x']+b['width']*0.7, b['y']+b['height']*0.3); await pg.wait_for_timeout(700)
        await pg.screenshot(path='/tmp/shots/03_home_lanes.png')
        await pg.mouse.wheel(0, 900); await pg.wait_for_timeout(700)
        await pg.screenshot(path='/tmp/shots/04_home_lanes2.png')
        await pg.goto(B+'/#/library'); await pg.wait_for_timeout(1500)
        await pg.screenshot(path='/tmp/shots/05_library.png')
        await pg.goto(B+'/#/send'); await pg.wait_for_timeout(800)
        # add a fake 300MB file upload via file chooser
        async with pg.expect_file_chooser() as fc:
            await pg.click('#pf')
        chooser = await fc.value
        await chooser.set_files('/tmp/big_upload_test.mp4')
        await pg.wait_for_timeout(700)
        await pg.screenshot(path='/tmp/shots/06_send.png')
        await pg.goto(B+'/#/activity'); await pg.wait_for_timeout(2500)
        await pg.screenshot(path='/tmp/shots/07_activity.png')
        await pg.goto(B+'/#/search'); await pg.wait_for_timeout(500)
        await pg.keyboard.type('matrix'); await pg.wait_for_timeout(600)
        await pg.screenshot(path='/tmp/shots/08_search.png')
        await pg.goto(B+'/#/home'); await pg.wait_for_timeout(900)
        await pg.click('.hero-slide.on [data-act=play]'); await pg.wait_for_timeout(1500)
        await pg.screenshot(path='/tmp/shots/09_player.png')
        print('GUEST ERRORS', errs)
        # host mode, phone size
        m = await br.new_context(viewport={'width':412,'height':915}, device_scale_factor=2, is_mobile=True, has_touch=True)
        hp = await m.new_page(); herr=[]
        hp.on('console', lambda x: herr.append(x.text) if x.type=='error' else None)
        hp.on('pageerror', lambda e: herr.append(str(e)))
        await hp.goto(B+'/?devhost=1&owner=owner-dev-token#/home'); await hp.wait_for_timeout(1800)
        await hp.screenshot(path='/tmp/shots/10_phone_home.png')
        await hp.goto(B+'/?devhost=1&owner=owner-dev-token#/connect'); await hp.wait_for_timeout(1200)
        await hp.screenshot(path='/tmp/shots/11_phone_connect.png', full_page=True)
        await hp.goto(B+'/?devhost=1&owner=owner-dev-token#/send'); await hp.wait_for_timeout(1000)
        await hp.screenshot(path='/tmp/shots/12_phone_send.png', full_page=True)
        print('HOST ERRORS', herr)
        await br.close()
asyncio.run(main())
