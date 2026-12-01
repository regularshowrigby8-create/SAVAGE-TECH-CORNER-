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
