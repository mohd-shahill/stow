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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface ShareUiState {
    data class Working(val message: String) : ShareUiState
    data class Queued(val message: String) : ShareUiState
    data class NeedsLogin(val message: String) : ShareUiState
    data class Failed(val message: String) : ShareUiState
}

/** Opens from Android's share sheet: Instagram → Share → Reel Saver. */
class ShareActivity : ComponentActivity() {

    private var state by mutableStateOf<ShareUiState>(ShareUiState.Working("Getting the post…"))
    private var target: InstagramLinks.Target? = null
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
        target = InstagramLinks.parse(text)

        // The hidden WebView lives in this 1x1 px frame while it reads the post.
        webHost = FrameLayout(this)
        val composeView = ComposeView(this).apply {
            setContent {
                AppTheme {
                    ShareCard(
                        state = state,
                        onClose = { finish() },
                        onLogin = { loginLauncher.launch(Intent(this@ShareActivity, LoginActivity::class.java)) },
                        onRetry = { start() },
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

        if (target == null) {
            state = ShareUiState.Failed("That doesn't look like a link to an Instagram post or reel.")
        } else {
            start()
        }
    }

    private fun start() {
        val t = target ?: return
        job?.cancel()
        state = ShareUiState.Working("Getting the post…")
        job = lifecycleScope.launch {
            val result = InstagramExtractor(this@ShareActivity, webHost).extract(t)
            state = when (result) {
                is InstagramExtractor.Result.Success -> {
                    val plan = MediaPlanner.plan(
                        result.item, result.shortcode, WebViewSetup.userAgent(this@ShareActivity), Codecs::canDecode
                    )
                    if (plan.entries.isEmpty()) {
                        ShareUiState.Failed("Instagram didn't include a photo or video in this post.")
                    } else {
                        DownloadQueue.enqueue(this@ShareActivity, plan)
                        val only = plan.entries.singleOrNull()
                        val what = when {
                            only == null -> plan.summary // "3 photos and 2 videos"
                            only.isPhoto -> "the ${only.quality}" // "the 3072×4096 photo"
                            else -> "the ${only.quality} video" // "the 720×406 VP9 video"
                        }
                        ShareUiState.Queued(
                            "Downloading $what from @${plan.username ?: "instagram"}. " +
                                "You'll get a notification when it's in your gallery."
                        )
                    }
                }
                is InstagramExtractor.Result.LoginRequired -> ShareUiState.NeedsLogin(result.message)
                is InstagramExtractor.Result.Failure -> ShareUiState.Failed(result.message)
            }
            if (state is ShareUiState.Queued) {
                delay(1800)
                finish()
            }
        }
    }
}

@Composable
private fun ShareCard(
    state: ShareUiState,
    onClose: () -> Unit,
    onLogin: () -> Unit,
    onRetry: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(Modifier.fillMaxWidth().widthIn(max = 420.dp)) {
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
