package org.s22ihome.app.strava

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.s22ihome.strava.OAuthCallbackServer
import javax.inject.Inject

/**
 * Runs Strava's OAuth consent.
 *
 * Default: an in-app WebView that intercepts the `http://localhost:8765/strava/callback` redirect,
 * because many consoles ship with no browser. Strava's email/password sign-in works there;
 * "Sign in with Google/Apple" refuses to run inside a WebView, so with [EXTRA_USE_BROWSER] the
 * external browser is used instead and [OAuthCallbackServer] catches the redirect on loopback.
 */
@AndroidEntryPoint
class StravaConnectActivity : ComponentActivity() {

    @Inject lateinit var strava: StravaManager

    private var state: String = ""
    private var callbackServer: OAuthCallbackServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!strava.credentials().isConfigured) {
            toast("Enter your Strava Client ID and Secret first")
            finish()
            return
        }
        state = strava.auth.newState()
        val url = strava.auth.authorizeUrl(state)
        if (intent.getBooleanExtra(EXTRA_USE_BROWSER, false)) startBrowserFlow(url) else startWebViewFlow(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startWebViewFlow(url: String) {
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            @Deprecated("Needed below API 24")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = intercept(Uri.parse(url))

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                intercept(request.url)
        }
        setContentView(web)
        web.loadUrl(url)
    }

    /** True (and handled) when this is our redirect; the WebView never actually loads it. */
    private fun intercept(uri: Uri): Boolean {
        val isCallback = uri.host == "localhost" && uri.path == OAuthCallbackServer.CALLBACK_PATH
        if (!isCallback) return false
        if (uri.getQueryParameter("state") != state) {
            toast("Strava sign-in failed (state mismatch). Try again.")
            finish()
            return true
        }
        val code = uri.getQueryParameter("code")
        if (code == null) {
            toast("Strava access was not granted")
            finish()
            return true
        }
        finishWithCode(code, uri.getQueryParameter("scope"))
        return true
    }

    private fun startBrowserFlow(url: String) {
        val server = OAuthCallbackServer(strava.credentials().callbackPort).also { callbackServer = it }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { server.await(state) }.getOrElse { OAuthCallbackServer.Result.Denied(it.message ?: "error") }
            }
            when (result) {
                is OAuthCallbackServer.Result.Code -> {
                    // Bring ourselves back in front of the browser.
                    startActivity(Intent(this@StravaConnectActivity, StravaConnectActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                    finishWithCode(result.code, result.scope)
                }
                is OAuthCallbackServer.Result.Denied -> { toast("Strava access was not granted"); finish() }
                OAuthCallbackServer.Result.TimedOut -> { toast("Strava sign-in timed out"); finish() }
            }
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: android.content.ActivityNotFoundException) {
            server.close()
            toast("No browser installed — using the built-in sign-in")
            startWebViewFlow(url)
        }
    }

    private fun finishWithCode(code: String, scope: String?) {
        lifecycleScope.launch {
            try {
                strava.completeAuthorization(code, scope)
                toast("Connected to Strava${strava.auth.athleteName?.let { " as $it" } ?: ""}")
            } catch (e: Exception) {
                toast(e.message ?: "Could not connect to Strava")
            }
            finish()
        }
    }

    override fun onDestroy() {
        callbackServer?.close()
        super.onDestroy()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_USE_BROWSER = "use_browser"
    }
}
