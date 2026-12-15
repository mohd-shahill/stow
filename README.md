# Stow

A personal Android app that saves videos, photos and sound from links. Share a post to Stow from any app,
or paste one or more links. (Until December 2026 it was called Reel Saver.)

## What it does

- **Best quality, or the one you pick.** The sheet lists every resolution with its file size. Or save just the sound.
- **Several links at once.** Paste up to 20 links; each is saved in your usual quality.
- **Library.** Everything you've saved, with search and filters. Open, share or delete a file, or go back to the post.
- **Downloads you can see.** Progress, cancel and try again, in the app and in the notification.
- **Settings.** Usual quality, ask or don't ask, Wi-Fi only, light or dark, your phone's colours.

Files go to the **Stow** folder in Movies, Pictures and Music.

## Sites

| Site | How it's read | Login |
|---|---|---|
| Instagram | Hidden WebView (`InstagramExtractor.kt`, `assets/extract.js`) | Only if Instagram asks, or for private accounts you follow |
| X | X's endpoint for embedded posts (`XExtractor.kt`) | Only for sensitive posts (then through yt-dlp) |
| YouTube, TikTok, Facebook, Pinterest, SoundCloud, Twitch clips, Bluesky, Dailymotion, LinkedIn, Streamable, Imgur | yt-dlp (`YtDlp.kt`) | No |
| Reddit, Vimeo | yt-dlp | They asked for one when checked on 2026-12-15 |
| Anything else yt-dlp supports | yt-dlp | Depends on the site |

yt-dlp can't imitate a browser on Android, which some sites require. `tools/site-check.py` (GitHub: **Site check**, run by hand)
shows which sites work without it.

## How it works

- **yt-dlp on the phone:** [youtubedl-android](https://github.com/yausername/youtubedl-android) brings Python 3.12, ffmpeg 7.1 and
  QuickJS. yt-dlp updates itself from its GitHub releases on first use and then once a day (Settings has an **Update** button).
  The app asks for all formats once (`-J`), then downloads from that saved answer (`--load-info-json`).
- **Quality list** (`InfoPlanner`): one choice per resolution and frame rate, preferring VP9, then H.264, HEVC and AV1, and skipping
  codecs the phone can't play and watermarked files.
- **Instagram** stores its best quality as separate video and sound files. `Mp4Remuxer.kt` joins them by copying the data as it is, so
  nothing is re-encoded. Photos are the full-size original (`PhotoPicker.kt`).
- **Sound only** keeps the original track (usually AAC in an `.m4a`), without converting it.
- **Logins** (`LoginActivity.kt`) happen on the site's own page. The cookies stay on the phone and are only given to yt-dlp for that site.

"Best quality" means the best copy the site kept.

## Build

GitHub Actions builds the APK on every push (`.github/workflows/build.yml`). A push to `main` is also published as a release
(`v2.0.<run number>`) with the APK attached. Phones need 64-bit ARM and Android 10 or newer.

**Device test** (run by hand from the Actions tab) installs the app on an Android emulator, downloads from several
sites, checks the files with ffprobe and takes screenshots (`tools/device_test.py`).

The release APK is signed with the key in the repository secrets `KEYSTORE_B64` and `KEYSTORE_PASSWORD`. Keep it: Android only installs
an update signed with the same key. The application ID is still `app.reelsaver` for the same reason.

Local build (JDK 17 and the Android SDK): open the folder in Android Studio, or run `gradle assembleDebug`.

## Licence

Stow is free software under the [GNU General Public License v3.0](LICENSE). You can use, change and share it under the same licence.

It's built with [youtubedl-android](https://github.com/yausername/youtubedl-android) and [FFmpeg](https://ffmpeg.org) (both GPL-3.0 here),
and [yt-dlp](https://github.com/yt-dlp/yt-dlp) (Unlicense).
