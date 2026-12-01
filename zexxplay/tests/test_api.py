import os
import tempfile
import unittest
from unittest.mock import patch
from fastapi.testclient import TestClient
from app import main

class APITests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.env = patch.dict(os.environ, {'ZEXXPLAY_DB': self.temp.name + '/test.sqlite', 'TMDB_API_KEY': '', 'TMDB_ACCESS_TOKEN': '', 'ZEXXPLAY_ADMIN_TOKEN': '', 'ZEXXPLAY_BROWSER': '0'})
        self.env.start()
        self.client = TestClient(main.app)
        self.client.__enter__()

    def tearDown(self):
        self.client.__exit__(None, None, None)
        self.env.stop()
        self.temp.cleanup()

    def test_health_and_static(self):
        self.assertEqual(self.client.get('/healthz').json()['app'], 'zexxplay')
        page = self.client.get('/')
        self.assertIn('zexxplay', page.text)
        self.assertIn("script-src 'self'", page.headers['content-security-policy'])
        self.assertEqual(self.client.get('/static/vendor/hls.min.js').status_code, 200)

    def test_tmdb_requires_real_key(self):
        response = self.client.get('/api/catalog')
        self.assertEqual(response.status_code, 503)
        self.assertIn('metadata, not video', response.json()['detail'])

    def test_invalid_catalog(self):
        self.assertEqual(self.client.get('/api/catalog?kind=arbitrary').status_code, 422)

    def test_private_seed_rejected_before_job(self):
        self.assertEqual(self.client.post('/api/hunts', json={'seeds': ['http://169.254.169.254/']}).status_code, 422)
        self.assertEqual(self.client.get('/api/hunts').json(), [])

    def test_empty_hunt_rejected(self):
        self.assertEqual(self.client.post('/api/hunts', json={}).status_code, 422)

    def test_browser_install_state_enforced(self):
        self.assertEqual(self.client.post('/api/hunts', json={'query': 'test', 'render_js': True}).status_code, 422)

    def test_cross_origin_writes_rejected(self):
        r = self.client.post('/api/hunts', json={'query': 'test'}, headers={'Origin': 'https://unrelated.example'})
        self.assertEqual(r.status_code, 403)

    def test_admin_protection(self):
        with patch.dict(os.environ, {'ZEXXPLAY_ADMIN_TOKEN': 'test-only-token'}):
            self.assertEqual(self.client.post('/api/hunts', json={}).status_code, 401)
            self.assertEqual(self.client.post('/api/hunts', json={}, headers={'X-Admin-Token': 'test-only-token'}).status_code, 422)

    def test_cannot_proxy_arbitrary_url(self):
        self.assertEqual(self.client.get('/api/media/forged.token').status_code, 403)
        self.assertEqual(self.client.post('/api/hunts/no-job/play', json={'url':'https://cdn.example/a.m3u8'}).status_code, 404)
        self.assertEqual(self.client.post('/api/hunts/no-job/play', json=[]).status_code, 422)

    def test_ticket_signing_and_expiry(self):
        ticket = main.media_ticket('https://cdn.example/a.m3u8')
        self.assertEqual(main.open_ticket(ticket.rsplit('/', 1)[1]), 'https://cdn.example/a.m3u8')
        with patch('app.main.time.time', return_value=10**12):
            with self.assertRaises(main.HTTPException):
                main.open_ticket(ticket.rsplit('/', 1)[1])

    def test_paginated_results_counts_and_play_after_first_page(self):
        def seed():
            main.store.save_job({'id': 'scale', 'status': 'completed'})
            for i in range(1005):
                main.store.result('scale', {'url': f'https://cdn.example/{i}.m3u8'})
        self.client.portal.call(seed)
        data = self.client.get('/api/hunts/scale?limit=200&offset=1000').json()
        self.assertEqual(data['total_results'], 1005)
        self.assertEqual(len(data['results']), 5)
        self.assertFalse(data['has_more'])
        self.assertEqual(self.client.get('/api/hunts/scale?limit=201').status_code, 422)
        response = self.client.post('/api/hunts/scale/play', json={'url': 'https://cdn.example/1004.m3u8'})
        self.assertEqual(response.status_code, 200)
        self.assertEqual(main.open_ticket(response.json()['url'].rsplit('/', 1)[1]), 'https://cdn.example/1004.m3u8')

    def test_tmdb_setup_validates_and_never_returns_credential(self):
        from unittest.mock import AsyncMock
        credential = 'a' * 32  # Test-only value; no real TMDB request.
        with patch('app.main.validate_tmdb_credential', new=AsyncMock()) as validate:
            result = self.client.post('/api/settings/tmdb', json={'credential': credential})
        self.assertEqual(result.status_code, 200)
        validate.assert_awaited_once_with(credential)
        config = self.client.get('/api/config')
        self.assertTrue(config.json()['tmdb_configured'])
        self.assertNotIn(credential, config.text + result.text)
        self.assertEqual(self.client.portal.call(main.tmdb_credentials), (None, credential))
        with patch.dict(os.environ, {'TMDB_API_KEY': 'b' * 32}):
            self.assertEqual(self.client.portal.call(main.tmdb_credentials), (None, 'b' * 32))

    def test_tmdb_setup_failure_does_not_save(self):
        from unittest.mock import AsyncMock
        with patch('app.main.validate_tmdb_credential', new=AsyncMock(side_effect=main.HTTPException(422, 'Invalid credential'))):
            self.assertEqual(self.client.post('/api/settings/tmdb', json={'credential': 'a'*32}).status_code, 422)
        self.assertFalse(self.client.portal.call(main.store.setting, 'tmdb_credential'))

    def test_tmdb_setup_rejects_invalid_key_format(self):
        self.assertEqual(self.client.post('/api/settings/tmdb', json={'credential': 'not-a-real-key-'*3}).status_code, 422)

    def test_no_hardcoded_metadata_fallback(self):
        script = self.client.get('/static/app.js').text
        self.assertNotIn('const previews', script)
        self.assertNotIn('The Mentalist', script)
        self.assertIn('quickHunt', script)
