"""Static HTML/JSON HLS candidates and actual playlist validation."""
import html
import json
import re
from urllib.parse import urljoin, urlsplit
from bs4 import BeautifulSoup
from .network import FetchError, safe_url

HLS = re.compile(r'\.m3u8?(?:[?#]|$)', re.I)

def candidates(text, base, content_type='text/html'):
    media, pages = set(), set()
    normalized = html.unescape(text).replace('\\/', '/').replace('\\u0026', '&').replace('\\u003d', '=')
    def add(value, target):
        if not value or value.startswith(('data:', 'blob:', 'javascript:', '#')):
            return
        try:
            target.add(safe_url(urljoin(base, value.strip())))
        except FetchError:
            pass
    if normalized.lstrip().startswith('#EXTM3U'):
        if '#EXT-X-STREAM-INF:' in normalized or '#EXT-X-TARGETDURATION:' in normalized:
            return {base}, set()
        # A public M3U channel directory is a list of candidates, not itself
        # a verified HLS stream. Do not label or count the directory as media.
        for line in normalized.splitlines():
            if line.strip() and not line.lstrip().startswith('#'):
                add(line.strip(), media)
                if len(media) >= 20000:
                    break
        return media, set()
    soup = BeautifulSoup(normalized, 'html.parser')
    for tag in soup.find_all(['source', 'video', 'audio', 'iframe', 'a']):
        for attr in ('src', 'href', 'data-src', 'data-url', 'data-video', 'data-player', 'data-embed'):
            val = tag.get(attr, '')
            if not isinstance(val, str):
                continue
            if HLS.search(val) or 'mpegurl' in str(tag.get('type', '')).lower():
                add(val, media)
            elif tag.name == 'iframe' or tag.name == 'a':
                add(val, pages)
    # Includes relative, protocol-relative, escaped JS literals and extensionless
    # sources explicitly identified by a player field. Never executes JavaScript.
    for m in re.finditer(r'''["']([^"'\s<>]+\.m3u8?(?:\?[^"'\s<>]*)?)["']''', normalized, re.I):
        add(m.group(1), media)
    for m in re.finditer(r'''(?:["']?(?:file|hls|playlist|manifest)["']?)\s*[:=]\s*["']([^"'<>]+)["']''', normalized, re.I):
        add(m.group(1), media)
    # Public playlist directories often expose raw .m3u8 URLs in text.
    for value in re.findall(r'https?://[^\s"<>]+', normalized):
        value = value.rstrip("'`),.;")
        if HLS.search(value):
            add(value, media)
    if 'json' in content_type:
        try:
            def visit(obj):
                if isinstance(obj, dict):
                    for k, v in obj.items():
                        if isinstance(v, str) and (HLS.search(v) or k.lower() in ('hls', 'playlist', 'manifest', 'file')):
                            add(v, media)
                        else:
                            visit(v)
                elif isinstance(obj, list):
                    for v in obj:
                        visit(v)
            visit(json.loads(text))
        except (ValueError, RecursionError):
            pass
    return set(sorted(media)[:20000]), set(sorted(pages)[:500])

def playlist(text, base):
    lines = [s.strip() for s in text.lstrip('\ufeff').strip().splitlines() if s.strip()]
    if not lines or lines[0] != '#EXTM3U':
        raise FetchError('Not an HLS playlist: missing #EXTM3U')
    variants, segments, init = [], [], None
    bandwidth, resolution = None, None
    pending_variant = False
    encrypted = False
    for line in lines[1:]:
        if line.startswith(('#EXT-X-KEY:', '#EXT-X-SESSION-KEY:')) and not re.search(r'(?:^|,)METHOD=NONE(?:,|$)', line.split(':', 1)[1]):
            encrypted = True
        if line.startswith('#EXT-X-STREAM-INF:'):
            pending_variant = True
            b = re.search(r'(?:[:,])BANDWIDTH=(\d+)', line)
            r = re.search(r'RESOLUTION=(\d+x\d+)', line)
            bandwidth, resolution = int(b[1]) if b else None, r[1] if r else None
        elif line.startswith('#EXT-X-MAP:'):
            m = re.search(r'URI="([^"]+)"', line)
            if m:
                init = safe_url(urljoin(base, m[1]))
        elif not line.startswith('#'):
            url = safe_url(urljoin(base, line))
            if pending_variant:
                variants.append({'url': url, 'bandwidth': bandwidth, 'resolution': resolution})
                pending_variant = False
            else:
                segments.append(url)
    if not variants and not segments:
        raise FetchError('Playlist contains no variants or media segments')
    if segments and '#EXT-X-TARGETDURATION:' not in text:
        raise FetchError('M3U channel list is not an HLS media playlist')
    return {'variants': variants, 'segments': segments, 'init': init, 'encrypted': encrypted,
            'live': '#EXT-X-ENDLIST' not in text, 'segment_count': len(segments)}

def media_bytes(body):
    # MPEG-TS, fragmented MP4, packed AAC, or ID3-prefixed audio.
    return bool(body) and (body[0] == 0x47 or body[:3] == b'ID3' or
        (len(body) > 8 and body[4:8] in (b'ftyp', b'styp', b'moof', b'sidx')) or
        (len(body) > 2 and body[0] == 0xff and body[1] & 0xf6 == 0xf0))

async def verify(web, url):
    """Validate a master, one rendition and a bounded sample; never claim full playback."""
    root = await web.get(url)
    parsed = playlist(root.text, root.url)
    chosen, current = parsed, root
    for _ in range(3):
        if chosen['encrypted']:
            raise FetchError('Encrypted playlist: not verified; no key/DRM bypass attempted')
        if not chosen['variants']:
            break
        variant = min(chosen['variants'], key=lambda x: x['bandwidth'] or 10**12)
        current = await web.get(variant['url'])
        chosen = playlist(current.text, current.url)
    if chosen['variants']:
        raise FetchError('Nested master depth limit reached')
    if chosen['encrypted']:
        raise FetchError('Encrypted playlist: not verified')
    if not chosen['segments']:
        raise FetchError('No segments to verify')
    # Byte-range streams are sampled from the initialization segment when given.
    sample = await web.get(chosen['init'] or chosen['segments'][0], sample=True)
    if not media_bytes(sample.body):
        raise FetchError('Segment sample is not recognizable TS/MP4/AAC media')
    return {'url': root.url, 'rendition_url': current.url, 'status': 'segment_verified',
            'variants': parsed['variants'], 'live': chosen['live'],
            'segment_count': chosen['segment_count'], 'sample_bytes': len(sample.body),
            'verification': 'Valid HLS + one reachable media/init sample; full playback and title identity not verified'}
