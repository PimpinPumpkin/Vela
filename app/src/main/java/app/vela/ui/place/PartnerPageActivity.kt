package app.vela.ui.place

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import app.vela.R
import app.vela.core.placedata.PartnerPageRoute
import app.vela.ui.AppLocale
import app.vela.ui.InAppBrowser
import dagger.hilt.android.AndroidEntryPoint
import okhttp3.OkHttpClient
import javax.inject.Inject

/**
 * A place's "Order online" or "Reserve a table" page inside Vela, full screen. It is Google's own page
 * that lists the partners ([PartnerPageRoute]); a tap on a partner opens a browser tab over it. The page
 * loads on the tap, and opening a place asks for nothing extra. Its text can be translated in place
 * ([PageTranslator]). When it cannot load it offers Try again, the partner's own page and the browser.
 */
@AndroidEntryPoint
class PartnerPageActivity : ComponentActivity() {
    @Inject lateinit var http: OkHttpClient
    private lateinit var web: WebView
    private lateinit var loading: ProgressBar
    private lateinit var errorBox: View
    private var startUrl = ""
    private var failed = false
    private var dead = false
    private var translator: PageTranslator? = null
    private var tState by mutableStateOf(PageTranslator.State.Idle)
    private var pageHost by mutableStateOf("")

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = intent.getBooleanExtra(EXTRA_DARK, false)
        if (dark) setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url == null || !PartnerPageRoute.isGooglePartnerPage(url)) { finish(); return }
        startUrl = url

        val bg = if (dark) 0xFF1F1F1F.toInt() else Color.WHITE
        val ink = if (dark) 0xFFE8EAED.toInt() else 0xFF202124.toInt()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }

        val root = FrameLayout(this)
        root.setBackgroundColor(bg)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }

        // A phone whose WebView is disabled or mid-update cannot build one: the browser tab shows the page instead.
        val made = runCatching { WebView(this) }.getOrNull()
        if (made == null) { InAppBrowser.open(this, url); finish(); return }
        web = made
        web.setBackgroundColor(bg)
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.setSupportMultipleWindows(false)
        s.mediaPlaybackRequiresUserGesture = true
        // A phone browser's identity, not the WebView's ("; wv" and "Version/4.0" mark an embedded view).
        s.userAgentString = WebSettings.getDefaultUserAgent(this).replace("; wv", "").replace(" Version/4.0", "")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            runCatching { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet()) }
        }
        if (dark && WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, true) }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) { finish() }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val u = request.url.toString()
                if (PartnerPageRoute.staysInPage(u)) return false
                openOutside(u)
                loading.visibility = View.GONE
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                failed = false
                errorBox.visibility = View.GONE
                loading.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String?) {
                loading.visibility = View.GONE
                // Shown only on success: Retry no longer flashes Chromium's own error page under the spinner.
                if (!failed) web.visibility = View.VISIBLE
                pageHost = Uri.parse(url ?: startUrl).host?.removePrefix("www.").orEmpty()
                if (!failed) translator?.onPageLoaded()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) showError()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (request.isForMainFrame && errorResponse.statusCode >= 400) showError()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // A WebView whose renderer died cannot be used again: Try again rebuilds the screen.
                dead = true
                showError()
                return true
            }
        }
        val barPx = (PAGE_BAR_DP * resources.displayMetrics.density).toInt()
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = barPx })
        // Translation of the page in place: the script and its one bridge method exist only on this screen.
        val pt = PageTranslator(web, lifecycleScope, AppLocale.effective().language, { PageTranslation.engine(http, it) }) { tState = it }
        pt.attach()
        translator = pt
        pageHost = Uri.parse(startUrl).host?.removePrefix("www.").orEmpty()
        val bar = ComposeView(this)
        bar.setContent {
            PageTranslateBar(
                pageHost, tState, dark,
                onGlobe = { if (tState == PageTranslator.State.Translated || tState == PageTranslator.State.Working) pt.showOriginal() else pt.start() },
                onTranslate = { pt.start() },
                onOriginal = { pt.showOriginal() },
            )
        }
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, barPx, Gravity.TOP))

        loading = ProgressBar(this)
        root.addView(loading, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        errorBox = buildErrorBox(ink)
        errorBox.visibility = View.GONE
        root.addView(errorBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!failed && web.canGoBack()) web.goBack() else finish()
            }
        })
        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) web.loadUrl(startUrl)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::web.isInitialized && !dead && !failed) web.saveState(outState)
    }

    override fun onPause() {
        if (::web.isInitialized) web.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.onResume()
    }

    override fun onDestroy() {
        translator?.detach()
        if (::web.isInitialized) {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        super.onDestroy()
    }

    private fun showError() {
        failed = true
        loading.visibility = View.GONE
        web.visibility = View.INVISIBLE
        errorBox.visibility = View.VISIBLE
    }

    private fun openOutside(url: String) {
        if (PartnerPageRoute.isWebLink(url)) { InAppBrowser.open(this, url); return }
        val i = runCatching {
            if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, Uri.parse(url))
        }.getOrNull() ?: return
        // A page may only reach a browsable activity, never a named component of the app or of another one.
        i.component = null
        i.selector = null
        i.addCategory(Intent.CATEGORY_BROWSABLE)
        val started = runCatching { startActivity(i) }.isSuccess
        if (!started) {
            val fallback = i.getStringExtra("browser_fallback_url")
            if (fallback != null && PartnerPageRoute.isWebLink(fallback)) InAppBrowser.open(this, fallback)
        }
    }

    private fun buildErrorBox(ink: Int): View {
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER_HORIZONTAL
        box.setPadding((24 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
        val msg = TextView(this)
        msg.text = getString(R.string.partner_page_error)
        msg.setTextColor(ink)
        msg.textSize = 16f
        msg.gravity = Gravity.CENTER
        box.addView(msg)
        fun add(label: String, onClick: () -> Unit) {
            val b = Button(this)
            b.text = label
            b.isAllCaps = false
            b.setOnClickListener { onClick() }
            box.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (12 * dp).toInt()
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
        add(getString(R.string.partner_page_retry)) { if (dead) recreate() else web.loadUrl(startUrl) }
        val direct = intent.getStringExtra(EXTRA_DIRECT_URL)?.takeIf { PartnerPageRoute.isWebLink(it) }
        if (direct != null) {
            val name = intent.getStringExtra(EXTRA_PROVIDER)?.takeIf { it.isNotBlank() }
                ?: Uri.parse(direct).host?.removePrefix("www.") ?: direct
            add(getString(R.string.partner_page_open_provider, name)) { InAppBrowser.open(this, direct) }
        }
        add(getString(R.string.partner_page_browser)) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(startUrl))) }
        }
        return box
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_DARK = "dark"
        const val EXTRA_PROVIDER = "provider"
        const val EXTRA_DIRECT_URL = "directUrl"
    }
}
