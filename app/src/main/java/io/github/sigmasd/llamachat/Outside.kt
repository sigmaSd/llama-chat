package io.github.sigmasd.llamachat

import org.json.JSONObject
import java.io.File

/**
 * What a page from someone else is held to. It takes [root] for the whole storage, so a page written to keep
 * "water/log.json" still finds it, and nothing of the user's. [alias]: the folder it was made in, which is
 * [root] itself while it's only being looked at (its files aren't in a folder of that name yet).
 */
data class Limits(
    /** Its folder in the files; null for a lone page, which gets none. */
    val root: String?,
    val alias: String = "",
    /** A lone page's own path. */
    val page: String? = null,
    /** The websites it may contact ("api.open-meteo.com"). */
    val sites: Set<String> = emptySet(),
    /** The user lifted its limits: only its files stay where they are. */
    val trusted: Boolean = false,
    /** The clean copy of the user's own artifact, for the gallery ([Publish]): any website, but none of their data. */
    val demo: Boolean = false,
) {
    /** Where its [path] is in the files. */
    fun inside(path: String): String {
        val r = root ?: throw IllegalStateException("no files here")
        val p = cleanPath(path)
        val rel = if (alias.isEmpty()) p else if (p == alias) "" else p.removePrefix("$alias/")
        return if (rel.isEmpty()) r else cleanPath("$r/$rel")
    }

    /** The files' [path] as the page knows it. */
    fun outside(path: String): String = path.removePrefix("$root/").let { if (alias.isEmpty()) it else "$alias/$it" }

    /** Whether the file at [path] may be served to it. */
    fun serves(path: String): Boolean = runCatching { cleanPath(path) }.getOrNull()?.let { it == page || (root != null && it.startsWith("$root/")) } ?: false

    /** Whether it may send something to [url]. */
    fun lets(url: String): Boolean {
        if (trusted) return true
        val u = runCatching { java.net.URI(url.substringBefore('#').substringBefore('?')) }.getOrNull() ?: return false
        if (u.scheme?.lowercase() !in setOf("https", "wss") || u.rawUserInfo != null) return false
        val site = (u.rawAuthority ?: return false).lowercase().removeSuffix(":443")
        return site in sites || servers.any { site.endsWith(it.removePrefix("*")) }
    }

    /**
     * Where [sites] send their big files from, under names a page doesn't have: its request is sent on there, and the
     * browser, refusing that, says only where the page asked, so the user couldn't be asked about it either.
     */
    private val servers: List<String>
        get() = if ("huggingface.co" in sites) listOf("*.hf.co") else emptyList()

    /**
     * For all that is served to it, so its scripts, frames and workers reach [sites] and nothing else. The first
     * is what every WebView knows; the second (Chrome 2026) also stops what the first leaves out: WebRTC, and
     * connecting early to a site (preconnect), whose very name can carry something out.
     */
    val headers: Map<String, String>
        get() {
            if (trusted) return emptyMap()
            val web = sites.sorted()
            val ok = "'self' https://${Files.HOST}" + web.joinToString("") { " https://$it wss://$it" } + servers.joinToString("") { " https://$it" }
            return mapOf(
                "Content-Security-Policy" to "default-src $ok data: blob: 'unsafe-inline' 'unsafe-eval'; frame-src $ok data: blob:; " +
                    "object-src 'none'; base-uri 'self'; form-action $ok",
                "Connection-Allowlist" to "(response-origin \"https://${Files.HOST}/*\"" + web.joinToString("") { " \"https://$it/*\" \"wss://$it/*\"" } + servers.joinToString("") { " \"https://$it/*\"" } + ")",
                "X-DNS-Prefetch-Control" to "off",
            )
        }
}

/** A page from someone else about to be saved as an artifact: what its card says, and the websites the yes covers. */
class Install(val name: String, val update: Boolean, val fresh: Boolean, val sites: Set<String>) {
    val text: String
        get() {
            val web = if (sites.isEmpty()) "" else sites.sorted().joinToString(", ")
            if (!fresh) return "“$name” is from someone else, and now also wants to contact: $web"
            return (if (update) "Update “$name” with a version from someone else" else "Install “$name”, from someone else") + "\n\n" + reach
        }

    /** What it can and can't do once it's there. */
    val reach: String
        get() = "It sees only its own files, and asks before it uses your model, calendar, contacts, location, notifications or other tools." +
            "\n\n" + (if (sites.isEmpty()) "It can't contact any website." else "It can contact: ${sites.sorted().joinToString(", ")}")
}

/** Pages that came from outside (shared into a chat, attached to an email), and artifacts made of them. */
object Outside {
    /** Where each artifact from someone else keeps its files: from-others/<its id>/. */
    const val DIR = "from-others"

    /** Beside a shared artifact's unpacked folder: what its zip said of it, out of its page's reach. */
    const val INFO = ".${Artifacts.SHARED_INFO}"

    /** The folder of the outside page at [path] ("" for a lone page), or null when it's the user's own. */
    fun root(path: String): String? {
        val p = path.split('/')
        return when (p[0]) {
            Files.CHATS -> if (p.size > 3) p.take(3).joinToString("/") else ""
            DIR -> if (p.size > 2) p.take(2).joinToString("/") else ""
            // An email's attachment is mail/<id>/<file>.
            "mail" -> if (p.size > 2) "" else null
            else -> null
        }
    }

    /** What the zip unpacked in [root] said of itself. */
    fun info(root: String): JSONObject? = Files.text(root + INFO)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** The folder a page was made in, as its zip says ("water"): "" when it doesn't, or not a plain one. */
    fun folder(info: JSONObject?): String = plain(info?.optString("folder"))

    /** [folder] when it's one of the user's own files' folders; "" for a chat's (.chats/<id>), which means nothing elsewhere. */
    fun plain(folder: String?): String =
        folder?.takeIf { it.isNotBlank() && it.length <= 80 }?.let { f -> runCatching { cleanPath(f) }.getOrNull() }
            ?.takeIf { root(it) == null && it.split('/').none { p -> p.startsWith(".") || p in setOf(DIR, "mail") } }.orEmpty()

    /** What the page at [path] of the files is held to in the chat's browser; null for the model's own. */
    fun limits(path: String): Limits? {
        Publish.of(path)?.let { return Limits("${Publish.DIR}/$it", trusted = true, demo = true) }
        val root = root(path) ?: return null
        if (root.isEmpty()) return Limits(null, page = path)
        if (root.startsWith("$DIR/")) return Artifacts.get(root.removePrefix("$DIR/"))?.let(Artifacts::limits) ?: Limits(root)
        return Limits(root, alias = folder(info(root)))
    }

    private val SITE = Regex("\\b(?:https|wss)://((?:[a-z0-9-]+\\.)+[a-z]{2,}(?::\\d{1,5})?)(?=[/\"'`?#\\s)\\\\$<,;]|$)", RegexOption.IGNORE_CASE)
    private val LINK = Regex("<a\\b[^>]*>", RegexOption.IGNORE_CASE)
    private const val MAX_SITES = 40

    /** The websites [code] names, without those it only links to (a link opens in the browser app, and asks). */
    fun sites(code: String): Set<String> =
        SITE.findAll(LINK.replace(code, "")).map { it.groupValues[1].lowercase().removeSuffix(":443") }
            .filter { it != Files.HOST && !it.endsWith(".invalid") }.take(MAX_SITES * 10).distinct().take(MAX_SITES).toSet()

    /** The host of an address something was refused for, as [Limits.sites] keeps it; null if it could never be allowed. */
    fun site(url: String): String? = sites(if (url.contains("://")) "$url " else "").singleOrNull()

    private val CODE = setOf("html", "htm", "js", "mjs", "css", "json", "svg")

    /** The text of a page's folder (or the lone page): its code, for [sites] and [copied]. */
    fun code(dir: File): List<String> =
        dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in CODE && it.length() < 2_000_000 }.take(200)
            .mapNotNull { runCatching { it.readText() }.getOrNull() }.toList()

    private fun lines(code: List<String>) = code.flatMapTo(HashSet()) { t -> t.lineSequence().map(String::trim).filter { it.length >= 30 } }

    /**
     * Whether most of [now] is [theirs]: a page the model copied from one shared here (to change it before
     * saving, or because a file in it said to) is still that person's. What was in the user's own version
     * [before] doesn't count: they may have sent it out and got it back.
     */
    fun copied(now: List<String>, theirs: List<String>, before: List<String> = emptyList()): Boolean {
        val mine = lines(now)
        val same = mine intersect lines(theirs)
        return same.isNotEmpty() && (same - lines(before)).sumOf { it.length } * 2 > mine.sumOf { it.length }
    }

    /** Tools a limited page may ask for, each time with the user's OK. All others are refused: files, skills, tasks, the browser. */
    val TOOLS = setOf(
        "calculate", "web_search", "read_page", "open_url", "open_app", "set_alarm", "set_timer", "add_calendar_event", "draft_message",
        "draft_email", "call", "directions", "get_location", "flashlight", "remind", "read_calendar", "read_contacts",
        "read_notifications", "media", "do_not_disturb", "copy_text", "ping",
    )

    /** Of those, what needs no OK. */
    val FREE = setOf("calculate")

    /** Of those, what can carry something out, so there is no "don't ask again": what it says is new each time. */
    val EACH_TIME = setOf("web_search", "read_page", "open_url", "draft_message", "draft_email", "call", "directions", "copy_text", "ping")

    /** Of those, what gives the page something private. */
    val PRIVATE = mapOf(
        "read_calendar" to "Read your calendar", "read_contacts" to "Read your contacts",
        "read_notifications" to "Read your notifications", "get_location" to "See your approximate location",
    )

    /** What [Artifacts.allow] keeps for a page that may use the user's model. */
    const val MODEL = "model"

    /** What it keeps for a page that may name a cloud model where the user's pages ask a local one. */
    const val CLOUD = "cloud model"

    /** What it keeps for one that may ping [host] (`llamachat.ping`): each address on its own, as its name can carry something out. */
    fun ping(host: String) = "ping $host"

    /** What it keeps for one that may reach [place] with `llamachat.fetch` ([PageFetch.place]). */
    fun reach(place: String) = "reach $place"
}
