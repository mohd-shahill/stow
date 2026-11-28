package app.reelsaver

import android.content.Context

/** A shared link the app can download from. */
sealed interface PostLink {
    data class Instagram(val target: InstagramLinks.Target) : PostLink
    data class X(val target: XLinks.Target) : PostLink
    data class YouTube(val target: YouTubeLinks.Target) : PostLink
}

object Links {
    fun parse(text: String): PostLink? =
        InstagramLinks.parse(text)?.let { PostLink.Instagram(it) }
            ?: XLinks.parse(text)?.let { PostLink.X(it) }
            ?: YouTubeLinks.parse(text)?.let { PostLink.YouTube(it) }
}

object Settings {
    private const val ASK_EACH_TIME = "ask_each_time"

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Show the format/quality card before downloading (on by default). */
    fun askEachTime(context: Context): Boolean = prefs(context).getBoolean(ASK_EACH_TIME, true)

    fun setAskEachTime(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(ASK_EACH_TIME, value).apply()
    }
}
