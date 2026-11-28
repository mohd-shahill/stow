package app.reelsaver

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File

object YouTubeLinks {
    // youtube.com/watch?v=ID, youtu.be/ID, /shorts/ID, /live/ID, /embed/ID, m. and music. subdomains
    private val VIDEO = Regex(
        """https?://(?:www\.|m\.|music\.)?(?:youtube\.com/(?:watch\?(?:[^#\s]*&)?v=|shorts/|live/|embed/|v/)|youtu\.be/)""" +
            """([A-Za-z0-9_-]{11})"""
    )

    data class Target(val videoId: String) {
        val url: String get() = "https://www.youtube.com/watch?v=$videoId"
    }

    fun parse(text: String): Target? = VIDEO.find(text)?.let { Target(it.groupValues[1]) }
}

/**
 * yt-dlp running on the phone (youtubedl-android: Python + ffmpeg + QuickJS for YouTube's
 * JavaScript challenges). The bundled yt-dlp is old, so it's updated from yt-dlp's GitHub
 * releases on first use and then at most once a day; YouTube changes often.
 */
object YouTubeEngine {
    private const val TAG = "ReelSaver"
    private const val PREFS = "youtube_engine"
    private const val LAST_UPDATE = "last_update"
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private val mutex = Mutex()

    @Volatile
    private var initialized = false

    sealed interface Result {
        data class Success(val post: Post) : Result
        data class Failure(val message: String) : Result
    }

    /** Version name of the installed yt-dlp, or null before the first update. */
    fun version(context: Context): String? =
        runCatching { YoutubeDL.versionName(context) ?: YoutubeDL.version(context) }.getOrNull()

    /** Unpacks Python/ffmpeg (first run) and keeps yt-dlp current. [onStatus] runs on the main thread. */
    suspend fun ensureReady(context: Context, onStatus: suspend (String) -> Unit = {}): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!initialized) {
                withContext(Dispatchers.Main) { onStatus("Preparing the YouTube downloader (first time only)…") }
                YoutubeDL.init(context.applicationContext)
                FFmpeg.init(context.applicationContext)
                initialized = true
            }
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (System.currentTimeMillis() - prefs.getLong(LAST_UPDATE, 0) > DAY_MS) {
                withContext(Dispatchers.Main) { onStatus("Updating the YouTube downloader…") }
                try {
                    YoutubeDL.updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
                    prefs.edit().putLong(LAST_UPDATE, System.currentTimeMillis()).apply()
                } catch (e: Exception) {
                    Log.w(TAG, "yt-dlp update failed; using the installed version", e)
                }
            }
        }
    }

    /** Update button on the main screen. Returns a message for the user. */
    suspend fun updateNow(context: Context): String = withContext(Dispatchers.IO) {
        try {
            ensureReady(context)
            val status = mutex.withLock { YoutubeDL.updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE) }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(LAST_UPDATE, System.currentTimeMillis()).apply()
            val v = version(context) ?: "?"
            if (status == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE) "Already up to date ($v)" else "Updated to $v"
        } catch (e: Exception) {
            "Update failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun cacheDir(context: Context) = File(context.cacheDir, "yt-dlp-cache").apply { mkdirs() }.absolutePath

    /** Reads every format of the video (yt-dlp -J) and saves that answer for the download step. */
    suspend fun fetch(context: Context, target: YouTubeLinks.Target, onStatus: suspend (String) -> Unit): Result =
        withContext(Dispatchers.IO) {
            try {
                ensureReady(context, onStatus)
                withContext(Dispatchers.Main) { onStatus("Getting the video from YouTube… (this can take up to a minute)") }
                val request = YoutubeDLRequest(target.url).apply {
                    addOption("-J")
                    addOption("--no-playlist")
                    addOption("--cache-dir", cacheDir(context))
                }
                val response = YoutubeDL.execute(request, "yt-info-${System.nanoTime()}", null)
                val info = JSONObject(response.out.substring(response.out.indexOf('{')))
                if (info.optString("live_status") == "is_live" || info.optBoolean("is_live")) {
                    return@withContext Result.Failure("This is a live stream. Reel Saver can download it after the stream ends.")
                }
                val dir = File(context.filesDir, "youtube").apply { mkdirs() }
                dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY_MS }?.forEach { it.delete() }
                val infoFile = File(dir, "${target.videoId}-${System.currentTimeMillis()}.info.json")
                infoFile.writeText(info.toString())
                val post = YouTubePlanner.post(info, infoFile.absolutePath, Codecs::canDecode)
                if (post.items.isEmpty()) Result.Failure("YouTube didn't offer a downloadable format for this video.")
                else Result.Success(post)
            } catch (e: YoutubeDLException) {
                Result.Failure(friendlyError(e.message))
            } catch (e: JSONException) {
                Result.Failure("yt-dlp sent an answer the app couldn't read. Try \"Update YouTube engine\" on the main screen.")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Result.Failure("YouTube download failed to start: ${e.message ?: e.javaClass.simpleName}")
            }
        }

    /**
     * Downloads [format] using the saved yt-dlp answer, so YouTube isn't asked again.
     * Video choices merge the chosen video with the AAC sound into MP4 (ffmpeg, no re-encoding).
     * Returns the downloaded file.
     */
    fun download(context: Context, infoPath: String, format: String, dir: File, processId: String, onProgress: (Float) -> Unit): File {
        val outDir = File(dir, "yt-$processId").apply { mkdirs() }
        val request = YoutubeDLRequest(emptyList()).apply {
            addOption("--load-info-json", infoPath)
            addOption("-f", format)
            addOption("--merge-output-format", "mp4")
            addOption("-o", File(outDir, "media.%(ext)s").absolutePath)
            addOption("--no-mtime")
            addOption("--newline")
            addOption("--cache-dir", cacheDir(context))
        }
        try {
            YoutubeDL.execute(request, processId) { progress, _, _ -> if (progress >= 0) onProgress(progress) }
        } catch (e: YoutubeDLException) {
            throw java.io.IOException(friendlyError(e.message))
        }
        return outDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && it.length() > 0 }
            ?.maxByOrNull { it.length() }
            ?: throw java.io.IOException("yt-dlp finished but no file was saved")
    }

    fun cancel(processId: String) {
        runCatching { YoutubeDL.destroyProcessById(processId) }
    }

    /** yt-dlp's stderr -> one readable line. */
    internal fun friendlyError(stderr: String?): String {
        val text = stderr.orEmpty()
        val line = text.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("ERROR:") }
            ?.removePrefix("ERROR:")?.trim()
            ?.replace(Regex("""^\[[^\]]+\]\s*[A-Za-z0-9_-]{11}:\s*"""), "")
            ?: text.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
            ?: "Unknown error"
        return when {
            "confirm you" in line && "bot" in line ->
                "YouTube wants to confirm you're not a bot. Try again later, or tap \"Update YouTube engine\" on the main screen."
            "Private video" in line -> "This video is private."
            "age" in line.lowercase() && "sign in" in line.lowercase() ->
                "This video is age-restricted; YouTube only shows it to signed-in users."
            "not available" in line ->
                "YouTube says this video isn't available. If it plays in the YouTube app, tap \"Update YouTube engine\" on the main screen and try again."
            else -> line
        }
    }
}

/** Turns yt-dlp's -J answer into a [Post]: one quality per resolution (and frame rate). Unit-tested. */
object YouTubePlanner {
    /** Audio-only: the original AAC (M4A) track when there is one. */
    const val AUDIO_FORMAT = "bestaudio[ext=m4a]/bestaudio[acodec^=mp4a]/bestaudio"

    fun post(info: JSONObject, infoPath: String, canDecode: (String) -> Boolean = { true }): Post {
        val id = info.str("id") ?: "video"
        val channel = info.str("channel") ?: info.str("uploader") ?: info.str("uploader_id")
        val formats = info.optJSONArray("formats")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
            .orEmpty()
            .filter { it.str("url") != null && it.str("ext") != "mhtml" }

        val video = formats.filter { (it.str("vcodec") ?: "none") != "none" && it.optInt("height") > 0 && canDecode(dashCodec(it.str("vcodec")!!)) }
        val audio = formats.filter { (it.str("acodec") ?: "none") != "none" && (it.str("vcodec") ?: "none") == "none" }
        val hasAudio = audio.isNotEmpty() || formats.any { (it.str("acodec") ?: "none") != "none" }
        val m4a = audio.filter { it.str("ext") == "m4a" }.maxByOrNull { it.optDouble("abr", 0.0).takeIf { a -> !a.isNaN() } ?: 0.0 }
        val audioKbps = m4a?.optDouble("abr", 0.0)?.takeIf { !it.isNaN() } ?: 0.0

        // One choice per (height, frame rate): the codec that plays best, then the highest bitrate.
        val choices = video
            .groupBy { it.optInt("height") to fpsOf(it) }
            .map { (_, group) ->
                group.maxWith(compareBy<JSONObject>({ codecRank(it.str("vcodec")!!) }, { kbps(it) }))
            }
            .sortedWith(compareByDescending<JSONObject> { it.optInt("height") }.thenByDescending { fpsOf(it) })
            .map { f ->
                val fid = f.str("format_id")!!
                val fps = fpsOf(f)
                val videoOnly = (f.str("acodec") ?: "none") == "none"
                VideoChoice(
                    videoUrl = null,
                    audioUrl = null,
                    fileUrl = null,
                    width = f.optInt("width"),
                    height = f.optInt("height"),
                    bitrate = ((kbps(f) + if (videoOnly) audioKbps else 0.0) * 1000).toLong(),
                    codec = Mp4Remuxer.codecName(dashCodec(f.str("vcodec")!!).substringBefore('.')) + if (fps > 30) " ${fps}fps" else "",
                    formatSpec = if (videoOnly) "$fid+bestaudio[ext=m4a]/$fid+bestaudio/$fid" else fid,
                )
            }

        val duration = info.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0
        val item = PostItem(
            choices = choices,
            durationSec = duration,
            hasAudio = hasAudio,
            audioBitrate = (audioKbps * 1000).toLong(),
            infoJsonPath = infoPath,
        )
        val items = if (choices.isNotEmpty() || hasAudio) listOf(item) else emptyList()
        return Post(id, channel, items, 0)
    }

    private fun kbps(f: JSONObject): Double =
        f.optDouble("tbr", 0.0).takeIf { !it.isNaN() } ?: f.optDouble("vbr", 0.0).takeIf { !it.isNaN() } ?: 0.0

    private fun fpsOf(f: JSONObject): Int = f.optDouble("fps", 0.0).takeIf { !it.isNaN() }?.let { Math.round(it).toInt() } ?: 0

    /** yt-dlp says "vp9" / "avc1.640028" / "av01.0.08M.08"; DASH-style strings for Codecs.canDecode. */
    internal fun dashCodec(vcodec: String): String = when {
        vcodec.startsWith("vp9") || vcodec.startsWith("vp09") -> "vp09"
        else -> vcodec
    }

    /** VP9 plays in hardware on nearly every phone and beats H.264 in quality; AV1 is often software-only. */
    private fun codecRank(vcodec: String): Int = when {
        vcodec.startsWith("vp9") || vcodec.startsWith("vp09") -> 3
        vcodec.startsWith("avc") -> 2
        vcodec.startsWith("av01") -> 1
        else -> 0
    }
}
