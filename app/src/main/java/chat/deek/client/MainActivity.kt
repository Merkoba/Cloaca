package chat.deek.client

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream

class MainActivity : ComponentActivity() {
    private val vm: ChatViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(SystemBarStyle.dark(clear), SystemBarStyle.dark(clear))
        setContent { CloacaTheme { Root(vm, (application as CloacaApp).userAgent) } }
    }

    override fun onStart() { super.onStart(); vm.onVisible() }
    override fun onStop() { vm.onHidden(); super.onStop() }
}

val Surface1 = Color(0xFF141B2E)
val Surface2 = Color(0xFF1D2740)
val Muted = Color(0xFF8D99B5)
val Quote = Color(0xFF9CCB6B)

@Composable
fun CloacaTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Color(0xFF6CB0FF), onPrimary = Color(0xFF00264D),
        background = Color(0xFF0B1020), onBackground = Color(0xFFE6EAF5),
        surface = Color(0xFF0B1020), onSurface = Color(0xFFE6EAF5),
        surfaceContainer = Surface1, surfaceContainerLow = Surface1, surfaceContainerHigh = Surface2,
        secondaryContainer = Color(0xFF24406B), onSecondaryContainer = Color(0xFFE6EAF5),
        surfaceVariant = Surface2, onSurfaceVariant = Muted,
    ),
    content = content,
)

@Composable
fun Root(vm: ChatViewModel, userAgent: String) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    when (vm.screen) {
        Screen.CHAT -> ChatScreen(vm)
        Screen.LOGIN -> LoginPage(userAgent, onLoggedIn = vm::loggedIn)
        Screen.LOADING -> Column(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            val error = vm.loadError

            if (error == null) CircularProgressIndicator() else {
                Text(error, Modifier.padding(horizontal = 32.dp), textAlign = TextAlign.Center)
                Button(onClick = { vm.start() }) { Text("Try again") }
            }
        }
    }
}

/**
 * deek.chat's own login, register and CAPTCHA pages. When they lead to the chat page the session
 * cookie is ready and the native client takes over.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginPage(userAgent: String, onLoggedIn: () -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    BackHandler(canGoBack) { web?.goBack() }

    Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
            CookieManager.getInstance().setAcceptCookie(true)

            WebView(context).apply {
                web = this

                // Without this the page is measured with zero height and the centred form ends up off screen.
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

                setBackgroundColor(0xFF0B1020.toInt())
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = userAgent

                webViewClient = object : WebViewClient() {
                    // Keep the web client itself from starting and connecting behind our back.
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        if (isChatScript(request.url.host, request.url.path))
                            WebResourceResponse("text/javascript", "utf-8", ByteArrayInputStream(ByteArray(0)))
                        else null

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.url.host != "deek.chat" // stay on the site

                    override fun onPageCommitVisible(view: WebView, url: String) = view.evaluateJavascript(FLOWING_LAYOUT, null)

                    override fun onPageFinished(view: WebView, url: String) {
                        view.evaluateJavascript(FLOWING_LAYOUT, null)
                        canGoBack = view.canGoBack()
                        if (isChatPage(url)) { CookieManager.getInstance().flush(); onLoggedIn() }
                    }
                }

                loadUrl("$SITE/login")
            }
        }, onRelease = { it.destroy() })
    }
}

/** Lets the login, register and CAPTCHA pages grow and scroll instead of depending on the window height. */
const val FLOWING_LAYOUT = """(function () {
  if (document.getElementById('deek-app-style')) return;
  var s = document.createElement('style'); s.id = 'deek-app-style';
  s.textContent = 'html,body,.entry--wrapper{height:auto!important;overflow:visible!important}' +
    '.entry--wrapper{padding:48px 0 24px}.entry--container{max-height:none!important;max-width:360px!important;font-size:1.05em!important}' +
    'input[type=text],input[type=password]{font-size:16px!important;padding:10px!important;width:100%}.submit-button{font-size:16px!important;padding:10px 24px!important}';
  document.head.appendChild(s);
})()"""

/** Visitors without a session are redirected from "/" to "/guest", so landing on "/" means we're in. */
fun isChatPage(url: String): Boolean = url.substringBefore('?').substringBefore('#').trimEnd('/') == SITE

fun isChatScript(host: String?, path: String?): Boolean = host == "deek.chat" && path?.startsWith("/assets/") == true && path.endsWith(".js")
