package app.reelsaver

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface ShareUiState {
    data class Working(val message: String) : ShareUiState
    data class Choosing(val post: Post) : ShareUiState
    data class Queued(val message: String) : ShareUiState
    data class NeedsLogin(val message: String) : ShareUiState
    data class Failed(val message: String) : ShareUiState
}

/** Opens from Android's share sheet: Instagram, X or YouTube → Share → Reel Saver. */
class ShareActivity : ComponentActivity() {

    private var state by mutableStateOf<ShareUiState>(ShareUiState.Working("Getting the post…"))
    private var link: PostLink? = null
    private var job: Job? = null
    private lateinit var webHost: FrameLayout

    private val loginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Session.isLoggedIn()) start()
        else state = ShareUiState.NeedsLogin("You're not logged in yet. Log in to download this post.")
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        link = Links.parse(text)

        // The hidden WebView (Instagram only) lives in this 1x1 px frame while it reads the post.
        webHost = FrameLayout(this)
        val composeView = ComposeView(this).apply {
            setContent {
                AppTheme {
                    ShareCard(
                        state = state,
                        onClose = { finish() },
                        onLogin = { loginLauncher.launch(Intent(this@ShareActivity, LoginActivity::class.java)) },
                        onRetry = { start() },
                        onDownload = { post, format, picked -> queue(post, format, picked) },
                    )
                }
            }
        }
        setContentView(FrameLayout(this).apply {
            addView(webHost, FrameLayout.LayoutParams(1, 1))
            addView(
                composeView,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        })

        if (Build.VERSION.SDK_INT >= 33 && !Notifications.canPost(this)) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (link == null) {
            state = ShareUiState.Failed("That doesn't look like a link to an Instagram, X or YouTube post.")
        } else {
            start()
        }
    }

    private fun start() {
        val l = link ?: return
        job?.cancel()
        state = ShareUiState.Working("Getting the post…")
        job = lifecycleScope.launch {
            val userAgent = WebViewSetup.userAgent(this@ShareActivity)
            state = when (l) {
                is PostLink.Instagram -> when (val r = InstagramExtractor(this@ShareActivity, webHost).extract(l.target)) {
                    is InstagramExtractor.Result.Success ->
                        onPost(InstagramPlanner.post(r.item, r.shortcode, Codecs::canDecode))
                    is InstagramExtractor.Result.LoginRequired -> ShareUiState.NeedsLogin(r.message)
                    is InstagramExtractor.Result.Failure -> ShareUiState.Failed(r.message)
                }
                is PostLink.X -> when (val r = XExtractor.fetch(l.target, userAgent)) {
                    is XExtractor.Result.Success -> onPost(r.post)
                    is XExtractor.Result.Failure -> ShareUiState.Failed(r.message)
                }
                is PostLink.YouTube -> {
                    val r = YouTubeEngine.fetch(this@ShareActivity, l.target) { status ->
                        state = ShareUiState.Working(status)
                    }
                    when (r) {
                        is YouTubeEngine.Result.Success -> onPost(r.post)
                        is YouTubeEngine.Result.Failure -> ShareUiState.Failed(r.message)
                    }
                }
            }
        }
    }

    /** Ask for format and quality when there's a video and the setting is on; otherwise download the best. */
    private fun onPost(post: Post): ShareUiState {
        if (post.items.isEmpty()) return ShareUiState.Failed("There's no photo or video in this post.")
        if (post.videos > 0 && Settings.askEachTime(this)) return ShareUiState.Choosing(post)
        queue(post, Format.VIDEO, null)
        return state
    }

    private fun queue(post: Post, format: Format, picked: VideoChoice?) {
        val plan = post.resolve(format, picked, WebViewSetup.userAgent(this))
        if (plan.entries.isEmpty()) {
            state = ShareUiState.Failed("Nothing to save in this format: the videos in this post have no sound.")
            return
        }
        DownloadQueue.enqueue(this, plan)
        val only = plan.entries.singleOrNull()
        val what = when {
            only == null -> plan.summary // "3 photos and 2 videos"
            only.isPhoto -> "the ${only.quality}" // "the 3072×4096 photo"
            only.audioOnly -> "the sound (${only.quality})" // "the sound (AAC 128 kbps audio)"
            else -> "the ${only.quality} video" // "the 720×406 VP9 video"
        }
        state = ShareUiState.Queued(
            "Downloading $what from @${plan.username ?: "unknown"}. " +
                "You'll get a notification when it's saved."
        )
        lifecycleScope.launch {
            delay(1800)
            finish()
        }
    }
}

@Composable
private fun ShareCard(
    state: ShareUiState,
    onClose: () -> Unit,
    onLogin: () -> Unit,
    onRetry: () -> Unit,
    onDownload: (Post, Format, VideoChoice?) -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(Modifier.fillMaxWidth().widthIn(max = 440.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Reel Saver", style = MaterialTheme.typography.titleLarge)
                when (state) {
                    is ShareUiState.Working -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Text(state.message)
                    }

                    is ShareUiState.Choosing -> Chooser(
                        post = state.post,
                        onCancel = onClose,
                        onDownload = { format, picked -> onDownload(state.post, format, picked) },
                    )

                    is ShareUiState.Queued -> Text(state.message)

                    is ShareUiState.NeedsLogin -> {
                        Text(state.message)
                        Text(
                            "Logging in is optional and only needed when Instagram blocks a download " +
                                "or the account is private. Your login stays on this phone.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onClose) { Text("Cancel") }
                            Button(onClick = onLogin) { Text("Log in") }
                        }
                    }

                    is ShareUiState.Failed -> {
                        Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                            Text(state.message)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onRetry) { Text("Try again") }
                            Button(onClick = onClose) { Text("Close") }
                        }
                    }
                }
            }
        }
    }
}

/** Format (MP4 / M4A) and quality, best preselected. */
@Composable
private fun Chooser(post: Post, onCancel: () -> Unit, onDownload: (Format, VideoChoice?) -> Unit) {
    var format by remember { mutableStateOf(Format.VIDEO) }
    var pickedIndex by remember { mutableIntStateOf(0) }
    val video = post.firstVideo
    val choices = video?.choices.orEmpty()

    Text(
        "@${post.username ?: "unknown"} · ${post.summary}",
        style = MaterialTheme.typography.bodyMedium,
    )

    Column(Modifier.selectableGroup()) {
        Text("Format", style = MaterialTheme.typography.titleSmall)
        Option("Video (MP4)", selected = format == Format.VIDEO) { format = Format.VIDEO }
        Option("Audio only (M4A)", selected = format == Format.AUDIO, enabled = post.hasAudio) { format = Format.AUDIO }
    }

    if (format == Format.VIDEO && choices.isNotEmpty()) {
        Column(Modifier.selectableGroup()) {
            Text("Quality", style = MaterialTheme.typography.titleSmall)
            Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                choices.forEachIndexed { i, c ->
                    val text = c.label(video?.durationSec ?: 0.0) + if (i == 0) "  (best)" else ""
                    Option(text, selected = pickedIndex == i) { pickedIndex = i }
                }
            }
        }
        if (post.videos > 1) {
            Text("Other videos in this post get the closest quality.", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (format == Format.AUDIO) {
        Text(
            "Saves the original sound without converting it, to Music/${GallerySaver.FOLDER}." +
                if (post.photos > 0) " Photos are skipped." else "",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onCancel) { Text("Cancel") }
        Button(onClick = {
            val picked = if (format == Format.VIDEO && pickedIndex > 0) choices.getOrNull(pickedIndex) else null
            onDownload(format, picked)
        }) { Text("Download") }
    }
}

@Composable
private fun Option(text: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(
            text,
            modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        )
    }
}
