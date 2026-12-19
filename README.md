<div align="center">

<img src="docs/screenshots/icon.png" width="96" alt="Moky IPTV icon">

# Moky IPTV Player

**A Netflix-style IPTV player for Android TV: films, series, live TV and a TV guide.**

Built from scratch in Kotlin with Compose for TV and Media3 ExoPlayer. Arabic and English interface.

[![Download APK](https://img.shields.io/badge/Download-APK-e50914?style=for-the-badge&logo=android&logoColor=white)](https://github.com/ahmedmoky/moky-iptv-player/releases/latest/download/MokyIPTV-Player.apk)
&nbsp;
[![Website](https://img.shields.io/badge/Website-livewave--iptv.web.app-1f6feb?style=for-the-badge)](https://livewave-iptv.web.app/moky)

![Version](https://img.shields.io/github/v/release/ahmedmoky/moky-iptv-player?label=version)
![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)
![Compose for TV](https://img.shields.io/badge/Compose%20for%20TV-4285F4?logo=jetpackcompose&logoColor=white)
![Media3](https://img.shields.io/badge/Media3-ExoPlayer-34A853)
![Android](https://img.shields.io/badge/Android-6.0%2B-3DDC84?logo=android&logoColor=white)

<img src="docs/screenshots/home.jpg" width="100%" alt="Moky home screen">

</div>

> **Bring your own subscription.** Moky is a player only. It ships with no channels, films or
> playlists. You sign in with your own Xtream Codes account.

<div dir="rtl">

**بالعربي:** Moky برنامج IPTV لتلفزيونات أندرويد، شكله زي Netflix: أفلام ومسلسلات وقنوات مباشرة ودليل برامج. بيجيب البوسترات والممثلين والإعلانات من TMDB، وفيه تقييم عمري ورقم سري للأطفال، وبيشغّل الأفلام من ذاكرة التلفزيون علشان ماتقطعش حتى لو النت بطيء. البرنامج مافيهوش أي محتوى، بيشغّل اشتراكك أنت بس.

</div>

---

## Contents

- [Screenshots](#screenshots)
- [Features](#features)
- [How disk playback works](#how-disk-playback-works)
- [Install on the TV](#install-on-the-tv)
- [Remote control](#remote-control)
- [Build from source](#build-from-source)
- [Project layout](#project-layout)
- [Disclaimer](#disclaimer)

## Screenshots

| Films catalog | 4K section |
| --- | --- |
| ![Movies catalog](docs/screenshots/movies.jpg) | ![4K category](docs/screenshots/4k.jpg) |
| **Film details** | **Series with episodes** |
| ![Film details](docs/screenshots/film-details.jpg) | ![Series episodes](docs/screenshots/series-episodes.jpg) |
| **Series details and age rating** | **Actor page** |
| ![Series details](docs/screenshots/series-details.jpg) | ![Actor page](docs/screenshots/actor.jpg) |

<p align="center"><img src="docs/screenshots/settings.jpg" width="70%" alt="Settings"></p>

## Features

### Browse like a streaming service
- **Home** with a rotating hero, *Recently added*, *Continue watching* and *My List*
- **Catalog** for films and series with search, sort, rating and year filters, and a 4K section
- **Details page** with rating, genres, country, director, cast and an auto-playing trailer
- **Series** with seasons, real episode frames, episode length and how much is left
- **Actor pages** with photo, age, birthplace and every title of theirs in your library
- **More like this** suggestions from the same genres
- Posters, backdrops and cast from TMDB, with Wikipedia and Wikidata as a fallback for people
- Android TV **Watch Next** row on the launcher, so you can resume from the home screen

### Play smoothly
- Media3 ExoPlayer with **4K HEVC, HDR10** and a **Dolby Atmos / Dolby Digital** track preference
- **Disk playback** that downloads ahead to the TV's storage (see below)
- **Resume** where you stopped, even on MP4 files that hide their keyframe index
- **Skip intro** button, **autoplay next episode**, subtitle size, aspect ratio
- Option to open films in **VLC or another external player**
- A clear on-screen note with progress and time left when the line is slower than the film
- Seek bar that shows how much is already downloaded, like YouTube

### Live TV and guide
- Channel list with a live preview and the next programmes
- **TV guide (EPG) grid** from your provider's `xmltv.php`, cached for 6 hours and loaded in the background
- MPEG-TS or HLS for live streams, switchable in Settings

### Family
- **Age badges** for the Middle East and a **parents guide** (violence, language, frightening scenes)
- Optional **4-digit PIN** with an age limit; titles above the limit ask for the PIN

### Fast on cheap TVs
- Built for TVs with about 2 GB of RAM and a weak GPU: no heavy animations, small memory use
- Lists refresh in the background every few hours without slowing start-up
- Built-in internet speed test against your own server
- **Several server addresses** for one subscription (Settings > Servers): each is tested, and if the one in use fails, the app switches to the next that works by itself, even in the middle of a film

## How disk playback works

IPTV servers often allow only **one connection** and can be slower than a 4K film needs.
Moky does not stream straight into the player. Instead:

1. One connection downloads the film ahead of you into the TV's storage, in 16 MB pieces.
2. The player reads only from storage, so short network drops never reach the picture.
3. If the line is slower than the film, Moky pauses once, stores about two minutes, and shows
   how long that will take, instead of stuttering every few seconds.
4. Storage stays under control: at most 8 GB or a third of the free space, the oldest films are
   removed first, and a film is deleted when you watch it to the end.

## Install on the TV

1. On the TV, install **Downloader** from the Play Store.
2. Open this link in it:
   `https://github.com/ahmedmoky/moky-iptv-player/releases/latest/download/MokyIPTV-Player.apk`
   (or the short link `livewave-iptv.web.app/m`).
3. Allow Downloader to install unknown apps, then install.
4. Open Moky and enter your Xtream Codes **server address, user name and password**.

Tested on a TCL Android TV.

## Remote control

| Key | Action |
| --- | --- |
| OK | Open / play / show controls |
| Back | Hide controls, then go back |
| Left / Right while watching a film | Seek 10 s back / forward |
| Left / Right while watching live TV | Previous / next channel |
| Up / Down while watching live TV | Open the channel list |
| Channel + / - | Previous / next channel |

## Build from source

Requirements: JDK 17 and the Android SDK (compileSdk 34).

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`.

Optional API keys go in `local.properties` (git-ignored):

```properties
tmdb.key=YOUR_TMDB_API_KEY     # posters, cast, trailers
cohere.key=YOUR_COHERE_KEY     # optional, parents guide text
```

Without a TMDB key the app still plays everything and shows the provider's own artwork.
The published APK has no Cohere key, so the written parents guide is off there.

## Project layout

| File | What it does |
| --- | --- |
| `Xtream.kt`, `Repo.kt`, `Model.kt` | Xtream Codes API, caching and data model |
| `Screens.kt`, `CatalogScreen.kt`, `OtherScreens.kt` | Home, catalog, search, settings |
| `DetailsActivity.kt`, `People.kt` | Details, cast and actor pages |
| `PlayerActivity.kt` | Player, controls, skip intro, next episode |
| `DiskPrefetch.kt` | Film store and disk playback |
| `LiveScreen.kt`, `Guide.kt`, `GuideScreen.kt` | Live TV and EPG grid |
| `Tmdb.kt`, `Trailer.kt`, `YtStream.kt` | TMDB data and trailers |
| `Parental.kt`, `ParentsGuide.kt`, `Certification.kt` | Age ratings, PIN, parents guide |
| `WatchNext.kt` | Android TV Watch Next row |

Changes for each version are in [CHANGELOG.md](CHANGELOG.md).

## Related

- [LiveWave](https://github.com/ahmedmoky/livewave-tv-player): a light live-TV player for M3U lists, by the same author.

## Disclaimer

Moky IPTV Player does not provide, host or sell any channels, films or streams. Use it only with
content and subscriptions you have the right to watch. Film data and images come from
[TMDB](https://www.themoviedb.org/); this product uses the TMDB API but is not endorsed or
certified by TMDB.
