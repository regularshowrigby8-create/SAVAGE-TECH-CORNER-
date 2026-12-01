"""Optional JS rendering through the same guarded, rate-limited HTTP transport.

No stealth patches, CAPTCHA solver, login automation or browser session import.
Every page/subresource request is intercepted; browser websocket traffic is closed.
"""
import asyncio
from .network import Blocked, FetchError

async def render(web, url):
    try:
        from playwright.async_api import async_playwright
    except ImportError:
        raise FetchError('Browser rendering not installed') from None
    observed = set()
    async def run():
        async with async_playwright() as p:
            browser = await p.chromium.launch(headless=True, args=['--disable-background-networking', '--disable-quic'])
            try:
                context = await browser.new_context(service_workers='block', accept_downloads=False)
                await context.route_web_socket('**/*', lambda ws: ws.close())
                async def route_request(route):
                    request = route.request
                    if request.resource_type == 'media':
                        observed.add(request.url)
                    if request.method != 'GET' or request.resource_type in ('image', 'font', 'media'):
                        await route.abort()
                        return
                    try:
                        doc = await web.get(request.url)
                        if 'mpegurl' in doc.content_type or doc.body.lstrip().startswith(b'#EXTM3U'):
                            observed.add(doc.url)
                        await route.fulfill(status=doc.status, body=doc.body, headers={'Content-Type': doc.content_type})
                    except (FetchError, ValueError):
                        await route.abort()
                await context.route('**/*', route_request)
                page = await context.new_page()
                await page.goto(url, wait_until='domcontentloaded', timeout=20000)
                await page.wait_for_timeout(3500)
                text = await page.content()
                if any(x in text.lower() for x in ('g-recaptcha', 'hcaptcha', 'cf-turnstile', 'verify you are human')):
                    raise Blocked('Browser encountered a CAPTCHA; manual authorized access required')
                return text, observed
            finally:
                await browser.close()
    try:
        return await asyncio.wait_for(run(), timeout=30)
    except FetchError:
        raise
    except Exception as exc:
        raise FetchError(f'Browser rendering failed ({type(exc).__name__}); install Chromium or inspect source access') from None
