package io.github.sigmasd.llamachat

import android.app.assist.AssistStructure
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import kotlinx.coroutines.flow.MutableStateFlow

/** The default assistant role: Android binds this while the app is the phone's assistant. */
class AssistantService : VoiceInteractionService()

class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistantSession(this)
}

/** What was on screen when the assistant was opened. Filled in as Android hands it over. */
data class Screen(
    val app: String = "",
    val text: String = "",
    val url: String = "",
    val screenshot: Bitmap? = null,
    /** Android has sent everything it will send (the screenshot comes last, or never). */
    val complete: Boolean = false,
)

object ScreenContext {
    val state = MutableStateFlow(Screen())
    var session: VoiceInteractionSession? = null
}

/**
 * The assistant's long-press while one of the app's message boxes is in front (the chat, the sheet): it
 * listens there, as a tap on its mic would, instead of opening a new sheet.
 */
object AssistKey {
    /** The message box in front, set while its screen is resumed ([Composer]). */
    @Volatile
    var front: Any? = null
    val presses = kotlinx.coroutines.flow.MutableSharedFlow<Any>(extraBufferCapacity = 1)
}

/**
 * Opened by long-pressing home / the power button (whatever the phone uses for the assistant). It draws
 * nothing itself: it opens the sheet ([QuickActivity]) at once and hands it the screen's text and screenshot
 * as they arrive (only when "Use text from screen" / "Use screenshot" are on in the assistant settings).
 */
class AssistantSession(service: VoiceInteractionSessionService) : VoiceInteractionSession(service) {
    private var flags = 0
    /** This show goes to a message box of the app's own ([AssistKey]): the screen isn't read. */
    private var forMic = false

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        // No window of our own (it would sit over the sheet and take its touches).
        setUiEnabled(false)
        forMic = AssistKey.front != null
        if (forMic) return
        flags = showFlags
        ScreenContext.state.value = Screen(complete = showFlags and (SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT) == 0)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val front = AssistKey.front
        if (forMic && front != null) {
            AssistKey.presses.tryEmit(front)
            // Nothing of this show is on screen; a sheet this session opened keeps it.
            if (ScreenContext.session !== this) hide()
            return
        }
        ScreenContext.session = this
        startAssistantActivity(
            Intent(context, QuickActivity::class.java)
                .setAction(QuickActivity.ACTION_ASSIST)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
        )
    }

    override fun onHandleAssist(state: AssistState) {
        if (forMic) return
        val structure = state.assistStructure ?: return
        if (!state.isFocused && ScreenContext.state.value.text.isNotEmpty()) return
        val text = screenText(structure)
        val url = state.assistContent?.webUri?.toString().orEmpty()
        val app = structure.activityComponent?.packageName.orEmpty()
        ScreenContext.state.value = ScreenContext.state.value.copy(
            app = app,
            text = text,
            url = url,
            complete = ScreenContext.state.value.complete || flags and SHOW_WITH_SCREENSHOT == 0,
        )
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        if (forMic) return
        ScreenContext.state.value = ScreenContext.state.value.copy(screenshot = screenshot, complete = true)
    }

    override fun onHide() {
        super.onHide()
        if (ScreenContext.session === this) ScreenContext.session = null
    }
}

/** The text of every view on screen, top to bottom, without repeats. */
private fun screenText(structure: AssistStructure): String {
    val seen = LinkedHashSet<String>()
    fun walk(node: AssistStructure.ViewNode) {
        val t = node.text?.toString()?.trim().orEmpty().ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
        if (t.isNotEmpty() && t.length > 1) seen += t
        for (i in 0 until node.childCount) walk(node.getChildAt(i))
    }
    for (i in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(i).rootViewNode)
    return seen.joinToString("\n").take(12_000)
}
