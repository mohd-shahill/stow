package app.reelsaver

import android.content.Context
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Gets a post's media data by opening the post in a hidden WebView (a real Chrome engine),
 * so Instagram sees a normal browser, then running assets/extract.js inside the page.
 *
 * [host] must be attached to a visible activity; the WebView is added to it at 1x1 px.
 */
class InstagramExtractor(private val context: Context, private val host: ViewGroup) {

    sealed interface Result {
        data class Success(val item: JSONObject, val shortcode: String, val via: String) : Result
        data class LoginRequired(val message: String) : Result
        data class Failure(val message: String) : Result
    }

    suspend fun extract(target: InstagramLinks.Target): Result = withContext(Dispatchers.Main) {
        withTimeoutOrNull(45_000) { load(target) }
            ?: Result.Failure("Instagram took too long to answer. Check your internet connection and try again.")
    }

    private suspend fun load(target: InstagramLinks.Target): Result = suspendCancellableCoroutine { cont ->
        val hookJs = readAsset("hook.js")
        val extractJs = readAsset("extract.js")
        val finished = AtomicBoolean(false)
        val webView = WebView(context)
        var shortcode = target.shortcode
        var injected = false

        fun cleanUp() {
            webView.post {
                webView.stopLoading()
                host.removeView(webView)
                webView.destroy()
                CookieManager.getInstance().flush()
            }
        }

        fun finish(result: Result) {
            if (!finished.compareAndSet(false, true)) return
            cleanUp()
            if (cont.isActive) cont.resume(result)
        }

        WebViewSetup.configure(webView)
        webView.addJavascriptInterface(Bridge { json -> finish(parse(json, shortcode)) }, "RSBridge")

        val documentStartHook = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (documentStartHook) {
            WebViewCompat.addDocumentStartJavaScript(webView, hookJs, setOf("https://www.instagram.com"))
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                // Skip images and video while reading the page: saves data, and the app downloads the video itself.
                val h = request.url.host ?: return null
                val mediaCdn = (h.endsWith("fbcdn.net") || h.endsWith("cdninstagram.com")) && !h.startsWith("static")
                val isScript = request.url.path.orEmpty().contains("rsrc.php")
                return if (mediaCdn && !isScript) blockedResponse() else null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (!documentStartHook) view.evaluateJavascript(hookJs, null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (injected || finished.get()) return
                val uri = Uri.parse(url)
                if (uri.host?.endsWith("instagram.com") != true) return
                val path = uri.path.orEmpty()
                if (path.startsWith("/accounts/login") || path.startsWith("/challenge")) {
                    finish(
                        Result.LoginRequired(
                            if (Accounts.isLoggedIn(Site.INSTAGRAM)) "Your Instagram login has expired or needs a check. Log in again."
                            else "Instagram is asking for a login before it shows this post."
                        )
                    )
                    return
                }
                if (shortcode == null) {
                    shortcode = InstagramLinks.shortcodeIn(url) ?: return // share link still redirecting
                }
                injected = true
                view.evaluateJavascript(extractJs + "\n__rsExtract(" + JSONObject.quote(shortcode) + ");", null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    finish(Result.Failure("Couldn't open Instagram (${error.description}). Check your internet connection."))
                }
            }
        }

        host.addView(webView, ViewGroup.LayoutParams(1, 1))
        webView.loadUrl(target.url)

        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) cleanUp()
        }
    }

    private fun parse(json: String, fallbackCode: String?): Result = try {
        val o = JSONObject(json)
        when {
            o.optBoolean("ok") -> {
                val item = o.getJSONObject("item")
                val code = item.str("code") ?: o.str("code") ?: fallbackCode ?: "post"
                Result.Success(item, code, o.optString("via"))
            }
            o.optBoolean("loginRequired") ->
                Result.LoginRequired(o.str("error") ?: "Instagram wants a login for this post.")
            else -> {
                val details = o.optJSONArray("log")
                    ?.let { arr -> (0 until arr.length()).joinToString("; ") { arr.optString(it) } }
                    .orEmpty()
                val message = o.str("error") ?: "Unknown error"
                Result.Failure(if (details.isBlank()) message else "$message\n\nDetails: $details")
            }
        }
    } catch (e: Exception) {
        Result.Failure("Couldn't read Instagram's answer: ${e.message}")
    }

    private fun readAsset(name: String): String =
        context.assets.open(name).bufferedReader().use { it.readText() }

    private fun blockedResponse() =
        WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private class Bridge(private val onResult: (String) -> Unit) {
        @JavascriptInterface
        fun result(json: String) = onResult(json)
    }
}

/** Like optString, but null for missing, JSON null and blank values. */
internal fun JSONObject.str(name: String): String? =
    if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }
