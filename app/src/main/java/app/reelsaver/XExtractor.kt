package app.reelsaver

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

object XLinks {
    // x.com/user/status/123, twitter.com/i/web/status/123, mobile.twitter.com, fxtwitter/vxtwitter/fixupx
    private val STATUS = Regex(
        """https?://(?:www\.|mobile\.|m\.)?(?:x|twitter|fxtwitter|vxtwitter|fixupx|fixvx)\.com/""" +
            """(?:i/web|i|[A-Za-z0-9_]{1,20})/status(?:es)?/(\d{5,25})"""
    )
    private val SHORT = Regex("""https?://t\.co/[A-Za-z0-9]+""")

    /** [tweetId] is null for t.co short links until they're resolved. */
    data class Target(val tweetId: String?, val shortUrl: String?)

    fun parse(text: String): Target? =
        STATUS.find(text)?.let { Target(it.groupValues[1], null) }
            ?: SHORT.find(text)?.let { Target(null, it.value) }

    fun tweetIdIn(url: String?): String? = url?.let { STATUS.find(it)?.groupValues?.get(1) }
}

/**
 * Reads a public post on X through the syndication endpoint that powers embedded tweets
 * (the same fallback yt-dlp uses). No login. Checked 2026-11-28: returns every MP4 quality of
 * each video, photos, and a "TweetTombstone" for removed or age-restricted posts.
 */
object XExtractor {

    sealed interface Result {
        data class Success(val post: Post) : Result
        /** [loginMayHelp]: X hid the post from logged-out viewers, so yt-dlp with an X login may get it. */
        data class Failure(val message: String, val loginMayHelp: Boolean = false) : Result
    }

    suspend fun fetch(target: XLinks.Target, userAgent: String): Result = withContext(Dispatchers.IO) {
        try {
            val id = target.tweetId
                ?: XLinks.tweetIdIn(target.shortUrl?.let { resolveShortLink(it) })
                ?: return@withContext Result.Failure("That link doesn't lead to a post on X.")
            val url = "https://cdn.syndication.twimg.com/tweet-result?id=$id&lang=en&token=${syndicationToken(id)}"
            val (code, body) = httpGet(url, userAgent)
            when {
                code == 404 -> Result.Failure("X says this post doesn't exist. It may be deleted or from a private account.")
                code !in 200..299 -> Result.Failure("X answered HTTP $code. Try again in a minute.")
                else -> parse(JSONObject(body), id)
            }
        } catch (e: JSONException) {
            Result.Failure("X sent an answer the app couldn't read.")
        } catch (e: IOException) {
            Result.Failure("Couldn't reach X (${e.message}). Check your internet connection.")
        }
    }

    internal fun parse(tweet: JSONObject, id: String): Result {
        if (tweet.optString("__typename") == "TweetTombstone") return Result.Failure(tombstoneMessage(tweet), loginMayHelp = true)
        if (tweet.length() == 0) {
            return Result.Failure(
                "X returned nothing for this post. It may be deleted, private, or marked sensitive.",
                loginMayHelp = true,
            )
        }
        val post = XPlanner.post(tweet, id)
        if (post.items.isEmpty()) return Result.Failure("This post on X has no photo or video.")
        return Result.Success(post)
    }

    private fun tombstoneMessage(tweet: JSONObject): String {
        val text = tweet.optJSONObject("tombstone")?.optJSONObject("text")?.str("text")
            ?.removeSuffix("Learn more")?.trim()
        return if (text.isNullOrBlank()) {
            "X hides this post from people who aren't logged in."
        } else {
            "X says: $text"
        }
    }

    /** t.co sends a plain 301 to non-browser clients (browsers get a JavaScript page). */
    private fun resolveShortLink(url: String): String? {
        var current = url
        repeat(5) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "Stow/2.0")
            }
            try {
                val location = conn.getHeaderField("Location") ?: return current
                current = URL(URL(current), location).toString()
                if (XLinks.tweetIdIn(current) != null) return current
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    private fun httpGet(url: String, userAgent: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to body
        } finally {
            conn.disconnect()
        }
    }
}

/** Turns X's syndication JSON into a [Post]. Plain JVM code (org.json), unit-tested with saved answers. */
object XPlanner {
    private val SIZE = Regex("""/(\d{2,5})x(\d{2,5})/""")

    fun post(tweet: JSONObject, id: String): Post {
        var source = tweet
        var medias = mediaOf(tweet)
        if (medias.isEmpty()) {
            // A post that only quotes another post: take the quoted post's media.
            tweet.optJSONObject("quoted_tweet")?.let { quoted ->
                val quotedMedia = mediaOf(quoted)
                if (quotedMedia.isNotEmpty()) {
                    source = quoted
                    medias = quotedMedia
                }
            }
        }
        val username = source.optJSONObject("user")?.str("screen_name")
            ?: tweet.optJSONObject("user")?.str("screen_name")
        val items = medias.mapNotNull { item(it) }
        val postId = source.str("id_str") ?: id
        return Post(
            postId, username, items, medias.size - items.size,
            title = source.str("text")?.let { firstLine(it) },
            thumbnailUrl = medias.firstNotNullOfOrNull { it.str("media_url_https") }?.let { "${it.substringBefore('?')}?name=small" },
            site = Site.X,
            sourceUrl = "https://x.com/${username ?: "i"}/status/$postId",
        )
    }

    private fun mediaOf(t: JSONObject): List<JSONObject> {
        t.optJSONArray("mediaDetails")?.let { arr ->
            val list = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            if (list.isNotEmpty()) return list
        }
        // Videos inside a "unified card" (e.g. promoted or app cards).
        val card = t.optJSONObject("card")?.optJSONObject("binding_values")
            ?.optJSONObject("unified_card")?.str("string_value") ?: return emptyList()
        val entities = runCatching { JSONObject(card).optJSONObject("media_entities") }.getOrNull() ?: return emptyList()
        return entities.keys().asSequence().mapNotNull { entities.optJSONObject(it) }.toList()
    }

    private fun item(m: JSONObject): PostItem? {
        val type = m.optString("type")
        if (type == "photo") return photo(m)
        val info = m.optJSONObject("video_info") ?: return null
        val variants = info.optJSONArray("variants") ?: return null
        val choices = (0 until variants.length())
            .mapNotNull { variants.optJSONObject(it) }
            .filter { it.optString("content_type") == "video/mp4" }
            .mapNotNull { v ->
                val url = v.str("url") ?: return@mapNotNull null
                val size = SIZE.find(url.substringBefore('?'))
                VideoChoice(
                    videoUrl = null,
                    audioUrl = null,
                    fileUrl = url,
                    width = size?.groupValues?.get(1)?.toInt() ?: 0,
                    height = size?.groupValues?.get(2)?.toInt() ?: 0,
                    bitrate = v.optLong("bitrate"),
                    codec = codecIn(url),
                )
            }
            // Biggest first; X's HLS stream never goes above its best MP4 (checked on 3 posts).
            .sortedWith(compareByDescending<VideoChoice> { it.width.toLong() * it.height }.thenByDescending { it.bitrate })
        if (choices.isEmpty()) return null
        return PostItem(
            choices = choices,
            durationSec = info.optLong("duration_millis") / 1000.0,
            hasAudio = type != "animated_gif", // X's GIFs are silent MP4s
        )
    }

    private fun codecIn(url: String): String = when {
        "/avc1/" in url -> "H.264"
        "/hevc/" in url || "/hvc1/" in url -> "HEVC"
        "/vp09/" in url -> "VP9"
        else -> ""
    }

    /** pbs.twimg.com/media/ID.jpg -> pbs.twimg.com/media/ID?format=jpg&name=orig (the original upload). */
    private fun photo(m: JSONObject): PostItem? {
        val src = (m.str("media_url_https") ?: m.str("media_url") ?: return null).substringBefore('?')
        val ext = src.substringAfterLast('.', "jpg")
        val url = src.substringBeforeLast('.') + "?format=$ext&name=orig"
        val w = m.optJSONObject("original_info")?.optInt("width") ?: 0
        val h = m.optJSONObject("original_info")?.optInt("height") ?: 0
        return PostItem(photoUrl = url, photoQuality = if (w > 0 && h > 0) "${w}×${h} photo" else "full-size photo")
    }
}

/** The token X's embed code sends: ((id / 1e15) * PI).toString(36) without zeros and dots. */
internal fun syndicationToken(id: String): String =
    jsNumberToString(id.toDouble() / 1e15 * Math.PI, 36).replace(Regex("(0+|\\.)"), "")

/** JavaScript's Number.prototype.toString(radix) for finite numbers (port of yt-dlp's js_number_to_string). */
internal fun jsNumberToString(value: Double, radix: Int): String {
    if (value == 0.0) return "0"
    val alphabet = "0123456789abcdefghijklmnopqrstuvwxyz"
    val v = abs(value)
    var integer = floor(v)
    var fraction = v - integer
    var delta = max(Math.nextUp(0.0), Math.ulp(v) / 2)
    val digits = ArrayList<Int>() // fractional digits
    while (fraction >= delta) {
        delta *= radix
        val scaled = fraction * radix
        val digit = floor(scaled)
        fraction = scaled - digit
        digits += digit.toInt()
        val needsRounding = fraction > 0.5 || (fraction == 0.5 && (digit.toInt() and 1) == 1)
        if (needsRounding && fraction + delta > 1) {
            var carried = false
            while (digits.isNotEmpty()) {
                val last = digits.size - 1
                if (digits[last] + 1 < radix) {
                    digits[last] = digits[last] + 1
                    carried = true
                    break
                }
                digits.removeAt(last)
            }
            if (!carried) integer += 1
            break
        }
    }
    val sb = StringBuilder()
    var n = integer.toLong()
    if (n == 0L) sb.append('0')
    while (n > 0) {
        sb.append(alphabet[(n % radix).toInt()])
        n /= radix
    }
    sb.reverse()
    if (digits.isNotEmpty()) {
        sb.append('.')
        digits.forEach { sb.append(alphabet[it]) }
    }
    if (value < 0) sb.insert(0, '-')
    return sb.toString()
}
