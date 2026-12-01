"""Bounded HTTP with public-only, DNS-pinned connections and polite host pacing."""
import asyncio
import ipaddress
import socket
import time
from dataclasses import dataclass
from urllib.parse import urljoin, urlsplit
from urllib.robotparser import RobotFileParser

import aiohttp
from aiohttp.abc import AbstractResolver

USER_AGENT = 'Zexxplay/0.1 (+public-page HLS discovery; respects robots.txt)'
MAX_BODY = 2_000_000

class FetchError(Exception):
    pass

class Blocked(FetchError):
    pass

def public_ip(value):
    ip = ipaddress.ip_address(value.split('%')[0])
    return ip.is_global and not ip.is_multicast and not ip.is_unspecified

def safe_url(value):
    try:
        u = urlsplit(value)
        if u.scheme not in ('http', 'https') or not u.hostname or u.username or u.password:
            raise ValueError()
        if u.port not in (None, 80, 443) or len(value) > 4096:
            raise ValueError()
        host = u.hostname.lower().rstrip('.')
        if '%' in host or host == 'localhost' or host.endswith(('.local', '.internal', '.localhost')):
            raise ValueError()
        try:
            if not public_ip(host):
                raise Blocked('Private or reserved address')
        except ValueError:
            if '.' not in host:
                raise Blocked('Local hostnames are not allowed')
        return u._replace(fragment='').geturl()
    except (ValueError, TypeError):
        raise Blocked('Only public HTTP(S) URLs on ports 80/443 are allowed') from None

class PublicResolver(AbstractResolver):
    async def resolve(self, host, port=0, family=socket.AF_INET):
        rows = await asyncio.get_running_loop().getaddrinfo(host, port, family=family, type=socket.SOCK_STREAM)
        if not rows or any(not public_ip(row[4][0]) for row in rows):
            raise OSError('DNS resolved to a private or reserved address')
        return [{'hostname': host, 'host': row[4][0], 'port': port, 'family': row[0], 'proto': row[2], 'flags': socket.AI_NUMERICHOST} for row in rows]

    async def close(self):
        pass

@dataclass
class Document:
    url: str
    body: bytes
    content_type: str
    status: int

    @property
    def text(self):
        return self.body.decode('utf-8-sig', errors='replace')

def is_challenge(doc):
    text = doc.body[:150_000].decode('utf-8', errors='ignore').lower()
    markers = ('cf-chl-', 'cf-turnstile', 'g-recaptcha', 'hcaptcha', 'verify you are human', 'checking your browser', 'just a moment...')
    return doc.status in (401, 403, 429) or ('html' in doc.content_type and any(m in text for m in markers))

class Web:
    def __init__(self, concurrency=5, delay=1.0):
        self.limit = asyncio.Semaphore(concurrency)
        self.delay = delay
        self.locks = {}
        self.next_at = {}
        self.cooldowns = {}
        self.robot_cache = {}
        self.session = None

    async def start(self):
        self.session = aiohttp.ClientSession(
            connector=aiohttp.TCPConnector(resolver=PublicResolver(), limit=8, ttl_dns_cache=30),
            timeout=aiohttp.ClientTimeout(total=15, connect=6),
            headers={'User-Agent': USER_AGENT}, trust_env=False,
            cookie_jar=aiohttp.DummyCookieJar(),
        )

    async def close(self):
        if self.session:
            await self.session.close()

    async def get(self, url, sample=False, max_body=MAX_BODY):
        url = safe_url(url)
        for _ in range(5):
            # DNS is checked by the connector at connection time, not just a preflight.
            host = urlsplit(url).hostname
            if self.cooldowns.get(host, 0) > time.monotonic():
                raise Blocked('Host cooling down after rate limit or access challenge')
            lock = self.locks.setdefault(host, asyncio.Lock())
            async with lock:
                await asyncio.sleep(max(0, self.next_at.get(host, 0) - time.monotonic()))
                try:
                    async with self.limit, self.session.get(url, allow_redirects=False, headers={'Range': 'bytes=0-65535'} if sample else {}) as r:
                        self.next_at[host] = time.monotonic() + self.delay
                        if r.status in (301, 302, 303, 307, 308):
                            url = safe_url(urljoin(url, r.headers.get('Location', '')))
                            continue
                        cap = 65536 if sample else max_body
                        data = bytearray()
                        async for chunk in r.content.iter_chunked(16384):
                            data.extend(chunk)
                            if len(data) > cap:
                                if sample:
                                    data = data[:cap]
                                    break
                                raise FetchError('Response exceeded configured safety limit')
                        doc = Document(str(r.url), bytes(data), r.headers.get('Content-Type', '').lower(), r.status)
                        if is_challenge(doc):
                            retry = r.headers.get('Retry-After', '')
                            cooldown = min(3600, max(60, int(retry))) if retry.isdigit() else 300
                            self.cooldowns[host] = time.monotonic() + cooldown
                            raise Blocked(f'HTTP {r.status}: access challenge/rate limit; no bypass attempted')
                        if r.status >= 400:
                            raise FetchError(f'HTTP {r.status}')
                        return doc
                except (aiohttp.ClientError, asyncio.TimeoutError, OSError) as exc:
                    raise FetchError(f'{type(exc).__name__}: request failed') from None
        raise FetchError('Too many redirects')

    async def allowed(self, url):
        u = urlsplit(safe_url(url))
        origin = f'{u.scheme}://{u.netloc}'
        cached = self.robot_cache.get(origin)
        if not cached or cached[0] < time.monotonic():
            parser = RobotFileParser()
            try:
                doc = await self.get(origin + '/robots.txt')
                parser.parse(doc.text.splitlines())
                policy = parser
            except Blocked:
                policy = False
            except FetchError as exc:
                # An absent robots file allows crawling; outages do not.
                policy = True if 'HTTP 404' in str(exc) or 'HTTP 410' in str(exc) else False
            self.robot_cache[origin] = (time.monotonic() + 600, policy)
        policy = self.robot_cache[origin][1]
        return policy if isinstance(policy, bool) else policy.can_fetch('Zexxplay', url)
