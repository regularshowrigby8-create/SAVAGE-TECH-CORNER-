"""Actual public-network smoke test, not a mocked provider success."""
import json
import time
import urllib.request

BASE = 'http://127.0.0.1:8000'
def request(path, data=None):
    raw = None if data is None else json.dumps(data).encode()
    req = urllib.request.Request(BASE + path, raw, {'Content-Type': 'application/json'})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)

for _ in range(30):
    try:
        assert request('/healthz')['app'] == 'zexxplay'
        break
    except Exception:
        time.sleep(1)
else:
    raise SystemExit('Application failed to start')

job = request('/api/hunts', {'seeds':['https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8'], 'max_pages':1, 'max_depth':0})
for _ in range(45):
    snapshot = request('/api/hunts/' + job['id'])
    if snapshot['job']['status'] in ('completed', 'failed'):
        if not snapshot['results']:
            raise SystemExit('Live verification found no HLS media: ' + json.dumps(snapshot['events']))
        result = snapshot['results'][0]
        assert result['status'] == 'segment_verified' and result['sample_bytes'] > 0
        session = request('/api/hunts/' + job['id'] + '/play', {'url':result['url']})
        with urllib.request.urlopen(BASE + session['url'], timeout=30) as r:
            manifest = r.read().decode()
        assert manifest.startswith('#EXTM3U') and '/api/media/' in manifest
        print('LIVE HLS VERIFIED: public master, rendition, media sample and signed playlist proxy')
        print('Sample bytes:', result['sample_bytes'], '; segment count:', result['segment_count'])
        break
    time.sleep(2)
else:
    raise SystemExit('Live HLS check timed out')

config = request('/api/config')
if config['tmdb_configured']:
    catalog = request('/api/catalog')
    assert catalog.get('results') and catalog['results'][0].get('id')
    print('LIVE TMDB VERIFIED: catalog returned actual API titles')
else:
    import urllib.error
    try:
        request('/api/catalog')
        raise AssertionError('An unconfigured catalog must not return placeholder cards')
    except urllib.error.HTTPError as exc:
        assert exc.code == 503
    print('TMDB NOT CONFIGURED: explicit 503, no placeholder catalog')
