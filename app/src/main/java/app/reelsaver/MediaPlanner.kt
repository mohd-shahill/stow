package app.reelsaver

import org.json.JSONArray
import org.json.JSONObject

/**
 * What to download for one photo or video of a post.
 * Video: DASH = separate video + audio files joined later; progressive = Instagram's single MP4.
 * Photo: [imageUrl] only.
 */
data class MediaEntry(
    val videoUrl: String?,
    val audioUrl: String?,
    val progressiveUrl: String?,
    val quality: String,
    val codec: String,
    val imageUrl: String? = null,
) {
    val isPhoto: Boolean get() = imageUrl != null && videoUrl == null && progressiveUrl == null
}

data class DownloadPlan(
    val shortcode: String,
    val username: String?,
    val userAgent: String,
    val entries: List<MediaEntry>,
    /** Items in the post that had nothing downloadable. */
    val skippedCount: Int,
) {
    val title: String get() = "@${username ?: "instagram"} · $shortcode"

    val photos: Int get() = entries.count { it.isPhoto }
    val videos: Int get() = entries.size - photos

    /** "2 photos and 1 video" */
    val summary: String
        get() = listOfNotNull(
            photos.takeIf { it > 0 }?.let { "$it photo${if (it == 1) "" else "s"}" },
            videos.takeIf { it > 0 }?.let { "$it video${if (it == 1) "" else "s"}" },
        ).joinToString(" and ")

    fun toJson(): JSONObject = JSONObject().apply {
        put("shortcode", shortcode)
        put("username", username ?: JSONObject.NULL)
        put("userAgent", userAgent)
        put("skippedCount", skippedCount)
        put("entries", JSONArray().apply {
            entries.forEach { e ->
                put(JSONObject().apply {
                    put("videoUrl", e.videoUrl ?: JSONObject.NULL)
                    put("audioUrl", e.audioUrl ?: JSONObject.NULL)
                    put("progressiveUrl", e.progressiveUrl ?: JSONObject.NULL)
                    put("quality", e.quality)
                    put("codec", e.codec)
                    put("imageUrl", e.imageUrl ?: JSONObject.NULL)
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
                )
            }
            return DownloadPlan(
                shortcode = o.getString("shortcode"),
                username = o.str("username"),
                userAgent = o.getString("userAgent"),
                entries = entries,
                skippedCount = o.optInt("skippedCount"),
            )
        }
    }
}

/** Picks the highest-quality version Instagram offers of each photo and video in a post. */
object MediaPlanner {

    /** [canDecode] says whether the phone can play a DASH codecs string (see [Codecs.canDecode]). */
    fun plan(
        item: JSONObject,
        shortcode: String,
        userAgent: String,
        canDecode: (String) -> Boolean = { true },
    ): DownloadPlan {
        val username = item.optJSONObject("user")?.str("username")
            ?: item.optJSONObject("owner")?.str("username")
        val carousel = item.optJSONArray("carousel_media")
        val medias = if (carousel != null && carousel.length() > 0) {
            (0 until carousel.length()).mapNotNull { carousel.optJSONObject(it) }
        } else {
            listOf(item)
        }
        val entries = mutableListOf<MediaEntry>()
        var skipped = 0
        for (m in medias) {
            val entry = videoEntry(m, canDecode) ?: photoEntry(m)
            if (entry != null) entries += entry else skipped++
        }
        return DownloadPlan(shortcode, username, userAgent, entries, skipped)
    }

    /** media_type 1 = photo, 2 = video, 8 = carousel. A video's image_versions2 is only its cover, so skip it. */
    private fun photoEntry(m: JSONObject): MediaEntry? {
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
        return MediaEntry(
            videoUrl = null,
            audioUrl = null,
            progressiveUrl = null,
            quality = "$size photo",
            codec = "image",
            imageUrl = best.url,
        )
    }

    private fun videoEntry(m: JSONObject, canDecode: (String) -> Boolean): MediaEntry? {
        val tracks = m.str("video_dash_manifest")
            ?.let { runCatching { DashParser.parse(it) }.getOrDefault(emptyList()) }
            .orEmpty()
        val progressive = bestProgressive(m.optJSONArray("video_versions"))

        // Any codec works now (Mp4Remuxer copies samples as they are), as long as the phone can play it.
        val video = tracks
            .filter { it.isVideo && canDecode(it.codecs) }
            .maxWithOrNull(
                compareBy<Track>(
                    { it.qualityRank },
                    { it.width.toLong() * it.height },
                    { codecPreference(it.codecs) },
                    { it.bandwidth },
                )
            )
        val audio = tracks.filter { it.isAudio }.maxByOrNull { it.bandwidth }

        if (video == null && progressive == null) return null

        val hasAudio = m.opt("has_audio") != false // missing = assume it has sound
        // A DASH video without its audio track would be silent; the single MP4 keeps the sound.
        val dashKeepsSound = audio != null || !hasAudio || progressive == null
        val progressiveRank = progressive?.rank ?: 0

        if (video != null && dashKeepsSound && progressiveRank <= video.qualityRank) {
            return MediaEntry(
                videoUrl = video.url,
                audioUrl = audio?.url,
                progressiveUrl = progressive?.url,
                quality = describe(video),
                codec = video.codecs.substringBefore('.'),
            )
        }
        val p = progressive ?: return null
        return MediaEntry(null, null, p.url, p.qualityText, "mp4")
    }

    /** "720×406 VP9": the manifest's size for the chosen stream, or its quality label. */
    private fun describe(t: Track): String {
        val size = if (t.width > 0 && t.height > 0) "${t.width}×${t.height}" else t.qualityText
        return "$size ${Mp4Remuxer.codecName(t.codecs.substringBefore('.'))}".trim()
    }

    private data class Progressive(val url: String, val width: Int, val height: Int) {
        val rank: Int get() = minOf(width, height).coerceAtLeast(0)
        val qualityText: String get() = if (rank > 0) "${rank}p" else "best"
    }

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
