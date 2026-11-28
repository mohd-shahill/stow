# Reel Saver

A personal Android app that saves Instagram and X (Twitter) videos, reels and photos, in the best
quality they have or in a quality you pick, or just the sound as M4A.

## How to use

1. Open a reel, video or photo post. Instagram: tap **Share** (paper plane), then **Share to…** / **More**.
   X: tap **Share**, then **Share via…**.
2. Pick **Reel Saver**. After "Getting the post…" the card asks:
   - **Format:** Video (MP4) or Audio only (M4A, the original sound, not converted)
   - **Quality:** every resolution on offer, with bitrate and approximate size; the best is preselected.
   Turn off **Ask for format and quality** on the main screen to always get the best video without the question.
3. Videos go to **Movies/Reel Saver**, photos to **Pictures/Reel Saver**, audio to **Music/Reel Saver**
   (carousels: every item). Tap the notification to open it.

You can also paste a link on the app's main screen.

Login is optional. Public posts work logged out. If Instagram blocks a download, or the account is private,
the app offers a one-time login. The login cookie stays in the app on the phone.
X needs no login; sensitive or age-restricted X posts (which X only shows to logged-in users) aren't supported.

## How it works

- **Getting the video info:** the app opens the post in a hidden WebView (Android's built-in Chrome engine),
  so Instagram sees an ordinary browser. `app/src/main/assets/extract.js` finds the post's media data in the page.
  If it isn't there, it asks Instagram's web API the same way the website and yt-dlp do.
- **Best quality:** Instagram stores the top quality as DASH: separate video-only and audio-only files.
  The app picks the highest `FBQualityLabel` (e.g. 1080p), preferring H.264 at equal quality.
- **X:** `XExtractor.kt` reads the post from X's syndication endpoint (the one that powers embedded tweets, also
  yt-dlp's fallback). Each video comes as several single MP4 files; the biggest is the best (X's HLS stream never
  goes higher). Photos use `?name=orig`, the original upload.
- **Audio only:** the sound track copied into an `.m4a` file (`Mp4Remuxer` with `audioOnly`), so it's exactly the
  AAC that Instagram/X stored. For X it's taken out of the best MP4.
- **Photos:** the full-size original. Logged out, Instagram gives each photo several URLs with no sizes listed;
  the size is in the URL's `stp` code (`p1080x1080` = scaled, `c0.504…` = square crop, none = original), see `PhotoPicker.kt`.
- **Joining:** `Mp4Remuxer.kt` joins video and audio into one MP4 by copying the samples as they are, so there's
  no quality loss and any codec works (many reels' best quality is VP9, which Android's `MediaMuxer` can't write to MP4).
  `MediaMuxer` is the backup; if both fail, the app falls back to Instagram's single MP4 file.

"Best quality" means the best copy Instagram kept. Many reels top out at 720p or 1080p,
and Instagram encodes less-watched videos at lower quality.

## Build

GitHub Actions builds the APK on every push (see `.github/workflows/build.yml`).
Pushes to `main` are also published as a **GitHub Release** (`v1.0.<run number>`) with the APK attached:
on the phone, open the repo's **Releases** page (logged in to GitHub, since the repo is private) and install the latest APK.
Builds of other branches are only in the run's **Artifacts** section.

The release APK is signed with a key stored in the repo secrets `KEYSTORE_B64` and `KEYSTORE_PASSWORD`.
Keep that key: Android installs an update over the old app only when it's signed with the same key.

Local build (needs JDK 17 and the Android SDK): open the folder in Android Studio, or run `gradle assembleDebug`.

## Files

| File | What it does |
|---|---|
| `ShareActivity.kt` | Receives the shared link, shows the card, runs the extractor, queues the download |
| `InstagramExtractor.kt` + `assets/extract.js`, `assets/hook.js` | Hidden WebView that reads the post's media data |
| `MediaPlanner.kt`, `DashParser.kt` | Every quality of each video; turns the format/quality choice into downloads |
| `DownloadWorker.kt` | Background download with notification (WorkManager) |
| `Muxer.kt` | Joins video + audio into one MP4 |
| `XExtractor.kt` | X links, syndication fetch, X's qualities and photos |
| `PhotoPicker.kt` | Picks the full-size photo |
| `Mp4Remuxer.kt` | Joins DASH video + audio into one MP4, or saves the audio as M4A (any codec, no re-encoding) |
| `GallerySaver.kt` | Saves to Movies, Pictures and Music / Reel Saver |
| `LoginActivity.kt` | Optional Instagram login |
