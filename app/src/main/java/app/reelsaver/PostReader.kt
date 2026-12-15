package app.reelsaver

import android.content.Context
import android.view.ViewGroup

/** Reads a link with the right reader for its site. [webHost] holds the hidden WebView Instagram needs. */
class PostReader(private val context: Context, private val webHost: ViewGroup) {

    sealed interface Result {
        data class Found(val post: Post) : Result
        data class NeedsLogin(val site: Site, val message: String) : Result
        data class Failed(val message: String) : Result
    }

    suspend fun read(link: PostLink, onStatus: suspend (String) -> Unit): Result = when (link) {
        is PostLink.Instagram -> {
            onStatus("Reading the post on Instagram")
            when (val r = InstagramExtractor(context, webHost).extract(link.target)) {
                is InstagramExtractor.Result.Success -> found(InstagramPlanner.post(r.item, r.shortcode, Codecs::canDecode))
                is InstagramExtractor.Result.LoginRequired -> Result.NeedsLogin(Site.INSTAGRAM, r.message)
                is InstagramExtractor.Result.Failure -> Result.Failed(r.message)
            }
        }
        is PostLink.X -> {
            onStatus("Reading the post on X")
            when (val r = XExtractor.fetch(link.target, WebViewSetup.userAgent(context))) {
                is XExtractor.Result.Success -> found(r.post)
                is XExtractor.Result.Failure -> when {
                    !r.loginMayHelp || link.target.tweetId == null -> Result.Failed(r.message)
                    Accounts.isLoggedIn(Site.X) -> ytDlp(link.url, Site.X, onStatus)
                    else -> Result.NeedsLogin(Site.X, r.message)
                }
            }
        }
        is PostLink.YouTube -> ytDlp(link.url, Site.YOUTUBE, onStatus)
        is PostLink.Other ->
            if (link.site == Site.YOUTUBE) Result.Failed("That's a channel or playlist. Share one video instead.")
            else ytDlp(link.url, link.site, onStatus)
    }

    private suspend fun ytDlp(url: String, site: Site, onStatus: suspend (String) -> Unit): Result =
        when (val r = YtDlp.fetch(context, url, site, onStatus)) {
            is YtDlp.Result.Success -> found(r.post)
            is YtDlp.Result.Failure ->
                if (r.needsLogin && site.canLogIn && !Accounts.isLoggedIn(site)) Result.NeedsLogin(site, r.message)
                else Result.Failed(r.message)
        }

    private fun found(post: Post): Result =
        if (post.items.isEmpty()) Result.Failed("There's no photo, video or sound in this post.") else Result.Found(post)
}
