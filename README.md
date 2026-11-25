# Reel Saver

A personal Android app that saves Instagram reels and videos in the best quality Instagram has.

## How to use

1. In Instagram, open a reel or post, tap **Share** (paper plane), then **Share to…** / **More**.
2. Pick **Reel Saver**. A small card shows "Getting video info…", then the download runs in the background.
3. The video is saved to **Movies/Reel Saver**. Tap the notification to play it.

You can also paste a link on the app's main screen.

Login is optional. Public posts work logged out. If Instagram blocks a download, or the account is private,
the app offers a one-time login. The login cookie stays in the app on the phone.

## How it works

- **Getting the video info:** the app opens the post in a hidden WebView (Android's built-in Chrome engine),
  so Instagram sees an ordinary browser. `app/src/main/assets/extract.js` finds the post's media data in the page.
  If it isn't there, it asks Instagram's web API the same way the website and yt-dlp do.
- **Best quality:** Instagram stores the top quality as DASH: separate video-only and audio-only files.
  The app picks the highest `FBQualityLabel` (e.g. 1080p), preferring H.264 at equal quality.
- **Joining:** Android's `MediaMuxer` joins video and audio into one MP4 without re-encoding, so there's no quality loss.
  If that fails, it falls back to Instagram's single MP4 file.

"Best quality" means the best copy Instagram kept. Many reels top out at 720p or 1080p,
and Instagram encodes less-watched videos at lower quality.

## Build

GitHub Actions builds the APK on every push to `main` (see `.github/workflows/build.yml`).
Download it from the run's **Artifacts** section.

The release APK is signed with a key stored in the repo secrets `KEYSTORE_B64` and `KEYSTORE_PASSWORD`.
Keep that key: Android installs an update over the old app only when it's signed with the same key.

Local build (needs JDK 17 and the Android SDK): open the folder in Android Studio, or run `gradle assembleDebug`.

## Files

| File | What it does |
|---|---|
| `ShareActivity.kt` | Receives the shared link, shows the card, runs the extractor, queues the download |
| `InstagramExtractor.kt` + `assets/extract.js`, `assets/hook.js` | Hidden WebView that reads the post's media data |
| `MediaPlanner.kt`, `DashParser.kt` | Pick the best video/audio streams |
| `DownloadWorker.kt` | Background download with notification (WorkManager) |
| `Muxer.kt` | Joins video + audio into one MP4 |
| `GallerySaver.kt` | Saves to Movies/Reel Saver |
| `LoginActivity.kt` | Optional Instagram login |
