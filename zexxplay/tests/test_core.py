import asyncio
import socket
import unittest
from unittest.mock import AsyncMock, patch

from app.extract import candidates, playlist, verify, media_bytes
from app.network import Blocked, Document, FetchError, PublicResolver, is_challenge, safe_url
from app.store import Store
from app.hunter import Hunter

BASE = 'https://public.example/watch/title'
MASTER = '#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\nlow/index.m3u8\n'
MEDIA = '#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg.ts\n#EXT-X-ENDLIST\n'

class ParserTests(unittest.TestCase):
    def test_relative_js(self):
        media, _ = candidates('<script>player.load("/hls/master.m3u8")</script>', BASE)
        self.assertIn('https://public.example/hls/master.m3u8', media)

    def test_extensionless(self):
        media, _ = candidates('<source src="/stream?id=1" type="application/vnd.apple.mpegurl">', BASE)
        self.assertIn('https://public.example/stream?id=1', media)

    def test_iframe_following(self):
        media, pages = candidates('<iframe src="https://player.example/embed/1"></iframe>', BASE)
        self.assertFalse(media)
        self.assertIn('https://player.example/embed/1', pages)

    def test_escaped_signed_link(self):
        media, _ = candidates(r'<script>var hls="https:\/\/cdn.example\/x.m3u8?a=1\u0026b=2"</script>', BASE)
        self.assertIn('https://cdn.example/x.m3u8?a=1&b=2', media)

    def test_json_extensionless(self):
        media, _ = candidates('{"data":{"hls":"/play?id=7"}}', BASE, 'application/json')
        self.assertIn('https://public.example/play?id=7', media)

    def test_master_relative_variant(self):
        p = playlist(MASTER, 'https://cdn.example/a/master.m3u8')
        self.assertEqual(p['variants'][0]['url'], 'https://cdn.example/a/low/index.m3u8')
        self.assertEqual(p['variants'][0]['resolution'], '640x360')

    def test_channel_list_not_media_playlist(self):
        with self.assertRaises(FetchError):
            playlist('#EXTM3U\n#EXTINF:-1,News\nhttps://cdn.example/live.m3u8', BASE)

    def test_challenge_not_hls(self):
        with self.assertRaises(FetchError):
            playlist('<html>Verify you are human</html>', BASE)

    def test_encryption_classified(self):
        self.assertTrue(playlist(MEDIA.replace('#EXTINF', '#EXT-X-KEY:METHOD=AES-128,URI="key"\n#EXTINF'), BASE)['encrypted'])
        self.assertFalse(playlist(MEDIA.replace('#EXTINF', '#EXT-X-KEY:METHOD=NONE\n#EXTINF'), BASE)['encrypted'])

    def test_private_urls_rejected(self):
        for url in ['http://127.0.0.1/x', 'http://10.1.2.3/x', 'http://169.254.169.254/latest', 'http://[::1]/', 'file:///tmp/a', 'http://user:pass@example.com/', 'http://example.com:8080/', 'http://localhost./', 'http://2130706433/']:
            with self.subTest(url=url), self.assertRaises(Blocked):
                safe_url(url)

    def test_public_url_allowed(self):
        self.assertEqual(safe_url('https://public.example/a#frag'), 'https://public.example/a')

    def test_challenge_detection(self):
        self.assertTrue(is_challenge(Document(BASE, b'<div class="h-captcha">hcaptcha</div>', 'text/html', 200)))
        self.assertTrue(is_challenge(Document(BASE, b'', '', 429)))
        self.assertFalse(media_bytes(b'<html>HTTP 200 but not media</html>'))

class FakeWeb:
    def __init__(self, docs):
        self.docs, self.calls = docs, []
    async def get(self, url, sample=False, **kwargs):
        self.calls.append((url, sample))
        if url not in self.docs:
            raise FetchError('Fixture not found')
        return self.docs[url]
    async def allowed(self, url):
        return True

def fixture_web(bad_sample=False):
    return FakeWeb({
        'https://cdn.example/master.m3u8': Document('https://cdn.example/master.m3u8', MASTER.encode(), 'application/vnd.apple.mpegurl', 200),
        'https://cdn.example/low/index.m3u8': Document('https://cdn.example/low/index.m3u8', MEDIA.encode(), 'application/vnd.apple.mpegurl', 200),
        'https://cdn.example/low/seg.ts': Document('https://cdn.example/low/seg.ts', b'<html>Access denied</html>' if bad_sample else b'\x47' + b'\0' * 187, 'video/mp2t', 200),
    })

class AsyncTests(unittest.IsolatedAsyncioTestCase):
    async def test_full_fixture_verification(self):
        web = fixture_web()
        result = await verify(web, 'https://cdn.example/master.m3u8')
        self.assertEqual(result['status'], 'segment_verified')
        self.assertEqual(result['sample_bytes'], 188)
        self.assertEqual(web.calls[-1], ('https://cdn.example/low/seg.ts', True))

    async def test_html_segment_rejected(self):
        with self.assertRaises(FetchError):
            await verify(fixture_web(True), 'https://cdn.example/master.m3u8')

    async def test_dns_private_answer_rejected(self):
        loop = asyncio.get_running_loop()
        records = [(socket.AF_INET, socket.SOCK_STREAM, 6, '', ('127.0.0.1', 443))]
        with patch.object(loop, 'getaddrinfo', AsyncMock(return_value=records)):
            with self.assertRaises(OSError):
                await PublicResolver().resolve('rebind.example', 443)

    async def test_mixed_dns_answer_rejected(self):
        loop = asyncio.get_running_loop()
        records = [(socket.AF_INET, socket.SOCK_STREAM, 6, '', (ip, 443)) for ip in ['8.8.8.8', '10.0.0.1']]
        with patch.object(loop, 'getaddrinfo', AsyncMock(return_value=records)):
            with self.assertRaises(OSError):
                await PublicResolver().resolve('mixed.example', 443)

    async def test_failed_search_has_no_fabricated_results(self):
        store = Store(':memory:')
        web = FakeWeb({})
        hunter = Hunter(web, store)
        self.assertEqual(await hunter.search('a title', {'id': 'test'}), [])
        self.assertEqual(store.events('test')[0]['kind'], 'search_blocked')
        store.close()

    async def test_crawler_follows_iframe_to_validated_media(self):
        store = Store(':memory:')
        web = fixture_web()
        web.docs[BASE] = Document(BASE, b'<iframe src="https://player.example/embed/1"></iframe>', 'text/html', 200)
        web.docs['https://player.example/embed/1'] = Document('https://player.example/embed/1', b'<script>const hls="https://cdn.example/master.m3u8"</script>', 'text/html', 200)
        hunter = Hunter(web, store)
        job = await hunter.start({'query': '', 'seeds': [BASE], 'continuous': False, 'render_js': False, 'max_pages': 10, 'max_depth': 2})
        await hunter.tasks[job['id']]
        self.assertEqual(store.job(job['id'])['status'], 'completed')
        results = store.results(job['id'])
        self.assertEqual(len(results), 1)
        self.assertEqual(results[0]['identity'], 'unverified')
        store.close()

    async def test_continuous_worker_stops_cleanly(self):
        store = Store(':memory:')
        hunter = Hunter(FakeWeb({}), store)
        job = await hunter.start({'query': '', 'seeds': [], 'continuous': True, 'render_js': False, 'max_pages': 1, 'max_depth': 0})
        await asyncio.sleep(0)
        self.assertEqual(store.job(job['id'])['status'], 'waiting')
        await hunter.stop(job['id'])
        self.assertEqual(store.job(job['id'])['status'], 'stopped')
        store.close()

class StoreTests(unittest.TestCase):
    def test_deduplicates_results(self):
        store = Store(':memory:')
        item = {'url': 'https://cdn.example/a.m3u8'}
        store.result('job', item)
        store.result('job', item)
        self.assertEqual(len(store.results('job')), 1)
        store.close()
