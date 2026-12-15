package app.reelsaver

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import java.io.File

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

    /** [desktop] for Instagram (its desktop page is the one the app reads); phone layout elsewhere. */
    @SuppressLint("SetJavaScriptEnabled")
    fun configure(webView: WebView, desktop: Boolean = true) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            userAgentString = if (desktop) {
                userAgent(webView.context)
            } else {
                // The plain Chrome-on-Android agent, without the WebView markers some login pages refuse.
                userAgentString.replace("; wv", "").replace(Regex("""Version/[\d.]+ """), "")
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
    }
}

/** Optional logins. The cookies stay in the WebView's cookie store on this phone. */
object Accounts {
    private fun cookies(site: Site): Map<String, String> =
        runCatching { CookieManager.getInstance().getCookie(site.cookieUrl) }.getOrNull().orEmpty()
            .split(';')
            .mapNotNull { pair ->
                val name = pair.substringBefore('=', "").trim()
                val value = pair.substringAfter('=', "").trim()
                if (name.isEmpty() || value.isEmpty()) null else name to value
            }
            .toMap()

    fun isLoggedIn(site: Site): Boolean = site.sessionCookie != null && cookies(site).containsKey(site.sessionCookie)

    /** Removes this site's cookies only; other logins stay. */
    fun logOut(site: Site) {
        val manager = CookieManager.getInstance()
        val host = site.cookieUrl.removePrefix("https://").trimEnd('/')
        val domain = host.removePrefix("www.")
        for (name in cookies(site).keys) {
            for (scope in listOf("", "; Domain=.$domain", "; Domain=.$host")) {
                manager.setCookie(site.cookieUrl, "$name=; Max-Age=0; Path=/; Secure$scope")
            }
        }
        manager.flush()
    }

    /**
     * The site's cookies as a cookies.txt for yt-dlp, or null when there are none.
     * Private to the app; the caller deletes it after the run.
     */
    fun cookieFile(context: Context, site: Site): File? {
        if (site == Site.OTHER || site == Site.YOUTUBE) return null
        val all = cookies(site)
        if (all.isEmpty()) return null
        val domain = site.cookieUrl.removePrefix("https://").removePrefix("www.").trimEnd('/')
        val expires = System.currentTimeMillis() / 1000 + 30L * 24 * 3600
        val dir = File(context.noBackupFilesDir, "cookies").apply { mkdirs() }
        return File.createTempFile("c", ".txt", dir).apply {
            writeText(
                "# Netscape HTTP Cookie File\n" + all.entries.joinToString("") { (name, value) ->
                    ".$domain\tTRUE\t/\tTRUE\t$expires\t$name\t$value\n"
                }
            )
        }
    }
}
