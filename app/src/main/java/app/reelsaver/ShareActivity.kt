package app.reelsaver

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The sheet that opens from any app's Share button, and from Stow's own Download button. */
class ShareActivity : ComponentActivity() {

    private var state by mutableStateOf<SheetState>(SheetState.Working("Reading the link"))
    private var links: List<PostLink> = emptyList()
    private var job: kotlinx.coroutines.Job? = null
    private lateinit var reader: PostReader

    private val loginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) start()
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        links = intent?.getStringArrayExtra(LINKS)?.mapNotNull { Links.parse(it) }
            ?: listOfNotNull(Links.parse(intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()))

        // The hidden WebView (Instagram only) lives in this 1x1 px frame while it reads the post.
        val webHost = FrameLayout(this)
        reader = PostReader(this, webHost)
        val sheet = ComposeView(this)
        sheet.setContent {
            val prefs by Settings.prefs.collectAsState()
            AppTheme {
                SaveSheet(
                    state = state,
                    usualQuality = prefs.quality,
                    onClose = { finish() },
                    onLogin = { site -> loginLauncher.launch(LoginActivity.intent(this, site)) },
                    onRetry = { start() },
                    onDownload = { post, format, choice -> queue(post.resolve(format, choice, WebViewSetup.userAgent(this))) },
                )
            }
        }
        setContentView(FrameLayout(this).apply {
            addView(webHost, FrameLayout.LayoutParams(1, 1))
            addView(sheet, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        })

        if (Build.VERSION.SDK_INT >= 33 && !Notifications.canPost(this)) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        start()
    }

    private fun start() {
        job?.cancel()
        job = lifecycleScope.launch {
            when (links.size) {
                0 -> state = SheetState.Failed("There's no link in what you shared.", canRetry = false)
                1 -> readOne(links[0])
                else -> readSeveral()
            }
        }
    }

    private suspend fun readOne(link: PostLink) {
        state = SheetState.Working("Reading the link")
        when (val r = reader.read(link) { state = SheetState.Working(it) }) {
            is PostReader.Result.Found -> {
                val prefs = Settings.prefs.value
                if (prefs.askEachTime && (r.post.videos > 0 || r.post.sounds > 0)) {
                    state = SheetState.Choosing(r.post, savedBefore = Library.previous(r.post.site, r.post.id) != null)
                } else {
                    queue(r.post.resolve(prefs.quality, WebViewSetup.userAgent(this)))
                }
            }
            is PostReader.Result.NeedsLogin -> state = SheetState.NeedsLogin(r.site, r.message)
            is PostReader.Result.Failed -> state = SheetState.Failed(r.message)
        }
    }

    /** Several links: no questions, the usual quality for each. */
    private suspend fun readSeveral() {
        val problems = mutableListOf<String>()
        links.forEachIndexed { i, link ->
            val prefix = "Link ${i + 1} of ${links.size}"
            state = SheetState.Working(prefix)
            when (val r = reader.read(link) { state = SheetState.Working("$prefix · $it") }) {
                is PostReader.Result.Found -> {
                    val plan = r.post.resolve(Settings.prefs.value.quality, WebViewSetup.userAgent(this))
                    if (plan.entries.isEmpty()) problems += "${link.site.label}: nothing to save" else DownloadQueue.enqueue(this, plan)
                }
                is PostReader.Result.NeedsLogin -> problems += r.message
                is PostReader.Result.Failed -> problems += "${link.site.label}: ${r.message}"
            }
        }
        val started = links.size - problems.size
        if (problems.isEmpty()) {
            finishWith("$started downloads started")
        } else {
            val intro = if (started > 0) "$started of ${links.size} downloads started. These didn't:" else "None of these links worked:"
            state = SheetState.Failed((listOf(intro) + problems).joinToString("\n\n"), canRetry = false)
        }
    }

    private fun queue(plan: DownloadPlan) {
        if (plan.entries.isEmpty()) {
            state = SheetState.Failed("There's no sound to save in this post.")
            return
        }
        DownloadQueue.enqueue(this, plan)
        val only = plan.entries.singleOrNull()
        val what = when {
            only == null -> plan.summary
            only.isPhoto -> "the photo"
            only.audioOnly -> "the sound"
            else -> "the video"
        }
        lifecycleScope.launch { finishWith("Saving $what") }
    }

    private suspend fun finishWith(message: String) {
        state = SheetState.Done(message)
        delay(1500)
        finish()
    }

    companion object {
        private const val LINKS = "links"
        fun intent(context: Context, links: List<String>): Intent =
            Intent(context, ShareActivity::class.java).putExtra(LINKS, links.toTypedArray())
    }
}
