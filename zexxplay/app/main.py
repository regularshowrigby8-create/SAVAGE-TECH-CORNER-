import asyncio
import base64
import hashlib
import hmac
import json
import os
import re
import secrets
import time
from contextlib import asynccontextmanager
from pathlib import Path
from urllib.parse import urljoin, urlsplit

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, JSONResponse, Response
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field, field_validator

from .extract import playlist
from .hunter import Hunter
from .network import FetchError, Web, safe_url
from .store import Store

ROOT = Path(__file__).resolve().parents[1]
web = Web()
store = None
hunter = None
signing_key = secrets.token_bytes(32)

@asynccontextmanager
async def lifespan(app):
    global store, hunter
    store = Store()
    await web.start()
    hunter = Hunter(web, store)
    yield
    await hunter.close()
    await web.close()
    store.close()

app = FastAPI(title='zexxplay', version='0.2.0', lifespan=lifespan)

@app.middleware('http')
async def boundaries(request: Request, call_next):
    if request.method not in ('GET', 'HEAD', 'OPTIONS'):
        origin = request.headers.get('origin')
        if origin and urlsplit(origin).netloc != request.headers.get('host'):
            return JSONResponse({'detail': 'Cross-origin writes are not allowed'}, status_code=403)
        token = os.getenv('ZEXXPLAY_ADMIN_TOKEN')
        if token and not hmac.compare_digest(request.headers.get('x-admin-token', ''), token):
            return JSONResponse({'detail': 'Admin token required'}, status_code=401)
    response = await call_next(request)
    response.headers['X-Content-Type-Options'] = 'nosniff'
    response.headers['Referrer-Policy'] = 'no-referrer'
    response.headers['Content-Security-Policy'] = "default-src 'self'; img-src 'self' https://image.tmdb.org data:; style-src 'self'; script-src 'self'; connect-src 'self'; media-src 'self' blob:; worker-src blob:; frame-ancestors 'self' https://*.e2b.app; base-uri 'none'; form-action 'self'"
    return response

class HuntRequest(BaseModel):
    query: str = Field(default='', max_length=160)
    seeds: list[str] = Field(default_factory=list, max_length=15)
    continuous: bool = False
    render_js: bool = False
    max_pages: int = Field(default=100, ge=1, le=500)
    target_sources: int = Field(default=1000, ge=1, le=10000)
    use_public_directory: bool = False
    max_depth: int = Field(default=3, ge=0, le=5)

    @field_validator('seeds')
    @classmethod
    def validate_seeds(cls, values):
        try:
            return list(dict.fromkeys(safe_url(v.strip()) for v in values if v.strip()))
        except FetchError as exc:
            raise ValueError(str(exc)) from None

@app.get('/healthz')
async def health():
    return {'ok': True, 'app': 'zexxplay', 'version': '0.2.0'}

@app.get('/api/config')
async def config():
    return {'tmdb_configured': bool(any(tmdb_credentials())),
            'tmdb_source': 'environment' if os.getenv('TMDB_ACCESS_TOKEN') or os.getenv('TMDB_API_KEY') else 'saved_server' if any(tmdb_credentials()) else 'unconfigured',
            'search': 'brave' if os.getenv('BRAVE_SEARCH_API_KEY') else 'public_html',
            'browser_enabled': os.getenv('ZEXXPLAY_BROWSER', '0') == '1',
            'admin_required': bool(os.getenv('ZEXXPLAY_ADMIN_TOKEN')),
            'network_note': 'Only public pages. Access challenges are reported, never bypassed.'}

@app.post('/api/hunts', status_code=202)
async def create_hunt(body: HuntRequest):
    if not body.query.strip() and not body.seeds and not body.use_public_directory:
        raise HTTPException(422, 'Enter a search query or at least one public source URL')
    if body.render_js and os.getenv('ZEXXPLAY_BROWSER', '0') != '1':
        raise HTTPException(422, 'Browser rendering is disabled. Install Chromium and set ZEXXPLAY_BROWSER=1.')
    try:
        return await hunter.start(body.model_dump())
    except ValueError as exc:
        raise HTTPException(409, str(exc)) from None

@app.get('/api/hunts')
async def hunts():
    return store.jobs()

@app.get('/api/hunts/{ident}')
async def hunt(ident: str, limit: int = 100, offset: int = 0):
    job = store.job(ident)
    if not job:
        raise HTTPException(404, 'Hunt not found')
    if not 1 <= limit <= 200 or offset < 0:
        raise HTTPException(422, 'Invalid result pagination')
    total = store.result_count(ident)
    return {'job': job, 'results': store.results(ident, limit, offset), 'events': store.events(ident),
            'total_results': total, 'queue': store.queue_stats(ident), 'limit': limit, 'offset': offset,
            'has_more': offset + limit < total}

@app.post('/api/hunts/{ident}/stop')
async def stop(ident: str):
    result = await hunter.stop(ident)
    if not result:
        raise HTTPException(404, 'Hunt not found')
    return result

@app.post('/api/hunts/{ident}/resume')
async def resume(ident: str):
    try:
        return await hunter.resume(ident)
    except ValueError as exc:
        raise HTTPException(409, str(exc)) from None


def tmdb_credentials():
    token, key = os.getenv('TMDB_ACCESS_TOKEN') or None, os.getenv('TMDB_API_KEY') or None
    if token or key:
        return token, key
    saved = store.setting('tmdb_credential') if store else ''
    return (saved, None) if saved.startswith('eyJ') else (None, saved or None)


class TmdbSetup(BaseModel):
    credential: str = Field(min_length=32, max_length=2048)


async def validate_tmdb_credential(credential):
    import aiohttp
    token = credential.startswith('eyJ')
    if not token and not re.fullmatch(r'[a-fA-F0-9]{32}', credential):
        raise HTTPException(422, 'Enter a TMDB v3 API key or v4 read-access token')
    try:
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=12), trust_env=False) as session:
            async with session.get('https://api.themoviedb.org/3/configuration',
                                   params={} if token else {'api_key': credential},
                                   headers={'Authorization': 'Bearer ' + credential} if token else {},
                                   allow_redirects=False) as response:
                if response.status != 200:
                    raise HTTPException(422, f'TMDB rejected the credential (HTTP {response.status})')
                data = await response.json()
                if not data.get('images'):
                    raise HTTPException(502, 'TMDB configuration response could not be validated')
    except (aiohttp.ClientError, asyncio.TimeoutError):
        raise HTTPException(502, 'Could not validate the TMDB credential; nothing was saved') from None


@app.post('/api/settings/tmdb')
async def setup_tmdb(body: TmdbSetup):
    credential = body.credential.strip()
    await validate_tmdb_credential(credential)
    store.set_setting('tmdb_credential', credential)
    TMDB_CACHE.clear()
    return {'ok': True, 'message': 'Validated and saved on the server; catalog cards now use live TMDB. Credentials are never returned to clients.'}


TMDB_CACHE = {}
@app.get('/api/catalog')
async def catalog(kind: str = 'trending', q: str = '', page: int = 1):
    routes = {'trending': '/trending/all/day', 'movies': '/movie/popular', 'series': '/tv/popular', 'top': '/movie/top_rated', 'search': '/search/multi'}
    if kind not in routes or not 1 <= page <= 100 or len(q) > 160:
        raise HTTPException(422, 'Invalid catalog request')
    token, key = tmdb_credentials()
    if not token and not key:
        raise HTTPException(503, 'TMDB is installed but needs TMDB_ACCESS_TOKEN or TMDB_API_KEY on the server. TMDB supplies metadata, not video streams.')
    cache_key = (kind, q, page)
    cached = TMDB_CACHE.get(cache_key)
    if cached and time.monotonic() - cached[0] < 300:
        return cached[1]
    import aiohttp
    params = {'page': str(page), 'include_adult': 'false', 'language': 'en-US'}
    if q:
        params['query'] = q
    if not token:
        params['api_key'] = key
    try:
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=12), trust_env=False) as session:
            async with session.get('https://api.themoviedb.org/3' + routes[kind], params=params, headers={'Authorization': 'Bearer ' + token} if token else {}, allow_redirects=False) as r:
                if r.status != 200:
                    raise HTTPException(502, f'TMDB returned HTTP {r.status}')
                data = await r.json()
        if len(TMDB_CACHE) > 100:
            TMDB_CACHE.clear()
        TMDB_CACHE[cache_key] = (time.monotonic(), data)
        return data
    except (aiohttp.ClientError, asyncio.TimeoutError):
        raise HTTPException(502, 'TMDB connection unavailable') from None

def media_ticket(url):
    data = base64.urlsafe_b64encode(json.dumps({'u': url, 'e': int(time.time()) + 3600}).encode()).decode().rstrip('=')
    sig = hmac.new(signing_key, data.encode(), hashlib.sha256).hexdigest()
    return '/api/media/' + data + '.' + sig

def open_ticket(ticket):
    try:
        data, sig = ticket.rsplit('.', 1)
        expected = hmac.new(signing_key, data.encode(), hashlib.sha256).hexdigest()
        if len(data) > 8192 or not hmac.compare_digest(sig, expected):
            raise ValueError()
        obj = json.loads(base64.urlsafe_b64decode(data + '=' * (-len(data) % 4)))
        if obj['e'] < time.time():
            raise ValueError()
        return safe_url(obj['u'])
    except (ValueError, KeyError, TypeError, FetchError):
        raise HTTPException(403, 'Invalid or expired media session') from None

class PlayRequest(BaseModel):
    url: str = Field(max_length=4096)

@app.post('/api/hunts/{ident}/play')
async def play(ident: str, body: PlayRequest):
    found = store.has_result(ident, body.url)
    if not found:
        raise HTTPException(404, 'Only a result verified by this hunt can be played')
    return {'url': media_ticket(body.url)}

@app.get('/api/media/{ticket}')
async def media(ticket: str):
    url = open_ticket(ticket)
    try:
        doc = await web.get(url, max_body=16_000_000)
        if doc.body.lstrip().startswith(b'#EXTM3U'):
            parsed = playlist(doc.text, doc.url)
            if parsed['encrypted']:
                raise FetchError('Encrypted playlists are not supported by this preview')
            if '#EXT-X-BYTERANGE' in doc.text:
                raise FetchError('Byte-range HLS playback is not yet supported')
            lines = []
            for line in doc.text.splitlines():
                if line.startswith('#'):
                    line = re.sub(r'URI="([^"]+)"', lambda m: 'URI="' + media_ticket(safe_url(urljoin(doc.url, m[1]))) + '"', line)
                elif line.strip():
                    line = media_ticket(safe_url(urljoin(doc.url, line.strip())))
                lines.append(line)
            return Response('\n'.join(lines), media_type='application/vnd.apple.mpegurl', headers={'Cache-Control': 'no-store'})
        # No general-purpose HTML proxy: only media objects may leave this endpoint.
        from .extract import media_bytes
        if not media_bytes(doc.body):
            raise FetchError('Upstream returned a non-media body')
        return Response(doc.body, media_type='video/mp2t' if doc.body[0] == 0x47 else 'video/mp4', headers={'Cache-Control': 'private, max-age=20'})
    except FetchError as exc:
        raise HTTPException(502, str(exc)) from None

app.mount('/static', StaticFiles(directory=ROOT / 'static'), name='static')
@app.get('/')
async def index():
    return FileResponse(ROOT / 'static/index.html')
