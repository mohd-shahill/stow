package app.reelsaver

import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

/** Optional: log in once so the app can fetch posts Instagram won't show logged out. */
class LoginActivity : ComponentActivity() {

    private var ready by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Start clean: if an old login expired, its cookie would otherwise look like a valid login.
        Session.logOut { ready = true }
        setContent {
            AppTheme {
                LoginScreen(
                    ready = ready,
                    onClose = { finish() },
                    onLoggedIn = {
                        CookieManager.getInstance().flush()
                        setResult(RESULT_OK)
                        Toast.makeText(this, "Logged in to Instagram", Toast.LENGTH_SHORT).show()
                        finish()
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginScreen(ready: Boolean, onClose: () -> Unit, onLoggedIn: () -> Unit) {
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        while (true) {
            delay(1000)
            if (Session.isLoggedIn()) {
                onLoggedIn()
                break
            }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Log in to Instagram") },
                actions = { TextButton(onClick = onClose) { Text("Cancel") } },
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Text(
                "Your login is stored only inside this app on this phone. Reel Saver uses it to ask " +
                    "Instagram for posts it won't show without an account.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            if (ready) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            WebViewSetup.configure(this)
                            webViewClient = WebViewClient()
                            loadUrl("https://www.instagram.com/accounts/login/")
                        }
                    },
                    onRelease = { it.destroy() },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
        }
    }
}
