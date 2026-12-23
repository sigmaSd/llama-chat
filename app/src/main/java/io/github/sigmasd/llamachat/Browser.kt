package io.github.sigmasd.llamachat

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/**
 * The model's own browser: one WebView, off screen unless the user opens it (from a tool's card). It runs
 * the pages' JavaScript, so it reads what plain fetching can't: pages built by scripts, and sites behind a
 * browser check. Links, buttons and fields get numbers in the text it returns, for clicking and typing.
 */
object Browser {
    /** What the last read found under each number. */
    class Element(val kind: String, val label: String, val href: String?)

    private lateinit var app: Context
    private var wrapper: MutableContextWrapper? = null
    private var web: WebView? = null
    /**
     * Every numbered element of the pages read, by number: the numbers count on from one page to the next
     * ([next] is the last given), so a link's number from a page left behind still opens it.
     */
    private val elements = LinkedHashMap<Int, Element>()
    private var next = 0
    private var loads = 0

    /**
     * What went wrong on the model's own pages since they were last read (script errors, files that didn't
     * load), so it sees its mistakes rather than only a page without them. Main thread.
     */
    private val errors = LinkedHashSet<String>()

    private fun error(text: String) {
        if (Files.Bridge.onPage && errors.size < 15) errors += text.take(300)
    }

    /**
     * What the model's page did that happens only once the user opens it as an artifact (a notification,
     * a tool that asks the user), told with its errors: else the model sees nothing happen. Main thread.
     */
    private val notes = LinkedHashSet<String>()

    fun note(text: String) {
        if (Files.Bridge.onPage && notes.size < 15) notes += text.take(300)
    }

    /** A script's or file's address, as the model's path when it's one of its files. */
    private fun where(url: String) = Files.pathOf(url) ?: url

    /**
     * Websites that forbid zooming can be zoomed all the same; a page of the model's own (a game) decides for itself.
     * The browser takes up new limits only when the page's width changes as well: it's a pixel wider for a moment.
     */
    internal const val ZOOMABLE = """(function(){var m=[].slice.call(document.querySelectorAll('meta[name="viewport" i]')).pop();if(!m)return;
var c=m.content,n=c.split(/[,;]/).filter(function(p){return !/^\s*(user-scalable|maximum-scale)\s*=/i.test(p)}).join(',');if(n===c)return;
var yes=',user-scalable=yes,maximum-scale=10';m.content='width='+(innerWidth+1)+yes;setTimeout(function(){m.content=n+yes},100)})()"""

    /** The page shown, for the live view's title bar. */
    var url by mutableStateOf("")
        private set
    var title by mutableStateOf("")
        private set

    /** The user has the live view open (they may be passing a check, or just watching). */
    var shown by mutableStateOf(false)

    fun init(context: Context) {
        app = context.applicationContext
    }

    fun element(n: Int) = elements[n]

    @SuppressLint("SetJavaScriptEnabled")
    private fun view(): WebView = web ?: WebView(MutableContextWrapper(app).also { wrapper = it }).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        // Two fingers or a double tap zoom, without the old + and - buttons.
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        // The model's pages keep their data in its files; other sites get nothing from it (Files.Bridge checks).
        addJavascriptInterface(Files.Bridge({ Files.Bridge.onPage }).also { it.web = this }, "llamachatNative")
        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (leaving != null) return
                Files.Bridge.onPage = Files.pathOf(url) != null
                if (url.startsWith("http")) this@Browser.url = url
            }

            // The model's files, at their own address.
            // (A page's scripts may run before onPageStarted gets here: the bridge is opened as the page is served.)
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                val ours = request.url.host in Files.HOSTS
                val held = Files.Bridge.limits
                val path = Files.pathOf(request.url.toString())
                if (request.isForMainFrame) {
                    // From a page of someone else's, only on to its own: the rest goes through load, once it's gone.
                    if (held != null && (path == null || !held.serves(path))) return Files.refused()
                    if (held == null && path != null) Files.Bridge.limits = Outside.limits(path)
                    Files.Bridge.onPage = ours
                }
                val limits = Files.Bridge.limits
                if (ours) return Files.serve(request.url.toString(), limits)
                return if (limits == null || limits.lets(request.url.toString())) null else Files.refused()
            }

            override fun onPageFinished(view: WebView, url: String) {
                leaving?.let { next ->
                    if (url != BLANK) return
                    leaving = null
                    Files.Bridge.limits = null
                    forget = true
                    view.loadUrl(next)
                    return
                }
                if (forget && url != BLANK) {
                    forget = false
                    view.clearHistory() // back would load the page it was refused to leave from
                }
                Files.Bridge.onPage = Files.pathOf(url) != null
                if (!Files.Bridge.onPage) view.evaluateJavascript(ZOOMABLE, null)
                loads++
                if (!url.startsWith("http")) return // the start page
                this@Browser.url = url
                this@Browser.title = view.title.orEmpty()
            }

            // Links that leave the web (intent:, mailto:, market:) stay unopened.
            // A page from someone else opens only its own: an address can carry out what it read.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val held = Files.Bridge.limits
                if (held == null) {
                    // The gallery's Install button, for a user looking at it here.
                    if (shown) Gallery.slug(request.url)?.let { shown = false; Gallery.open(it) }
                    return request.url.scheme !in setOf("http", "https")
                }
                if (Files.pathOf(request.url.toString())?.let(held::serves) == true) return false
                note("It tried to open ${request.url.toString().take(120)}, refused here: " + if (held.demo) "links stay shut in the clean copy" else "it's from someone else (as an artifact, it asks the user)")
                return true
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (!request.isForMainFrame) error("Couldn't load ${where(request.url.toString())} (${response.statusCode} ${response.reasonPhrase.orEmpty()})".trim())
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, e: WebResourceError) {
                if (!request.isForMainFrame) error("Couldn't load ${where(request.url.toString())}: ${e.description}")
            }
        }
        webChromeClient = object : WebChromeClient() {
            // Refused here, where the model checks its pages: it's told so, else it takes the page for broken.
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                request.deny()
                note("The page asked for the camera or the microphone, refused in this browser (NotAllowedError): once it's saved as an artifact, it asks the user there")
            }

            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    val at = m.sourceId()?.takeIf { it.isNotBlank() }?.let { " (${where(it)} line ${m.lineNumber()})" }.orEmpty()
                    error(m.message() + at)
                }
                return false
            }

            // Dialogs stay unshown, as with no client: nobody may be looking, and the view may be off screen.
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult) = true.also { result.cancel() }
            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult) = true.also { result.cancel() }
            override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult) = true.also { result.cancel() }
            override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult) = true.also { result.confirm() }
        }
        web = this
        offscreen()
    }

    private const val BLANK = "about:blank"

    /** Where the browser goes once a page from someone else is gone (it's on its way to [BLANK]). */
    private var leaving: String? = null
    private var forget = false

    /**
     * Opens [url]. From a page of someone else's, by way of a blank one: its scripts run until the next page is
     * there, and must not find the limits lifted ([Files.Bridge.limits]) while they do.
     */
    private fun load(url: String) {
        val v = view()
        val held = Files.Bridge.limits
        if (held == null || Files.pathOf(url)?.let(held::serves) == true) {
            leaving = null
            return v.loadUrl(url)
        }
        leaving = url
        v.loadUrl(BLANK)
    }

    /** Lays the page out as a phone screen while nothing shows it, so scripts and layout run as usual. */
    private fun WebView.offscreen() {
        if (parent != null) return
        val m = resources.displayMetrics
        val w = minOf(m.widthPixels, m.heightPixels)
        val h = maxOf(m.widthPixels, m.heightPixels)
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    /** For the live view: the WebView, moved into the user's screen ([context] is that screen's). */
    fun attach(context: Context): WebView {
        val v = view()
        (v.parent as? ViewGroup)?.removeView(v)
        wrapper?.baseContext = context
        // Compose adds it as wrap_content, and a WebView that wraps its height lays pages out 0 high: a page
        // sized to the screen (html, body { height: 100%; overflow: hidden }, as canvas games are) shows nothing.
        v.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        return v
    }

    /** The live view of [context]'s screen closed: the page goes back off screen, unless another screen has it now. */
    fun detach(context: Context) {
        val v = web ?: return
        if (wrapper?.baseContext !== context) return
        (v.parent as? ViewGroup)?.removeView(v)
        wrapper?.baseContext = app
        v.zoomBy(0.02f) // all the way out: the model's pictures of the page show it as it was
        v.offscreen()
    }

    /**
     * The browser button with no page open yet: a blank start page in the app's colors (a WebView that
     * never loaded anything paints over its whole window).
     */
    fun start(background: Int) {
        if (url.isNotBlank()) return
        val color = String.format("#%06X", background and 0xFFFFFF)
        view().loadDataWithBaseURL(null, "<html><body style=\"background:$color\"></body></html>", "text/html", "utf-8", null)
    }

    /** The user typed in the address field: an address opens, anything else is searched. */
    fun go(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val url = when {
            Regex("^[a-z][a-z0-9+.-]*://", RegexOption.IGNORE_CASE).containsMatchIn(t) -> t
            !t.contains(' ') && Regex("^[^/]+\\.[a-z]{2,}(:\\d+)?(/.*)?$", RegexOption.IGNORE_CASE).matches(t) -> "https://$t"
            else -> "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(t, "UTF-8")
        }
        url.also { this.url = it }.let(::load)
    }

    /** Shows the user a page: an address, or one of the model's files by its path. */
    fun show(page: String) {
        val u = if (Regex("^[a-z]+:", RegexOption.IGNORE_CASE).containsMatchIn(page)) page else Files.url(page)
        if (web?.url != u) load(u)
        url = u
        shown = true
    }

    /** The model is opening, clicking or typing in a page (a link the user taps then goes to their browser app). */
    private var working = 0

    private suspend fun <T> work(block: suspend () -> T): T {
        working++
        try { return block() } finally { working-- }
    }

    /**
     * A link the user tapped in a chat: a web page opens here, where they can ask about it (and send it on to
     * their browser app). Not while the model uses the browser, nor for other links (mail, phone, maps): false.
     */
    fun follow(link: String): Boolean {
        if (working > 0 || !Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(link)) return false
        show(link)
        return true
    }

    /** Goes back a page, if there is one. */
    fun back(): Boolean {
        val v = web?.takeIf { it.canGoBack() } ?: return false
        val held = Files.Bridge.limits
        if (held != null) {
            val before = v.copyBackForwardList().let { it.getItemAtIndex(it.currentIndex - 1)?.url } ?: return false
            if (Files.pathOf(before)?.let(held::serves) != true) return false
        }
        v.goBack()
        return true
    }

    /** Opens a page and reads it once it settles. */
    suspend fun open(url: String, show: Boolean = false): Page = withContext(Dispatchers.Main) { work {
        view()
        val before = loads
        errors.clear()
        notes.clear()
        load(url)
        // Shown as it loads, with its address in the bar (an empty bar would take the keyboard).
        if (show) {
            this@Browser.url = url
            shown = true
        }
        settle(before)
        read()
    } }

    /** Clicks a numbered link or button, and reads what follows. */
    suspend fun click(n: Int): Page = withContext(Dispatchers.Main) { work {
        val v = view()
        val before = loads
        val ok = js(v, "(function(){var e=document.querySelector('[data-llama=\"$n\"]');if(!e)return false;e.scrollIntoView({block:'center'});e.click();return true})()")
        if (ok != "true") {
            // a link from a page left behind: opened from where it goes
            val to = elements[n]?.href?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: throw IllegalStateException("there is no [$n] on the page any more: read it again")
            load(to)
            settle(before)
        } else settle(before, navigation = false)
        read()
    } }

    /** Types into a numbered field (and presses Enter, or submits its form), and reads what follows. */
    suspend fun type(n: Int, text: String, submit: Boolean): Page = withContext(Dispatchers.Main) { work {
        val v = view()
        val before = loads
        val script = """(function(){
var e=document.querySelector('[data-llama="$n"]');if(!e)return false;
e.focus();
var proto=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
var set=Object.getOwnPropertyDescriptor(proto,'value');if(set&&set.set)set.set.call(e,${JSONObject.quote(text)});else e.value=${JSONObject.quote(text)};
e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));
if($submit){
var k={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true};
e.dispatchEvent(new KeyboardEvent('keydown',k));e.dispatchEvent(new KeyboardEvent('keypress',k));e.dispatchEvent(new KeyboardEvent('keyup',k));
if(e.form){if(e.form.requestSubmit)e.form.requestSubmit();else e.form.submit();}
}
return true})()"""
        if (js(v, script) != "true") throw IllegalStateException("there is no field [$n] on the page any more: read it again")
        settle(before, navigation = false)
        read()
    } }

    /**
     * A web search in the browser, for when the plain one gets a captcha: DuckDuckGo's page, else Bing's.
     * The results as numbered lines (title, link, snippet), like [Gateway.search].
     */
    suspend fun search(query: String): String = withContext(Dispatchers.Main) {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        for ((url, script) in listOf("https://duckduckgo.com/?q=$q&ia=web" to DDG_RESULTS, "https://www.bing.com/search?q=$q" to BING_RESULTS)) {
            try {
                open(url)
            } catch (_: Exception) {
                continue
            }
            repeat(4) { // results may come in after the page settles
                val out = js(view(), script).unquote()
                if (out.isNotBlank() && out != "null") return@withContext out
                delay(700)
            }
        }
        throw GatewayError("the search engines asked for a captcha; try again in a minute")
    }

    /** The live view's window, while it's open (screenshots are copied from it). */
    var window: android.view.Window? = null

    /**
     * The visible part of the page, as a JPEG data URL for the vision model (and the card). A WebView off
     * screen paints nothing, so this opens the live view for a moment and copies it from the screen.
     */
    suspend fun screenshot(): String = withContext(Dispatchers.Main) {
        val v = web ?: throw IllegalStateException("no page is open")
        val opened = !shown
        shown = true
        try {
            // In the live view's own window, not just any: the copy is taken from that window's surface.
            withTimeoutOrNull(5_000) { while (!(v.isAttachedToWindow && v.rootView === window?.decorView && v.width > 0 && v.height > 0)) delay(100) }
                ?: throw IllegalStateException("a screenshot needs the app on screen")
            delay(900) // the page's first frames
            // A window just shown may not have its surface yet ("Window doesn't have a backing surface!"): wait for it.
            var tries = 0
            while (true) {
                try {
                    return@withContext capture(v, window ?: throw IllegalStateException("a screenshot needs the app on screen"))
                } catch (e: IllegalArgumentException) {
                    if (++tries >= 15) throw IllegalStateException("the page didn't come on screen; try again")
                    delay(200)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            throw IllegalStateException()
        } finally {
            if (opened) shown = false
        }
    }

    private suspend fun capture(v: WebView, w: android.view.Window): String {
        val at = IntArray(2)
        v.getLocationInWindow(at)
        val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        val ok = suspendCancellableCoroutine { cont ->
            android.view.PixelCopy.request(
                w, android.graphics.Rect(at[0], at[1], at[0] + v.width, at[1] + v.height), bitmap,
                { cont.resume(it == android.view.PixelCopy.SUCCESS) }, android.os.Handler(android.os.Looper.getMainLooper()),
            )
        }
        if (!ok) throw IllegalStateException("couldn't copy the page from the screen")
        val scaled = Bitmap.createScaledBitmap(bitmap, v.width * 720 / maxOf(v.width, 1), v.height * 720 / maxOf(v.width, 1), true)
        val out = ByteArrayOutputStream()
        withContext(Dispatchers.Default) { scaled.compress(Bitmap.CompressFormat.JPEG, 80, out) }
        return "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }

    /** A page read: [errors] are what went wrong on the model's own page since it was last read. */
    class Page(val url: String, val title: String, val text: String, val check: Boolean, val errors: List<String> = emptyList(), val notes: List<String> = emptyList())

    /**
     * Waits for the page to load and its text to stop changing (scripts filling it in). A browser check
     * ("Just a moment…") usually passes by itself within seconds; it gets longer to.
     */
    private suspend fun settle(loadsBefore: Int, navigation: Boolean = true) {
        val v = view()
        // A click may or may not navigate: give it a moment to start.
        withTimeoutOrNull(if (navigation) 20_000 else 1_500) { while (loads == loadsBefore) delay(200) }
        withTimeoutOrNull(25_000) {
            var last = -1
            var steady = 0
            while (steady < 2) {
                delay(600)
                val state = JSONObject(js(v, "JSON.stringify({r:document.readyState,n:(document.body&&document.body.innerText||'').length,c:$CHECK.test(document.title)})").unquote())
                val n = state.optInt("n")
                steady = if (state.optString("r") == "complete" && n == last && !state.optBoolean("c")) steady + 1 else 0
                last = n
            }
        }
    }

    private suspend fun read(): Page {
        val v = view()
        val j = JSONObject(js(v, extract(next)).unquote())
        next = maxOf(next, j.optInt("last", next))
        val els = j.optJSONArray("els") ?: JSONArray()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val n = e.getInt("n")
            elements.remove(n)
            elements[n] = Element(e.optString("k"), e.optString("l"), e.optString("h").takeIf { it.isNotBlank() })
        }
        while (elements.size > 5000) elements.remove(elements.keys.first())
        url = j.optString("url")
        title = j.optString("title")
        val found = errors.toList().also { errors.clear() }
        val did = notes.toList().also { notes.clear() }
        return Page(url, title, j.optString("text"), j.optBoolean("check"), found, did)
    }

    private suspend fun js(v: WebView, script: String): String = suspendCancellableCoroutine { cont ->
        v.evaluateJavascript(script) { cont.resume(it ?: "null") }
    }

    /** evaluateJavascript gives results as JSON: a string comes back quoted. */
    private fun String.unquote(): String = if (startsWith("\"")) JSONArray("[$this]").getString(0) else this

    private const val CHECK = "/just a moment|attention required|verify you are human|checking your browser|un instant/i"

    /**
     * The page as text for the model: the main content when it has some (the biggest `<main>`, else the
     * biggest `<article>`: a feed's first article is one post), else the page without its menus, header, footer and blocks that are nearly all links. Links, buttons and
     * fields get [numbers]; in the left-out parts only the fields do (a shop's search box sits in its header).
     * The numbers count on from [base], through every page read; an element keeps its number when the page is
     * read again.
     */
    private fun extract(base: Int) = """(function(){
var SKIP='script,style,noscript,svg,template,iframe,canvas';
var CHROME='nav,header,footer,aside,[role=navigation],[role=banner],[role=contentinfo],[role=menu],[role=menubar],[aria-hidden=true],dialog:not([open])';
var n=$base,out=[],els=[];
function vis(e){var s=getComputedStyle(e);if(s.display==='none'||s.visibility==='hidden')return false;var r=e.getBoundingClientRect();return r.width>0||r.height>0||s.display==='contents'}
function dense(e){if(e.querySelector('main,[role=main]'))return false;var t=(e.innerText||'').length;if(t<300)return false;var a=e.querySelectorAll('a'),l=0;if(a.length<15)return false;a.forEach(function(x){l+=(x.innerText||'').length});return l/t>0.75}
function label(e){return((e.innerText||e.value||e.getAttribute('aria-label')||e.title||e.placeholder||e.alt||'')+'').replace(/\s+/g,' ').trim().slice(0,80)}
function where(h){try{var u=new URL(h),p=decodeURIComponent(u.pathname+u.search);if(p.length>70)p=p.slice(0,40)+'…'+p.slice(-28);return(u.host===location.host?'':u.host)+p}catch(e){return h.slice(0,70)}}
function number(c,kind){var k=+c.getAttribute('data-llama');if(!k){k=++n;c.setAttribute('data-llama',k)}els.push({n:k,k:kind,l:label(c),h:c.tagName==='A'?c.href:''});return k}
function field(c){var t=c.tagName==='SELECT'?'choice':c.tagName==='TEXTAREA'?'text box':(c.type||'text')+' field';
 if(c.type==='submit'||c.type==='button'){out.push(' ['+number(c,'button')+': '+label(c)+'] ');return}
 var k=number(c,'field');var d=c.placeholder||c.getAttribute('aria-label')||c.name||'';
 var v=c.tagName==='SELECT'?(c.options[c.selectedIndex]||{}).text:(c.type==='checkbox'||c.type==='radio')?(c.checked?'ticked':'not ticked'):c.value;
 out.push(' ['+k+': '+t+(d?' “'+d+'”':'')+(v?' = '+v:'')+'] ')}
function biggest(sel){var b=null,m=0;document.querySelectorAll(sel).forEach(function(e){var l=(e.innerText||'').trim().length;if(l>m){m=l;b=e}});return m>400?b:null}
var root=biggest('main,[role=main]')||biggest('article')||document.body;
function walk(e,chrome){
 for(var c=e.firstChild;c;c=c.nextSibling){
  if(c.nodeType===3){if(!chrome){var t=c.textContent.replace(/\s+/g,' ');if(t.trim())out.push(t)}continue}
  if(c.nodeType!==1||c.matches(SKIP)||!vis(c))continue;
  var tag=c.tagName;
  if(/^(INPUT|SELECT|TEXTAREA)$/.test(tag)){if(c.type!=='hidden')field(c);continue}
  var ch=chrome||(root===document.body&&(c.matches(CHROME)||dense(c)));
  if(ch){walk(c,true);continue}
  var block=/^(P|DIV|LI|H[1-6]|TR|SECTION|ARTICLE|UL|OL|TABLE|BR|DD|DT|FORM|FIGURE|BLOCKQUOTE|PRE)$/.test(tag);
  if(block)out.push('\n');
  if(/^H[1-6]$/.test(tag))out.push('#'.repeat(+tag[1])+' ');
  if(tag==='IMG'&&c.alt)out.push('[image: '+c.alt.trim()+'] ');
  // A link with no text of its own (an icon, a card's cover) shows where it goes, so its number means something.
  if(tag==='A'&&c.href&&/^https?:/.test(c.href)){var k=number(c,'link');out.push('['+k+((c.innerText||'').trim()?'':': '+(c.getAttribute('aria-label')||where(c.href)))+'] ')}
  else if(tag==='BUTTON'||c.getAttribute('role')==='button'){
   // A button with no name (an icon) is left out: nothing says what it does.
   if(!(c.innerText||'').trim()){var l=label(c);if(l)out.push(' ['+number(c,'button')+': '+l+'] ');continue}
   out.push('['+number(c,'button')+': ');walk(c,false);out.push('] ');continue}
  walk(c,false);
  if(block)out.push('\n');
  if(tag==='TD'||tag==='TH')out.push(' | ');
 }
}
if(root!==document.body){
 // The main part leaves out the header, where shops keep their search box: list the fields out there first.
 document.querySelectorAll('input,select,textarea').forEach(function(c){
  if(root.contains(c)||c.type==='hidden'||c.type==='submit'||c.type==='button'||!vis(c))return;
  field(c);out.push('\n');
 });
 out.push('\n');
}
walk(root,false);
var text=out.join('').replace(/[ \t ]+/g,' ').replace(/ *\n */g,'\n').replace(/\n{3,}/g,'\n\n').trim();
return JSON.stringify({url:location.href,title:document.title,text:text,els:els,last:n,check:$CHECK.test(document.title)});
})()"""
}

/** DuckDuckGo's results page: the top results as "1. title / link / snippet". */
private const val DDG_RESULTS = """(function(){var o=[];
document.querySelectorAll('article[data-testid="result"]').forEach(function(a){
 var l=a.querySelector('a[data-testid="result-title-a"]');if(!l||o.length>=6)return;
 var s=a.querySelector('[data-result="snippet"]');
 o.push((o.length+1)+'. '+l.innerText.trim()+'\n   '+l.href+'\n   '+(s?s.innerText.replace(/\s+/g,' ').trim():''));
});return o.join('\n');})()"""

/** Bing's results page, with its redirect links turned back into the sites' own. */
private const val BING_RESULTS = """(function(){var o=[];
document.querySelectorAll('li.b_algo').forEach(function(a){
 var l=a.querySelector('h2 a');if(!l||o.length>=6)return;
 var h=l.href,m=h.match(/[?&]u=a1([^&]+)/);
 if(m){try{h=atob(decodeURIComponent(m[1]).replace(/-/g,'+').replace(/_/g,'/'));}catch(e){}}
 var s=a.querySelector('.b_caption p')||a.querySelector('p');
 o.push((o.length+1)+'. '+l.innerText.trim()+'\n   '+h+'\n   '+(s?s.innerText.replace(/\s+/g,' ').trim():''));
});return o.join('\n');})()"""
