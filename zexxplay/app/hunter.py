import asyncio
import os
import re
import time
import uuid
from urllib.parse import parse_qs, quote_plus, urljoin, urlsplit
from bs4 import BeautifulSoup
from .extract import candidates, verify
from .network import Blocked, FetchError, safe_url

# A public, non-addon web directory is a discovery starting point, not proof
# of availability or permission to view every indexed channel. Never added to
# title-specific hunts: live TV channels are not matches for TMDB movies.
PUBLIC_DIRECTORY = 'https://iptv-org.github.io/iptv/index.m3u'
QUERY_SUFFIXES = ('m3u8', 'HLS stream', 'public live playlist', 'watch HLS', 'streaming playlist', 'live m3u8')


class Hunter:
    def __init__(self, web, store):
        self.web, self.store = web, store
        self.tasks = {}

    def launch(self, job):
        task = asyncio.create_task(self.run(job))
        self.tasks[job['id']] = task
        task.add_done_callback(lambda _: self.tasks.pop(job['id'], None))

    def capacity(self):
        if sum(not t.done() for t in self.tasks.values()) >= 2:
            raise ValueError('Two hunts are already running; stop one first')

    async def start(self, request):
        self.capacity()
        ident = uuid.uuid4().hex
        job = dict(request, id=ident, status='queued', created=time.time(), cycles=0,
                   pages=0, candidates=0, verified=0, blocked=0, failures=0,
                   target_sources=request.get('target_sources', 1000), search_round=0)
        seeds = list(job['seeds'])
        if job.get('use_public_directory', False) and not job['query'].strip():
            seeds.append(PUBLIC_DIRECTORY)
        self.store.save_job(job)
        self.store.enqueue(ident, [dict(url=u, kind='page', depth=0, found_on='user seed' if u != PUBLIC_DIRECTORY else 'public web directory') for u in dict.fromkeys(seeds)])
        self.launch(job)
        return job

    async def resume(self, ident):
        self.capacity()
        job = self.store.job(ident)
        if not job:
            raise ValueError('Hunt not found')
        if ident in self.tasks:
            raise ValueError('This hunt is already running')
        job.setdefault('target_sources', 1000)
        job.setdefault('search_round', 0)
        job['status'] = 'queued'
        self.store.save_job(job)
        self.launch(job)
        return job

    async def stop(self, ident):
        task = self.tasks.get(ident)
        if task:
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass
        return self.store.job(ident)

    async def close(self):
        for ident in list(self.tasks):
            await self.stop(ident)

    async def search(self, query, job):
        if not query and not job.get('use_public_directory'):
            return []
        round_number = job.get('search_round', 0)
        suffix = QUERY_SUFFIXES[round_number % len(QUERY_SUFFIXES)]
        page = (round_number // len(QUERY_SUFFIXES)) % 10
        text = ((query + ' ' + suffix) if query else ('public live television ' + suffix)).strip()
        job['search_round'] = round_number + 1
        token = os.getenv('BRAVE_SEARCH_API_KEY')
        if token:
            import aiohttp
            try:
                async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=12), trust_env=False) as session:
                    async with session.get('https://api.search.brave.com/res/v1/web/search', params={'q': text, 'count': 20, 'offset': page}, headers={'X-Subscription-Token': token}, allow_redirects=False) as response:
                        if response.status != 200:
                            raise FetchError(f'Brave search HTTP {response.status}')
                        data = await response.json()
                urls = []
                for result in data.get('web', {}).get('results', []):
                    try:
                        urls.append(safe_url(result['url']))
                    except (KeyError, FetchError):
                        continue
                return urls[:20]
            except Exception:
                self.store.event(job['id'], 'search_error', 'Brave search unavailable; trying public HTML search')
        url = 'https://html.duckduckgo.com/html/?q=' + quote_plus(text) + '&s=' + str(page * 30)
        try:
            if not await self.web.allowed(url):
                raise Blocked('Search engine robots policy or access challenge disallows this crawl')
            doc = await self.web.get(url)
            soup = BeautifulSoup(doc.text, 'html.parser')
            urls = []
            for a in soup.select('a.result__a'):
                raw = urljoin(doc.url, a.get('href', ''))
                raw = parse_qs(urlsplit(raw).query).get('uddg', [raw])[0]
                try:
                    urls.append(safe_url(raw))
                except FetchError:
                    continue
            if not urls:
                self.store.event(job['id'], 'search_empty', 'Search returned no usable results. No synthetic results added; queued website candidates still run.')
            return urls[:30]
        except FetchError as exc:
            self.store.event(job['id'], 'search_blocked', str(exc))
            return []

    async def run(self, job):
        ident = job['id']
        try:
            while self.store.result_count(ident) < job['target_sources']:
                job['status'] = 'running'
                job['cycles'] += 1
                self.store.save_job(job)
                seeds = await self.search(job['query'], job)
                self.store.enqueue(ident, [dict(url=u, kind='page', depth=0, found_on='web search') for u in seeds])
                count = 0
                while count < job['max_pages'] and self.store.result_count(ident) < job['target_sources']:
                    batch = self.store.claim(ident, min(8, job['max_pages'] - count))
                    if not batch:
                        break
                    await asyncio.gather(*(self.scan(job, record) for record in batch))
                    count += len(batch)
                    job['verified'] = self.store.result_count(ident)
                    job['queue'] = self.store.queue_stats(ident)
                    self.store.save_job(job)
                job['verified'] = self.store.result_count(ident)
                job['queue'] = self.store.queue_stats(ident)
                if job['verified'] >= job['target_sources']:
                    job['status'] = 'target_reached'
                    self.store.event(ident, 'target_reached', f"Verified URL target reached: {job['verified']}. This does not establish title identity or 1,000 independent servers.")
                    break
                if not job['continuous']:
                    job['status'] = 'completed'
                    break
                # Keep draining newly discovered work; do not throw away the
                # frontier or force a 90-second pause after a tiny batch.
                if job['queue']['pending'] and count >= job['max_pages']:
                    await asyncio.sleep(2)
                    continue
                job['status'] = 'waiting'
                self.store.save_job(job)
                self.store.event(ident, 'waiting', f"{job['verified']}/{job['target_sources']} verified URLs; {job['queue']['pending']} queued. Continuing when more work/retries are available.")
                await asyncio.sleep(90)
            else:
                job['status'] = 'target_reached'
        except asyncio.CancelledError:
            job['status'] = 'stopped'
            raise
        except Exception as exc:
            job['status'] = 'failed'
            self.store.event(ident, 'error', f'Worker failure: {type(exc).__name__}')
        finally:
            self.store.save_job(job)

    async def scan(self, job, record):
        ident, url = job['id'], record['url']
        retry = False
        cancelled = False
        try:
            if self.store.has_result(ident, url):
                return
            if not await self.web.allowed(url):
                raise Blocked('robots.txt disallows crawling or host policy could not be verified')
            if record['kind'] == 'media':
                job['candidates'] += 1
                await self.validate(job, url, record['found_on'])
            else:
                # Public M3U directories can legitimately contain thousands of
                # entries; allow a bounded 16 MB read instead of truncating them.
                doc = await self.web.get(url, max_body=16_000_000) if re.search(r'\.m3u(?:\?|$)', url, re.I) else await self.web.get(url)
                job['pages'] += 1
                media, pages = candidates(doc.text, doc.url, doc.content_type)
                if job['render_js'] and not media and 'html' in doc.content_type:
                    from .browser import render
                    rendered, observed = await render(self.web, doc.url)
                    dynamic_media, dynamic_pages = candidates(rendered, doc.url)
                    media |= dynamic_media | observed
                    pages |= dynamic_pages
                records = [dict(url=c, kind='media', depth=record['depth'], found_on=doc.url) for c in media]
                # A direct HLS seed has the same URL as its frontier page.
                # Convert it in place instead of enqueueing a duplicate PK.
                if url in media:
                    job['candidates'] += 1
                    await self.validate(job, url, record['found_on'] or doc.url)
                    records = [r for r in records if r['url'] != url]
                if record['depth'] < job['max_depth']:
                    terms = set(re.findall(r'\w+', job['query'].lower()))
                    ranked = sorted(pages, key=lambda x: -(sum(t in x.lower() for t in terms) + 2 * bool(re.search(r'watch|embed|player|video|hls', x, re.I))))
                    records.extend(dict(url=c, kind='page', depth=record['depth'] + 1, found_on=doc.url) for c in ranked[:200])
                added = self.store.enqueue(ident, records)
                if added:
                    self.store.event(ident, 'queued', f'{added} new URLs queued from {urlsplit(doc.url).hostname}; candidates are not verified sources')
        except asyncio.CancelledError:
            cancelled = True
            raise
        except Blocked as exc:
            job['blocked'] += 1
            retry = True
            self.store.event(ident, 'blocked', f'{urlsplit(url).hostname}: {exc}')
        except (FetchError, ValueError) as exc:
            job['failures'] += 1
            retry = 'HTTP 404' not in str(exc) and 'Not an HLS' not in str(exc) and 'Encrypted playlist' not in str(exc)
            self.store.event(ident, 'rejected' if record['kind'] == 'media' else 'fetch_error', f'{urlsplit(url).hostname}: {exc}')
        finally:
            if cancelled:
                self.store.release(ident, record)
            else:
                self.store.finish(ident, record, retry=retry)
            self.store.save_job(job)

    async def validate(self, job, url, found_on):
        item = await verify(self.web, url)
        ident = job['id']
        if self.store.result_count(ident) < job['target_sources']:
            item.update(found_on=found_on, discovered=time.time(), query=job['query'], identity='unverified')
            self.store.result(ident, item)
            job['verified'] = self.store.result_count(ident)
            self.store.event(ident, 'verified', f"{job['verified']}/{job['target_sources']} HLS URLs checked: {urlsplit(url).hostname}; title identity not verified")
