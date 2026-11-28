package app.reelsaver

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object DownloadQueue {
    const val TAG = "download"
    const val TITLE_PREFIX = "title:"
    const val TIME_PREFIX = "time:"

    fun enqueue(context: Context, plan: DownloadPlan) {
        val now = System.currentTimeMillis()
        val dir = File(context.filesDir, "jobs").apply { mkdirs() }
        val file = File(dir, "$now-${plan.shortcode}.json")
        file.writeText(plan.toJson().toString())

        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_PLAN to file.absolutePath))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(TAG)
            .addTag(TITLE_PREFIX + plan.title)
            .addTag(TIME_PREFIX + now)
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }
}

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val notificationId = id.hashCode()
    private var title = "Reel Saver"
    private var lastUpdate = 0L

    override suspend fun getForegroundInfo(): ForegroundInfo =
        Notifications.foregroundInfo(
            notificationId,
            Notifications.progress(applicationContext, title, "Starting download…", null)
        )

    override suspend fun doWork(): Result {
        val planPath = inputData.getString(KEY_PLAN)
            ?: return Result.failure(workDataOf(KEY_MESSAGE to "Missing job file"))
        val planFile = File(planPath)
        val plan = try {
            DownloadPlan.fromJson(JSONObject(planFile.readText()))
        } catch (e: Exception) {
            return Result.failure(workDataOf(KEY_MESSAGE to "Couldn't read the job: ${e.message}"))
        }
        title = plan.title

        try {
            setForeground(getForegroundInfo())
        } catch (e: Exception) {
            // Android can refuse a foreground service when the app is in the background; reels are small, so carry on.
            Log.w(TAG, "Running without a foreground service", e)
        }

        val workDir = File(applicationContext.cacheDir, "downloads/$id").apply { mkdirs() }
        var finished = false
        try {
            val saved = mutableListOf<GallerySaver.Saved>()
            val qualities = mutableListOf<String>()
            val count = plan.entries.size
            plan.entries.forEachIndexed { i, entry ->
                val kind = when {
                    entry.isPhoto -> "Photo"
                    entry.audioOnly -> "Audio"
                    else -> "Video"
                }
                val label = if (count > 1) "$kind ${i + 1} of $count" else kind
                if (entry.ytFormat != null) {
                    val file = produceYouTube(entry, workDir, i, label)
                    report("$label: saving", null, force = true)
                    val ext = file.extension.lowercase().ifBlank { "mp4" }
                    if (entry.audioOnly) {
                        if (ext == "m4a" || ext == "mp4") {
                            // Normal M4A (YouTube's audio file is a fragmented MP4)
                            val out = File(workDir, "audio-$i.m4a")
                            val src = if (runCatching { Mp4Remuxer.remux(listOf(file), out, audioOnly = true) }.isSuccess) out else file
                            saved += GallerySaver.saveAudio(applicationContext, src, fileName(plan, i, count, "m4a"))
                        } else {
                            // No AAC track on offer: keep YouTube's original (Opus in WebM)
                            saved += GallerySaver.saveAudio(applicationContext, file, fileName(plan, i, count, ext), "audio/webm")
                        }
                        qualities += entry.quality
                    } else {
                        val mime = when (ext) {
                            "mp4" -> "video/mp4"
                            "webm" -> "video/webm"
                            else -> "video/x-matroska"
                        }
                        qualities += Mp4Remuxer.probe(file)?.description ?: entry.quality
                        saved += GallerySaver.saveVideo(applicationContext, file, fileName(plan, i, count, ext), mime)
                    }
                    file.delete()
                } else if (entry.audioOnly) {
                    val out = File(workDir, "audio-$i.m4a")
                    qualities += produceAudio(plan, entry, workDir, i, out, label)
                    report("$label: saving to Music", null, force = true)
                    saved += GallerySaver.saveAudio(applicationContext, out, fileName(plan, i, count, "m4a"))
                    out.delete()
                } else if (entry.isPhoto) {
                    val img = File(workDir, "img-$i")
                    download(entry.imageUrl!!, img, plan.userAgent) { p -> report("$label: downloading", p) }
                    val type = GallerySaver.imageType(img)
                    report("$label: saving to gallery", null, force = true)
                    saved += GallerySaver.saveImage(applicationContext, img, fileName(plan, i, count, type.extension), type)
                    qualities += entry.quality
                    img.delete()
                } else {
                    val out = File(workDir, "out-$i.mp4")
                    qualities += produce(plan, entry, workDir, i, out, label)
                    report("$label: saving to gallery", null, force = true)
                    saved += GallerySaver.saveVideo(applicationContext, out, fileName(plan, i, count, "mp4"))
                    out.delete()
                }
            }
            val where = listOfNotNull(
                "Pictures/${GallerySaver.FOLDER}".takeIf { plan.photos > 0 },
                "Movies/${GallerySaver.FOLDER}".takeIf { plan.videos > 0 },
                "Music/${GallerySaver.FOLDER}".takeIf { plan.audios > 0 },
            ).joinToString(" and ")
            val message = "Saved ${plan.summary} (${qualities.joinToString(", ")}) to $where"
            Notifications.show(
                applicationContext, notificationId + 1,
                Notifications.done(applicationContext, plan.title, message, saved)
            )
            finished = true
            return Result.success(workDataOf(KEY_MESSAGE to message))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Download failed", e)
            val message = e.message ?: e.javaClass.simpleName
            Notifications.show(
                applicationContext, notificationId + 1,
                Notifications.failed(applicationContext, plan.title, message)
            )
            finished = true
            return Result.failure(workDataOf(KEY_MESSAGE to message))
        } finally {
            Notifications.cancel(applicationContext, notificationId)
            workDir.deleteRecursively()
            if (finished) planFile.delete() // keep it if Android stopped us, so the retry can run
        }
    }

    /** Downloads one video into [out]; returns what was saved, e.g. "720×406 VP9". */
    private suspend fun produce(plan: DownloadPlan, e: MediaEntry, dir: File, i: Int, out: File, label: String): String {
        if (e.videoUrl != null) {
            try {
                val video = File(dir, "v-$i.mp4")
                download(e.videoUrl, video, plan.userAgent) { p -> report("$label: video ${e.quality}", p) }
                var audio: File? = null
                if (e.audioUrl != null) {
                    audio = File(dir, "a-$i.mp4")
                    download(e.audioUrl, audio, plan.userAgent) { p -> report("$label: audio", p) }
                }
                report("$label: joining video and audio", null, force = true)
                val description = try {
                    Mp4Remuxer.remux(listOfNotNull(video, audio), out).description
                } catch (ex: Exception) {
                    // Second try with Android's MediaMuxer (handles H.264/HEVC/AV1, not VP9).
                    Log.w(TAG, "Mp4Remuxer failed, trying MediaMuxer", ex)
                    Muxer.mux(video, audio, out)
                    Mp4Remuxer.probe(out)?.description ?: e.quality
                }
                video.delete()
                audio?.delete()
                return description
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                if (e.progressiveUrl == null) throw ex
                Log.w(TAG, "Best-quality tracks failed, falling back to the single MP4", ex)
            }
        }
        val url = e.progressiveUrl ?: throw IOException("No downloadable video file in this post")
        download(url, out, plan.userAgent) { p -> report("$label: downloading", p) }
        val info = Mp4Remuxer.probe(out)?.description ?: e.quality
        return if (e.videoUrl != null) "$info, lower-quality fallback" else info
    }

    /** YouTube: yt-dlp downloads from the saved answer, merging the video with the AAC sound (ffmpeg, no re-encoding). */
    private suspend fun produceYouTube(e: MediaEntry, dir: File, i: Int, label: String): File = coroutineScope {
        report("$label: starting YouTube download", null, force = true)
        YouTubeEngine.ensureReady(applicationContext)
        val processId = "yt-$id-$i"
        val progress = MutableStateFlow<Float?>(null)
        val ticker = launch { progress.collect { p -> report("$label: downloading", p?.toInt()) } }
        try {
            runInterruptible(Dispatchers.IO) {
                YouTubeEngine.download(applicationContext, e.ytInfoPath!!, e.ytFormat!!, dir, processId) { progress.value = it }
            }
        } catch (ex: CancellationException) {
            YouTubeEngine.cancel(processId)
            throw ex
        } finally {
            ticker.cancel()
        }
    }

    /** Saves only the sound, as M4A, exactly as Instagram/X stored it (AAC, no conversion). */
    private suspend fun produceAudio(plan: DownloadPlan, e: MediaEntry, dir: File, i: Int, out: File, label: String): String {
        if (e.audioUrl != null) {
            try {
                val track = File(dir, "a-$i.mp4")
                download(e.audioUrl, track, plan.userAgent) { p -> report("$label: downloading", p) }
                Mp4Remuxer.remux(listOf(track), out, audioOnly = true)
                track.delete()
                return e.quality
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                if (e.progressiveUrl == null) throw ex
                Log.w(TAG, "Audio track failed, taking the audio out of the single MP4", ex)
            }
        }
        val url = e.progressiveUrl ?: throw IOException("No sound to download in this post")
        val source = File(dir, "src-$i.mp4")
        download(url, source, plan.userAgent) { p -> report("$label: downloading", p) }
        report("$label: taking out the sound", null, force = true)
        Mp4Remuxer.remux(listOf(source), out, audioOnly = true)
        source.delete()
        return e.quality
    }

    private suspend fun download(
        url: String,
        dest: File,
        userAgent: String,
        onProgress: suspend (Int?) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Referer", if ("twimg.com" in url) "https://x.com/" else "https://www.instagram.com/")
            setRequestProperty("Accept", "*/*")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("The media server answered HTTP $code")
            val total = conn.contentLengthLong
            var done = 0L
            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        onProgress(if (total > 0) (done * 100 / total).toInt() else null)
                    }
                }
            }
            if (total > 0 && done < total) throw IOException("The download was cut off")
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun report(text: String, percent: Int?, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastUpdate < 700) return
        lastUpdate = now
        val line = if (percent != null) "$text $percent%" else text
        setProgress(workDataOf(KEY_PROGRESS to line))
        Notifications.show(applicationContext, notificationId, Notifications.progress(applicationContext, title, text, percent))
    }

    private fun fileName(plan: DownloadPlan, i: Int, count: Int, extension: String): String {
        val base = "${plan.username ?: "instagram"}_${plan.shortcode}" + if (count > 1) "_${i + 1}" else ""
        return base.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".$extension"
    }

    companion object {
        const val KEY_PLAN = "plan"
        const val KEY_MESSAGE = "message"
        const val KEY_PROGRESS = "progress"
        private const val TAG = "ReelSaver"
    }
}
