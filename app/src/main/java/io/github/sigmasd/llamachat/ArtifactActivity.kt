package io.github.sigmasd.llamachat

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * An artifact, full screen: its page in a WebView of its own, at the artifact's own address. Each artifact
 * is a task of its own (with its name and icon in the recent apps), opened from Artifacts or its icon.
 */
class ArtifactActivity : ComponentActivity() {
    private var web: WebView? = null
    private var bridge: Files.Bridge? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val a = intent.data?.host?.let(Artifacts::get)
        if (a == null) {
            Toast.makeText(this, "This artifact was deleted", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        describe(a)
        val frame = FrameLayout(this)
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val plain = if (night) 0xFF121212.toInt() else 0xFFFFFFFF.toInt()
        bars(frame, plain, plain)
        // The page sits between the status bar and the navigation bar, and above the keyboard.
        ViewCompat.setOnApplyWindowInsetsListener(frame) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        bridge = Files.Bridge { true }.also { it.web = w }
        w.addJavascriptInterface(bridge!!, "llamachatNative")
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                Artifacts.serve(a, request.url) ?: if (request.url.host == Files.HOST) Files.serve(request.url.toString()) else null

            // Its own pages open here; links to the web open in the phone's browser.
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(PAGE_COLORS) { json ->
                    val colors = runCatching { org.json.JSONArray(org.json.JSONTokener(json).nextValue() as String) }.getOrNull() ?: return@evaluateJavascript
                    val top = parse(colors.optString(0)) ?: return@evaluateJavascript
                    bars(frame, top, parse(colors.optString(1)) ?: top)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == Artifacts.host(a)) return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                }
                return true
            }
        }
        // The user is looking: alerts, confirms and prompts show as usual.
        w.webChromeClient = WebChromeClient()
        frame.addView(w, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        web = w
        if (savedInstanceState == null || w.restoreState(savedInstanceState) == null) w.loadUrl(Artifacts.url(a))
        onBackPressedDispatcher.addCallback(this) {
            if (w.canGoBack()) w.goBack() else finish()
        }
    }

    /**
     * The bars around the page take its colors ([top] by the status bar, [bottom] by the navigation bar),
     * with icons that show on them.
     */
    private fun bars(frame: FrameLayout, top: Int, bottom: Int) {
        frame.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom))
        WindowCompat.getInsetsController(window, frame).apply {
            isAppearanceLightStatusBars = ColorUtils.calculateLuminance(top) > 0.5
            isAppearanceLightNavigationBars = ColorUtils.calculateLuminance(bottom) > 0.5
        }
    }

    /** A CSS color ("rgb(26, 26, 46)", "rgba(…, 1)") as a color, or null for none or a see-through one. */
    private fun parse(css: String): Int? {
        val n = Regex("[\\d.]+").findAll(css).map { it.value.toFloat() }.toList()
        if (n.size < 3 || (n.size >= 4 && n[3] < 0.5f)) return null
        return 0xFF000000.toInt() or (n[0].toInt() shl 16) or (n[1].toInt() shl 8) or n[2].toInt()
    }

    /** Its name and icon in the recent apps. */
    private fun describe(a: Artifact) {
        // The builder takes only an icon resource: a drawn icon needs the older constructor.
        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription(a.name, Artifacts.icon(a, 192)))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web?.saveState(outState)
    }

    override fun onDestroy() {
        bridge?.close()
        web?.destroy()
        super.onDestroy()
    }
}

/**
 * The page's colors at its top and bottom, as a JSON array: the body's (or else the page's) background
 * color, or the first and last colors of its background gradient.
 */
private const val PAGE_COLORS = """(function(){
function of(e){if(!e)return null;var s=getComputedStyle(e);
var c=s.backgroundColor;if(c&&c!=='transparent'&&!/rgba\(.*,\s*0\)$/.test(c))return [c,c];
var g=(s.backgroundImage||'').match(/rgba?\([^)]*\)/g);return g?[g[0],g[g.length-1]]:null}
return JSON.stringify(of(document.body)||of(document.documentElement)||[])})()"""
