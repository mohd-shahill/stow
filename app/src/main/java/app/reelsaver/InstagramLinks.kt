package app.reelsaver

object InstagramLinks {
    // instagram.com/reel/CODE, /reels/CODE, /p/CODE, /tv/CODE, also /username/reel/CODE
    private val POST = Regex("""https?://(?:www\.|m\.)?instagram\.com/(?:[A-Za-z0-9._]+/)?(p|reels?|tv)/([A-Za-z0-9_-]+)""")

    // instagram.com/share/reel/XYZ: a redirect link; the real shortcode is known only after loading it
    private val SHARE = Regex("""https?://(?:www\.)?instagram\.com/share/\S+""")

    /** What the hidden WebView should load. [shortcode] is null for share links. */
    data class Target(val url: String, val shortcode: String?)

    fun parse(text: String): Target? {
        SHARE.find(text)?.let { return Target(it.value, null) }
        val match = POST.find(text) ?: return null
        val kind = match.groupValues[1].let { if (it.startsWith("reel")) "reel" else it }
        val code = match.groupValues[2]
        return Target("https://www.instagram.com/$kind/$code/", code)
    }

    fun shortcodeIn(url: String): String? =
        if (SHARE.containsMatchIn(url)) null else POST.find(url)?.groupValues?.get(2)
}
