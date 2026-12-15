package app.reelsaver

/**
 * Sites the app knows by name. Any other link still goes to yt-dlp, which supports many more.
 * [sessionCookie] is the cookie that means "logged in" (names from yt-dlp's extractors).
 * Checked 2026-12-15 without a login or browser imitation: TikTok, Facebook, Pinterest, SoundCloud,
 * Twitch clips, Bluesky, Dailymotion, LinkedIn, Streamable, Imgur. Reddit and Vimeo asked for a login.
 */
enum class Site(
    val label: String,
    val color: Long,
    private val hosts: List<String>,
    val loginUrl: String? = null,
    val sessionCookie: String? = null,
    val cookieUrl: String = "https://www.${hosts.firstOrNull()}/",
) {
    INSTAGRAM("Instagram", 0xFFE1306C, listOf("instagram.com"), "https://www.instagram.com/accounts/login/", "sessionid"),
    YOUTUBE("YouTube", 0xFFE62117, listOf("youtube.com", "youtu.be")),
    TIKTOK("TikTok", 0xFF17A2A2, listOf("tiktok.com"), "https://www.tiktok.com/login", "sessionid"),
    X(
        "X", 0xFF6B7885,
        listOf("x.com", "twitter.com", "t.co", "fxtwitter.com", "vxtwitter.com", "fixupx.com", "fixvx.com"),
        "https://x.com/i/flow/login", "auth_token", "https://x.com/",
    ),
    REDDIT("Reddit", 0xFFFF4500, listOf("reddit.com", "redd.it"), "https://www.reddit.com/login/", "reddit_session"),
    FACEBOOK("Facebook", 0xFF1877F2, listOf("facebook.com", "fb.watch", "fb.com"), "https://www.facebook.com/login/", "c_user"),
    PINTEREST("Pinterest", 0xFFBD081C, listOf("pinterest.com", "pin.it")),
    SOUNDCLOUD("SoundCloud", 0xFFF26F23, listOf("soundcloud.com")),
    TWITCH("Twitch", 0xFF9146FF, listOf("twitch.tv")),
    BLUESKY("Bluesky", 0xFF1185FE, listOf("bsky.app")),
    VIMEO("Vimeo", 0xFF12A5D8, listOf("vimeo.com"), "https://vimeo.com/log_in", "vimeo", "https://vimeo.com/"),
    DAILYMOTION("Dailymotion", 0xFF4A6CF7, listOf("dailymotion.com", "dai.ly")),
    LINKEDIN("LinkedIn", 0xFF0A66C2, listOf("linkedin.com", "lnkd.in")),
    STREAMABLE("Streamable", 0xFF0F90FA, listOf("streamable.com")),
    IMGUR("Imgur", 0xFF1BB76E, listOf("imgur.com")),
    OTHER("Other site", 0xFF7A8794, emptyList());

    val canLogIn: Boolean get() = loginUrl != null

    companion object {
        fun of(url: String): Site {
            val host = Regex("""^https?://([^/?#:]+)""", RegexOption.IGNORE_CASE).find(url)
                ?.groupValues?.get(1)?.lowercase() ?: return OTHER
            // pinterest.ca, pinterest.co.uk… are the same site
            if (Regex("""(^|\.)pinterest\.[a-z.]{2,6}$""").containsMatchIn(host)) return PINTEREST
            return entries.firstOrNull { site -> site.hosts.any { host == it || host.endsWith(".$it") } } ?: OTHER
        }

        fun named(name: String?): Site = entries.firstOrNull { it.name == name } ?: OTHER
    }
}

/** A link the app can download from. */
sealed interface PostLink {
    val url: String
    val site: Site

    data class Instagram(val target: InstagramLinks.Target) : PostLink {
        override val url get() = target.url
        override val site get() = Site.INSTAGRAM
    }

    data class X(val target: XLinks.Target) : PostLink {
        override val url get() = target.shortUrl ?: "https://x.com/i/status/${target.tweetId}"
        override val site get() = Site.X
    }

    data class YouTube(val target: YouTubeLinks.Target) : PostLink {
        override val url get() = target.url
        override val site get() = Site.YOUTUBE
    }

    /** Everything else goes straight to yt-dlp. */
    data class Other(override val url: String) : PostLink {
        override val site get() = Site.of(url)
    }
}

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

object Links {
    private val URL = Regex("""https?://[^\s<>"'`]+""", RegexOption.IGNORE_CASE)
    const val MAX_BATCH = 20

    /** The first link in [text], e.g. what an app's Share button sends. */
    fun parse(text: String): PostLink? =
        InstagramLinks.parse(text)?.let { PostLink.Instagram(it) }
            ?: XLinks.parse(text)?.let { PostLink.X(it) }
            ?: YouTubeLinks.parse(text)?.let { PostLink.YouTube(it) }
            ?: URL.find(text)?.let { PostLink.Other(it.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}')) }

    /** Every different link in [text], for downloading several at once. */
    fun parseAll(text: String): List<PostLink> =
        URL.findAll(text).mapNotNull { parse(it.value) }.distinctBy { it.url }.take(MAX_BATCH).toList()
}
