package app.reelsaver

import android.media.MediaCodecList

/** Which video formats this phone can play. */
object Codecs {
    private fun mimeFor(codecs: String): String? = when {
        codecs.isBlank() || codecs.startsWith("avc") -> "video/avc"
        codecs.startsWith("hvc1") || codecs.startsWith("hev1") -> "video/hevc"
        codecs.startsWith("vp09") -> "video/x-vnd.on2.vp9"
        codecs.startsWith("av01") -> "video/av01"
        else -> null
    }

    private val decoders: Set<String> by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder }
            .flatMap { info -> info.supportedTypes.map { it.lowercase() } }
            .toSet()
    }

    /** [codecs] is the DASH codecs string, e.g. "avc1.64001F" or "vp09.00.30.08". */
    fun canDecode(codecs: String): Boolean = mimeFor(codecs)?.let { it in decoders } ?: false
}
