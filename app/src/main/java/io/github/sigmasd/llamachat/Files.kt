package io.github.sigmasd.llamachat

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A file the model keeps, by its path in the app's storage ("notes/fajr.md", "fajr/index.html"). */
data class StoredFile(val path: String, val size: Long, val updated: Long) {
    val page get() = path.endsWith(".html", ignoreCase = true) || path.endsWith(".htm", ignoreCase = true)
}

/**
 * The model's storage: files that last between chats and scheduled runs (notes, data, web pages), in a
 * folder of the app's own. The browser serves them at [BASE], so a page's relative links load its other
 * files, and pages read and write them through `window.llamachat` ([Bridge]).
 */
object Files {
    private lateinit var root: File
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())

    /** For the Files screen: newest first. */
    val list = mutableStateListOf<StoredFile>()

    /** An address no site has (Android keeps it for apps' own content). */
    const val HOST = "appassets.androidplatform.net"
    const val BASE = "https://$HOST/files/"

    /** What one write may hold: a page, a year of daily lines, a data file. */
    const val MAX = 1_000_000

    fun init(context: Context) {
        app = context.applicationContext
        root = File(context.filesDir, "files").apply { mkdirs() }
        migrateNotes(context)
        // Files of chats that are gone: a share sheet the app was stopped in (it couldn't clean up), or a chat
        // deleted before this. At start no sheet is open yet, so any folder not in the history is one of those.
        val kept = History.chats.map { it.id }.toSet()
        File(root, CHATS).listFiles()?.filter { it.name !in kept }?.forEach { runCatching { it.deleteRecursively() } }
        refresh()
    }

    /** The notes of before files: each becomes notes/<name>.txt (the old file is kept aside). */
    private fun migrateNotes(context: Context) {
        val old = File(context.filesDir, "notes.json")
        if (!old.exists()) return
        try {
            val a = JSONArray(old.readText())
            for (i in 0 until a.length()) {
                val n = a.getJSONObject(i)
                val f = File(root, "notes/" + n.getString("name").replace('/', '-').replace(Regex("[#?\\\\]"), "").trim() + ".txt")
                f.parentFile?.mkdirs()
                if (!f.exists()) f.writeText(n.getString("text"))
                n.optLong("updated").takeIf { it > 0 }?.let { f.setLastModified(it) }
            }
            old.renameTo(File(context.filesDir, "notes.json.old"))
        } catch (_: Exception) {
        }
    }

    /** A path made safe: inside the storage, no "..", no leading slash, no characters that break an address. */
    fun clean(path: String): String {
        val p = path.trim().replace('\\', '/').removePrefix(BASE).removePrefix("/").removePrefix("files/")
            .replace(Regex("[#?]"), "-").split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." }
        if (p.isEmpty()) throw IllegalStateException("the file needs a path, like notes/list.md")
        if (p.any { it == ".." }) throw IllegalStateException("“..” isn't allowed in a path")
        return p.joinToString("/").take(200)
    }

    private fun file(path: String) = File(root, clean(path))

    /** Where a file or folder is on disk (for artifacts, which copy a page's folder). */
    fun local(path: String) = file(path)

    fun exists(path: String) = runCatching { file(path).isFile }.getOrDefault(false)

    fun text(path: String): String? = runCatching { file(path).takeIf { it.isFile }?.readText() }.getOrNull()

    /** Writes [text] as the file at [path], replacing it. */
    fun write(path: String, text: String): StoredFile {
        val f = file(path)
        if (f.isDirectory) throw IllegalStateException("“${clean(path)}” is a folder")
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(text.take(MAX))
        if (!tmp.renameTo(f)) throw IllegalStateException("couldn't save the file")
        refresh()
        return StoredFile(clean(path), f.length(), f.lastModified())
    }

    /** Writes [bytes] as the file at [path] (an email's attachment), replacing it. */
    fun writeBytes(path: String, bytes: ByteArray): StoredFile {
        val f = file(path)
        if (f.isDirectory) throw IllegalStateException("“${clean(path)}” is a folder")
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        refresh()
        return StoredFile(clean(path), f.length(), f.lastModified())
    }

    /** Replaces the one place [find] is in the file. */
    fun edit(path: String, find: String, replace: String): StoredFile {
        val text = text(path) ?: throw IllegalStateException("there is no file “${clean(path)}”" + others())
        if (find.isEmpty()) throw IllegalStateException("find is empty")
        var count = 0
        var at = text.indexOf(find)
        while (at >= 0 && count < 2) { count++; at = text.indexOf(find, at + 1) }
        if (count == 0) throw IllegalStateException("the file doesn't contain that text exactly: read it and copy the text to change")
        if (count > 1) throw IllegalStateException("that text is in the file more than once: give more of it around the part to change")
        return write(path, text.replaceFirst(find, replace))
    }

    /** Deletes a file, or a folder with all it holds. */
    fun delete(path: String): Boolean {
        val f = file(path)
        if (!f.exists()) return false
        f.deleteRecursively()
        // Folders left empty go too.
        var dir = f.parentFile
        while (dir != null && dir != root && dir.list()?.isEmpty() == true) {
            dir.delete()
            dir = dir.parentFile
        }
        refresh()
        return true
    }

    /** The address a page is opened at in the browser. */
    fun url(path: String) = BASE + clean(path).split('/').joinToString("/") { android.net.Uri.encode(it) }

    /** The path of a file's address, or null for any other address. */
    fun pathOf(url: String): String? =
        if (url.startsWith(BASE)) android.net.Uri.decode(url.removePrefix(BASE).substringBefore('?').substringBefore('#')) else null

    private fun others() = all().takeIf { it.isNotEmpty() }?.let { ". The files are: " + it.take(30).joinToString(", ") { f -> f.path } } ?: ". There are no files yet."

    /** The model's files, without the chats' own ([CHATS]). */
    private fun all(): List<StoredFile> = walk().filter { !it.path.startsWith("$CHATS/") }

    private fun walk(): List<StoredFile> =
        root.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }
            .map { StoredFile(it.relativeTo(root).invariantSeparatorsPath, it.length(), it.lastModified()) }
            .sortedByDescending { it.updated }.toList()

    /**
     * Files shared into a chat live in .chats/<chat id>/: the model reads them like its own, but they stay off
     * the Files screen and go when the chat is deleted (or a share sheet closes without being kept).
     */
    const val CHATS = ".chats"

    /** The most one shared file may be. */
    const val MAX_SHARED = 20_000_000

    /** Saves a file shared into chat [chat], and unpacks it next to it if it's a zip. Returns what the model is told. */
    fun saveShared(chat: String, name: String, bytes: ByteArray): String {
        val safe = name.replace('/', '-').replace(Regex("[#?\\\\]"), "-").trim().ifEmpty { "file" }.take(100)
        val path = clean("$CHATS/$chat/$safe")
        val f = file(path)
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        val saved = "$path (${size(bytes.size.toLong())})"
        if (!isZip(bytes)) return "saved as $saved" + if (binary(f)) ", not text: it can't be read here" else ""
        val folder = path.substringBeforeLast('.').takeIf { it != path && !it.endsWith("/") } ?: "$path-unpacked"
        return try {
            val entries = unzip(bytes)
            // A zip of one folder (tea-timer/SKILL.md, as Export makes) unpacks its contents, not a folder in a folder.
            val top = entries.keys.map { it.substringBefore('/', "") }.distinct().singleOrNull()?.takeIf { it.isNotEmpty() }
            var shared: JSONObject? = null
            val paths = entries.mapNotNull { (p, b) ->
                val rel = clean(if (top != null) p.removePrefix("$top/") else p)
                // An artifact shared from Llama Chat: what it says goes to the model, not into the files.
                if (rel == Artifacts.SHARED_INFO) {
                    shared = runCatching { JSONObject(b.decodeToString()) }.getOrNull()
                    return@mapNotNull null
                }
                val out = file("$folder/$rel")
                out.parentFile?.mkdirs()
                out.writeBytes(b)
                "$folder/$rel"
            }
            "saved as $saved and unpacked: " + paths.take(40).joinToString(", ") + (if (paths.size > 40) ", …" else "") +
                (shared?.let { s ->
                    val same = Artifacts.list.filter { it.name.equals(s.optString("name").trim(), true) }.map { it.id }
                    "\n" + sharedArtifactNote(folder, s, same)
                } ?: "")
        } catch (e: Exception) {
            "saved as $saved (couldn't unpack it: ${e.message})"
        }
    }

    /** Deletes the files shared into chat [chat]. */
    fun deleteChat(chat: String) {
        runCatching { File(root, "$CHATS/$chat").deleteRecursively() }
    }

    fun isZip(bytes: ByteArray) = bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

    /** A zip's files by path (folders and macOS's extra files left out), within limits a phone can take. */
    fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            var total = 0L
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory || e.name.startsWith("__MACOSX/")) continue
                val b = zip.readBytes()
                total += b.size
                if (total > 20_000_000 || out.size >= 200) throw IllegalStateException("the zip is too big (over 20 MB or 200 files unpacked)")
                out[e.name.replace('\\', '/').trimStart('/')] = b
            }
        }
        return out
    }

    /** Not text: a NUL byte in its start. */
    private fun binary(f: File) = runCatching { f.inputStream().use { s -> val b = ByteArray(8192); val n = s.read(b); (0 until maxOf(n, 0)).any { b[it] == 0.toByte() } } }.getOrDefault(false)

    fun refresh() {
        val now = all()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            list.clear(); list.addAll(now)
        } else {
            main.post { list.clear(); list.addAll(now) }
        }
    }

    /** What read_file returns: the list of files, a part of one, or its lines that contain [find]. */
    fun read(asked: String, find: String, offset: Int): String {
        // ".", "/" or "./": the whole storage.
        val path = if (asked.replace(Regex("[./\\s]"), "").isEmpty()) "" else asked
        if (path.isBlank() || path.trim().trimEnd('/').let { p -> runCatching { file(p).isDirectory }.getOrDefault(false) }) {
            val under = path.trim().trimEnd('/').takeIf { it.isNotEmpty() }?.let { clean(it) + "/" } ?: ""
            val files = (if (under.startsWith("$CHATS/")) walk() else all()).filter { it.path.startsWith(under) }.sortedBy { it.path }
            return if (files.isEmpty()) "There are no files" + (if (under.isEmpty()) " yet." else " in $under.")
            else files.joinToString("\n") { "- ${it.path} (${size(it.size)})" }
        }
        runCatching { file(path) }.getOrNull()?.takeIf { it.isFile && binary(it) }?.let {
            return "“${clean(path)}” isn't text (${size(it.length())}): it can't be read here."
        }
        val text = text(path) ?: throw IllegalStateException("there is no file “${clean(path)}”" + others())
        if (find.isNotBlank()) {
            val lines = text.lines().withIndex().filter { it.value.contains(find.trim(), ignoreCase = true) }
            return if (lines.isEmpty()) "No line of ${clean(path)} contains “$find”." else lines.take(200).joinToString("\n") { "${it.index + 1}: ${it.value}" }
        }
        val from = offset.coerceIn(0, text.length)
        val to = minOf(from + PART, text.length)
        return text.substring(from, to) + when {
            to < text.length -> "\n[Characters $from-$to of ${text.length}. To read on: read_file with offset $to, or find the lines you need.]"
            else -> ""
        }
    }

    private const val PART = 12_000

    fun size(n: Long) = when {
        n >= 1_000_000 -> "%.1f MB".format(n / 1e6)
        n >= 1000 -> "${n / 1000} KB"
        else -> "$n bytes"
    }

    /** The browser's answer for a file's address (404 for one that isn't there). */
    fun serve(url: String): WebResourceResponse? {
        val path = pathOf(url) ?: return null
        val f = runCatching { file(path) }.getOrNull()?.let { if (it.isDirectory) File(it, "index.html") else it }
        if (f == null || !f.isFile) return WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, "Not found".byteInputStream())
        return response(f, mime(f))
    }

    /** A file as the browser's answer; a page gets [SHIM] first, so its scripts find `window.llamachat`. */
    fun response(f: File, mime: String): WebResourceResponse {
        val headers = mapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to "*")
        if (mime != "text/html") return WebResourceResponse(mime, "utf-8", 200, "OK", headers, f.inputStream())
        val html = f.readText()
        // After <head> (or <html>, or the doctype): a script before the doctype would put the page in quirks mode.
        val at = Regex("(?i)<head\\b[^>]*>|<html\\b[^>]*>|<!doctype[^>]*>").find(html)?.range?.last?.plus(1) ?: 0
        val page = html.substring(0, at) + "<script>$SHIM</script>" + html.substring(at)
        return WebResourceResponse(mime, "utf-8", 200, "OK", headers, page.byteInputStream())
    }

    fun mime(f: File): String = when (val ext = f.extension.lowercase()) {
        "html", "htm" -> "text/html"
        "js", "mjs" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        "svg" -> "image/svg+xml"
        "md", "txt", "csv" -> "text/plain"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /**
     * `window.llamachat` for the model's pages, over the app's [Bridge] (`llamachatNative`): the files, `ask`
     * and `tool`, which answer with a Promise (a bridge call can't wait), and `notify`. The web's
     * Notification, which WebView doesn't have, shows through `notify`.
     */
    private const val SHIM = """(function(){var n=window.llamachatNative;if(!n||window.llamachat)return;
var waiting={},next=0,wakeFn=null;
window.__llamachatAnswer=function(id,text,error){var w=waiting[id];if(!w)return;delete waiting[id];if(error!=null)w[1](new Error(error));else w[0](text)};
var call=function(f){return new Promise(function(ok,fail){var id='a'+(next++);waiting[id]=[ok,fail];f(id)})};
var wake=function(d,t){return call(function(id){n.wake(id,d,String(t))}).then(function(x){return x==='true'})};
var json=function(s,d){try{return JSON.parse(s)}catch(_){return d}};
var blob=function(b){return new Promise(function(ok,fail){var r=new FileReader();r.onload=function(){ok(r.result)};r.onerror=function(){fail(r.error)};r.readAsDataURL(b)})};
var picture=function(x){if(x==null)return Promise.reject(new Error('llamachat.ask: an image is missing'));
if(typeof x==='string'){if(/^data:/i.test(x))return Promise.resolve(x);var url=new URL(x,location.href).href;
return fetch(url).then(function(r){if(!r.ok)throw 0;return r.blob()}).then(blob,function(){return url})}
if(x instanceof Blob)return blob(x);if(typeof x.toDataURL==='function')return Promise.resolve(x.toDataURL('image/jpeg',0.9));
var w=x.naturalWidth||x.videoWidth||x.width,h=x.naturalHeight||x.videoHeight||x.height;
if(w&&h){try{var c=document.createElement('canvas');c.width=w;c.height=h;c.getContext('2d').drawImage(x,0,0,w,h);return Promise.resolve(c.toDataURL('image/jpeg',0.9))}
catch(e){if(x.src)return picture(x.src);return Promise.reject(e)}}
return Promise.reject(new Error('llamachat.ask: not an image (give a data URL, a URL, a Blob or File, a canvas, an <img> or a <video>)'))};
window.__llamachatWake=function(){var tries=0;(function go(){if(!wakeFn){if(++tries<30)return setTimeout(go,100);return n.woke(false,'The page has no llamachat.onWake(…)')}
Promise.resolve().then(function(){return wakeFn()}).then(function(r){n.woke(true,r==null?'':String(r))},function(e){n.woke(false,String(e&&e.message||e))})})()};
window.llamachat={read:function(p){return n.read(String(p))},write:function(p,t){return n.write(String(p),String(t))},
list:function(){return n.list()},remove:function(p){return n.remove(String(p))},
ask:function(prompt,o){o=o||{};var l=[].concat(o.images||[],o.image!=null?[o.image]:[]);return Promise.all(l.map(picture)).then(function(u){return call(function(id){n.ask(id,String(prompt),String(o.system||''),JSON.stringify(u),!!o.local)})})},
model:function(o){return call(function(id){n.model(id,!!(o&&o.local))}).then(function(x){return json(x,null)})},
tool:function(name,args){return new Promise(function(ok,fail){var id='a'+(next++);waiting[id]=[ok,fail];n.tool(id,String(name),JSON.stringify(args||{}))})},
notify:function(title,text){return n.notify(String(title==null?'':title),String(text==null?'':text))},
unlock:function(reason){return call(function(id){n.unlock(id,String(reason==null?'':reason))}).then(function(x){return x==='true'})},
hidden:n.hidden(),onWake:function(f){wakeFn=f},
wake:{daily:function(t){return wake('',t)},weekly:function(d,t){return wake(String(d),t)},status:function(){return json(n.wakeStatus(),null)}},
reminders:{list:function(){return json(n.reminders(),[])},
replace:function(l){var r=(l||[]).map(function(x){return{at:x.at instanceof Date?x.at.getTime():x.at,text:String(x.text==null?'':x.text),ring:!!(x.ring||x.alarm)}});
return call(function(id){n.setReminders(id,JSON.stringify(r))}).then(Number)}}};
if(!window.Notification){var N=function(title,o){o=o||{};n.notify(String(title),String(o.body||''))};N.permission='granted';
N.requestPermission=function(cb){if(cb)cb('granted');return Promise.resolve('granted')};window.Notification=N}
if(!window.speechSynthesis&&n.speak){
var fire=function(o,l,e,x){var ev={type:e,utterance:o,error:x,charIndex:0,elapsedTime:0,target:o};if(typeof o['on'+e]==='function')try{o['on'+e](ev)}catch(_){}
(l[e]||[]).slice().forEach(function(f){try{f.call(o,ev)}catch(_){}})};
var on=function(l){return{addEventListener:function(e,f){(l[e]=l[e]||[]).push(f)},removeEventListener:function(e,f){var a=l[e];if(a&&a.indexOf(f)>=0)a.splice(a.indexOf(f),1)}}};
var U=function(t){this.text=t==null?'':String(t);this.lang='';this.voice=null;this.rate=1;this.pitch=1;this.volume=1;this._l={}};
U.prototype.addEventListener=function(e,f){(this._l[e]=this._l[e]||[]).push(f)};
U.prototype.removeEventListener=function(e,f){var a=this._l[e];if(a&&a.indexOf(f)>=0)a.splice(a.indexOf(f),1)};
var talks={},voices=[],sl={},S=on(sl);
S.speaking=false;S.pending=false;S.paused=false;S.onvoiceschanged=null;
S.getVoices=function(){return voices.slice()};
S.speak=function(u){var id='s'+(next++);talks[id]=u;S.pending=true;n.speak(id,String(u.text),String((u.voice&&u.voice.lang)||u.lang||''),+u.rate||1,+u.pitch||1)};
S.cancel=function(){n.stopSpeaking()};S.pause=function(){};S.resume=function(){};
window.__llamachatSpeech=function(id,e,x){var u=talks[id];if(!u)return;if(e==='start')S.speaking=true;else{delete talks[id];S.pending=S.speaking=Object.keys(talks).length>0}fire(u,u._l,e,x)};
var tries=0,load=function(){var v=[];try{v=JSON.parse(n.voices())}catch(_){}
if(!v.length){if(++tries<40)setTimeout(load,250);return}
voices=v.map(function(x,i){return{name:x.name,lang:x.lang,voiceURI:x.name,localService:true,'default':i===0}});fire(S,sl,'voiceschanged')};load();
window.speechSynthesis=S;window.SpeechSynthesisUtterance=U}
})();"""

    /**
     * `llamachatNative` in a WebView showing the model's pages (the browser, an artifact): read, write, list
     * and delete the files, so a page keeps its data (a tracker, a list it edits), and ask the model. Only
     * while [allowed]: other sites get nothing from it.
     */
    class Bridge(
        private val allowed: () -> Boolean,
        private val host: Host? = null,
        /** The artifact the page is (its own reminders and wake), or null for a page of the model's files. */
        private val page: String? = null,
        /** Running hidden on its schedule ([PageRuns]): nobody is there to ask, or to hear it. */
        private val hidden: Boolean = false,
    ) {
        init {
            Speech.warm(app)
        }

        /** What only a page the user opened (an artifact) can do: ask the user, and show notifications. */
        interface Host {
            /** The user's OK for [call]: the context to run it with, or null for no. */
            suspend fun ask(call: ToolCall): android.content.Context?

            fun notify(title: String, text: String)

            /** The user's OK for the page to wake on [days] (none: every day) at [hour]:[minute]; true once it's on. */
            suspend fun wake(days: Set<Int>, hour: Int, minute: Int): Boolean
        }

        companion object {
            /** The browser is on one of the model's pages (set by the browser as pages load). */
            @Volatile
            var onPage = false
        }

        /** The page got something from a tool kept for local models: only they answer it from then on. */
        @Volatile
        private var keptLocal = false

        /** Where answers to [ask] go. */
        var web: android.webkit.WebView? = null
        private val scope = kotlinx.coroutines.MainScope()

        private fun <T> guard(f: () -> T): T? = if (allowed()) runCatching(f).getOrNull() else null

        @JavascriptInterface
        fun read(path: String): String? = guard { text(path) }

        @JavascriptInterface
        fun write(path: String, text: String): Boolean = guard {
            Files.write(path, text)
            page?.let { Artifacts.wrote(it, path) }
            true
        } ?: false

        @JavascriptInterface
        fun list(): String = guard { JSONArray(all().map { JSONObject().put("path", it.path).put("size", it.size).put("updated", it.updated) }).toString() } ?: "[]"

        @JavascriptInterface
        fun remove(path: String): Boolean = guard { delete(path) } ?: false

        /**
         * Asks the model (without thinking, for speed); the answer goes to the page's Promise for [id]. [images] is a
         * JSON list of data URLs (the shim reads Blobs, canvases and the like into them), or web addresses the page
         * couldn't fetch itself; each is scaled down like an attached picture. [local]: only a local model answers
         * ([Local.pick]), as always once the page got something from a tool kept for local models.
         */
        @JavascriptInterface
        fun ask(id: String, prompt: String, system: String, images: String, local: Boolean) {
            if (!allowed()) return answer(id, null, "not allowed here")
            if (hidden) return answer(id, null, HIDDEN)
            scope.launch {
                try {
                    val list = JSONArray(images.ifBlank { "[]" })
                    val pictures = (0 until list.length()).map { Attach.picture(list.getString(it)) }
                    val to = answering(local)
                    val note = if (Local.of(to)) "\n\n" + Local.PRIVATE else ""
                    val b = StringBuilder()
                    Gateway.stream(system.ifBlank { ASK_SYSTEM } + note, listOf(Msg(Role.User, prompt, pictures)), quick = true, oneShot = true, to = to)
                        .collect { if (it is Event.Text) it.content?.let(b::append) }
                    answer(id, b.toString().trim(), null)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    answer(id, null, e.message ?: e.toString())
                }
            }
        }

        /** The model a page's [ask] goes to now, and its server. */
        private suspend fun answering(local: Boolean) = Local.forPages(only = local || keptLocal)

        /**
         * Which model [ask] would go to now, for the page to show: its name, its id and whether it's local, as JSON;
         * "null" when there is none. Never its server: pages can reach the web.
         */
        @JavascriptInterface
        fun model(id: String, local: Boolean) {
            if (!allowed()) return answer(id, null, "not allowed here")
            if (hidden) return answer(id, null, HIDDEN)
            scope.launch {
                val to = try {
                    answering(local)
                } catch (_: GatewayError) {
                    null
                }
                answer(id, to?.let { JSONObject().put("name", Local.name(it)).put("id", it.second).put("local", Local.of(it)).toString() } ?: "null", null)
            }
        }

        /** Runs one of the model's tools; the result's text goes to the page's Promise, or why it wasn't done. */
        @JavascriptInterface
        fun tool(id: String, name: String, args: String) {
            if (!allowed()) return answer(id, null, "not allowed here")
            if (hidden) return answer(id, null, HIDDEN)
            scope.launch {
                try {
                    val call = Tools.fromPage(name, args, host?.let { h -> h::ask })
                    if (call.state == ToolCall.State.Done && name in Prefs.current.toolsLocal) keptLocal = true
                    if (host == null && call.state == ToolCall.State.Declined) Browser.note("llamachat.tool(“$name”, $args): runs once the user opens the artifact (and confirms)")
                    if (call.state == ToolCall.State.Done) answer(id, call.result, null) else answer(id, null, call.result.removePrefix("Failed: "))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    answer(id, null, e.message ?: e.toString())
                }
            }
        }

        /**
         * A notification now. In the app's browser, only when the user has it open (they tapped the button);
         * while the model checks the page out of their sight, the model is only told about it.
         */
        @JavascriptInterface
        fun notify(title: String, text: String): Boolean {
            if (!allowed()) return false
            val h = host
            main.post {
                when {
                    hidden -> page?.let(Artifacts::get)?.let { a -> Artifacts.notify(a, title, text) }
                    h != null -> h.notify(title, text)
                    Browser.shown && Schedules.canNotify() -> Schedules.notify(
                        Schedules.CHANNEL_REMINDERS, (title + text + System.nanoTime()).hashCode(), title.ifBlank { "Llama Chat" }, text,
                        android.content.Intent(web?.context?.applicationContext ?: return@post, MainActivity::class.java),
                    )
                    else -> Browser.note("A notification: “$title: $text”")
                }
            }
            return true
        }

        /**
         * Android's fingerprint (or screen lock) prompt, for a page's lock: true once passed, false if cancelled.
         * Only with the user there: an artifact they opened, or the browser while they look at it.
         */
        @JavascriptInterface
        fun unlock(id: String, reason: String) {
            if (!allowed()) return answer(id, null, "not allowed here")
            if (hidden) return answer(id, null, HIDDEN)
            scope.launch {
                try {
                    val context = web?.context
                    val title = page?.let(Artifacts::get)?.name ?: "Llama Chat"
                    when {
                        context == null -> answer(id, null, "no page")
                        host == null && !Browser.shown -> {
                            Browser.note("llamachat.unlock(): shows the fingerprint prompt once the user opens the page")
                            answer(id, null, "The user isn't looking at the page")
                        }
                        else -> answer(id, Unlock.ask(context, title, reason).toString(), null)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    answer(id, null, e.message ?: e.toString())
                }
            }
        }

        private fun answer(id: String, text: String?, error: String?) {
            val js = "window.__llamachatAnswer(${JSONObject.quote(id)},${text?.let(JSONObject::quote) ?: "null"},${error?.let(JSONObject::quote) ?: "null"})"
            main.post { web?.evaluateJavascript(js, null) }
        }

        @JavascriptInterface
        fun voices(): String = guard { Speech.voices() } ?: "[]"

        @JavascriptInterface
        fun hidden(): Boolean = hidden

        /** Called by a page run hidden when its `llamachat.onWake` is done: whether it worked, and what it said. */
        var onWoke: ((Boolean, String) -> Unit)? = null

        /** How many reminders the page set in this run (null: none set). */
        @Volatile
        var set: Int? = null

        @JavascriptInterface
        fun woke(ok: Boolean, message: String) {
            onWoke?.invoke(ok, message)
        }

        /**
         * `llamachat.wake.weekly(day, time)` / `.daily(time)`: in the artifact, the user's OK (once); in the
         * chat's check, only noted; hidden, whether it's on.
         */
        @JavascriptInterface
        fun wake(id: String, days: String, time: String) {
            if (!allowed()) return answer(id, null, "not allowed here")
            val d = days.split(',', ' ').filter { it.isNotBlank() }.map { DAY_NAMES.indexOf(it.trim().take(3).lowercase()) + 1 }
            if (d.any { it == 0 }) return answer(id, null, "days are mon, tue, wed, thu, fri, sat, sun")
            val hm = time.split(':').mapNotNull { it.trim().toIntOrNull() }
            if (hm.size < 2 || hm[0] !in 0..23 || hm[1] !in 0..59) return answer(id, null, "give the time as HH:MM")
            scope.launch {
                val on = when {
                    host != null -> host.wake(d.toSet(), hm[0], hm[1])
                    page != null -> Schedules.wakeOf(page)?.enabled == true
                    else -> true.also { Browser.note("llamachat.wake(${days.ifBlank { "every day" }} at $time): in the artifact, it asks the user once, then wakes the page hidden at that time") }
                }
                answer(id, on.toString(), null)
            }
        }

        /** The page's wake: `{on, days, time, lastRun}`, or null when it has none. */
        @JavascriptInterface
        fun wakeStatus(): String = guard {
            val s = page?.let(Schedules::wakeOf) ?: return@guard "null"
            JSONObject().put("on", s.enabled).put("days", JSONArray(s.days.sorted().map { DAY_NAMES[it - 1] })).put("time", "%02d:%02d".format(s.hour, s.minute))
                .put("lastRun", s.lastRun).toString()
        } ?: "null"

        /** The page's own reminders, soonest first: `[{at: "YYYY-MM-DDTHH:MM", text, ring}]`. */
        @JavascriptInterface
        fun reminders(): String = guard {
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", java.util.Locale.ROOT)
            JSONArray(Schedules.reminders.filter { it.page == page && page != null }.sortedBy { it.at }.map { JSONObject().put("at", f.format(it.at)).put("text", it.text).put("ring", it.alarm) }).toString()
        } ?: "[]"

        /** `llamachat.reminders.replace(list)`: the page's reminders become [json]'s; answers how many were set. */
        @JavascriptInterface
        fun setReminders(id: String, json: String) {
            if (!allowed()) return answer(id, null, "not allowed here")
            val list = try {
                val a = JSONArray(json)
                if (a.length() > MAX_PAGE_REMINDERS) throw IllegalArgumentException("at most $MAX_PAGE_REMINDERS reminders: plan fewer days ahead")
                (0 until a.length()).map { i ->
                    val r = a.getJSONObject(i)
                    val at = time(r.opt("at")) ?: throw IllegalArgumentException("reminder ${i + 1}: “at” is a Date, a time in ms, or \"YYYY-MM-DDTHH:MM\"")
                    val text = r.optString("text").trim().ifEmpty { throw IllegalArgumentException("reminder ${i + 1} has no text") }
                    Triple(text.take(200), at, r.optBoolean("ring"))
                }
            } catch (e: Exception) {
                return answer(id, null, e.message ?: e.toString())
            }
            main.post {
                val p = page
                if (p == null) {
                    val f = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.ENGLISH)
                    val times = list.map { it.second }.sorted()
                    Browser.note("llamachat.reminders.replace: ${list.size} reminders" + (if (times.isEmpty()) "" else ", ${f.format(times.first())} to ${f.format(times.last())}") + ": set when the page runs as the user's artifact")
                    return@post answer(id, list.count { it.second > System.currentTimeMillis() }.toString(), null)
                }
                val n = Schedules.setPageReminders(p, Artifacts.get(p)?.name ?: "A page", list)
                set = n
                answer(id, n.toString(), null)
            }
        }

        /** A Date's time (ms), an ISO time with its zone, or a local "YYYY-MM-DDTHH:MM". */
        private fun time(v: Any?): Long? = when (v) {
            is Number -> v.toLong()
            is String -> runCatching { java.time.OffsetDateTime.parse(v.trim()).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching {
                    java.time.LocalDateTime.parse(v.trim().replace(' ', 'T').let { if (it.length == 16) "$it:00" else it }.take(19))
                        .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                }.getOrNull()
            else -> null
        }

        /** Says an utterance, telling the page when it starts and ends (its events). */
        @JavascriptInterface
        fun speak(id: String, text: String, lang: String, rate: Float, pitch: Float) {
            if (!allowed()) return
            fun tell(event: String, error: String? = null) {
                val js = "window.__llamachatSpeech(${JSONObject.quote(id)},${JSONObject.quote(event)},${error?.let(JSONObject::quote) ?: "null"})"
                main.post { web?.evaluateJavascript(js, null) }
            }
            // The model checking its page out of sight: nothing said aloud, but the page goes on as if it was.
            if (hidden || (host == null && !Browser.shown)) {
                Browser.note("speechSynthesis said “${text.take(80)}”: it speaks when the user has the page on screen")
                tell("start")
                tell("end")
                return
            }
            spoke = true
            Speech.speak(id, text, lang, rate, pitch) { event, error -> tell(event, error) }
        }

        @JavascriptInterface
        fun stopSpeaking() {
            if (allowed()) Speech.stop()
        }

        /** This page spoke: it's quiet once it's gone. */
        @Volatile
        private var spoke = false

        /** Stops the answers still coming, and its voice (the page is gone). */
        fun close() {
            scope.cancel()
            if (spoke) Speech.stop()
        }
    }
}

/** Why a page run hidden can't use the model or the tools. */
private const val HIDDEN = "Not while the page runs hidden: it can use its files, its reminders (llamachat.reminders) and llamachat.notify."

/** The most reminders one page keeps (Android allows an app about 500 alarms in all). */
private const val MAX_PAGE_REMINDERS = 300

/** What a page's `llamachat.ask` gets as instructions when it gives none. */
private const val ASK_SYSTEM = "You answer requests from a small app on the user's phone. Reply with exactly what the request asks for, with no introduction or comments."

/** What the model is told of an artifact shared from Llama Chat, unpacked in [folder]: how to install it. */
fun sharedArtifactNote(folder: String, info: JSONObject, sameName: List<String> = emptyList()): String {
    val name = info.optString("name").take(40)
    val icon = info.optString("icon").take(16)
    val page = folder.trimEnd('/') + "/" + info.optString("page").ifBlank { "index.html" }.trimStart('/')
    val color = info.optString("color").takeIf { Regex("#[0-9a-fA-F]{6}").matches(it) }
    return "It's an artifact shared from Llama Chat, “$name” $icon. To install it when the user asks, save it with save_artifact: " +
        "page $page, name “$name”, icon $icon" + (color?.let { ", color $it" } ?: "") + ". Don't change it first unless they ask." +
        when (sameName.size) {
            0 -> ""
            1 -> " The user already has an artifact called “$name” (id ${sameName[0]}): ask whether this updates it (save_artifact with update ${sameName[0]}: " +
                "a new version, keeping its data and home-screen icon) or is added beside it."
            else -> " The user already has artifacts called “$name” (ids ${sameName.joinToString()}): ask whether this updates one of them " +
                "(save_artifact with update and its id) or is added beside them."
        }
}
