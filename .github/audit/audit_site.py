"""Audit du site EN LIGNE (lancé par GitHub Actions) : vraie écoute du direct dans
Chrome, Firefox et WebKit (moteur de Safari), mode hors ligne, installation, en-têtes."""
import asyncio, json, os, time
from playwright.async_api import async_playwright

URL = 'https://almeldawy.github.io/quranradio/'
OUT = 'resultats-audit'
os.makedirs(OUT, exist_ok=True)
R = {'url': URL, 'navigateurs': {}}

STATE = """() => { const a = document.getElementById('audioEngine');
  return {paused: a.paused, t: Math.round(a.currentTime*10)/10, ready: a.readyState, net: a.networkState,
          err: a.error && a.error.code, src: a.currentSrc || a.getAttribute('src'),
          toast: document.getElementById('errorToast').classList.contains('visible') ? document.getElementById('errorToast').innerText : ''} }"""

async def ecoute(p, nom, launcher, opts):
    r = {'reseau': [], 'console': []}
    try:
        b = await launcher.launch(**opts)
        ctx = await b.new_context(viewport={'width': 390, 'height': 844})
        pg = await ctx.new_page()
        pg.on('console', lambda m: r['console'].append(f"{m.type}: {m.text[:200]}"))
        pg.on('response', lambda resp: r['reseau'].append(f"{resp.status} {resp.url[:120]}") if 'radiojar' in resp.url else None)
        pg.on('requestfailed', lambda rq: r['reseau'].append(f"ÉCHEC {rq.url[:120]} {rq.failure}") if 'radiojar' in rq.url else None)
        await pg.goto(URL, wait_until='load'); await pg.wait_for_timeout(1500)
        await pg.click('#masterPlayBtn')
        t0 = time.time(); ok = False
        while time.time() - t0 < 25:
            st = await pg.evaluate(STATE)
            if not st['paused'] and st['t'] > 3: ok = True; break
            await pg.wait_for_timeout(1000)
        r['lecture_ok'] = ok; r['etat_lecture'] = st; r['delai_s'] = round(time.time() - t0, 1)
        await pg.wait_for_timeout(5000)
        r['etat_apres_5s'] = await pg.evaluate(STATE)
        r['affichage'] = await pg.evaluate("[document.body.className, document.getElementById('etat').textContent, document.getElementById('heure').textContent]")
        await pg.screenshot(path=f'{OUT}/{nom}-lecture.png')
        await pg.click('#masterPlayBtn'); await pg.wait_for_timeout(1500)
        st = await pg.evaluate(STATE); r['arret_ok'] = st['paused'] and not st['src']; r['etat_arret'] = st
        await b.close()
    except Exception as e:
        r['exception'] = repr(e)[:400]
    R['navigateurs'][nom] = r

async def chrome_pwa(p):
    r = {}
    ctx = await p.chromium.launch_persistent_context('/tmp/profil', channel='chrome', headless=True, viewport={'width': 390, 'height': 844})
    pg = ctx.pages[0] if ctx.pages else await ctx.new_page()
    resp = await pg.goto(URL); await pg.wait_for_timeout(5000)
    r['entetes_page'] = {k: v for k, v in resp.headers.items() if k in ('cache-control', 'content-type', 'content-encoding', 'strict-transport-security', 'content-security-policy', 'x-content-type-options')}
    r['service_worker'] = await pg.evaluate("navigator.serviceWorker.getRegistrations().then(r=>r.map(x=>[x.scope, x.active && x.active.scriptURL, x.active && x.active.state]))")
    r['caches'] = {}
    for k in await pg.evaluate("caches.keys()"):
        r['caches'][k] = await pg.evaluate(f"caches.open('{k}').then(c=>c.keys()).then(r=>r.map(x=>x.url))")
    cdp = await ctx.new_cdp_session(pg)
    r['installabilite'] = await cdp.send('Page.getInstallabilityErrors')
    man = await cdp.send('Page.getAppManifest'); r['manifeste_erreurs'] = man.get('errors')
    await ctx.set_offline(True)
    try:
        await pg.reload(); await pg.wait_for_timeout(2500)
        r['hors_ligne'] = await pg.evaluate("""() => ({titre: document.title, bouton: !!document.getElementById('masterPlayBtn'),
           polices: [...document.fonts].filter(f=>f.status==='loaded').map(f=>f.family+' '+f.weight),
           titre_poste: document.querySelector('h1').textContent})""")
        await pg.click('#masterPlayBtn'); await pg.wait_for_timeout(1000)
        r['hors_ligne']['message'] = await pg.evaluate("document.getElementById('errorToast').innerText")
        await pg.screenshot(path=f'{OUT}/chrome-hors-ligne.png')
    except Exception as e:
        r['hors_ligne'] = {'exception': repr(e)[:300]}
    await ctx.set_offline(False)
    # en-têtes de chaque fichier
    r['fichiers'] = {}
    for f in ['manifest.json', 'service-worker.js', 'fonts/fonts.css', 'favicon.png', '3dK88qLo_400x400.jpg', 'fonts/amiri-arabic-400-normal.woff2']:
        rr = await ctx.request.get(URL + f)
        r['fichiers'][f] = [rr.status, rr.headers.get('cache-control'), rr.headers.get('content-type'), len(await rr.body())]
    await ctx.close()
    R['chrome_pwa'] = r

async def main():
    async with async_playwright() as p:
        await ecoute(p, 'chrome', p.chromium, {'channel': 'chrome', 'headless': True, 'args': ['--autoplay-policy=no-user-gesture-required']})
        await ecoute(p, 'firefox', p.firefox, {'headless': True, 'firefox_user_prefs': {'media.autoplay.default': 0}})
        await ecoute(p, 'webkit-safari', p.webkit, {'headless': True})
        await chrome_pwa(p)
    json.dump(R, open(f'{OUT}/site.json', 'w'), ensure_ascii=False, indent=1)
    print(json.dumps(R, ensure_ascii=False, indent=1)[:12000])

asyncio.run(main())
