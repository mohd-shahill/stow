package app.reelsaver

import org.json.JSONArray
import org.json.JSONObject

/** What to download for one video. DASH = separate video + audio files joined later. */
data class MediaEntry(
    val videoUrl: String?,
    val audioUrl: String?,
    val progressiveUrl: String?,
    val quality: String,
    val codec: String,
)

data class DownloadPlan(
    val shortcode: String,
    val username: String?,
    val userAgent: String,
    val entries: List<MediaEntry>,
    val photoCount: Int,
) {
    val title: String get() = "@${username ?: "instagram"} · $shortcode"

    fun toJson(): JSONObject = JSONObject().apply {
        put("shortcode", shortcode)
        put("username", username ?: JSONObject.NULL)
        put("userAgent", userAgent)
        put("photoCount", photoCount)
        put("entries", JSONArray().apply {
            entries.forEach { e ->
                put(JSONObject().apply {
                    put("videoUrl", e.videoUrl ?: JSONObject.NULL)
                    put("audioUrl", e.audioUrl ?: JSONObject.NULL)
                    put("progressiveUrl", e.progressiveUrl ?: JSONObject.NULL)
                    put("quality", e.quality)
                    put("codec", e.codec)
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
                )
            }
            return DownloadPlan(
                shortcode = o.getString("shortcode"),
                username = o.str("username"),
                userAgent = o.getString("userAgent"),
                entries = entries,
                photoCount = o.optInt("photoCount"),
            )
        }
    }
}

/** Picks the highest-quality streams Instagram offers for each video in a post. */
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
        var photos = 0
        for (m in medias) {
            val entry = entryFor(m, canDecode)
            if (entry != null) entries += entry else photos++
        }
        return DownloadPlan(shortcode, username, userAgent, entries, photos)
    }

    private fun entryFor(m: JSONObject, canDecode: (String) -> Boolean): MediaEntry? {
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
