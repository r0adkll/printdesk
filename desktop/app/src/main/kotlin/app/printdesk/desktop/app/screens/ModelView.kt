package app.printdesk.desktop.app.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import app.printdesk.desktop.Solid
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo

/** Where the model starts: turned a little and tipped toward the viewer, so three sides show. */
private const val YAW = 0.6f
private const val PITCH = 0.55f

/**
 * A model to turn by hand (D84): drag turns it, the wheel or a pinch on the trackpad zooms.
 * [colors] are RGB, one per slot of [solid]. [reset] going up puts the view back as it started.
 */
@Composable
internal fun ModelView(solid: Solid, colors: List<Int>, description: String, reset: Int, modifier: Modifier = Modifier) {
  var yaw by remember(solid, reset) { mutableFloatStateOf(YAW) }
  var pitch by remember(solid, reset) { mutableFloatStateOf(PITCH) }
  var zoom by remember(solid, reset) { mutableFloatStateOf(1f) }
  var size by remember { mutableStateOf(IntSize.Zero) }
  var image by remember { mutableStateOf<ImageBitmap?>(null) }

  // One picture at a time, always of the newest view: turns that arrive while one is drawn are skipped over.
  LaunchedEffect(solid, colors) {
    snapshotFlow { listOf(yaw, pitch, zoom, size.width.toFloat(), size.height.toFloat()) }.conflate().collect { (y, p, z) ->
      val (width, height) = size
      if (width > 0 && height > 0) {
        image = withContext(Dispatchers.Default) {
          val pixels = solid.render(width, height, y, p, z, colors.toIntArray(), 0)
          // ARGB ints, least byte first, are the bytes Skia's native pixels want.
          val bytes = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asIntBuffer().put(pixels) }.array()
          Bitmap().apply { allocPixels(ImageInfo.makeN32(width, height, ColorAlphaType.PREMUL)); installPixels(bytes) }.asComposeImageBitmap()
        }
      }
    }
  }

  Box(
    modifier.onSizeChanged { size = it }.semantics { contentDescription = description }
      .pointerInput(solid) {
        detectDragGestures { change, drag ->
          change.consume()
          yaw -= drag.x * 0.008f
          pitch = (pitch + drag.y * 0.008f).coerceIn(-1.5f, 1.5f)
        }
      }
      .pointerInput(solid) {
        awaitPointerEventScope {
          while (true) {
            val event = awaitPointerEvent()
            if (event.type == PointerEventType.Scroll) zoom = (zoom * (1f - event.changes.first().scrollDelta.y * 0.06f)).coerceIn(0.4f, 12f)
          }
        }
      },
  ) {
    image?.let { Image(it, contentDescription = null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds) }
  }
}
