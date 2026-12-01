"""Deterministic capacity tests, not claims of 1,000 live-web matches."""
import asyncio
import tempfile
import unittest
from unittest.mock import AsyncMock, patch

from app.extract import candidates
from app.hunter import Hunter, PUBLIC_DIRECTORY
from app.network import Document
from app.store import Store


class ScaleStoreTests(unittest.TestCase):
    def test_persistent_frontier_and_paginated_thousand_results(self):
        with tempfile.TemporaryDirectory() as directory:
            filename = directory + '/scale.sqlite'
            store = Store(filename)
            store.save_job({'id': 'scale', 'status': 'running'})
            records = [dict(url=f'https://cdn.example/{i}.m3u8', kind='media') for i in range(1205)]
            self.assertEqual(store.enqueue('scale', records), 1205)
            self.assertEqual(store.enqueue('scale', records), 0)
            store.claim('scale', 8)
            store.set_setting('example', 'persistent')
            store.close()
            store = Store(filename)
            self.assertEqual(store.job('scale')['status'], 'interrupted')
            self.assertEqual(store.queue_stats('scale')['pending'], 1205)
            for record in records:
                store.result('scale', record)
            self.assertEqual(store.result_count('scale'), 1205)
            urls = [r['url'] for offset in range(0, 1205, 200) for r in store.results('scale', 200, offset)]
            self.assertEqual(len(set(urls)), 1205)
            self.assertTrue(store.has_result('scale', records[0]['url']))
            self.assertEqual(store.setting('example'), 'persistent')
            store.close()

    def test_retry_backoff_and_cancel_release(self):
        store = Store(':memory:')
        store.enqueue('j', [dict(url='https://cdn.example/a', kind='media')])
        with patch('app.store.time.time', return_value=100):
            record = store.claim('j')[0]
            store.release('j', record)
            record = store.claim('j')[0]
            self.assertEqual(record['attempts'], 1)
            store.finish('j', record, retry=True)
            self.assertEqual(store.claim('j'), [])
        with patch('app.store.time.time', return_value=401):
            record = store.claim('j')[0]
            self.assertEqual(record['attempts'], 2)
            store.finish('j', record, retry=True)
        with patch('app.store.time.time', return_value=1002):
            record = store.claim('j')[0]
            store.finish('j', record, retry=True)
            self.assertEqual(store.claim('j'), [])
            self.assertEqual(store.queue_stats('j')['done'], 1)
        store.close()

    def test_directory_extraction_is_not_a_verified_source(self):
        text = '#EXTM3U\n' + '\n'.join(f'#EXTINF:-1,Fixture {i}\nhttps://cdn.example/{i}.m3u8' for i in range(1205))
        media, pages = candidates(text, PUBLIC_DIRECTORY)
        self.assertEqual(len(media), 1205)
        self.assertNotIn(PUBLIC_DIRECTORY, media)
        self.assertFalse(pages)


class ScaleHunterTests(unittest.IsolatedAsyncioTestCase):
    async def test_worker_verifies_thousand_unique_fixture_playlists(self):
        class FixtureWeb:
            calls = 0

            async def allowed(self, url):
                return True

            async def get(self, url, **kwargs):
                self.calls += 1
                if url == 'https://public.example/directory.m3u':
                    body = '#EXTM3U\n' + '\n'.join(f'https://cdn.example/{i}.m3u8' for i in range(1105))
                elif url.endswith('.m3u8'):
                    body = '#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nsegment.ts\n'
                else:
                    return Document(url, b'G' + b'\0' * 187, 'video/mp2t', 200)
                return Document(url, body.encode(), 'application/vnd.apple.mpegurl', 200)

        store = Store(':memory:')
        web = FixtureWeb()
        hunter = Hunter(web, store)
        job = await hunter.start(dict(query='', seeds=['https://public.example/directory.m3u'],
                                      continuous=False, render_js=False, max_pages=5000,
                                      max_depth=1, target_sources=1001))
        await hunter.tasks[job['id']]
        self.assertEqual(store.result_count(job['id']), 1001)
        self.assertEqual(store.job(job['id'])['status'], 'target_reached')
        self.assertGreaterEqual(web.calls, 2003)
        self.assertTrue(all(r['identity'] == 'unverified' for r in store.results(job['id'])))
        self.assertGreater(store.queue_stats(job['id'])['pending'], 0)
        store.close()

    async def test_title_hunt_does_not_seed_unrelated_channel_directory(self):
        store = Store(':memory:')
        hunter = Hunter(None, store)
        with patch.object(hunter, 'launch'):
            job = await hunter.start(dict(query='A movie 2026', seeds=[], continuous=True,
                                          render_js=False, max_pages=100, max_depth=3,
                                          use_public_directory=True))
        self.assertEqual(store.queue_stats(job['id'])['total'], 0)
        store.close()

    async def test_stop_and_resume_preserves_active_url(self):
        store = Store(':memory:')
        started = asyncio.Event()

        async def get(url):
            started.set()
            await asyncio.Event().wait()

        web = type('Web', (), {})()
        web.allowed = AsyncMock(return_value=True)
        web.get = get
        hunter = Hunter(web, store)
        job = await hunter.start(dict(query='', seeds=['https://public.example/'], continuous=False,
                                      render_js=False, max_pages=10, max_depth=1))
        await started.wait()
        await hunter.stop(job['id'])
        self.assertEqual(store.queue_stats(job['id'])['pending'], 1)
        with patch.object(hunter, 'launch'):
            resumed = await hunter.resume(job['id'])
        self.assertEqual(resumed['status'], 'queued')
        self.assertEqual(store.claim(job['id'])[0]['attempts'], 1)
        store.close()
