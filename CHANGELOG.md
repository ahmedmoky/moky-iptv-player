# Moky IPTV - Changelog

## 3.11.5 (versionCode 40) - 2026-12-19
- Several hosts for one subscription: Settings > Servers lists them, tests each one (time to answer, or "not working"), adds new ones (several at once), moves one to the top, deletes, or picks the one to use.
- Automatic switch: lists, guide and info calls try the other hosts when the one in use fails; during playback, from the second error (or when the film download gives up) the app checks the host and moves to the next that works, at the same position. The host that worked is used on the next launch.
- Films stored on the TV are named by their path, so the same film on another host keeps its stored part. Films stored by older versions keep their stored part too.
- A host that refuses a film (403/404) is given up after 3 tries instead of 20, so the switch to another host takes about 40 s instead of minutes.

## 3.11.4 (versionCode 39) - 2026-12-19
- Home screen: the film download now really stops in the background (the player's read-ahead used to start it again) and starts again at once when you come back. A piece whose file was closed by a stopped download is reopened instead of failing with ClosedChannelException.
- Faster startup and poster loading:
  - Unified all 7 separate `OkHttpClient` instances into one shared `Http.client` (shared connection pool, `maxRequestsPerHost = 16`, `maxRequests = 64`), letting TV grids download up to 16 posters in parallel instead of 5.
  - Preload cached catalog from disk in `App.onCreate()` before the first frame finishes (protected by a `Mutex`), switched `Repo.readCompact()` to a zero-split TSV reader, run 4K indexing in parallel per catalog, and cached `Prefs` lists in memory.
  - Explicitly sized Coil `ImageRequest`s (`240×360` for poster cards, `420×236` for wide cards, `1280×720` for backdrops) with `Precision.INEXACT`, `bitmapFactoryMaxParallelism(4)`, and 20% memory cache.
  - Accelerated TMDB poster lookups: await `posters.tsv` load first (auto-compacting duplicates), deduplicate in-flight requests per title, raise concurrency to 12, cap poster-card search to 2 quick queries, skip unnecessary coroutines when cached/disabled, debounce fast scrolling (`50 ms`), and prefetch visible + upcoming posters in parallel on Home and Catalog screens.
- Disk playback (`DiskPrefetch`) and player stability:
  - Fixed two deadlocks in `DiskReadSource.read()` during refill (now checks `feed.failed` and the 45 s stall timeout inside the refill loop, and caps `refillBytes()` under `aheadCap`).
  - Made `Film` piece file handles thread-safe (`Piece` wrapper) to prevent `ClosedChannelException`, cut ranges before deleting in `dropBefore()`, closed file handles in `DiskPrefetch.release()`, joined download thread before deleting in `drop()`, fixed HTTP 200 skip corruption, handled HTTP 416, fixed `indexNeed()` when opening mid-file, reset `moovEnd`/`patches` across URIs, and only stripped `stss` after validating the rebuilt keyframe table.
  - Stopped `DiskPrefetch` on `ON_STOP`, replaced `view.postDelayed` retry callbacks with cancellable coroutine `retryJob`, added `RoutingDataSource` so switching between `.mp4` and `.m3u8` episodes works seamlessly, fixed `seek()` before duration loads, auto-cleared transient `status` banners ("Intro skipped"), wired button focus tooltips (`hint`), and fixed focus trapping on empty side panels.
- Parental control and details page:
  - Closed PIN bypasses: blocked playback while movie details are still loading, enforced PIN in `PlayerActivity` for unverified / external / Watch Next launches (with safe `Nav.mediaOrNull`), hid blocked titles behind a dark scrim, and stopped publishing titles to Android TV Watch Next while parental lock is enabled.
  - Stopped caching failed `Prefetch.base()` requests for 30 minutes, stopped background trailers behind "See full cast" and "More like this", fixed `clipWanted` waiting for `clipView`, completed `grab()` immediately on error or `ON_STOP` so `Conn.lock` is not held for 35 s, avoided `PlayerFactory.warm()` racing with `Conn.lock`, and sanitized TMDB trailer IDs via `youtubeId()` with thread-safe `AtomicBoolean` flags.
- Xtream, Repo, UI, TV Guide and Settings fixes:
  - URL-encoded `user`/`pass` in stream URLs, preserved server subpaths and IPv6 hosts in `Xtream.normalize()`, treated `exp_date = "0"` as Unlimited, and deduplicated category/stream IDs to prevent Compose duplicate-key crashes.
  - Prevented one failing Xtream endpoint from failing the entire `Repo.load()`, cleared all session caches and Watch Next on sign-out, preserved language across `logout()` (fixed `defaultsv` reset), and cleared `pos_*`/`dur_*`/`seen_*` keys in `clearHistory()`.
  - Restored the "Continue watching" row on Home with `ON_RESUME` refresh, fixed Catalog initial focus jumping off "Continue watching" to "All", fixed Live TV favorites/EPG updates and synchronous preview stop before fullscreen, allowed scrolling left back in time in TV Guide and parsed timezone-less XMLTV timestamps, moved `PinDialog` outside `SettingsScreen`'s `LazyColumn` with proper `NEWPIN` title, added in-progress guards to speed test and manual refresh, moved disk I/O off the Main thread in Settings/ParentsGuide/Thumbs, fixed `Tmdb.preferAr` race and exact birthday age calculation.

## 3.9.3 (versionCode 24) - 2026-11-29, published
- Details page opens filled in: while a poster has the focus for about half a second, its details (the provider's and TMDB's) load in the background, so OK opens the page complete instead of "Loading details…" with an empty poster for 2-6 s (seen in the user's video). Kept in memory for 30 minutes. When OK is pressed faster than that, the poster box shows the same poster the card showed instead of an empty frame.
- Buffer default 600 s (600 added to the Buffer list), applied once also to TVs that already have Moky; their other settings are not touched this time. The real buffer is still capped by the TV's memory (about 96 MB).

## 3.9.2 (versionCode 23) - 2026-11-29, published
- New defaults, applied once also to TVs that already have Moky (their old choices for these settings are replaced; PIN, age limit, aspect, subtitle size, live format, intro length and history are kept): English interface, buffer 60 s, auto trailer On with sound after 7 s (7 s added to the Trailer start time list), Skip intro Off, autoplay next episode On, prefer Dolby On, external player Off, guide refresh every 6 hours.
- External player: when the TV has no VLC or other video player, films and episodes now play in Moky's own player instead of doing nothing.

## 3.9 (versionCode 21) - 2026-11-29, published
- New setting "Trailer start time" (2, 5, 10, 15, 20 or 30 s): how long the details page waits before its trailer starts. Auto trailer is still On / Off.
- Pictures from TMDB first: poster cards in every list ask TMDB for the poster and show it (the provider's picture only when TMDB has no match), and the details page keeps its backdrop empty until TMDB answers instead of showing the provider's picture first and swapping it. TMDB searches are kept on the TV for 30 days, so lists open faster the second time. Episode pictures are unchanged.
- Details page redesign, closer to Kiko's layout with our own look, and everything on ONE screen with no up / down scrolling: the poster on the left (red frame), the title, year, genres, age badge and synopsis beside it, a glass panel (faint white wash over the backdrop, no blur) at the top right with the rating, director, the first three of the cast and "See full cast", then the buttons (Play, Trailer, My List, and the new "More like this"), seasons and episode cards.
- The Cast row and the "More like this" row are gone from the page. "See full cast" opens a page with every name, and the new "More like this" button (after My List) opens a poster grid; both pages use the series' own backdrop. Back returns to the details page. Checked on the TCL with a series; a film page was not opened.
- Film page: the whole block (poster, title, details, synopsis, buttons, glass panel) sits low over the picture with a soft dark fade from the bottom, so the picture shows above it; a series keeps the top layout. Buttons no longer lose their edges when focused (the first and last were clipped). The cast page shows portrait photos instead of circles. Checked on the TCL with a film and a series.
- Episode pictures, fixed at the root (some episodes kept the series cover for ever). Four causes: (1) an episode was only given a frame when its picture's address was shared with another episode, but the provider gives the series cover under a different address per episode; now, when TMDB knows the series, every episode without TMDB's own still gets a frame (TMDB marks which episodes have a real still). (2) Frames saved on the TV were only shown when the whole season had one picture, so a season mixing TMDB stills and covers lost its saved frames on the next visit; now each episode decides on its own. (3) The frame grab gave up after 15 s, about the server's first answer for a file; now 35 s with one more try later. (4) The trailer looped for ever and frames wait while it plays; it now plays once, then the picture comes back. Frames are taken a third of the way into the episode (before: the opening titles, the same picture for every episode); old frames are discarded once. Only the open season, nearest the focused episode first, one at a time. Checked on the TCL: "عنبر الموت" (4 episodes) and "اشغال شقة" (15) now show a different real frame per episode, about 3 s each.

## 3.8 (versionCode 20) - 2026-11-28
- "Continue watching" on the TV home screen (Android TV Watch Next): a film or episode you stop after the first 30 s appears in the home row with its picture, one row per film and one per series (its latest episode). Pressing it opens Moky at the saved position. It is removed when you finish the title or clear history. Tested on the TCL: the row shows Moky titles (e.g. The Dark Knight Rises, Blind Game).
- Live TV controls now work like LiveWave: Left / Right flip channels, Up / Down open the channel list, OK shows the controls.
- The info line stays on the right under the clock, now larger and in colour: an HD / FHD / 4K tag, picture size, codec, sound (e.g. AAC 2.0), speed and buffer, each in its own colour; the HDR / Dolby badge stays in front. Live channels show a red LIVE mark next to the clock.
- Live guide: when the short guide has nothing, the player uses the full XMLTV guide, and matches a channel by name without its quality tag (BEIN SPORTS 5 FHD now shows the guide of BEIN SPORTS 5 4K). Checked on the TCL: now and next programme shown on BEIN SPORTS 5 FHD. Channels the provider has no guide for at all still show "No guide data".
- Note: the TV Guide screen showed "no programme guide" only while the guide was still loading in the background; it lists 49 channels once loaded.

## 3.7 (versionCode 19) - 2026-11-28
- New "4K" group in Movies (and in Series when it has any): every title whose name says 4K / UHD / 2160, or that sits in a provider category named so. On the TCL: 92 films, newest first. It sits right after "All" in the side list.
- The search keyboard inside Movies and Series is much smaller (about half the width and height, compact keys and text) so it no longer covers the posters. The full Search screen is unchanged.


## 3.6 (versionCode 18) - 2026-11-28
- The player's info line now shows a badge for the HDR / Dolby kind (HDR10 with a spectrum bar, HLG, Dolby Vision, Dolby Atmos, Dolby Digital+, TrueHD, DTS) in front of the technical details. The badges are our own drawing in the spirit of the official marks; the official logos are licensed trademarks and are not copied.
- Tested with "Black Adam - 4k" on the TCL: shows the HDR10 badge, 1600p H.265, hardware HEVC decoding.
- Finding about the Buffer setting: at 300 s the player still shows 1-3 s of buffer on 4K films because the connection to the server is the limit (the in-app speed test gave 10.7 Mbps, a 4K film needs 25+). A second limit is a 96 MB cap on the buffer's memory so the weak TV does not stutter. HDR10+ cannot be told apart from HDR10 with this player version, so it shows as HDR10.


## 3.5 (versionCode 17) - 2026-11-28
- Dolby: when a film has several audio tracks, the player now picks Dolby Atmos (E-AC3 JOC), then Dolby Digital+ (E-AC3), then Dolby Digital (AC3) first. New Settings row "تفضيل صوت Dolby / Atmos" (default on).
- HDR: the player window now asks the TV for HDR mode (Dolby Vision / HDR10 / HDR10+ / HLG are passed to the display).
- The info line at the top of the player now names what the film carries: Dolby Vision / HDR10 / HLG, and Dolby Atmos / Dolby Digital+ / Dolby Digital / TrueHD / DTS.
- Tested on the TCL TV: "الكلاب السبعة" is 1080p H.264 with a Dolby Digital+ (E-AC3) track, shown as "Dolby Digital+" on the info line (not Atmos, not HDR). "The Mitchells vs the Machines" is 404p H.264 (no Dolby label). No Dolby Vision, HDR10+ or Atmos title was available to test; the TV reports support for all of them.


## 3.4 (versionCode 16) - 2026-11-27
- TV Guide is now a real programme guide (EPG grid): channels down, time across (3-hour window), details bar with the programme's name, time and description.
- It reads the provider's single XMLTV file (about 1.4 MB, about 1 s) kept on disk and refreshed every 6 hours, fetched in the background at start. Only the channels that have a guide are listed (49 on this server). Nothing plays inside it.
- OK on the programme that is on now opens the channel; on a later or earlier one it shows its start time.
- The guide is loaded once at a time (no duplicate downloads when the screen and the background fetch overlap).
- Live TV is back to channels + preview + next programmes only (the guide mode was removed from it).

## 3.3 (versionCode 15)
- Film start: server warm-up (first request per file takes about 15 s) plus an OkHttp data source; Details page opens from TMDB while the provider is slow; next episode warmed after 60 s.
- Skip Intro appears when a film or episode starts from zero (Settings toggle, default on).
- Side menu lands on Home instead of Settings.
- Earlier in 3.x: Middle-East age ratings, PIN and age limit, Parents guide (Cohere), actor panel with poster grid, native ExoPlayer trailers with sound, Kiko-style Home hero and one-row mode, redesigned player controls, external player moved to Settings.
