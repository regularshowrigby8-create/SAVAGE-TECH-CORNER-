"""Real Chromium, fake authorized fixture transport. No external website dependency."""
import os
import unittest
from app.browser import render
from app.network import Document, FetchError
from app.extract import candidates

@unittest.skipUnless(os.getenv('ZEXXPLAY_BROWSER') == '1', 'Chromium renderer is optional locally; enabled in live preview CI')
class BrowserTests(unittest.IsolatedAsyncioTestCase):
    async def test_runtime_hls_source_discovered(self):
        class PublicFixture:
            async def get(self, url):
                if url == 'https://public.example/':
                    return Document(url, b'''<html><body><script>
                      fetch('/public-source').then(r=>r.json()).then(x=>{
                        const source=document.createElement('source');
                        source.src=x.hls;source.type='application/vnd.apple.mpegurl';
                        document.body.append(source);
                      });
                    </script></body></html>''', 'text/html', 200)
                if url == 'https://public.example/public-source':
                    return Document(url, b'{"hls":"https://cdn.example/master.m3u8"}', 'application/json', 200)
                raise FetchError('Unexpected request blocked by fixture')
        html, _ = await render(PublicFixture(), 'https://public.example/')
        media, _ = candidates(html, 'https://public.example/')
        self.assertIn('https://cdn.example/master.m3u8', media)

    async def test_ui_one_click_hunt_and_live_only_catalog(self):
        import json
        from pathlib import Path
        from playwright.async_api import async_playwright
        root = Path(__file__).resolve().parents[1]
        submitted = []
        connected = False
        fixture_title = {'id': 1, 'title': 'API fixture title', 'release_date': '2026-01-01', 'vote_average': 7.5}
        async with async_playwright() as pw:
            browser = await pw.chromium.launch(headless=True)
            page = await browser.new_page()

            async def route(request_route):
                request = request_route.request
                path = request.url.replace('https://ui.example', '')
                if path == '/':
                    await request_route.fulfill(body=(root/'static/index.html').read_text(), content_type='text/html')
                elif path == '/static/app.js':
                    await request_route.fulfill(body=(root/'static/app.js').read_text(), content_type='application/javascript')
                elif path == '/api/config':
                    await request_route.fulfill(json={'tmdb_configured': connected, 'browser_enabled': False})
                elif path.startswith('/api/catalog'):
                    await request_route.fulfill(json={'results': [fixture_title], 'total_pages': 1})
                elif path == '/api/hunts' and request.method == 'POST':
                    submitted.append(json.loads(request.post_data))
                    await request_route.fulfill(json={'id': 'fixture-hunt'})
                elif path == '/api/hunts':
                    await request_route.fulfill(json=[])
                elif path.startswith('/api/hunts/fixture-hunt'):
                    await request_route.fulfill(json={'job': {'status':'running','query':'','cycles':1,'pages':0,'candidates':0,'blocked':0,'target_sources':1000}, 'results':[], 'events':[], 'total_results':0,'queue':{'pending':1200},'has_more':False})
                else:
                    await request_route.fulfill(body='', content_type='text/plain')

            await page.route('**/*', route)
            await page.goto('https://ui.example/')
            await page.wait_for_function("document.getElementById('catalogBadge').textContent === 'TMDB NOT CONNECTED'")
            self.assertEqual(await page.locator('.card').count(), 0)
            await page.click('#heroHunt')
            await page.wait_for_function("document.getElementById('huntStatus').textContent === 'RUNNING'")
            self.assertEqual(len(submitted), 1)
            self.assertEqual(submitted[0]['target_sources'], 1000)
            self.assertTrue(submitted[0]['continuous'])
            self.assertTrue(submitted[0]['use_public_directory'])
            await page.close()
            connected = True
            page = await browser.new_page()
            await page.route('**/*', route)
            await page.goto('https://ui.example/')
            await page.wait_for_function("document.getElementById('heroTitle').textContent === 'API fixture title'")
            await page.click('#heroHunt')
            await page.wait_for_function("document.getElementById('huntStatus').textContent === 'RUNNING'")
            self.assertEqual(submitted[-1]['query'], 'API fixture title 2026')
            self.assertFalse(submitted[-1]['use_public_directory'])
            await browser.close()
