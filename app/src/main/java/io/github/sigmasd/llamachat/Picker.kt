package io.github.sigmasd.llamachat

/**
 * What the model chip's list shows (as the desktop app's src/picker.ts): the models in sections by where they come
 * from, each under the name a person knows it by.
 * - A server's models make one section, titled "llamatop" for llamatop's runs, else the server's name. When some of
 *   its models aren't running, the ones that are say "loaded" (the rest start when asked, as usual).
 * - acp-chat's gateway makes a section per agent (Claude, Codex, opencode). Its model ids are "<agent>" (a session
 *   as the agent opens one) or "<agent>/<model>". The first row is the agent's default, with the model it resolves
 *   to when that's known ("Your default · Sonnet 5"); the agent's own "default" model, the same thing, isn't listed
 *   again. Models are shown by the agent's name for them ("Opus"), else their id; Claude's full ids
 *   ("claude-opus-4-8", the versions behind its aliases) go in "Other versions".
 * - Many models whose ids name a provider ("opencode/deepseek/…", OpenRouter's "openai/…") go in a folder per
 *   provider.
 * Pure: tested in PickerTest.
 */
object Picker {
    /** One model to pick: [name] is what the row shows, [description] the line under it; [loaded]: running, where some aren't. */
    data class Row(val model: Model, val name: String, val description: String = "", val loaded: Boolean = false)

    /** Models shown closed until opened: a provider's, or an agent's other versions. */
    data class Folder(val title: String, val rows: List<Row>)

    /** [note]: muted after the title, where it runs. */
    data class Section(val key: String, val title: String, val note: String, val rows: List<Row>, val folders: List<Folder>)

    /** The agents' names, by their ids. */
    private val AGENT_NAMES = mapOf("claude" to "Claude", "codex" to "Codex", "opencode" to "opencode")

    /** A section with more models than this puts those whose ids name a provider in folders. */
    private const val FOLDER_ABOVE = 12

    /** The folder of an agent's full model ids. */
    const val VERSIONS = "Other versions"

    /** A model of acp-chat's agents. */
    fun isAgent(m: Model) = m.agent.isNotBlank() || m.owner == "acp-chat"

    private fun agentOf(m: Model) = m.agent.ifBlank { m.id.substringBefore('/') }

    /** An agent's model's own part of the id ("claude/sonnet" → "sonnet"; "" for the agent's own entry). */
    private fun rest(m: Model) = m.id.drop(agentOf(m).length + 1)

    private fun capital(s: String) = s.replaceFirstChar { it.uppercase() }

    private val DEFAULT = Regex("^default\\b", RegexOption.IGNORE_CASE)

    /** What a model is called: the agent's name for it, else a one-word alias capitalised ("opus" → "Opus"), else its id. */
    private fun nameOf(m: Model, id: String): String {
        if (m.title.isNotBlank() && !DEFAULT.containsMatchIn(m.title)) return m.title
        return if (Regex("^[a-z]+$").matches(id)) capital(id) else id
    }

    /**
     * The model an agent's default resolves to, as a name: the title of the model a session opens with (the
     * gateway's `opens` and its title on the agent's own entry: "Opus 5.5"), else that model's name in the list,
     * else what the agent's "default" model says of itself (Claude's description is the model: "Opus 5.5"; older
     * ones said "Use the default model (currently Sonnet 5)"); "" when unknown.
     */
    private fun resolved(agent: Model, models: List<Model>): String {
        fun of(id: String) = models.firstOrNull { it.server == agent.server && it.id == id }
        val prefix = agentOf(agent)
        if (agent.opens.isNotBlank() && agent.opens != "default") {
            if (agent.title.isNotBlank() && !DEFAULT.containsMatchIn(agent.title)) return withoutProvider(agent.title, agent.opens)
            val m = of("$prefix/${agent.opens}")
            return if (m != null) nameOf(m, agent.opens) else nameOf(agent.copy(title = ""), agent.opens)
        }
        val said = of("$prefix/default")?.description?.ifBlank { null } ?: agent.description
        Regex("currently\\s+([^)·,;]+?)\\s*(?:[)·,;]|\\.\\s|\\.$|$)", RegexOption.IGNORE_CASE).find(said)?.let { return it.groupValues[1].trim() }
        // a short description is the model's name ("Opus 5.5"); a sentence isn't
        return if (said.isNotEmpty() && said.length <= 32 && !Regex("[.!?]$").containsMatchIn(said)) said else ""
    }

    /** An opencode model's title without its provider ("deepseek/DeepSeek V4 Pro" → "DeepSeek V4 Pro"). */
    private fun withoutProvider(title: String, id: String): String {
        val provider = if ('/' in id) id.substringBefore('/') else ""
        return if (provider.isNotEmpty() && title.startsWith("$provider/")) title.drop(provider.length + 1) else title
    }

    /** Where a model goes: its section, its folder, its names (in its section, and on the chip); [hidden]: not listed. */
    private class Place(val key: String, val title: String, val note: String, val folder: String, val name: String, val label: String, val hidden: Boolean, val agent: Boolean)

    private fun place(m: Model, models: List<Model>): Place {
        if (isAgent(m)) {
            val agent = agentOf(m)
            val title = AGENT_NAMES[agent] ?: capital(agent)
            val own = rest(m)
            val key = "${m.server} $agent"
            if (own.isEmpty()) {
                val to = resolved(m, models)
                return Place(key, title, m.where, "", if (to.isNotEmpty()) "Your default · $to" else "Your default", to.ifEmpty { "$title's default" }, hidden = false, agent = true)
            }
            val hidden = own == "default" && models.any { it.server == m.server && it.id == agent }
            if ('/' in own) {
                // a provider's model (opencode's): the agent's name for it, else its id, with the provider on the chip
                val id = own.substringAfter('/')
                val titled = if (m.title.isNotBlank() && !DEFAULT.containsMatchIn(m.title)) withoutProvider(m.title, own) else ""
                return Place(key, title, m.where, own.substringBefore('/'), titled.ifEmpty { id }, titled.ifEmpty { own }, hidden, agent = true)
            }
            val name = if (own == "default") "Your default" else nameOf(m, own)
            // the versions behind the aliases ("claude-opus-4-8" behind "opus")
            val version = own.startsWith("$agent-")
            return Place(key, title, m.where, if (version) VERSIONS else "", name, name, hidden, agent = true)
        }
        val llamatop = m.owner == "llamatop"
        val folder = if ('/' in m.id) m.id.substringBefore('/') else ""
        return Place(
            m.server,
            if (llamatop) "llamatop" else m.where,
            if (llamatop && m.where != "llamatop") m.where else "",
            folder,
            if (folder.isNotEmpty()) m.id.substringAfter('/') else m.id,
            m.id,
            hidden = false,
            agent = false,
        )
    }

    /** The list's sections, in the models' order. */
    fun sections(models: List<Model>): List<Section> {
        class Found(val p: Place) {
            val loose = mutableListOf<Row>()
            val byFolder = linkedMapOf<String, MutableList<Row>>()
            val all = mutableListOf<Model>()
        }
        val found = linkedMapOf<String, Found>()
        for (m in models) {
            val p = place(m, models)
            if (p.hidden) continue
            val s = found.getOrPut(p.key) { Found(p) }
            s.all += m
            val row = Row(m, p.name, m.description.takeIf { p.agent && it != p.name.substringAfter(" · ") }.orEmpty())
            if (p.folder.isEmpty()) s.loose += row else s.byFolder.getOrPut(p.folder) { mutableListOf() } += row
        }
        return found.values.map { s ->
            // "loaded" only says something where some models aren't
            val marks = s.all.any { !it.ready }
            fun Row.marked() = if (marks) copy(loaded = model.ready) else this
            val rows = s.loose.map { it.marked() }.toMutableList()
            val folders = mutableListOf<Folder>()
            val count = rows.size + s.byFolder.values.sumOf { it.size }
            for ((title, list) in s.byFolder) {
                // an agent's providers and versions are always folders; a server's providers only among many models
                if (s.p.agent || (count > FOLDER_ABOVE && list.size > 1)) folders += Folder(title, list.map { it.marked() })
                else rows += list.map { it.marked().copy(name = "$title/${it.name}") }
            }
            // an agent's versions last, after its providers
            Section(s.p.key, s.p.title, s.p.note, rows, folders.sortedBy { it.title == VERSIONS })
        }
    }

    /** Not in the list: an agent's "default", the same as its own entry. */
    fun hidden(m: Model, models: List<Model>) = place(m, models).hidden

    /** What someone may call a model ([Named]): its id or the end of it, its name, each also with where it's from. */
    fun called(m: Model, models: List<Model>): List<String> {
        val p = place(m, models)
        // an agent's own entry is the agent by name: the model it resolves to has its own
        if (p.agent && rest(m).isEmpty()) return listOf(m.id, p.title, "${p.title} default")
        val names = listOf(m.id, m.id.substringAfterLast('/'), p.name, p.label).distinct()
        return names + names.map { "${p.title} $it" } + names.map { "$it ${p.title}" } + names.map { "$it ${m.where}" }
    }

    /** How far from what a plain name means: 0 for an agent's or a server's own, 1 for a version behind an alias, 2 through another provider. */
    fun depth(m: Model): Int = when {
        !isAgent(m) -> 0
        '/' in rest(m) -> 2
        rest(m).startsWith(agentOf(m) + "-") -> 1
        else -> 0
    }

    /** What the chip shows for a model: its name, and where it comes from (an agent's name; else its server's). */
    fun label(m: Model, models: List<Model>): Pair<String, String> {
        val p = place(m, models)
        return p.label to p.title
    }
}
