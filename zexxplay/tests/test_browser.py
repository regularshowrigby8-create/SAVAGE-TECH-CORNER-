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
