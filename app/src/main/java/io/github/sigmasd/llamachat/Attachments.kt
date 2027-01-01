package io.github.sigmasd.llamachat

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import java.io.File

/** Images to send with the next message: from the camera or the photo picker. */
class Attachments {
    val images = mutableStateListOf<String>()
    var error by mutableStateOf<String?>(null)
    internal var menu by mutableStateOf(false)

    fun take(): List<String> = images.toList().also { images.clear() }
}

/**
 * The + button (Camera, Photos) and what it needs: the photo picker, the camera app writing to our cache,
 * and the camera permission, asked when Camera is first picked.
 */
@Composable
fun AddButton(a: Attachments) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        scope.launch {
            for (u in uris) {
                try {
                    a.images += Attach.image(context, u)
                } catch (e: Exception) {
                    a.error = e.message
                }
            }
        }
    }
    var photo by rememberSaveable { mutableStateOf<Uri?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = photo ?: return@rememberLauncherForActivityResult
        photo = null
        scope.launch {
            try {
                if (ok) a.images += Attach.image(context, uri)
            } catch (e: Exception) {
                a.error = e.message
            } finally {
                context.contentResolver.delete(uri, null, null)
            }
        }
    }
    fun openCamera() {
        val dir = File(context.cacheDir, "photos").apply { mkdirs() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(dir, "photo-${System.currentTimeMillis()}.jpg"))
        photo = uri
        try {
            takePhoto.launch(uri)
        } catch (_: ActivityNotFoundException) {
            a.error = "No camera app"
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else a.error = "Taking photos needs the camera permission"
    }
    Box {
        ToolButton(R.drawable.ic_add, "Add") { a.error = null; a.menu = true }
        DropdownMenu(expanded = a.menu, onDismissRequest = { a.menu = false }) {
            DropdownMenuItem(
                text = { Text("Camera") },
                leadingIcon = { Ic(R.drawable.ic_camera, null) },
                onClick = {
                    a.menu = false
                    if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
                    else cameraPermission.launch(Manifest.permission.CAMERA)
                },
            )
            DropdownMenuItem(
                text = { Text("Photos") },
                leadingIcon = { Ic(R.drawable.ic_image, null) },
                onClick = {
                    a.menu = false
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
            )
        }
    }
}

/** The images waiting to be sent (a tap shows one whole, its ✕ removes it), and why the last one couldn't be added. */
@Composable
fun AttachmentRow(a: Attachments) {
    if (a.images.isEmpty() && a.error == null) return
    var big by remember { mutableStateOf<Int?>(null) }
    big?.let { Pictures(a.images.toList(), it) { big = null } }
    Row(Modifier.padding(start = 6.dp, top = 6.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        a.images.toList().forEachIndexed { i, url ->
            Box(Modifier.padding(end = 6.dp)) {
                Thumbnail(url, 72.dp) { big = i }
                Text(
                    "✕",
                    Modifier.align(Alignment.TopEnd).clickable(onClickLabel = "Remove it") { a.images.remove(url) }.padding(start = 10.dp, bottom = 10.dp, top = 3.dp, end = 3.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 5.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        a.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

/**
 * A warning when the next message may not fit in the model's context: what the chat takes, plus a rough
 * count for the new text (about 3.5 characters a token), images, and what was shared ([more] characters).
 */
@Composable
fun contextWarning(c: Conversation, text: String, images: Int, more: Int = 0): String? {
    val prefs by Prefs.state.collectAsState()
    val size = Models.picked(c.settings(prefs))?.context ?: return null
    if (size <= 0) return null
    val next = c.tokens + ((text.length + more) / 3.5).toInt() + images * 800
    if (next < size * 0.9) return null
    return if (next >= size) (if (c.messages.isEmpty()) "This won't fit in the model's context (about %,d of %,d tokens)." else "The context is full (about %,d of %,d tokens): older messages will be summarised when you send.").format(next, size)
    else "The context is nearly full (about %,d of %,d tokens).".format(next, size)
}
