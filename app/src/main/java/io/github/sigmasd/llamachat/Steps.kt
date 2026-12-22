package io.github.sigmasd.llamachat

/** How long an answer goes on by itself: a step is one turn of the model, with the tools it calls in it. */
object Steps {
    /** In a chat: it pauses there, tools kept, until the user lets it go on ([Conversation.goOn]). */
    const val PAUSE = 100

    /** With nobody to ask (agents, scheduled runs): the last one has no tools, so it ends in an answer. */
    const val ALONE = 50

    const val LAST = "[The steps for this answer are used up, so it has no more tools: answer now with what you have, and say what is left undone.]"

    /** What a call made without tools gets. */
    const val NOT_RUN = "Not run: this answer has no more tools."

    /** The steps taken since the user's last message. */
    fun taken(messages: List<Msg>): Int = messages.takeLastWhile { it.role != Role.User || it.auto }.count { it.role == Role.Assistant }
}

/** The latest calls of an answer, to tell a model that goes in circles: same call, same result, again and again. */
class Repeats {
    private val seen = ArrayDeque<List<Any>>()

    /** What to add to the result of [call], once it's the [TIMES]th time among the last [WINDOW] calls; null before. */
    fun note(call: ToolCall): String? {
        val key = listOf(call.name, call.arguments.trim(), call.result, call.images.toList())
        seen += key
        if (seen.size > WINDOW) seen.removeFirst()
        val times = seen.count { it == key }
        if (times < TIMES) return null
        return "$NOTE $times times lately and got the same result each time. Don't make it again: try something else, or answer with what you have.]"
    }

    companion object {
        const val NOTE = "[You made this same call"
        const val TIMES = 3
        const val WINDOW = 10
    }
}
