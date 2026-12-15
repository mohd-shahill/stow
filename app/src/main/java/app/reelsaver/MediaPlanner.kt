package app.reelsaver

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

enum class Format { VIDEO, AUDIO }

/** One downloadable version of a video. */
data class VideoChoice(
    val videoUrl: String?, // DASH video-only track, joined with audioUrl
    val audioUrl: String?, // DASH audio-only track
    val fileUrl: String?, // single MP4 with sound (X, or Instagram's progressive file)
    val width: Int,
    val height: Int,
    val bitrate: Long, // bits per second, video + audio; 0 if unknown
    val codec: String, // "H.264", "VP9", or "" if unknown
    val formatSpec: String? = null, // yt-dlp -f value
    val sizeBytes: Long = 0, // 0 if the site doesn't say
) {
    /** The "1080" of 1080p, also for upright video; some sites give only the height. */
    val shortSide: Int get() = if (width > 0 && height > 0) minOf(width, height) else maxOf(width, height)

    /** "1080p", or "Original" when the site doesn't give a size. */
    val headline: String get() = if (shortSide > 0) "${shortSide}p" else "Original"

    /** "1080×1920 · VP9 60fps" */
    val detail: String
        get() = listOf(if (width > 0 && height > 0) resolution else "", codec).filter { it.isNotBlank() }.joinToString(" · ")

    /** Real or estimated file size in bytes; 0 if unknown. */
    fun size(durationSec: Double): Long = when {
        sizeBytes > 0 -> sizeBytes
        bitrate > 0 && durationSec > 0 -> (bitrate * durationSec / 8).toLong()
        else -> 0
    }

    val resolution: String get() = if (width > 0 && height > 0) "${width}×${height}" else "standard"

    /** "720×406 VP9" */
    val name: String get() = "$resolution $codec".trim()

}

fun sizeText(bytes: Double): String =
    if (bytes >= 1e9) String.format(Locale.US, "%.1f GB", bytes / 1e9)
    else if (bytes >= 1e7) String.format(Locale.US, "%.0f MB", bytes / 1e6)
    else if (bytes >= 1e6) String.format(Locale.US, "%.1f MB", bytes / 1e6)
    else "${(bytes / 1e3).toInt().coerceAtLeast(1)} KB"

/** One photo or video of a post. A video lists every quality on offer, best first. */
data class PostItem(
    val photoUrl: String? = null,
    val photoQuality: String? = null,
    val choices: List<VideoChoice> = emptyList(),
    val fallbackUrl: String? = null, // Instagram's single MP4, used if the DASH tracks fail
    val durationSec: Double = 0.0,
    val hasAudio: Boolean = true,
    val audioBitrate: Long = 0,
    val audioCodec: String = "AAC",
    val infoJsonPath: String? = null, // saved yt-dlp -J answer
) {
    val isPhoto: Boolean get() = photoUrl != null

    /** A song or podcast: there's no video to choose. */
    val isSoundOnly: Boolean get() = !isPhoto && choices.isEmpty() && fallbackUrl == null
}

/** Everything downloadable in one post or video, before the user picks format and quality. */
data class Post(
    val id: String,
    val username: String?,
    val items: List<PostItem>,
    val skipped: Int,
    val title: String? = null,
    val thumbnailUrl: String? = null,
    val site: Site = Site.OTHER,
    val sourceUrl: String = "",
) {
    val photos: Int get() = items.count { it.isPhoto }
    val sounds: Int get() = items.count { it.isSoundOnly }
    val videos: Int get() = items.size - photos - sounds
    val firstVideo: PostItem? get() = items.firstOrNull { !it.isPhoto && !it.isSoundOnly }
    val hasAudio: Boolean get() = items.any { !it.isPhoto && it.hasAudio }

    /** "1 video and 3 photos" */
    val summary: String get() = countText(videos, "video", photos, "photo", sounds, "audio file")

    /** The choice of [firstVideo] a quality setting means; null = the best one. */
    fun choiceFor(quality: Quality): VideoChoice? {
        val limit = quality.maxShortSide ?: return null
        val choices = firstVideo?.choices.orEmpty()
        val pick = choices.firstOrNull { it.shortSide in 1..limit } ?: choices.lastOrNull()
        return pick.takeIf { it != choices.firstOrNull() }
    }

    /** Download plan for a quality setting, without asking. */
    fun resolve(quality: Quality, userAgent: String): DownloadPlan =
        if (quality == Quality.AUDIO && hasAudio) resolve(Format.AUDIO, null, userAgent)
        else resolve(Format.VIDEO, choiceFor(quality), userAgent)

    /**
     * [picked] is a choice of [firstVideo]; null = best quality everywhere.
     * Other videos in the post get their closest quality that isn't bigger.
     * In AUDIO format, photos and silent videos are skipped.
     */
    fun resolve(format: Format, picked: VideoChoice?, userAgent: String): DownloadPlan {
        val entries = items.mapNotNull { item ->
            when {
                item.isPhoto -> if (format == Format.VIDEO) photoEntry(item) else null
                format == Format.AUDIO || item.isSoundOnly -> audioEntry(item)
                else -> videoEntry(item, picked)
            }
        }
        return DownloadPlan(
            id, username, userAgent, entries, items.size - entries.size + skipped,
            title = title, thumbnailUrl = thumbnailUrl, site = site, sourceUrl = sourceUrl,
        )
    }

    private fun photoEntry(item: PostItem) = MediaEntry(
        videoUrl = null, audioUrl = null, progressiveUrl = null,
        quality = item.photoQuality ?: "photo", codec = "image", imageUrl = item.photoUrl,
    )

    private fun audioEntry(item: PostItem): MediaEntry? {
        if (!item.hasAudio) return null
        if (item.infoJsonPath != null) {
            val kbps = if (item.audioBitrate > 0) " ${item.audioBitrate / 1000} kbps" else ""
            return MediaEntry(
                videoUrl = null, audioUrl = null, progressiveUrl = null,
                quality = "${item.audioCodec}$kbps audio", codec = "aac", audioOnly = true,
                ytInfoPath = item.infoJsonPath, ytFormat = InfoPlanner.AUDIO_FORMAT, durationSec = item.durationSec,
            )
        }
        val dashAudio = item.choices.firstNotNullOfOrNull { it.audioUrl }
        // Best single file: the audio is taken out of it when there's no separate audio track.
        val file = item.choices.firstNotNullOfOrNull { it.fileUrl } ?: item.fallbackUrl
        if (dashAudio == null && file == null) return null
        val kbps = if (item.audioBitrate > 0) " ${item.audioBitrate / 1000} kbps" else ""
        return MediaEntry(
            videoUrl = null, audioUrl = dashAudio, progressiveUrl = file,
            quality = "AAC$kbps audio", codec = "aac", audioOnly = true, durationSec = item.durationSec,
        )
    }

    private fun videoEntry(item: PostItem, picked: VideoChoice?): MediaEntry? {
        val choice = pick(item, picked)
            ?: return item.fallbackUrl?.let { MediaEntry(null, null, it, "standard", "mp4", durationSec = item.durationSec) }
        if (choice.formatSpec != null) {
            return MediaEntry(
                videoUrl = null, audioUrl = null, progressiveUrl = null,
                quality = choice.name, codec = choice.codec,
                ytInfoPath = item.infoJsonPath, ytFormat = choice.formatSpec, durationSec = item.durationSec,
            )
        }
        return MediaEntry(
            videoUrl = choice.videoUrl,
            audioUrl = choice.audioUrl,
            progressiveUrl = choice.fileUrl ?: item.fallbackUrl,
            quality = choice.name,
            codec = choice.codec,
            durationSec = item.durationSec,
        )
    }

    private fun pick(item: PostItem, picked: VideoChoice?): VideoChoice? {
        val choices = item.choices
        if (choices.isEmpty()) return null
        if (picked == null) return choices.first()
        if (picked in choices) return picked
        // Another video of the post: not bigger than the pick, and the closest bitrate.
        val fits = choices.filter { it.shortSide <= picked.shortSide }.ifEmpty { listOf(choices.last()) }
        return if (picked.bitrate > 0) fits.minByOrNull { abs(it.bitrate - picked.bitrate) } else fits.first()
    }
}

/** The first line of a caption, without trailing links. */
internal fun firstLine(text: String): String? =
    text.lineSequence().map { it.replace(Regex("""https?://\S+"""), "").trim() }.firstOrNull { it.isNotEmpty() }?.take(160)

private fun countText(a: Int, aName: String, b: Int, bName: String, c: Int = 0, cName: String = ""): String =
    listOfNotNull(
        a.takeIf { it > 0 }?.let { "$it $aName${if (it == 1) "" else "s"}" },
        b.takeIf { it > 0 }?.let { "$it $bName${if (it == 1) "" else "s"}" },
        c.takeIf { it > 0 }?.let { "$it $cName${if (it == 1) "" else "s"}" },
    ).joinToString(" and ")

/**
 * What the downloader does for one item, after the user's choice.
 * Video: DASH (videoUrl + audioUrl, joined) or a single MP4 (progressiveUrl, also the fallback).
 * Audio only: the DASH audio track, or the audio taken out of the single MP4.
 * Photo: [imageUrl].
 */
data class MediaEntry(
    val videoUrl: String?,
    val audioUrl: String?,
    val progressiveUrl: String?,
    val quality: String,
    val codec: String,
    val imageUrl: String? = null,
    val audioOnly: Boolean = false,
    val ytInfoPath: String? = null, // downloaded by yt-dlp from this saved answer
    val ytFormat: String? = null,
    val durationSec: Double = 0.0,
) {
    val isPhoto: Boolean get() = imageUrl != null && videoUrl == null && progressiveUrl == null
}

data class DownloadPlan(
    val shortcode: String,
    val username: String?,
    val userAgent: String,
    val entries: List<MediaEntry>,
    /** Items in the post that weren't downloaded (nothing usable, or not in the chosen format). */
    val skippedCount: Int,
    val title: String? = null,
    val thumbnailUrl: String? = null,
    val site: Site = Site.OTHER,
    val sourceUrl: String = "",
) {
    /** What to call it in lists and notifications. */
    val displayTitle: String get() = title?.takeIf { it.isNotBlank() } ?: "${site.label} post by ${username ?: "unknown"}"

    val photos: Int get() = entries.count { it.isPhoto }
    val audios: Int get() = entries.count { it.audioOnly }
    val videos: Int get() = entries.size - photos - audios

    /** "2 photos and 1 video", "1 audio file" */
    val summary: String get() = countText(photos, "photo", videos, "video", audios, "audio file")

    fun toJson(): JSONObject = JSONObject().apply {
        put("shortcode", shortcode)
        put("username", username ?: JSONObject.NULL)
        put("userAgent", userAgent)
        put("skippedCount", skippedCount)
        put("title", title ?: JSONObject.NULL)
        put("thumbnailUrl", thumbnailUrl ?: JSONObject.NULL)
        put("site", site.name)
        put("sourceUrl", sourceUrl)
        put("entries", JSONArray().apply {
            entries.forEach { e ->
                put(JSONObject().apply {
                    put("videoUrl", e.videoUrl ?: JSONObject.NULL)
                    put("audioUrl", e.audioUrl ?: JSONObject.NULL)
                    put("progressiveUrl", e.progressiveUrl ?: JSONObject.NULL)
                    put("quality", e.quality)
                    put("codec", e.codec)
                    put("imageUrl", e.imageUrl ?: JSONObject.NULL)
                    put("audioOnly", e.audioOnly)
                    put("ytInfoPath", e.ytInfoPath ?: JSONObject.NULL)
                    put("ytFormat", e.ytFormat ?: JSONObject.NULL)
                    put("durationSec", e.durationSec)
                })
            }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): DownloadPlan {
            val arr = o.getJSONArray("entries")
            val entries = (0 until arr.length()).map { i ->
                val e = arr.getJSONObject(i)
                MediaEntry(
                    videoUrl = e.str("videoUrl"),
                    audioUrl = e.str("audioUrl"),
                    progressiveUrl = e.str("progressiveUrl"),
                    quality = e.str("quality") ?: "best",
                    codec = e.str("codec") ?: "",
                    imageUrl = e.str("imageUrl"),
                    audioOnly = e.optBoolean("audioOnly"),
                    ytInfoPath = e.str("ytInfoPath"),
                    ytFormat = e.str("ytFormat"),
                    durationSec = e.optDouble("durationSec", 0.0),
                )
            }
            return DownloadPlan(
                shortcode = o.getString("shortcode"),
                username = o.str("username"),
                userAgent = o.getString("userAgent"),
                entries = entries,
                skippedCount = o.optInt("skippedCount"),
                title = o.str("title"),
                thumbnailUrl = o.str("thumbnailUrl"),
                site = Site.named(o.str("site")),
                sourceUrl = o.str("sourceUrl").orEmpty(),
            )
        }
    }
}

/** Turns an Instagram post's media data into a [Post] with every quality Instagram offers. */
object InstagramPlanner {

    /** [canDecode] says whether the phone can play a DASH codecs string (see [Codecs.canDecode]). */
    fun post(item: JSONObject, shortcode: String, canDecode: (String) -> Boolean = { true }): Post {
        val username = item.optJSONObject("user")?.str("username")
            ?: item.optJSONObject("owner")?.str("username")
        val carousel = item.optJSONArray("carousel_media")
        val medias = if (carousel != null && carousel.length() > 0) {
            (0 until carousel.length()).mapNotNull { carousel.optJSONObject(it) }
        } else {
            listOf(item)
        }
        val items = medias.mapNotNull { videoItem(it, canDecode) ?: photoItem(it) }
        return Post(
            shortcode, username, items, medias.size - items.size,
            title = item.optJSONObject("caption")?.str("text")?.let { firstLine(it) },
            thumbnailUrl = thumbnail(item) ?: medias.firstNotNullOfOrNull { thumbnail(it) },
            site = Site.INSTAGRAM,
            sourceUrl = "https://www.instagram.com/p/$shortcode/",
        )
    }

    /** A small version of the cover or photo, for the share card. */
    private fun thumbnail(m: JSONObject): String? {
        val arr = m.optJSONObject("image_versions2")?.optJSONArray("candidates") ?: return null
        val all = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { c -> c.str("url")?.let { PhotoPicker.Candidate(it, c.optInt("width"), c.optInt("height")) } }
        }
        val uncropped = all.filter { !it.cropped }.ifEmpty { all }
        return (uncropped.firstOrNull { maxOf(it.width, if (it.isOriginal) 0 else it.sizeLimit) in 400..800 } ?: uncropped.lastOrNull())?.url
    }

    private fun videoItem(m: JSONObject, canDecode: (String) -> Boolean): PostItem? {
        val tracks = m.str("video_dash_manifest")
            ?.let { runCatching { DashParser.parse(it) }.getOrDefault(emptyList()) }
            .orEmpty()
        val progressive = bestProgressive(m.optJSONArray("video_versions"))
        val audio = tracks.filter { it.isAudio }.maxByOrNull { it.bandwidth }
        val hasAudio = m.opt("has_audio") != false // missing = assume it has sound
        val duration = m.optDouble("video_duration").takeIf { !it.isNaN() } ?: 0.0

        // A DASH video without its audio track would be silent; then only the single MP4 is offered.
        val dash = if (audio != null || !hasAudio) {
            tracks
                .filter { it.isVideo && canDecode(it.codecs) }
                .sortedWith(
                    compareByDescending<Track> { it.qualityRank }
                        .thenByDescending { it.width.toLong() * it.height }
                        .thenByDescending { codecPreference(it.codecs) }
                        .thenByDescending { it.bandwidth }
                )
                .map {
                    VideoChoice(
                        videoUrl = it.url,
                        audioUrl = audio?.url,
                        fileUrl = null,
                        width = it.width,
                        height = it.height,
                        bitrate = it.bandwidth + (audio?.bandwidth ?: 0),
                        codec = Mp4Remuxer.codecName(it.codecs.substringBefore('.')),
                    )
                }
        } else {
            emptyList()
        }
        val single = progressive?.let { VideoChoice(null, null, it.url, it.width, it.height, 0, "") }
        val choices = when {
            dash.isEmpty() -> listOfNotNull(single)
            single != null && single.shortSide > dash.first().shortSide -> listOf(single) + dash
            else -> dash
        }
        if (choices.isEmpty()) return null
        return PostItem(
            choices = choices,
            fallbackUrl = progressive?.url,
            durationSec = duration,
            hasAudio = hasAudio,
            audioBitrate = audio?.bandwidth ?: 0,
        )
    }

    /** media_type 1 = photo, 2 = video, 8 = carousel. A video's image_versions2 is only its cover, so skip it. */
    private fun photoItem(m: JSONObject): PostItem? {
        val mediaType = m.optInt("media_type", 0)
        // isNull = missing or JSON null, so a "video_versions": null key doesn't count as a video.
        if (mediaType == 2 || !m.isNull("video_versions") || !m.isNull("video_dash_manifest")) return null
        val arr = m.optJSONObject("image_versions2")?.optJSONArray("candidates") ?: return null
        val candidates = (0 until arr.length()).mapNotNull { i ->
            val c = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = c.str("url") ?: return@mapNotNull null
            PhotoPicker.Candidate(url, c.optInt("width"), c.optInt("height"))
        }
        val best = PhotoPicker.best(candidates) ?: return null
        val ow = m.optInt("original_width")
        val oh = m.optInt("original_height")
        val size = when {
            best.width > 0 && best.height > 0 -> "${best.width}×${best.height}"
            best.isOriginal && ow > 0 && oh > 0 -> "${ow}×${oh}"
            best.sizeLimit != Int.MAX_VALUE -> "${best.sizeLimit}px"
            else -> "full-size"
        }
        return PostItem(photoUrl = best.url, photoQuality = "$size photo")
    }

    private data class Progressive(val url: String, val width: Int, val height: Int)

    private fun bestProgressive(arr: JSONArray?): Progressive? {
        if (arr == null) return null
        val list = (0 until arr.length()).mapNotNull { i ->
            val v = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = v.str("url") ?: return@mapNotNull null
            Progressive(url, v.optInt("width"), v.optInt("height"))
        }
        // Ties keep the first entry, which Instagram lists as its best.
        return list.maxByOrNull { it.width.toLong() * it.height }
    }

    /** At equal quality prefer H.264, which every app plays, then HEVC, VP9, AV1. */
    private fun codecPreference(codecs: String): Int = when {
        codecs.isBlank() || codecs.startsWith("avc") -> 4
        codecs.startsWith("hvc1") || codecs.startsWith("hev1") -> 3
        codecs.startsWith("vp09") -> 2
        else -> 1
    }
}
