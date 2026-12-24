package io.github.sigmasd.llamachat

/**
 * How hard a model thinks, as one choice per model: what the Thinking chip beside the model offers, what it says,
 * and what a request sends. Offered only what really happens (as the desktop app's src/thinking.ts):
 * - a model with efforts (meta.efforts): Default, then its levels least to most, then Off if it can stop thinking;
 * - a model that can only think or not (its template reads enable_thinking, no levels): On and Off;
 * - a model that can't stop thinking and has no levels (most agents), or doesn't think: nothing to choose.
 * A model can stop thinking when its template reads enable_thinking (llama-server's chat_template_kwargs) or it
 * has an effort that turns it off ("off": Qwen4; "none": Inkling 2). acp-chat's agents ignore enable_thinking.
 */
object Thinking {
    /** The efforts that turn thinking off, as templates name them. */
    val OFF = listOf("off", "none")

    /** What a request sends: [thinking] as chat_template_kwargs.enable_thinking, [effort] as reasoning_effort; null: left out. */
    data class Request(val thinking: Boolean? = null, val effort: String? = null)

    /** The levels a model takes, least first, without the ones that turn thinking off. */
    fun levels(m: Model) = m.efforts.filter { it !in OFF }

    /** Its effort that turns thinking off ("off", "none"), if it has one. */
    private fun offLevel(m: Model) = m.efforts.firstOrNull { it in OFF }

    /** Whether a model's thinking can really be turned off. */
    fun canStop(m: Model) = m.thinkingSwitch || offLevel(m) != null

    /**
     * The choices offered for a model, in order: "" (Default; for an on/off model, On), its levels, "off" when it
     * can stop thinking. Empty: nothing to choose (no chip).
     */
    fun choices(m: Model): List<String> {
        val l = levels(m)
        val off = if (canStop(m)) listOf("off") else emptyList()
        if (l.isNotEmpty()) return listOf("") + l + off
        return if (off.isNotEmpty()) listOf("", "off") else emptyList()
    }

    /** Only On and Off: no levels to pick between. */
    fun onOff(m: Model) = levels(m).isEmpty() && canStop(m)

    /**
     * The model's choice now: the one picked for it ([picked], from Settings.efforts), if it still offers it; else,
     * from the Thinking switch that came before ([thinkingOn]: the models it was on for, off for the others; null
     * on an install that never had it), Off where Off is offered; else Default.
     */
    fun choiceFor(m: Model, picked: String?, thinkingOn: Set<String>?): String {
        val offered = choices(m)
        val p = if (picked != null && picked in OFF) "off" else picked
        if (p != null && p in offered) return p
        if (p == null && thinkingOn != null && m.id !in thinkingOn && "off" in offered) return "off"
        return ""
    }

    /** The choice of [m] that [effort] says ("high", "extra high", "highest", "none"); fails with what it takes. */
    fun said(m: Model, effort: String): String {
        val e = effort.lowercase().filter { it.isLetterOrDigit() }.removeSuffix("effort")
        val l = levels(m)
        val choice = when (e) {
            in OFF, "no", "false", "nothinking" -> "off"
            "", "default", "on", "true" -> ""
            "extrahigh", "veryhigh" -> "xhigh"
            "med", "mid" -> "medium"
            "highest", "maximum", "most" -> l.lastOrNull()
            "lowest", "minimum", "least" -> l.firstOrNull()
            "min" -> if ("minimal" in l) "minimal" else l.firstOrNull()
            // (its top level, by whatever name the model has for it)
            "max" -> if ("max" in l) "max" else l.lastOrNull()
            else -> l.firstOrNull { it.filter(Char::isLetterOrDigit) == e } ?: e
        }
        val offered = choices(m)
        if (choice == "" || choice != null && choice in offered) return choice
        val takes = offered.filter { it.isNotEmpty() }
        throw IllegalStateException(if (takes.isEmpty()) "${m.id} has no effort to choose: leave effort out" else "${m.id} doesn't take the effort “$effort”; it takes ${takes.joinToString(", ")}")
    }

    /** What a request sends for [choice]: enable_thinking only to a model whose template reads it, the effort for a level (its off level for Off). */
    fun request(m: Model, choice: String): Request {
        if (choice == "off" && canStop(m)) return Request(false, offLevel(m))
        val said = if (m.thinkingSwitch) true else null
        return Request(said, choice.takeIf { it in levels(m) })
    }

    /**
     * For a question asked at the end of a chat that is answered with [choice]: without thinking where the template
     * can stop it, but with the chat's own effort. Many templates write the effort at the prompt's start, and another
     * one would make the server read the whole chat again.
     */
    fun same(m: Model, choice: String): Request = request(m, choice).let { if (m.thinkingSwitch) it.copy(thinking = false) else it }

    /**
     * [text] without the thinking some models leave in it, told not to think or not: whole, or only its end tag, with
     * what they thought before it. Only for what the app asks for itself: an answer may be about such tags.
     */
    fun without(text: String): String {
        val t = text.replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "")
        return t.substringAfterLast("</think>").substringBefore("<think>").trim().ifEmpty { t.substringBefore("</think>").substringBefore("<think>").trim() }
    }

    /** For a quick request on its own (a chat's title, a page's ask): without thinking where it can stop, as before. */
    fun quick(m: Model) = Request(false, offLevel(m))

    /** A choice as the chip and its menu name it ("xhigh" → "Extra high"; "" → "Default", or "On"). */
    fun name(choice: String, onOff: Boolean = false): String = when (choice) {
        "" -> if (onOff) "On" else "Default"
        "off" -> "Off"
        else -> EFFORT_NAMES[choice] ?: choice.replaceFirstChar { it.uppercase() }
    }

    /** [name], short enough for the chip beside the model on a phone upright ("X-high", "Med"). */
    fun shortName(choice: String, onOff: Boolean = false): String = SHORT_NAMES[choice] ?: name(choice, onOff)

    private val SHORT_NAMES = mapOf("minimal" to "Min", "medium" to "Med", "xhigh" to "X-high")

    private val EFFORT_NAMES = mapOf(
        "minimal" to "Minimal",
        "low" to "Low",
        "medium" to "Medium",
        "high" to "High",
        "xhigh" to "Extra high",
        "max" to "Max",
        "ultra" to "Ultra",
    )

    /** Efforts from the least to the most; others after them, as they come (a template lists them any way). */
    private val ORDER = listOf("minimal", "low", "medium", "high", "xhigh", "max")

    /** A server's efforts as a model's: "default" (no effort sent: the app's own Default) left out, least first. */
    fun sorted(efforts: List<String>) =
        efforts.filter { it.isNotEmpty() && it != "default" }.distinct().sortedBy { ORDER.indexOf(it).let { i -> if (i < 0) ORDER.size else i } }

    /**
     * The efforts a template accepts, as llamatop reads them: a list (`reasoning_effort not in ('xhigh', 'high', 'low',
     * 'off')`, Qwen4) or the keys of a map (`reasoning_effort_map = {'low': 8, 'high': 256}`, Muse Glimmer).
     */
    fun templateEfforts(template: String): List<String> {
        val listed = Regex("reasoning_effort\\s+(?:not\\s+)?in\\s*[(\\[]([^)\\]]*)[)\\]]").findAll(template)
            .flatMap { m -> Regex("['\"]([\\w-]+)['\"]").findAll(m.groupValues[1]).map { it.groupValues[1] } }
        val mapped = Regex("reasoning_effort\\w*\\s*=\\s*\\{([^}]*)\\}").findAll(template)
            .flatMap { m -> Regex("['\"]([\\w-]+)['\"]\\s*:").findAll(m.groupValues[1]).map { it.groupValues[1] } }
        return (listed + mapped).distinct().toList()
    }
}
