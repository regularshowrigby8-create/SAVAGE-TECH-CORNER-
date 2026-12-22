# BingeBox24 live extraction report

- Watch page: https://reanime.cz/watch/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu?ep=latest
- Embed URLs discovered: 2 {'flixcloud.cc': 2}
- **Servers extracted: 3**

## Servers

| # | Server URL | Found by | Playable by app player |
|---|---|---|---|
| 1 | `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD8s5ctue9B5ZvrOdTlBsfVLavDvdsBjkiMdp/audio/native.m3u8` | playwright-sniff | no |
| 2 | `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD8s5ctue9B5ZvrOdTlBsfVLavDvdsBjkiMdp/video.m3u8` | playwright-sniff | no |
| 3 | `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD9fsGFPgNeLovjry7erGi9g1dE9LkIaBGqgh/master.m3u8` | playwright-sniff | no |

## Playback verification (Nova own-player headers)

Each extracted server fetched the way Nova's player fetches it (browser UA; Referer = origin embed page when needed).

- `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD8s5ctue9B5ZvrOdTlBsfVLavDvdsBjkiMdp/audio/native.m3u8` host=fetch8.flixcloud.cc playable=False via=None referer=https://reanime.cz/watch/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu?ep=latest attempts=[{'via': 'bare', 'status': 200, 'extm3u': False, 'ok': False, 'ctype': 'application/vnd.apple.mpegurl', 'body': '6y9m86vqsHIM/mgePV7cO7huVhE1pNEVsfI8B9fOab7wRmv1r+THE0rCHih5aNNctGFRbAjFoWnHqRh74odovKxaDcXS7dxNHI5VciVixhScAwhuFPq6H62bUBqptR3emyNx6dzv71tq42RnSCulMa9wKQg0pcsb'}, {'via': 'nova-referer', 'status': 200, 'extm3u': False, 'ok': False, 'ctype': 'application/vnd.apple.mpegurl', 'body': '6y9m86vqsHIM/mgePV7cO7huVhE1pNEVsfI8B9fOab7wRmv1r+THE0rCHih5aNNctGFRbAjFoWnHqRh74odovKxaDcXS7dxNHI5VciVixhScAwhuFPq6H62bUBqptR3emyNx6dzv71tq42RnSCulMa9wKQg0pcsb'}, {'via': 'browser-session', 'status': None, 'extm3u': False, 'ok': False}]
- `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD8s5ctue9B5ZvrOdTlBsfVLavDvdsBjkiMdp/video.m3u8` host=fetch8.flixcloud.cc playable=False via=None referer=https://reanime.cz/watch/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu?ep=latest attempts=[{'via': 'bare', 'status': 200, 'extm3u': False, 'ok': False, 'ctype': 'application/vnd.apple.mpegurl', 'body': '6y9m86vqsHIM/mgePV7cO7huVhE1pNEVsfI8B9fOab7wRmv1r+THE0rCHih5aNNctGFRbAjFoWnHqRh74odovKxaDcXS7dxNHI5VciVixhScAwhuFPq6H62bUBqptR3emyNx6dzv71tq42RnSCulMa9wKQg0pcsb'}, {'via': 'nova-referer', 'status': 200, 'extm3u': False, 'ok': False, 'ctype': 'application/vnd.apple.mpegurl', 'body': '6y9m86vqsHIM/mgePV7cO7huVhE1pNEVsfI8B9fOab7wRmv1r+THE0rCHih5aNNctGFRbAjFoWnHqRh74odovKxaDcXS7dxNHI5VciVixhScAwhuFPq6H62bUBqptR3emyNx6dzv71tq42RnSCulMa9wKQg0pcsb'}, {'via': 'browser-session', 'status': None, 'extm3u': False, 'ok': False}]
- `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD9fsGFPgNeLovjry7erGi9g1dE9LkIaBGqgh/master.m3u8` host=fetch8.flixcloud.cc playable=False via=None referer=https://reanime.cz/watch/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu?ep=latest attempts=[{'via': 'bare', 'status': 200, 'extm3u': False, 'ok': False, 'ctype': 'application/vnd.apple.mpegurl', 'body': '6y9m86vqsHIM/mgePV7cJrhlPxU/vqNp/+w4GtDOAKGFL3rup+OxIX/+DQtFQrg/0XA+EyWgtBOx8l8j8Ycx4+pGcuaonrA5aP4NaHp2n1LReS0RNc27FJS7FDThwXTIjSx/8qqN2CFq6BwLRVK+I7h7KR8kzcAf'}, {'via': 'nova-referer', 'status': 200, 'extm3u': False, 'ok': False, 'ctype': 'application/vnd.apple.mpegurl', 'body': '6y9m86vqsHIM/mgePV7cJrhlPxU/vqNp/+w4GtDOAKGFL3rup+OxIX/+DQtFQrg/0XA+EyWgtBOx8l8j8Ycx4+pGcuaonrA5aP4NaHp2n1LReS0RNc27FJS7FDThwXTIjSx/8qqN2CFq6BwLRVK+I7h7KR8kzcAf'}, {'via': 'browser-session', 'status': None, 'extm3u': False, 'ok': False}]

## Would the app list these as individual usable servers?

| Embed | Label in app | Listed | Media | Static hits | Via |
|---|---|---|---|---|---|
| `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1` | HD-1 | False | 0 | 0 | none |
| `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1&autoPlay=true&skI=false&skO=false&a=1&project_r_ts=1797963521873` | flixcloud.cc | True | 3 | 0 | stage5-sniff |

## Embeds discovered

- `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1`
- `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1&autoPlay=true&skI=false&skO=false&a=1&project_r_ts=1797963521873`

## Per-method detail

### nova_postjs

- direct: []
- stage2: []
- tier13: []
- embeds: ['https://flixcloud.cc/e/m4qqb5ua1vqh?v=1&autoPlay=true&skI=false&skO=false&a=1&project_r_ts=1797963521873']

### playwright

- media requests captured: 3
  - `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD8s5ctue9B5ZvrOdTlBsfVLavDvdsBjkiMdp/audio/native.m3u8`
  - `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD8s5ctue9B5ZvrOdTlBsfVLavDvdsBjkiMdp/video.m3u8`
  - `https://fetch8.flixcloud.cc/_v8/8qNPfhcPRZJ3hTRzA0OxD9fsGFPgNeLovjry7erGi9g1dE9LkIaBGqgh/master.m3u8`
- server-picker / play labels seen in DOM:
  - Search anime... / ⌘ / S / EN / JP / SIGN IN / Watch The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life Episode 12 / Home / The Laid-Off Cheat-Granti
  - Search anime... / ⌘ / S / EN / JP / SIGN IN / Watch The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life Episode 12 / Home / The Laid-Off Cheat-Granti
  - Home / The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life / Episode 12 /  / Loading player... /  / If episode is not working, please report it, and 
  - Home / The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life / Episode 12 /  / Loading player... /  / If episode is not working, please report it, and 
  - Home / The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life / Episode 12 /  / Loading player... /  / If episode is not working, please report it, and 
  - Loading player...
  - Loading player...
  - Loading player...
  - If episode is not working, please report it, and we will fix it as soon as possible. /  / 1.9K / WATCHING / Enable Theater Mode /  / KEYBOARD SHORTCUTS /  / Spa
  - 1.9K / WATCHING / Enable Theater Mode /  / KEYBOARD SHORTCUTS /  / Space K / Play / Pause / ← → / Seek 5s / J L / Seek 10s / 0–9 / Jump to 0–90% / Home End / St
  - 1.9K / WATCHING / Enable Theater Mode /  / KEYBOARD SHORTCUTS /  / Space K / Play / Pause / ← → / Seek 5s / J L / Seek 10s / 0–9 / Jump to 0–90% / Home End / St
  - KEYBOARD SHORTCUTS /  / Space K / Play / Pause / ← → / Seek 5s / J L / Seek 10s / 0–9 / Jump to 0–90% / Home End / Start / End / ↑ ↓ / Volume / M / Mute / C / S
  - KEYBOARD SHORTCUTS /  / Space K / Play / Pause / ← → / Seek 5s / J L / Seek 10s / 0–9 / Jump to 0–90% / Home End / Start / End / ↑ ↓ / Volume / M / Mute / C / S
  - KEYBOARD SHORTCUTS /  / Space K / Play / Pause / ← → / Seek 5s / J L / Seek 10s / 0–9 / Jump to 0–90% / Home End / Start / End / ↑ ↓ / Volume / M / Mute / C / S
  - KEYBOARD SHORTCUTS /  / Space K / Play / Pause / ← → / Seek 5s / J L / Seek 10s / 0–9 / Jump to 0–90% / Home End / Start / End / ↑ ↓ / Volume / M / Mute / C / S
  - Space K / Play / Pause / ← → / Seek 5s / J L / Seek 10s / 0–9 / Jump to 0–90% / Home End / Start / End / ↑ ↓ / Volume / M / Mute / C / Subtitles on / off / < > 
  - Play / Pause
  - Slower / Faster
  - Disable Auto Play
  - Disable Auto Play
  - Disable Auto Play
  - Auto Play
  - Disable Auto Play
  - You are watching Episode 12 If the current server is not working, please try switching to other servers.  SUB: HD-2HD-1   DUB: HD-2HD-1
  - You are watching Episode 12 If the current server is not working, please try switching to other servers.  SUB: HD-2HD-1   DUB: HD-2HD-1
  - You are watching Episode 12 If the current server is not working, please try switching to other servers.
  - If the current server is not working, please try switching to other servers.
  - SUB: HD-2HD-1
  - HD-2HD-1
  - HD-2
  - HD-2
  - HD-1
  - HD-1
  - DUB: HD-2HD-1
  - HD-2HD-1
  - HD-2
  - HD-2
  - HD-1
  - HD-1
  - You are Watching / Episode 12 / If current server doesn't work please try other servers beside. / SUB: / HD-2 / HD-1 / DUB: / HD-2 / HD-1
  - You are Watching / Episode 12 / If current server doesn't work please try other servers beside. / SUB: / HD-2 / HD-1 / DUB: / HD-2 / HD-1
  - You are Watching / Episode 12 / If current server doesn't work please try other servers beside.
  - If current server doesn't work please try other servers beside.
  - SUB: / HD-2 / HD-1 / DUB: / HD-2 / HD-1
  - SUB: / HD-2 / HD-1
  - HD-2 / HD-1
  - HD-2
  - HD-2
  - HD-1
  - HD-1
  - DUB: / HD-2 / HD-1
  - HD-2 / HD-1
  - HD-2
  - HD-2
  - HD-1
  - HD-1
  - Your ultimate destination for anime streaming, discussions, and community. Discover, watch, and connect with fellow anime enthusiasts. /  / EN / / / JP /  / © 2
  - © 2026 Re:ANIME. All rights reserved. /  / Re:ANIME does not store any files on our server, we only link to media hosted on 3rd party services. /  / News / Priv
  - © 2026 Re:ANIME. All rights reserved. /  / Re:ANIME does not store any files on our server, we only link to media hosted on 3rd party services. /  / News / Priv
  - Server changed to HD-1 (DUB)
  - Server changed to HD-1 (DUB)
  - Server changed to HD-1 (DUB)
  - Server changed to HD-2 (DUB)
  - Server changed to HD-2 (DUB)
  - Server changed to HD-2 (DUB)
  - Server changed to HD-1 (SUB)
  - Server changed to HD-1 (SUB)
  - Server changed to HD-1 (SUB)
  - Server changed to HD-2 (SUB)
  - Server changed to HD-2 (SUB)
  - Server changed to HD-2 (SUB)
  - Server changed to HD-1 (DUB)
  - Server changed to HD-1 (DUB)
  - Server changed to HD-1 (DUB)
  - Server changed to HD-2 (DUB)
  - Server changed to HD-2 (DUB)
  - Server changed to HD-2 (DUB)
  - Server changed to HD-1 (SUB)
  - Server changed to HD-1 (SUB)
  - Server changed to HD-1 (SUB)
- page title: The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life - Episode 12 | Re:ANIME | final url: https://flixcloud.cc/e/m4qqb5ua1vqh?v=1
- iframe: `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1&autoPlay=true&skI=false&skO=false&a=1&project_r_ts=1797963521873`
- iframe seen during polling: `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1&autoPlay=true&skI=false&skO=false&a=1&project_r_ts=1797963521873`
- embed visit srv=HD-1 title='404: File not found - FlixCloud' media=0 url=`https://flixcloud.cc/e/m4qqb5ua1vqh?v=1`
- harvested ?x=None srv=HD-1 host=flixcloud.cc: `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1`
- api response 200 https://reanime.cz/api/v1/community/unread-count body: `{"unread_count":0}`
- api response 200 https://reanime.cz/api/v1/anime/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu/rating body: `{"animeId":"7nmwuu","average":9.1,"count":2760,"userScore":0}`
- api response 200 https://reanime.cz/api/thumbnails/207329?mal=63431 body: `{"success":true,"thumbnails":{"1":"https://fetch8.flixcloud.cc/thumbnail/52bf8da9-54b5-4c65-9f6a-c5d4f5668d81","2":"https://fetch8.flixcloud.cc/thumbnail/4ff636a4-43cc-42bb-9720-8c0f7f6cb8e1","3":"htt`
- api response 200 https://reanime.cz/api/flix/207329/12?mal=63431 body: `{"success":true,"servers":[{"$id":"hd1-m4qqb5ua1vqh-sub","serverName":"HD-1","dataLink":"https://flixcloud.cc/e/m4qqb5ua1vqh?v=1","dataType":"sub","continue":false,"softsub":false,"hardsub":false},{"$`
- api response 200 https://reanime.cz/api/v1/anime/comments/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu/12?page=1&sort=new body: `{"comments":[{"id":"6b2abdc0ebab2eaec7f3","author":"conquis","authorId":"6a6e41ab8134fe4128c2","authorPfp":"https://static.anicdn.cc/uploads/conquis.png?t=1797860313969","authorFrame":"rec_room_lightn`
- api response 200 https://reanime.cz/api/v1/anime/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu/recommendations body: `{"recommendations":[{"id":"yc3tmq","title":{"english":"Welcome to the Outcast's Restaurant!","romaji":"Tsuihousha Shokudou e Youkoso!"},"cover_image":{"color":"#d6a11a","extra_large":"https://s4.anili`
- visible text sample:
  ```
  Search anime...
  ⌘
  S
  EN
  JP
  SIGN IN
  Watch The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life Episode 12
  Home
  The Laid-Off Cheat-Granting Mage Enjoys a Second Lease on Life
  Episode 12
  
  Loading player...
  
  If episode is not working, please report it, and we will fix it as soon as possible.
  
  1.9K
  WATCHING
  Enable Theater Mode
  
  KEYBOARD SHORTCUTS
  
  Space K
  Play / Pause
  ← →
  Seek 5s
  ```
- api-ish request: `GET https://reanime.cz/api/v1/community/unread-count`
- api-ish request: `GET https://reanime.cz/api/v1/anime/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu/rating`
- api-ish request: `GET https://reanime.cz/api/v1/anime/comments/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu/12?page=1&sort=new`
- api-ish request: `GET https://reanime.cz/api/thumbnails/207329?mal=63431`
- api-ish request: `GET https://reanime.cz/api/flix/207329/12?mal=63431`
- api-ish request: `GET https://reanime.cz/api/v1/anime/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu/recommendations`
- clickable texts (100): 07. Episode 7

No synopsis yet.

SUB
DUB
NOV 17, 2026; 08. Episode 8

No synopsis yet.

SUB
DUB
NOV 24, 2026; 09. Episode 9

No synopsis yet.

SUB
DUB
DEC 1, 2026; 10. Episode 10

No synopsis yet.

SUB
DUB
DEC 8, 2026; 2026; ALL; Add to Watchlist; Adventure; Auto Next; Auto Play; Auto Skip Intro & Outro; Comedy; Community; Create Watch2Gether Room; Crunchyroll; Dubbed episodes; EN
JP; Exiled; Fantasy; Found Family; Good Smile Company; Guides; HD-1; HD-2; Hide sidebar; Home; JR Toukai Agency; Keyboard Shortcuts; Kodansha; Leaderboard; Male Protagonist; Navigation menu; News; P.A.WORKS; Random; Rate 1 out of 10; Rate 10 out of 10; Rate 2 out of 10; Rate 3 out of 10; Rate 4 out of 10
- page error: `console.warning: An iframe which has both allow-scripts and allow-same-origin for its sandbox attribute can escape its sandboxing.`
- page error: `console.error: Access to fetch at 'https://stats.reanime.to/api/event' from origin 'https://reanime.cz' has been blocked by CORS policy: No 'Access-Control-Allow-Origin' header is present on the requested resource.`
- page error: `REQFAIL POST https://stats.reanime.to/api/event net::ERR_FAILED`
- page error: `console.error: Failed to load resource: net::ERR_FAILED`
- page error: `console.warning: <link rel=preload> uses an unsupported `as` value`
- page error: `REQFAIL GET https://fernbucket.cc/subtitles/b160c68f-9270-4d0c-b130-97c5fb93314f/b160c68f-9270-4d0c-b130-97c5fb93314f_ara_5.ass net::ERR_ABORTED`
- page error: `REQFAIL GET https://fetch8.flixcloud.cc/thumbnail/b160c68f-9270-4d0c-b130-97c5fb93314f net::ERR_BLOCKED_BY_RESPONSE.NotSameOrigin`
- page error: `console.error: Failed to load resource: net::ERR_BLOCKED_BY_RESPONSE.NotSameOrigin`
- page error: `console.warning: Canvas2D: Multiple readback operations using getImageData are faster with the willReadFrequently attribute set to true. See: https://html.spec.whatwg.org/multipage/canvas.html#concept-canvas-will-read`
- page error: `REQFAIL GET https://fernbucket.cc/fonts/b160c68f-9270-4d0c-b130-97c5fb93314f/ARIAL.ttf net::ERR_ABORTED`

### moonggetter

- `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1` identifier=null videos=None error=Unknown url entry: no_evidence
- `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1&autoPlay=true&skI=false&skO=false&a=1&project_r_ts=1797963521873` identifier=null videos=None error=Unknown url entry: no_evidence

### streamvid

- `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1&autoPlay=true&skI=false&skO=false&a=1&project_r_ts=1797963521873` rc=1 urls=[]
  ```
  [91mError:[0m Ninguna estrategia pudo extraer el video
  ```
- `https://flixcloud.cc/e/m4qqb5ua1vqh?v=1` rc=1 urls=[]
  ```
  [91mError:[0m Ninguna estrategia pudo extraer el video
  ```

### yt_dlp

- `https://reanime.cz/watch/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu?ep=latest` rc=1 urls=[]
  ```
  ERROR: Unsupported URL: https://reanime.cz/watch/the-laid-off-cheat-granting-mage-enjoys-a-second-lease-on-life-7nmwuu?ep=latest
  ```
