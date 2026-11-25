package app.reelsaver

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView

object WebViewSetup {
    @Volatile
    private var cachedUserAgent: String? = null

    /**
     * Desktop Chrome user agent with the phone's real Chrome version.
     * Instagram's logged-out desktop page embeds the post's video data (checked 2026-11-25).
     * The same value is used for video downloads so Instagram sees one consistent browser.
     */
    fun userAgent(context: Context): String {
        cachedUserAgent?.let { return it }
        val default = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault("")
        val major = Regex("""Chrome/(\d+)""").find(default)?.groupValues?.get(1) ?: "140"
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
        cachedUserAgent = ua
        return ua
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(webView: WebView) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            userAgentString = userAgent(webView.context)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
    }
}

/** Instagram login state, kept in the WebView cookie store on this phone only. */
object Session {
    private val SESSION_COOKIE = Regex("""(?:^|;\s*)sessionid=[^;\s]+""")

    fun isLoggedIn(): Boolean =
        CookieManager.getInstance().getCookie("https://www.instagram.com")
            ?.let { SESSION_COOKIE.containsMatchIn(it) } == true

    fun logOut(done: () -> Unit) {
        val cookies = CookieManager.getInstance()
        cookies.removeAllCookies {
            cookies.flush()
            done()
        }
    }
}
