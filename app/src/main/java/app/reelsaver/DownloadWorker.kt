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
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** A download as the app's screens show it. */
data class Job(
    val id: UUID,
    val title: String,
    val site: Site,
    val sourceUrl: String,
    val thumbnailUrl: String?,
    val state: State,
    val message: String,
    val percent: Int?, // null = no number yet
    val startedAt: Long,
) {
    enum class State { WAITING, RUNNING, DONE, FAILED }
}

object DownloadQueue {
    const val TAG = "download"
    private const val TITLE = "title:"
    private const val TIME = "time:"
    private const val SITE = "site:"
    private const val LINK = "link:"
    private const val THUMB = "thumb:"

    fun enqueue(context: Context, plan: DownloadPlan) {
        val now = System.currentTimeMillis()
        val dir = File(context.filesDir, "jobs").apply { mkdirs() }
        val file = File(dir, "$now-${plan.shortcode.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)}.json")
        file.writeText(plan.toJson().toString())
        val network = if (Settings.prefs.value.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_PLAN to file.absolutePath))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .addTag(TAG)
            .addTag(TITLE + plan.displayTitle)
            .addTag(TIME + now)
            .addTag(SITE + plan.site.name)
            .addTag(LINK + plan.sourceUrl)
            .addTag(THUMB + plan.thumbnailUrl.orEmpty())
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }

    /** Every download that isn't cleared yet, newest first. */
    fun jobs(context: Context): Flow<List<Job>> =
        WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG).map { infos ->
            infos.mapNotNull { job(it) }.sortedByDescending { it.startedAt }
        }

    private fun job(info: WorkInfo): Job? {
        fun tag(prefix: String) = info.tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
        val state = when (info.state) {
            WorkInfo.State.RUNNING -> Job.State.RUNNING
            WorkInfo.State.SUCCEEDED -> Job.State.DONE
            WorkInfo.State.FAILED -> Job.State.FAILED
            WorkInfo.State.CANCELLED -> return null
            else -> Job.State.WAITING
        }
        return Job(
            id = info.id,
            title = tag(TITLE) ?: "Download",
            site = Site.named(tag(SITE)),
            sourceUrl = tag(LINK).orEmpty(),
            thumbnailUrl = tag(THUMB)?.takeIf { it.isNotBlank() },
            state = state,
            message = when (state) {
                Job.State.WAITING -> if (Settings.prefs.value.wifiOnly) "Waiting for Wi-Fi" else "Waiting to start"
                Job.State.RUNNING -> info.progress.getString(DownloadWorker.KEY_PROGRESS) ?: "Starting"
                else -> info.outputData.getString(DownloadWorker.KEY_MESSAGE).orEmpty()
            },
            percent = info.progress.getInt(DownloadWorker.KEY_PERCENT, -1).takeIf { it >= 0 },
            startedAt = tag(TIME)?.toLongOrNull() ?: 0L,
        )
    }

    fun cancel(context: Context, id: UUID) {
        WorkManager.getInstance(context).cancelWorkById(id)
    }

    /** Clears finished, failed and cancelled downloads from the list. Saved files stay. */
    fun clearFinished(context: Context) {
        WorkManager.getInstance(context).pruneWork()
    }
}

class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val notificationId = id.hashCode()
    private var title = "Stow"
    private var lastUpdate = 0L
    private var itemIndex = 0
    private var itemCount = 1

    override suspend fun getForegroundInfo(): ForegroundInfo =
        Notifications.foregroundInfo(
            notificationId,
            Notifications.progress(applicationContext, id, title, "Starting", null)
        )

    override suspend fun doWork(): Result {
        val planPath = inputData.getString(KEY_PLAN)
            ?: return Result.failure(workDataOf(KEY_MESSAGE to "The download's details are missing"))
        val planFile = File(planPath)
        val plan = try {
            DownloadPlan.fromJson(JSONObject(planFile.readText()))
        } catch (e: Exception) {
            return Result.failure(workDataOf(KEY_MESSAGE to "The download's details can't be read"))
        }
        title = plan.displayTitle

        try {
            setForeground(getForegroundInfo())
        } catch (e: Exception) {
            // Android can refuse a foreground service when the app is in the background; most posts are small, so carry on.
            Log.w(TAG, "Running without a foreground service", e)
        }

        val workDir = File(applicationContext.cacheDir, "downloads/$id").apply { mkdirs() }
        var finished = false
        try {
            val saved = mutableListOf<GallerySaver.Saved>()
            val qualities = mutableListOf<String>()
            var problem: String? = null
            itemCount = plan.entries.size.coerceAtLeast(1)
            for ((i, entry) in plan.entries.withIndex()) {
                itemIndex = i
                // One broken item of a post doesn't cost you the others.
                try {
                    val (file, quality) = save(plan, entry, workDir, i)
                    saved += file
                    qualities += quality
                    Library.add(
                        applicationContext,
                        SavedItem(
                            uri = file.uri.toString(), mime = file.mime, title = plan.displayTitle, author = plan.username,
                            site = plan.site, sourceUrl = plan.sourceUrl, postId = plan.shortcode, quality = quality,
                            sizeBytes = file.sizeBytes, durationSec = entry.durationSec, savedAt = System.currentTimeMillis(),
                        )
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Item ${i + 1} failed", e)
                    problem = e.message ?: e.javaClass.simpleName
                }
            }
            finished = true
            if (saved.isEmpty()) {
                val message = problem ?: "Nothing could be saved"
                Notifications.show(applicationContext, notificationId + 1, Notifications.failed(applicationContext, title, message))
                return Result.failure(workDataOf(KEY_MESSAGE to message))
            }
            val message = when {
                problem != null -> "Saved ${saved.size} of $itemCount. $problem"
                saved.size == 1 -> "Saved · ${qualities.first()}"
                else -> "Saved ${plan.summary}"
            }
            Notifications.show(applicationContext, notificationId + 1, Notifications.done(applicationContext, title, message, saved))
            return Result.success(workDataOf(KEY_MESSAGE to message))
        } finally {
            Notifications.cancel(applicationContext, notificationId)
            workDir.deleteRecursively()
            if (finished) planFile.delete() // keep it if Android stopped us, so the retry can run
        }
    }

    /** Downloads one photo, video or sound and puts it in the phone's gallery. */
    private suspend fun save(plan: DownloadPlan, entry: MediaEntry, dir: File, i: Int): Pair<GallerySaver.Saved, String> {
        val context = applicationContext
        val count = plan.entries.size
        if (entry.ytFormat != null) {
            val file = runYtDlp(entry, plan.site, dir, i)
            report("Saving", null, force = true)
            val ext = file.extension.lowercase().ifBlank { "mp4" }
            if (!entry.audioOnly) {
                val mime = when (ext) {
                    "webm" -> "video/webm"
                    "mkv" -> "video/x-matroska"
                    else -> "video/mp4"
                }
                val quality = Mp4Remuxer.probe(file)?.description ?: entry.quality
                return GallerySaver.saveVideo(context, file, fileName(plan, i, count, ext), mime) to quality
            }
            if (ext == "m4a" || ext == "mp4") {
                // A plain M4A: from a DASH sound file, or the sound inside a video when there's no separate track.
                val out = File(dir, "audio-$i.m4a")
                Mp4Remuxer.remux(listOf(file), out, audioOnly = true)
                return GallerySaver.saveAudio(context, out, fileName(plan, i, count, "m4a")) to entry.quality
            }
            val mime = when (ext) {
                "mp3" -> "audio/mpeg"
                "opus", "ogg" -> "audio/ogg"
                "wav" -> "audio/x-wav"
                "flac" -> "audio/flac"
                else -> "audio/webm"
            }
            return GallerySaver.saveAudio(context, file, fileName(plan, i, count, ext), mime) to entry.quality
        }
        if (entry.audioOnly) {
            val out = File(dir, "audio-$i.m4a")
            val quality = produceAudio(plan, entry, dir, i, out)
            return GallerySaver.saveAudio(context, out, fileName(plan, i, count, "m4a")) to quality
        }
        if (entry.isPhoto) {
            val img = File(dir, "img-$i")
            download(entry.imageUrl!!, img, plan.userAgent) { p -> report("Downloading photo", p) }
            val type = GallerySaver.imageType(img)
            return GallerySaver.saveImage(context, img, fileName(plan, i, count, type.extension), type) to entry.quality
        }
        val out = File(dir, "out-$i.mp4")
        val quality = produce(plan, entry, dir, i, out)
        return GallerySaver.saveVideo(context, out, fileName(plan, i, count, "mp4")) to quality
    }

    /** Downloads one video into [out]; returns what was saved, e.g. "720×406 VP9". */
    private suspend fun produce(plan: DownloadPlan, e: MediaEntry, dir: File, i: Int, out: File): String {
        if (e.videoUrl != null) {
            try {
                val video = File(dir, "v-$i.mp4")
                download(e.videoUrl, video, plan.userAgent) { p -> report("Downloading video", p) }
                var audio: File? = null
                if (e.audioUrl != null) {
                    audio = File(dir, "a-$i.mp4")
                    download(e.audioUrl, audio, plan.userAgent) { report("Downloading sound", null) }
                }
                report("Joining video and sound", null, force = true)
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
        val url = e.progressiveUrl ?: throw IOException("There's no video file to download in this post")
        download(url, out, plan.userAgent) { p -> report("Downloading video", p) }
        val info = Mp4Remuxer.probe(out)?.description ?: e.quality
        return if (e.videoUrl != null) "$info, lower-quality fallback" else info
    }

    /** yt-dlp downloads from the saved answer, merging video and sound (ffmpeg, no re-encoding). */
    private suspend fun runYtDlp(e: MediaEntry, site: Site, dir: File, i: Int): File = coroutineScope {
        report("Starting", null, force = true)
        YtDlp.ensureReady(applicationContext)
        val processId = "dl-$id-$i"
        val progress = MutableStateFlow<Float?>(null)
        val stage = if (e.audioOnly) "Downloading sound" else "Downloading video"
        val ticker = launch { progress.collect { p -> report(stage, p?.toInt()) } }
        try {
            runInterruptible(Dispatchers.IO) {
                YtDlp.download(applicationContext, e.ytInfoPath!!, e.ytFormat!!, site, dir, processId) { progress.value = it }
            }
        } catch (ex: CancellationException) {
            YtDlp.cancel(processId)
            throw ex
        } finally {
            ticker.cancel()
        }
    }

    /** Saves only the sound, as M4A, exactly as Instagram/X stored it (AAC, no conversion). */
    private suspend fun produceAudio(plan: DownloadPlan, e: MediaEntry, dir: File, i: Int, out: File): String {
        if (e.audioUrl != null) {
            try {
                val track = File(dir, "a-$i.mp4")
                download(e.audioUrl, track, plan.userAgent) { p -> report("Downloading sound", p) }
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
        val url = e.progressiveUrl ?: throw IOException("There's no sound to download in this post")
        val source = File(dir, "src-$i.mp4")
        download(url, source, plan.userAgent) { p -> report("Downloading sound", p) }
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

    /** [percent] is for the current item; the bar shows the whole post. */
    private suspend fun report(stage: String, percent: Int?, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastUpdate < 400) return
        lastUpdate = now
        val overall = when {
            percent != null -> (itemIndex * 100 + percent.coerceIn(0, 100)) / itemCount
            itemIndex > 0 -> itemIndex * 100 / itemCount
            else -> null
        }
        val line = if (itemCount > 1) "$stage · ${itemIndex + 1} of $itemCount" else stage
        setProgress(workDataOf(KEY_PROGRESS to line, KEY_PERCENT to (overall ?: -1)))
        Notifications.show(
            applicationContext, notificationId, Notifications.progress(applicationContext, id, title, line, overall)
        )
    }

    private fun fileName(plan: DownloadPlan, i: Int, count: Int, extension: String): String {
        val base = "${plan.username ?: plan.site.label}_${plan.shortcode}" + if (count > 1) "_${i + 1}" else ""
        return base.replace(Regex("[^A-Za-z0-9._-]"), "_").take(100) + ".$extension"
    }

    companion object {
        const val KEY_PLAN = "plan"
        const val KEY_MESSAGE = "message"
        const val KEY_PROGRESS = "progress"
        const val KEY_PERCENT = "percent"
        private const val TAG = "Stow"
    }
}
