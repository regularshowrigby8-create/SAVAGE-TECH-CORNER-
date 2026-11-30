# Setup-free challenge handling for Nova finders

Status: **planned integration, not implemented CAPTCHA solving**. This is a
requirement of the existing `discovery-fallback` stage, after admission,
verification and lifecycle fixes. No external API, credentials, dependency or
solver service has been embedded by adding this plan.

## Upstream assessment (2026-11-30)

The repositories and their README/license metadata were inspected via GitHub.
Their advertised coverage is not a guarantee that any particular provider will
accept a request. No live CAPTCHA bypass was tested.

| Project | Inspected revision | License metadata | Deployment implications |
|---|---|---|---|
| [TRAWL](https://github.com/germondai/trawl) | `b2bb0485d2fd4f9b194fa0926f79396663700f93` | AGPL-3.0 | Self-hosted service with a browser runtime. Its documented Docker image is `ghcr.io/germondai/trawl:1.12.0`; native endpoint `/scrape`. Not an Android library. |
| [SeleniumBase](https://github.com/seleniumbase/SeleniumBase) | `98a165fc63707e92ea16aed724c3b3c8c4f3aedc` | MIT | Python/browser automation runtime; not a setup-free Kotlin dependency. |
| [Camoufox](https://github.com/daijro/camoufox) | `5f04e725bd884f33e8b8848d0335b245e71e36f7` | MPL-2.0 | Custom browser plus Python/Node drivers; packaging it as an ordinary Android HTTP library is not supported by the inspected integration instructions. |
| [Patchright](https://github.com/Kaliiiiiiiiii-Vinyzu/patchright) | `521ad98adbb35e09c135864058428b117bf47be8` | Apache-2.0 | Patched Playwright/browser installation; a server wrapper would still need hosting and maintenance. |

The supplied `docker run ... germondai/trawl` command is not the current README's
published image command. TRAWL advertises compatibility modes, but that is not
proof that an arbitrary `/v1` request will work without configuring/deploying a
server. The current README itself distinguishes receiving HTML from proving a
CAPTCHA was solved. Importing AGPL code also needs a licensing decision; it
must not be silently copied into the Android application.

`http://localhost:8191` on a TV or phone refers to that device, not the developer's
machine or a GitHub Actions runner. No service listens there in Nova. Baking that
URL into an APK would introduce a broken dependency, not a fallback. No public
shared proxy or third-party paid CAPTCHA service will be enabled by default.

## Chosen no-server alternative

Reuse the existing Android `FinderBrowser` (Chromium WebView) and session-aware
finder HTTP client. Both already live under `src/main`, so the mechanism can be
shared by TV and mobile without Docker, a Python interpreter, a solver key or a
second browser engine. A working Android System WebView is a device prerequisite;
if absent or disabled, report browser-unavailable rather than crash or claim
clearance. WebView is not stealth automation and may be refused by providers.

This is a **bounded rendering/session fallback**, not a promise of automatic
Turnstile, reCAPTCHA, hCaptcha or other interactive CAPTCHA solving. If a site
requires interaction, report it as blocked/verification-required. Do not automate
clicking unknown widgets or assume an invisible WebView satisfies them. An
in-app user-assisted flow would be separate UI work with TV remote support.

## Actual integration gaps found

1. The new `servers/Net.kt` client does not use `FinderBrowser` or the translated
   finder's cookie store. Hardening `HttpClient.kt` alone will not reach it.
2. `FinderHttp.solve()` invokes `page.mint(...)` but ignores its returned cookie
   map, despite comments describing browser-to-HTTP transfer. It is not evidence
   that subsequent HTTP calls carry browser clearance.
3. `FinderBrowser.load()` puts its timeout inside `gate.withLock`. Time spent
   queued for the shared browser is therefore outside that local timeout.
4. The browser returns DOM text without a verified HTTP status/final-navigation
   record. It must not be wrapped as a fabricated successful HTTP response.
5. The existing network log uses a mutable list from WebView callbacks. Its
   threading and navigation ownership need tests before relying on it for
   expansion or provenance.

## Planned request ladder and constraints

1. Run offline admission and safe-URL checks first. Corporate/static hosts,
   private targets and disallowed schemes never reach a browser fallback.
2. Try bounded direct HTTP with an origin-scoped session.
3. Detect actual challenge pages, including challenge pages served as HTTP 200.
   An ordinary page mentioning Cloudflare or embedding an unrelated CAPTCHA
   widget is not sufficient evidence that the page itself is blocked.
4. Permit at most one browser fallback per candidate within the remaining round
   budget. Include waiting for browser ownership in the deadline. Do not send
   JSON APIs, large downloads or media probes through a browser indiscriminately.
5. Keep navigation ownership, safe redirect policy, final URL and session scope
   intact. Any cookie bridge must preserve safe host/path/secure/expiry scope;
   never broadcast clearance or credentials to other origins. Some providers
   bind sessions to browser identity and cannot be cleared by copying cookies.
6. Retry the real HTTP request if appropriate. Do not synthesize HTTP 200 from
   arbitrary rendered text or turn a CAPTCHA response into an accepted source.
7. Re-run normal SITE/ADDON verification and extraction on the resulting content.
   Challenge clearance is not a substitute for live catalogue/stream checks.
8. If still challenged, log BLOCKED with a reason and cooldown. Continue with
   independent adapters and revalidated last-known-good candidates. If all
   lanes fail, return a degraded/empty result rather than a fabricated pass.

## Required tests before integration approval

- HTTP 200/403 challenge pages are never accepted as catalogue pages/manifests.
- Normal pages mentioning challenge providers are not falsely classified.
- Browser lock wait, rendering and retries respect the shared deadline.
- Cancellation releases only the current browser/navigation owner.
- Cross-origin redirects and private network targets remain prohibited.
- Cookies cannot leak between tenants/origins or be broadened during transfer.
- Browser-unavailable and interactive-verification-required are observable.
- Real response status and final URL cannot be replaced with invented values.
- Both TV and mobile retain their ordinary direct HTTP/media paths.

The existing sequential verifier must run after each implementation increment.
Android/WebView behavior needs Android tests and a device/emulator check; the
standalone Kotlin logic suite cannot prove WebView rendering or CAPTCHA clearance.
