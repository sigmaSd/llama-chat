package io.github.sigmasd.llamachat

import org.json.JSONArray
import org.json.JSONObject

/** A model chosen for one piece of work, with how hard it thinks there (one of [Thinking.choices]; null: as picked for it). */
data class Chosen(val to: Pair<Server, String>, val model: Model, val effort: String? = null) {
    val local get() = Local.of(to.first, to.second, model)

    /** "Opus (Claude), high effort". */
    val text get() = Local.name(to) + effort?.let { ", " + Named.effortText(it, model) }.orEmpty()

    val ref get() = ModelRef(to.first.baseUrl, to.second)
}

/**
 * Models by the names people and models give them ("opus", "claude/sonnet", "qwen"): for an agent, a new chat, a
 * scheduled task or a page that is to use a given one. A name that could be several is refused with what there is,
 * rather than guessed.
 */
object Named {
    /** What [args] ask for (`model`, `effort`, `local`), or null when they name neither a model nor an effort. [base]: whose effort it is when no model is named. */
    suspend fun of(args: JSONObject, base: suspend () -> Pair<Server, String>): Chosen? =
        find(args.optString("model"), args.optString("effort"), args.optBoolean("local"), base)

    suspend fun find(name: String, effort: String, only: Boolean, base: suspend () -> Pair<Server, String>): Chosen? {
        val said = name.trim().takeUnless { it.equals("default", true) }.orEmpty()
        if (said.isEmpty() && effort.isBlank()) return null
        var last: IllegalStateException? = null
        // As last listed, else as listed now: the app may have just started, or the model with it.
        for (fresh in listOf(false, true)) {
            if (fresh) Models.fresh() else if (Models.list.isEmpty()) continue
            try {
                val m = if (said.isNotEmpty()) match(said, Models.chat, only) else base().let { to -> Local.listed(to) ?: throw IllegalStateException("${Local.name(to)} isn't listed now, so its efforts aren't known") }
                val s = Prefs.current.servers.firstOrNull { it.baseUrl == m.server } ?: throw IllegalStateException("its server was removed from the settings")
                return Chosen(s to m.id, m, effort.takeIf { it.isNotBlank() }?.let { Thinking.said(m, it) })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                last = e
            }
        }
        throw last!!
    }

    private fun squash(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** A name to look for words in: a version's parts joined by dots, however it's written ("opus-4-8" → "opus4.8"). */
    private fun plain(s: String) = s.lowercase().replace(Regex("(?<=\\d)[._-](?=\\d)"), "\u0000").replace(Regex("[^\\p{L}\\p{N}\u0000 ]"), "").replace('\u0000', '.')

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}._-]+")).map(::plain).filter { it.isNotEmpty() }

    /** Whether one of [names] together has each of [words]; a number only as a whole one ("3.5" isn't in "4-35B", nor "3" in "A3B"). */
    private fun has(names: List<String>, words: List<String>): Boolean {
        val hay = names.joinToString(" ", transform = ::plain)
        return words.all { w -> Regex((if (w[0].isDigit()) "(?<!\\d)" else "") + Regex.escape(w) + if (w.all { it.isDigit() || it == '.' }) "(?![\\d\\p{L}])" else if (w.last().isDigit()) "(?!\\d)" else "").containsMatchIn(hay) }
    }

    /** The one of [models] that [said] names; [only]: among the local ones. */
    fun match(said: String, models: List<Model>, only: Boolean = false, isLocal: (Model) -> Boolean = Local::of, at: String = Prefs.current.server): Model {
        val all = models.filterNot { Picker.hidden(it, models) }
        if (all.isEmpty()) throw IllegalStateException("no server lists its models now: is the computer on?")
        val open = if (only) all.filter(isLocal) else all
        // the same model on several servers: the picked one's, else one that is running
        fun List<Model>.once() = groupBy { it.id }.map { (_, same) -> same.firstOrNull { it.server == at } ?: same.firstOrNull { it.ready } ?: same.first() }
        val q = squash(said)
        val words = words(said)
        val steps = listOf<(Model) -> Boolean>(
            { it.id.equals(said, true) },
            { m -> Picker.called(m, models).any { squash(it) == q } },
            { m -> words.isNotEmpty() && has(Picker.called(m, models), words) },
        )
        fun best(from: List<Model>): List<Model> {
            val found = steps.firstNotNullOfOrNull { f -> from.filter(f).once().ifEmpty { null } } ?: return emptyList()
            // An agent's own before the same through another provider, and its aliases before the versions behind them.
            val least = found.minOf { Picker.depth(it) }
            val near = found.filter { Picker.depth(it) == least }
            // Of several on a computer, the one that is running.
            return near.singleOrNull()?.let(::listOf) ?: near.filter { it.ready }.takeIf { it.size == 1 && near.size > 1 } ?: near
        }
        val found = best(open)
        if (found.size == 1) return found[0]
        if (found.size > 1) throw IllegalStateException("“$said” could be ${names(found)}: give one of these ids")
        if (only) best(all).firstOrNull()?.let { throw IllegalStateException("“$said” is ${it.id}, which runs in the cloud, and this is only for models on the user's own computer") }
        throw IllegalStateException("no model here is called “$said”. There ${if (only) "are, on the user's own computer" else "are"}: ${names(open)}")
    }

    private fun names(l: List<Model>, most: Int = 25) = l.take(most).joinToString(", ") { it.id } + if (l.size > most) " and ${l.size - most} more (list_models finds them)" else ""

    fun effortText(choice: String, m: Model) = when (choice) {
        "" -> "default effort"
        "off" -> "without thinking"
        else -> Thinking.name(choice, Thinking.onOff(m)).lowercase() + " effort"
    }

    private fun efforts(m: Model) = Thinking.choices(m).filter { it.isNotEmpty() }

    /** The `list_models` tool: the ones that [search] finds, where each runs, and its efforts. [on]: the one asking. */
    fun list(search: String, on: Pair<Server, String>?): String {
        val models = Models.chat.filterNot { Picker.hidden(it, Models.chat) }
        val words = words(search)
        val found = models.filter { m -> has(Picker.called(m, models) + m.where, words) }
        fun line(m: Model) = "- ${m.id}" + Picker.label(m, models).let { (n, from) -> if (squash(n) == squash(m.id)) "" else " ($n, $from)" } +
            (if (models.any { it.server == m.server && !it.ready }) (if (m.ready) ", running" else ", starts when asked") else "") +
            efforts(m).let { if (it.isEmpty()) "" else "; efforts: ${it.joinToString(", ")}" } + (if (on != null && on.second == m.id && on.first.baseUrl == m.server) " ← you" else "")
        val (home, cloud) = found.partition(Local::of)
        return listOfNotNull(
            home.takeIf { it.isNotEmpty() }?.let { l -> "On the user's own computer:\n" + l.take(LISTED).joinToString("\n", transform = ::line) },
            cloud.takeIf { it.isNotEmpty() }?.let { l -> "In the cloud:\n" + l.take(LISTED).joinToString("\n", transform = ::line) + if (l.size > LISTED) "\n(${l.size - LISTED} more: search for a name)" else "" },
            "Nothing listed${if (words.isEmpty()) "" else " matches “$search”"}.".takeIf { found.isEmpty() },
            Models.error?.let { "Not reached: $it" },
        ).joinToString("\n\n")
    }

    /** The most of each kind [list] gives at once. */
    private const val LISTED = 40

    /** What `llamachat.models()` gives a page: never the servers, as pages can reach the web. */
    fun forPage(only: Boolean): String {
        val models = Models.chat.filterNot { Picker.hidden(it, Models.chat) }
        return JSONArray().apply {
            models.filter { !only || Local.of(it) }.sortedBy { !Local.of(it) }.distinctBy { it.id }.forEach { m ->
                val agent = Picker.isAgent(m)
                put(JSONObject().put("id", m.id).put("name", if (agent) Picker.label(m, models).let { (n, a) -> "$n ($a)" } else m.id).put("local", Local.of(m)).put("ready", m.ready).put("efforts", JSONArray(efforts(m))))
            }
        }.toString()
    }
}
