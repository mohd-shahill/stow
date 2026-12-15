package app.reelsaver

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * yt-dlp running on the phone (youtubedl-android: Python + ffmpeg + QuickJS for YouTube's
 * JavaScript challenges). Used for every site except Instagram and X, which have their own readers.
 * The bundled yt-dlp is old, so it's updated from yt-dlp's GitHub releases on first use and then
 * at most once a day; sites change often.
 */
object YtDlp {
    private const val TAG = "Stow"
    private const val PREFS = "youtube_engine"
    private const val LAST_UPDATE = "last_update"
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val MAX_ITEMS = 10

    private val mutex = Mutex()

    @Volatile
    private var initialized = false

    sealed interface Result {
        data class Success(val post: Post) : Result

        /** [needsLogin]: the site only shows this to logged-in users. */
        data class Failure(val message: String, val needsLogin: Boolean = false) : Result
    }

    /** Version name of the installed yt-dlp, or null before the first update. */
    fun version(context: Context): String? =
        runCatching { YoutubeDL.version(context) ?: YoutubeDL.versionName(context) }.getOrNull()

    /** Unpacks Python/ffmpeg (first run) and keeps yt-dlp current. [onStatus] runs on the main thread. */
    suspend fun ensureReady(context: Context, onStatus: suspend (String) -> Unit = {}): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!initialized) {
                withContext(Dispatchers.Main) { onStatus("Getting the downloader ready") }
                YoutubeDL.init(context.applicationContext)
                FFmpeg.init(context.applicationContext)
                initialized = true
            }
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (System.currentTimeMillis() - prefs.getLong(LAST_UPDATE, 0) > DAY_MS) {
                withContext(Dispatchers.Main) { onStatus("Updating the downloader") }
                try {
                    YoutubeDL.updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
                    prefs.edit().putLong(LAST_UPDATE, System.currentTimeMillis()).apply()
                } catch (e: Exception) {
                    Log.w(TAG, "yt-dlp update failed; using the installed version", e)
                }
            }
        }
    }

    /** Update button in Settings. Returns a message for the user. */
    suspend fun updateNow(context: Context): String = withContext(Dispatchers.IO) {
        try {
            ensureReady(context)
            val status = mutex.withLock { YoutubeDL.updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE) }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(LAST_UPDATE, System.currentTimeMillis()).apply()
            if (status == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE) "Already the newest version" else "Updated"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't update: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun cacheDir(context: Context) = File(context.cacheDir, "yt-dlp-cache").apply { mkdirs() }.absolutePath

    /** Runs [block] with the site's cookies (when there are any) and deletes the cookie file afterwards. */
    private inline fun <T> withCookies(context: Context, site: Site, request: YoutubeDLRequest, block: () -> T): T {
        val cookies = runCatching { Accounts.cookieFile(context, site) }.getOrNull()
        try {
            if (cookies != null) request.addOption("--cookies", cookies.absolutePath)
            return block()
        } finally {
            cookies?.delete()
        }
    }

    /** Reads every format at [url] (yt-dlp -J) and saves that answer for the download step. */
    suspend fun fetch(context: Context, url: String, site: Site, onStatus: suspend (String) -> Unit): Result =
        withContext(Dispatchers.IO) {
            val processId = "info-${System.nanoTime()}"
            try {
                ensureReady(context, onStatus)
                withContext(Dispatchers.Main) {
                    onStatus(if (site == Site.OTHER) "Looking for video on this page" else "Reading the post on ${site.label}")
                }
                val request = YoutubeDLRequest(url).apply {
                    addOption("-J")
                    addOption("--no-playlist")
                    addOption("--playlist-items", "1:$MAX_ITEMS")
                    addOption("--socket-timeout", "25")
                    addOption("--cache-dir", cacheDir(context))
                }
                val out = withCookies(context, site, request) {
                    runInterruptible { YoutubeDL.execute(request, processId, null).out }
                }
                val info = JSONObject(out.substring(out.indexOf('{').coerceAtLeast(0)))
                // A post with several videos comes back as a playlist of complete answers.
                val entries = info.optJSONArray("entries")
                    ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
                    ?: listOf(info)
                if (entries.any { it.optString("live_status") == "is_live" || it.optBoolean("is_live") }) {
                    return@withContext Result.Failure("This is a live stream. You can save it once it has ended.")
                }
                val dir = File(context.filesDir, "youtube").apply { mkdirs() }
                dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY_MS }?.forEach { it.delete() }
                val saved = entries.mapIndexed { i, entry ->
                    val file = File(dir, "${System.currentTimeMillis()}-$i.info.json")
                    file.writeText(entry.toString())
                    entry to file.absolutePath
                }
                val post = InfoPlanner.post(saved, site, url, Codecs::canDecode)
                if (post.items.isEmpty()) Result.Failure("There's no video or sound to save in this post.")
                else Result.Success(post)
            } catch (e: YoutubeDLException) {
                Log.w(TAG, "yt-dlp: ${e.message}")
                YtDlpErrors.explain(e.message, site)
            } catch (e: JSONException) {
                Result.Failure("The downloader sent an answer the app couldn't read. Update it in Settings and try again.")
            } catch (e: CancellationException) {
                cancel(processId)
                throw e
            } catch (e: Exception) {
                Result.Failure("Couldn't read this link: ${e.message ?: e.javaClass.simpleName}")
            }
        }

    /**
     * Downloads [format] using the saved answer, so the site isn't asked again. Separate video and
     * sound tracks are merged into MP4 (ffmpeg, no re-encoding). Returns the downloaded file.
     */
    fun download(
        context: Context, infoPath: String, format: String, site: Site, dir: File, processId: String,
        onProgress: (Float) -> Unit,
    ): File {
        val outDir = File(dir, processId).apply { mkdirs() }
        val request = YoutubeDLRequest(emptyList()).apply {
            addOption("--load-info-json", infoPath)
            addOption("-f", format)
            addOption("--merge-output-format", "mp4")
            addOption("-o", File(outDir, "media.%(ext)s").absolutePath)
            addOption("--no-mtime")
            addOption("--newline")
            addOption("--concurrent-fragments", "4")
            addOption("--cache-dir", cacheDir(context))
        }
        try {
            withCookies(context, site, request) {
                YoutubeDL.execute(request, processId) { progress, _, _ -> if (progress >= 0) onProgress(progress) }
            }
        } catch (e: YoutubeDLException) {
            throw IOException(YtDlpErrors.explain(e.message, site).message)
        }
        return outDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && it.length() > 0 }
            ?.maxByOrNull { it.length() }
            ?: throw IOException("The download finished but no file was saved")
    }

    fun cancel(processId: String) {
        runCatching { YoutubeDL.destroyProcessById(processId) }
    }
}

/** yt-dlp's stderr -> one readable line. Plain JVM code, unit-tested. */
object YtDlpErrors {
    fun explain(stderr: String?, site: Site): YtDlp.Result.Failure {
        val text = stderr.orEmpty()
        val line = text.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("ERROR:") }
            ?.removePrefix("ERROR:")?.trim()
            ?.replace(Regex("""^\[[^\]]+\]\s*([^\s:]+:\s*)?"""), "")
            ?: text.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
            ?: "Unknown error"
        val lower = line.lowercase()
        fun login(message: String) = YtDlp.Result.Failure(message, needsLogin = true)
        return when {
            "confirm you" in lower && "bot" in lower ->
                YtDlp.Result.Failure("${site.label} wants to check you're not a bot. Try again in a while, or update the downloader in Settings.")
            "unsupported url" in lower ->
                YtDlp.Result.Failure("The downloader doesn't know this page. Share the link of the post or video itself.")
            "private video" in lower -> YtDlp.Result.Failure("This video is private.")
            "confirm your age" in lower || "age-restricted" in lower || "nsfw" in lower ->
                login("${site.label} only shows this post to logged-in adults.")
            "login" in lower || "log in" in lower || "logged-in" in lower || "logged in" in lower ||
                "--cookies" in lower || "authentication" in lower || "registered users" in lower ->
                login("${site.label} only shows this post after you log in.")
            "unable to download" in lower && ("resolve" in lower || "timed out" in lower || "network is unreachable" in lower) ->
                YtDlp.Result.Failure("Couldn't reach ${site.label}. Check your internet connection.")
            "404" in lower -> YtDlp.Result.Failure("${site.label} says this post doesn't exist. It may have been deleted.")
            "no video" in lower || "there's no video" in lower -> YtDlp.Result.Failure("There's no video in this post.")
            "not available" in lower ->
                YtDlp.Result.Failure("${site.label} says this video isn't available. If it plays in the app, update the downloader in Settings and try again.")
            else -> YtDlp.Result.Failure(line.substringBefore("; please report").take(240))
        }
    }
}

/** Turns yt-dlp's -J answer into a [Post]: one quality per resolution (and frame rate). Plain JVM code, unit-tested. */
object InfoPlanner {
    /** Sound only: the original AAC track, else any sound track, else the sound inside the best MP4. */
    const val AUDIO_FORMAT = "bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/bestaudio/best[ext=mp4]/best"

    fun post(
        infos: List<Pair<JSONObject, String>>,
        site: Site = Site.OTHER,
        sourceUrl: String = "",
        canDecode: (String) -> Boolean = { true },
    ): Post {
        val items = infos.mapNotNull { (info, path) -> item(info, path, canDecode) }
        val first = infos.firstOrNull()?.first ?: JSONObject()
        return Post(
            id = first.str("id") ?: "video",
            username = first.str("channel") ?: first.str("uploader") ?: first.str("uploader_id"),
            items = items,
            skipped = infos.size - items.size,
            title = first.str("title")?.let { firstLine(it) },
            thumbnailUrl = first.str("thumbnail"),
            site = site,
            sourceUrl = first.str("webpage_url") ?: sourceUrl,
        )
    }

    private class F(json: JSONObject, val order: Int) {
        val id = json.str("format_id")
        val ext = json.str("ext").orEmpty()
        val vcodec = json.str("vcodec") // null = the site doesn't say
        val acodec = json.str("acodec")
        val width = json.optInt("width")
        val height = json.optInt("height")
        val fps = num(json, "fps").let { Math.round(it).toInt() }
        val kbps = num(json, "tbr").takeIf { it > 0 } ?: num(json, "vbr")
        val abr = num(json, "abr").takeIf { it > 0 } ?: num(json, "tbr")
        val size = num(json, "filesize").takeIf { it > 0 } ?: num(json, "filesize_approx")
        val usable = id != null && json.str("url") != null && ext !in setOf("mhtml", "gif", "jpg", "png", "webp") &&
            json.opt("has_drm") != true && "watermark" !in json.str("format_note").orEmpty().lowercase()
        val isVideo = vcodec != "none"
        val isSound = vcodec == "none" && acodec != null && acodec != "none"
        val hasSound = acodec != "none" // unknown counts as yes
        val codec = codecName(vcodec)

        private fun num(o: JSONObject, name: String): Double =
            o.optDouble(name, 0.0).let { if (it.isNaN()) 0.0 else it }
    }

    private fun item(info: JSONObject, infoPath: String, canDecode: (String) -> Boolean): PostItem? {
        // yt-dlp lists formats worst to best, so a later one wins a tie.
        val formats = (info.optJSONArray("formats")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
            ?: listOf(info).filter { it.str("url") != null })
            .mapIndexed { i, f -> F(f, i) }
            .filter { it.usable }
        val video = formats.filter { it.isVideo && (it.vcodec == null || canDecode(dashCodec(it.vcodec))) }
        val sounds = formats.filter { it.isSound }
        val m4a = sounds.filter { it.ext == "m4a" || it.acodec.orEmpty().startsWith("mp4a") }.maxByOrNull { it.abr }
        val sound = m4a ?: sounds.maxByOrNull { it.abr }

        val better = compareBy<F>({ codecRank(it.vcodec) }, { it.kbps }, { it.order })
        val sized = video.filter { it.height > 0 }
        val best = if (sized.isNotEmpty()) {
            sized.groupBy { it.height to it.fps }.values.map { it.maxWith(better) }
                .sortedWith(compareByDescending<F> { it.height }.thenByDescending { it.fps })
        } else {
            // No sizes given (LinkedIn): only the best one is worth offering.
            listOfNotNull(video.maxWithOrNull(compareBy<F>({ it.kbps }, { it.order })))
        }
        val choices = best.map { f ->
            val videoOnly = !f.hasSound
            VideoChoice(
                videoUrl = null,
                audioUrl = null,
                fileUrl = null,
                width = f.width,
                height = f.height,
                bitrate = ((f.kbps + if (videoOnly && f.kbps > 0) sound?.abr ?: 0.0 else 0.0) * 1000).toLong(),
                codec = listOf(f.codec, if (f.fps > 30) "${f.fps}fps" else "").filter { it.isNotEmpty() }.joinToString(" "),
                formatSpec = if (videoOnly) "${f.id}+bestaudio[ext=m4a]/${f.id}+bestaudio/${f.id}" else f.id,
                sizeBytes = if (f.size > 0) (f.size + if (videoOnly) sound?.size ?: 0.0 else 0.0).toLong() else 0,
            )
        }
        val hasAudio = sounds.isNotEmpty() || video.any { it.hasSound }
        if (choices.isEmpty() && sounds.isEmpty()) return null
        return PostItem(
            choices = choices,
            durationSec = info.optDouble("duration", 0.0).let { if (it.isNaN()) 0.0 else it },
            hasAudio = hasAudio,
            audioBitrate = ((sound?.abr ?: 0.0) * 1000).toLong(),
            audioCodec = when {
                sound == null || m4a != null -> "AAC"
                sound.acodec == "mp3" || sound.ext == "mp3" -> "MP3"
                sound.acodec.orEmpty().startsWith("opus") -> "Opus"
                else -> sound.acodec.orEmpty().substringBefore('.').uppercase()
            },
            infoJsonPath = infoPath,
        )
    }

    private fun codecName(vcodec: String?): String = when (val c = vcodec?.let { dashCodec(it) }?.substringBefore('.')) {
        null, "none" -> ""
        else -> Mp4Remuxer.codecName(c)
    }

    /** Sites name codecs differently ("vp9", "h264", "bytevc1"); DASH-style names for [Codecs.canDecode]. */
    internal fun dashCodec(vcodec: String): String {
        val v = vcodec.lowercase()
        return when {
            v.startsWith("vp9") || v.startsWith("vp09") -> "vp09"
            v == "h264" || v == "avc" -> "avc1"
            v == "h265" || v == "hevc" || v.startsWith("bytevc1") -> "hvc1"
            v == "av1" -> "av01"
            else -> vcodec
        }
    }

    /** VP9 plays in hardware on nearly every phone and beats H.264 in quality; AV1 is often software-only. */
    private fun codecRank(vcodec: String?): Int = when (vcodec?.let { dashCodec(it) }?.substringBefore('.')) {
        "vp09" -> 4
        null, "avc1", "avc3" -> 3
        "hvc1", "hev1" -> 2
        "av01" -> 1
        else -> 0
    }
}
