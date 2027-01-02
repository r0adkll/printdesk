package app.printdesk.desktop.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import app.printdesk.live.CameraVideo
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue

/** Two seconds of video of [DrawnScene], as the server sent it from a simulated camera: how it starts, then each picture. */
object DrawnVideo {
  val pieces: List<ByteArray> by lazy {
    val all = checkNotNull(javaClass.getResourceAsStream("/drawn.mp4")).readBytes()
    val pieces = mutableListOf<ByteArray>()
    var at = 0
    while (at < all.size) {
      // Two boxes to each: ftyp and moov, or moof and mdat.
      val first = ByteBuffer.wrap(all, at, 4).getInt()
      val both = first + ByteBuffer.wrap(all, at + first, 4).getInt()
      pieces += all.copyOfRange(at, at + both)
      at += both
    }
    pieces
  }
}

class MacVideoDecoderTest {
  @Test
  fun `the parts a decoder needs are taken out of what the server sends`() {
    val start = assertNotNull(CameraVideo.start(DrawnVideo.pieces[0]))
    assertEquals(640 to 360, start.width to start.height)
    assertEquals(listOf(7, 8), listOf(start.sequence, start.picture).map { it[0].toInt() and 0x1F })
    for (piece in DrawnVideo.pieces.drop(1)) assertEquals(0, assertNotNull(CameraVideo.sample(piece))[0].toInt())
    assertNull(CameraVideo.start(DrawnVideo.pieces[1]))
    assertNull(CameraVideo.sample(DrawnVideo.pieces[0]))
    for (size in listOf(0, 7, 300)) {
      assertNull(CameraVideo.start(DrawnVideo.pieces[0].copyOf(size)), "$size bytes")
      assertNull(CameraVideo.sample(DrawnVideo.pieces[1].copyOf(size)), "$size bytes")
    }
  }

  @Test
  fun `the Mac decodes a camera's video, and goes on after a picture that is broken`() {
    assumeTrue(System.getProperty("os.name").startsWith("Mac"))
    val decoder = assertNotNull(MacVideoDecoder.create(CameraVideo.start(DrawnVideo.pieces[0])!!))
    decoder.use {
      val pictures = DrawnVideo.pieces.drop(1).map { piece -> assertNotNull(decoder.decode(CameraVideo.sample(piece)!!)) }
      assertEquals(30, pictures.size)
      pictures.forEachIndexed { at, picture -> assertLooksLike(DrawnScene.image(at).let { image -> { x, y -> image.getRGB(x, y) } }, picture, "picture $at") }
      decoder.decode(ByteArray(50) { 1 })
      assertNotNull(decoder.decode(CameraVideo.sample(DrawnVideo.pieces[1])!!))
    }
    assertNull(decoder.decode(CameraVideo.sample(DrawnVideo.pieces[1])!!), "it is closed")
    assertNull(MacVideoDecoder.create(CameraVideo.Start(ByteArray(4), ByteArray(4), 640, 360)))
  }

  private fun assertLooksLike(expected: (Int, Int) -> Int, picture: ImageBitmap, what: String) {
    assertEquals(640 to 360, picture.width to picture.height)
    val seen = picture.toPixelMap()
    var apart = 0.0
    var count = 0
    for (x in 4 until 640 step 12) for (y in 4 until 360 step 12) {
      val rgb = expected(x, y)
      val color = seen[x, y]
      apart += abs((rgb shr 16 and 0xFF) / 255.0 - color.red) + abs((rgb shr 8 and 0xFF) / 255.0 - color.green) + abs((rgb and 0xFF) / 255.0 - color.blue)
      count += 3
    }
    assertTrue(apart / count < 0.03, "$what is ${apart / count} off")
  }
}
