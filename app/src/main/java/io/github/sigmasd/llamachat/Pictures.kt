package io.github.sigmasd.llamachat

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** The most a picture is zoomed in, and what a double tap does. */
private const val MOST = 6f
private const val DOUBLE = 2.5f

/** Pictures (data URLs) over the screen, from the [start]th. */
@Composable
fun Pictures(urls: List<String>, start: Int = 0, close: () -> Unit) = Pictures(urls.size, start, close) { i ->
    runCatching { Base64.decode(urls[i].substringAfter(","), Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }.getOrNull()
}

/**
 * [count] pictures over the screen, one at a time, whole: a swipe goes to the next, two fingers or a double tap zoom,
 * and a tap, ✕ or back closes. [load] reads the one shown.
 */
@Composable
fun Pictures(count: Int, start: Int, close: () -> Unit, load: (Int) -> ImageBitmap?) {
    if (count == 0) return
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(start.coerceIn(0, count - 1)) { count }
        var zoomed by remember { mutableStateOf(false) }
        LaunchedEffect(pager.settledPage) { zoomed = false }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed) { i ->
                val bitmap = remember(i) { load(i) }
                if (bitmap == null) Text("This picture can't be shown.", Modifier.align(Alignment.Center).padding(24.dp), color = Color.White)
                else Zoomable(bitmap, if (count > 1) "Picture ${i + 1} of $count" else "Picture", shown = pager.settledPage == i, onZoom = { zoomed = it }, onTap = close)
            }
            IconButton(onClick = close, Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp).size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f))) {
                Ic(R.drawable.ic_close, "Close", tint = Color.White)
            }
            if (count > 1) Text("${pager.currentPage + 1} / $count", Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp), color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** How far a picture zoomed [scale] times in [box] may move: never off the screen. */
internal fun within(offset: Offset, scale: Float, box: IntSize): Offset {
    val x = box.width * (scale - 1) / 2
    val y = box.height * (scale - 1) / 2
    return Offset(offset.x.coerceIn(-x, x), offset.y.coerceIn(-y, y))
}

@Composable
private fun Zoomable(bitmap: ImageBitmap, description: String, shown: Boolean, onZoom: (Boolean) -> Unit, onTap: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    // Another one was swiped to: this one is whole again when it's back.
    LaunchedEffect(shown) {
        if (!shown) {
            scale = 1f
            offset = Offset.Zero
        }
    }
    /** Zooms to [to], with what's under [at] staying there. */
    fun zoom(to: Float, at: Offset, box: IntSize) {
        val new = to.coerceIn(1f, MOST)
        val from = at - Offset(box.width / 2f, box.height / 2f)
        offset = within(from - (from - offset) * (new / scale), new, box)
        scale = new
        onZoom(new > 1f)
    }
    Image(
        bitmap, description,
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoom(if (scale > 1f) 1f else DOUBLE, it, size) }, onTap = { onTap() }) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val e = awaitPointerEvent()
                        // One finger on a whole picture is a swipe to the next one, or a tap: left alone.
                        val fingers = e.changes.count { it.pressed }
                        if (fingers > 1 || fingers == 1 && scale > 1f) {
                            val pan = e.calculatePan()
                            if (fingers > 1) zoom(scale * e.calculateZoom(), e.calculateCentroid(), size)
                            offset = within(offset + pan, scale, size)
                            if (fingers > 1 || pan != Offset.Zero) e.changes.forEach { it.consume() }
                        }
                    } while (e.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
        contentScale = ContentScale.Fit,
    )
}
