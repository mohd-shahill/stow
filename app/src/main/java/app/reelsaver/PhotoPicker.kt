package app.reelsaver

import java.net.URLDecoder

/**
 * Picks the full-size photo from Instagram's image_versions2.candidates.
 *
 * Logged out, candidates have only a URL (no width/height). The size is encoded in the
 * URL's `stp` parameter (checked 2026-11-26 on posts Df5WFYiJXmA and DgIxT9JG6no):
 *   dst-jpg_e35_tt6                          -> original (3072×4096)
 *   dst-jpg_e35_p1080x1080_tt6               -> scaled to fit 1080×1080
 *   c0.504.3024.3024a_dst-jpg_e35_s640x640   -> cropped to a square, then scaled
 * So: prefer uncropped, then the largest known size, then no size limit (= original).
 * Plain JVM code so it can be unit-tested.
 */
object PhotoPicker {

    data class Candidate(val url: String, val width: Int = 0, val height: Int = 0) {
        private val stp: String = Regex("""[?&]stp=([^&#]+)""").find(url)?.groupValues?.get(1)
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            .orEmpty()

        /** Square crop, e.g. "c0.504.3024.3024a_". */
        val cropped: Boolean = Regex("""(?:^|_)c\d+(?:\.\d+)*a?(?:_|$)""").containsMatchIn(stp)

        /** Size limit from "p1080x1080" / "s640x640"; Int.MAX_VALUE when there is none (original). */
        val sizeLimit: Int = Regex("""(?:^|_)[ps](\d+)x(\d+)""").findAll(stp)
            .map { maxOf(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
            .maxOrNull() ?: Int.MAX_VALUE

        val isOriginal: Boolean get() = !cropped && sizeLimit == Int.MAX_VALUE
    }

    /** Ties keep the earlier candidate; Instagram lists its best first. */
    fun best(candidates: List<Candidate>): Candidate? =
        candidates.maxWithOrNull(
            compareBy<Candidate>(
                { !it.cropped },
                { it.width.toLong() * it.height },
                { it.sizeLimit },
            )
        )
}
