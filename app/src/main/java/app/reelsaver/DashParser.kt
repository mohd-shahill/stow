package app.reelsaver

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/** One stream from Instagram's DASH manifest (video-only or audio-only). */
data class Track(
    val url: String,
    val mime: String,
    val codecs: String,
    val width: Int,
    val height: Int,
    val bandwidth: Long,
    val label: String?,
) {
    val isVideo: Boolean get() = mime.startsWith("video")
    val isAudio: Boolean get() = mime.startsWith("audio")

    /**
     * Instagram's FBQualityLabel ("720p", "1080p") is the reliable quality signal.
     * The width/height attributes can be the same for every quality (seen 2026-11-25).
     */
    val qualityRank: Int
        get() = label?.let { Regex("""(\d{3,4})p""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: minOf(width, height).coerceAtLeast(0)

    val qualityText: String
        get() = label?.takeIf { it.isNotBlank() } ?: if (qualityRank > 0) "${qualityRank}p" else "best"
}

object DashParser {
    fun parse(xml: String): List<Track> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(StringReader(xml))

        val tracks = mutableListOf<Track>()
        var setAttrs: Map<String, String> = emptyMap()
        var repAttrs: Map<String, String>? = null
        var inBaseUrl = false
        val baseUrl = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "AdaptationSet" -> setAttrs = parser.attributeMap()
                    "Representation" -> {
                        repAttrs = parser.attributeMap()
                        baseUrl.setLength(0)
                    }
                    "BaseURL" -> if (repAttrs != null) {
                        inBaseUrl = true
                        baseUrl.setLength(0)
                    }
                }
                XmlPullParser.TEXT -> if (inBaseUrl) baseUrl.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "BaseURL" -> inBaseUrl = false
                    "Representation" -> {
                        val rep = repAttrs
                        val url = baseUrl.toString().trim()
                        if (rep != null && url.startsWith("http")) {
                            tracks += buildTrack(rep, setAttrs, url)
                        }
                        repAttrs = null
                    }
                    "AdaptationSet" -> setAttrs = emptyMap()
                }
            }
            event = parser.next()
        }
        return tracks
    }

    private fun buildTrack(rep: Map<String, String>, set: Map<String, String>, url: String): Track {
        fun attr(name: String): String? = rep[name] ?: set[name]
        val mime = attr("mimeType") ?: when (attr("contentType")) {
            "video" -> "video/mp4"
            "audio" -> "audio/mp4"
            else -> ""
        }
        return Track(
            url = url,
            mime = mime,
            codecs = attr("codecs").orEmpty(),
            width = attr("width")?.toIntOrNull() ?: 0,
            height = attr("height")?.toIntOrNull() ?: 0,
            bandwidth = rep["bandwidth"]?.toLongOrNull() ?: 0L,
            label = rep["FBQualityLabel"],
        )
    }

    private fun XmlPullParser.attributeMap(): Map<String, String> =
        (0 until attributeCount).associate { getAttributeName(it) to getAttributeValue(it) }
}
