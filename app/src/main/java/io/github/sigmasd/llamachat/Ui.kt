package io.github.sigmasd.llamachat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import java.util.Locale
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme: ColorScheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** One message: the user's in a bubble on the right; the model's thinking (folded) above its answer. */
@Composable
fun MessageView(msg: Msg, busy: Boolean, markdown: Boolean = true) {
    if (msg.role == Role.User) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Column(
                Modifier
                    .widthIn(max = 320.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (msg.images.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { msg.images.take(4).forEach { Thumbnail(it, 96.dp) } }
                }
                if ((msg.shown ?: msg.content).isNotEmpty()) SelectionContainer {
                    Text(
                        msg.shown ?: msg.content,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 12,
                    )
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        if (msg.reasoning.isNotEmpty()) Reasoning(msg.reasoning, thinking = busy && msg.content.isEmpty())
        if (msg.content.isNotEmpty()) SelectionContainer { if (markdown) Markdown(msg.content) else Text(msg.content) }
        else if (busy && msg.reasoning.isEmpty() && msg.error == null) {
            CircularProgressIndicator(Modifier.padding(4.dp).size(18.dp), strokeWidth = 2.dp)
        }
        msg.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        msg.stats?.let {
            Text(
                String.format(Locale.ROOT, "%.0f t/s · %d tokens · prompt %d new, %d cached", it.perSecond, it.predicted, it.prompt, it.cached),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun Reasoning(text: String, thinking: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { open = !open }
            .padding(8.dp),
    ) {
        Text(
            (if (thinking) "Thinking… " else "Thought ") + (if (open) "▾" else "▸"),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val shown = if (open) text else text.trim().lines().lastOrNull().orEmpty().takeIf { thinking }
        if (!shown.isNullOrEmpty()) {
            Text(
                shown,
                style = MaterialTheme.typography.bodySmall,
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (open) Int.MAX_VALUE else 2,
            )
        }
    }
}

/** The text field with the microphone and send / stop. */
@Composable
fun InputBar(
    text: String,
    onText: (String) -> Unit,
    busy: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    voice: Voice,
    modifier: Modifier = Modifier,
    placeholder: String = "Message",
    /** Send is allowed with no text (an image says enough). */
    canSendEmpty: Boolean = false,
    leading: @Composable (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voice.start { onText(if (text.isBlank()) it else "$text $it") }
    }
    DisposableEffect(voice) { onDispose { voice.stop() } }
    Column(modifier) {
        voice.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            leading?.invoke()
            OutlinedTextField(
                value = if (voice.listening && voice.partial.isNotEmpty()) voice.partial else text,
                onValueChange = onText,
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (voice.listening) "Listening…" else placeholder) },
                maxLines = 6,
                shape = RoundedCornerShape(24.dp),
            )
            IconButton(onClick = {
                if (voice.listening) {
                    voice.stop()
                } else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    voice.start { onText(if (text.isBlank()) it else "$text $it") }
                } else {
                    mic.launch(Manifest.permission.RECORD_AUDIO)
                }
            }) {
                Ic(if (voice.listening) R.drawable.ic_stop else R.drawable.ic_mic, if (voice.listening) "Stop listening" else "Speak")
            }
            FilledIconButton(onClick = if (busy) onStop else onSend, enabled = busy || text.isNotBlank() || canSendEmpty) {
                Ic(if (busy) R.drawable.ic_stop else R.drawable.ic_send, if (busy) "Stop" else "Send")
            }
        }
    }
}

@Composable
fun Ic(id: Int, description: String?) = Icon(painterResource(id), description)

/** A small preview of a data-URL image. */
@Composable
fun Thumbnail(dataUrl: String, size: Dp) {
    val bitmap = remember(dataUrl) {
        try {
            val bytes = Base64.decode(dataUrl.substringAfter(","), Base64.DEFAULT)
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        } catch (_: Exception) {
            null
        }
    } ?: return
    Image(bitmap, null, Modifier.size(size).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
}

@Composable
fun rememberVoice(): Voice {
    val context = LocalContext.current
    return remember { Voice(context) }
}
