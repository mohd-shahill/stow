package app.reelsaver

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

/** Optional: log in to one site, so the app can read posts the site won't show otherwise. */
class LoginActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val site = Site.named(intent.getStringExtra(SITE))
        if (!site.canLogIn) {
            finish()
            return
        }
        // Start clean: if an old login expired, its cookie would otherwise look like a valid login.
        if (savedInstanceState == null) Accounts.logOut(site)
        setContent {
            AppTheme {
                LoginScreen(
                    site = site,
                    onClose = { finish() },
                    onLoggedIn = {
                        CookieManager.getInstance().flush()
                        setResult(RESULT_OK)
                        Toast.makeText(this, "Logged in to ${site.label}", Toast.LENGTH_SHORT).show()
                        finish()
                    },
                )
            }
        }
    }

    companion object {
        private const val SITE = "site"
        fun intent(context: Context, site: Site): Intent =
            Intent(context, LoginActivity::class.java).putExtra(SITE, site.name)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginScreen(site: Site, onClose: () -> Unit, onLoggedIn: () -> Unit) {
    LaunchedEffect(site) {
        while (!Accounts.isLoggedIn(site)) delay(1000)
        onLoggedIn()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Log in to ${site.label}", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(StowIcons.Close, contentDescription = "Close") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            Text(
                "You're logging in on ${site.label}'s own page. The login stays on this phone and is only used to read posts.",
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        WebViewSetup.configure(this, desktop = site == Site.INSTAGRAM)
                        webViewClient = WebViewClient()
                        loadUrl(site.loginUrl!!)
                    }
                },
                onRelease = { it.destroy() },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
