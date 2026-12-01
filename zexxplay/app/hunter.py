import asyncio
import os
import re
import time
import uuid
from collections import deque
from urllib.parse import parse_qs, quote_plus, urljoin, urlsplit
from bs4 import BeautifulSoup
from .extract import candidates, verify
from .network import Blocked, FetchError, safe_url

DEMO_SEEDS = ['https://test-streams.mux.dev/']

class Hunter:
    def __init__(self, web, store):
        self.web, self.store = web, store
        self.tasks = {}

    async def start(self, request):
        if sum(not t.done() for t in self.tasks.values()) >= 2:
            raise ValueError('Two hunts are already running; stop one first')
        ident = uuid.uuid4().hex
        job = dict(request, id=ident, status='queued', created=time.time(), cycles=0, pages=0, candidates=0, verified=0, blocked=0, failures=0)
        self.store.save_job(job)
        task = asyncio.create_task(self.run(job))
        self.tasks[ident] = task
        task.add_done_callback(lambda _: self.tasks.pop(ident, None))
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
        if not query:
            return []
        token = os.getenv('BRAVE_SEARCH_API_KEY')
        # Optional Brave API is used through a dedicated fixed-origin client so
        # its secret is never forwarded to arbitrary crawl destinations.
        if token:
            import aiohttp
            try:
                async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=12), trust_env=False) as session:
                    async with session.get('https://api.search.brave.com/res/v1/web/search', params={'q': query + ' m3u8', 'count': 10}, headers={'X-Subscription-Token': token}, allow_redirects=False) as response:
                        if response.status != 200:
                            raise FetchError(f'Brave search HTTP {response.status}')
                        data = await response.json()
                return [safe_url(r['url']) for r in data.get('web', {}).get('results', []) if r.get('url')][:10]
            except Exception:
                self.store.event(job['id'], 'search_error', 'Brave search unavailable; trying public HTML search')
        url = 'https://html.duckduckgo.com/html/?q=' + quote_plus(query + ' m3u8')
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
                self.store.event(job['id'], 'search_empty', 'Search returned no usable results. No synthetic results added. Supply authorized website seeds or a Brave search key.')
            return urls[:10]
        except FetchError as exc:
            self.store.event(job['id'], 'search_blocked', str(exc))
            return []

    async def run(self, job):
        ident = job['id']
        validated = {}  # URL -> monotonic timestamp; revalidate after 5 minutes.
        try:
            while True:
                job['status'] = 'running'
                job['cycles'] += 1
                job['cycle_candidates'] = 0
                if len(validated) > 2000:
                    validated.clear()
                self.store.save_job(job)
                seeds = list(job['seeds'])
                seeds.extend(await self.search(job['query'], job))
                if not seeds:
                    self.store.event(ident, 'empty', 'No crawl seeds. Add public pages, an HLS URL, or an available search provider.')
                frontier = deque((u, 0) for u in dict.fromkeys(seeds))
                visited = set()
                count = 0
                while frontier and count < job['max_pages']:
                    batch = []
                    while frontier and len(batch) < 4 and count + len(batch) < job['max_pages']:
                        url, depth = frontier.popleft()
                        if url not in visited:
                            visited.add(url)
                            batch.append((url, depth))
                    if not batch:
                        continue
                    outcomes = await asyncio.gather(*(self.scan(job, u, d, validated) for u, d in batch))
                    count += len(batch)
                    terms = set(re.findall(r'\w+', job['query'].lower()))
                    for (url, depth), links in zip(batch, outcomes):
                        if depth < job['max_depth']:
                            # Prefer watch/player links and title-related paths;
                            # do not walk an unbounded unrelated web graph.
                            ranked = sorted(links, key=lambda x: -(sum(t in x.lower() for t in terms) + 2 * bool(re.search(r'watch|embed|player|video|hls', x, re.I))))
                            for link in ranked[:12]:
                                if len(frontier) < 200:
                                    frontier.append((link, depth + 1))
                job['verified'] = len(self.store.results(ident))
                if not job['continuous']:
                    job['status'] = 'completed'
                    break
                job['status'] = 'waiting'
                self.store.save_job(job)
                self.store.event(ident, 'waiting', 'Pass complete. Next pass in 90 seconds; server worker stays active when browser closes.')
                await asyncio.sleep(90)
        except asyncio.CancelledError:
            job['status'] = 'stopped'
            raise
        except Exception as exc:
            job['status'] = 'failed'
            self.store.event(ident, 'error', f'Worker failure: {type(exc).__name__}')
        finally:
            self.store.save_job(job)

    async def scan(self, job, url, depth, validated):
        ident = job['id']
        try:
            if not await self.web.allowed(url):
                raise Blocked('robots.txt disallows crawling or host policy could not be verified')
            doc = await self.web.get(url)
            job['pages'] += 1
            media, pages = candidates(doc.text, doc.url, doc.content_type)
            if job['render_js'] and not media and 'html' in doc.content_type:
                from .browser import render
                rendered, observed = await render(self.web, doc.url)
                dynamic_media, dynamic_pages = candidates(rendered, doc.url)
                media |= dynamic_media | observed
                pages |= dynamic_pages
            for candidate in sorted(media)[:12]:
                if job.get('cycle_candidates', 0) >= 40:
                    break
                if time.monotonic() - validated.get(candidate, -1000) < 300:
                    continue
                validated[candidate] = time.monotonic()
                job['candidates'] += 1
                job['cycle_candidates'] = job.get('cycle_candidates', 0) + 1
                try:
                    item = await verify(self.web, candidate)
                    item.update(found_on=doc.url, discovered=time.time(), query=job['query'], identity='unverified')
                    self.store.result(ident, item)
                    self.store.event(ident, 'verified', f'HLS + media sample verified at {urlsplit(candidate).hostname}; title identity not verified')
                except FetchError as exc:
                    job['failures'] += 1
                    self.store.event(ident, 'rejected', f'{urlsplit(candidate).hostname}: {exc}')
            self.store.save_job(job)
            return pages
        except Blocked as exc:
            job['blocked'] += 1
            self.store.event(ident, 'blocked', f'{urlsplit(url).hostname}: {exc}')
        except (FetchError, ValueError) as exc:
            job['failures'] += 1
            self.store.event(ident, 'fetch_error', f'{urlsplit(url).hostname}: {exc}')
        self.store.save_job(job)
        return set()
