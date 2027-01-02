package app.printdesk.desktop.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.printdesk.live.CameraVideo
import com.sun.jna.Callback
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/** Turns the pictures of a camera's video (D121) into ones to show. To be used by one thread at a time. */
interface VideoDecoder : AutoCloseable {
  /** In the order they were sent. Null for a picture that cannot be decoded, which the next may not depend on. */
  fun decode(sample: ByteArray): ImageBitmap?
}

/**
 * The Mac's own decoder, from its `VideoToolbox` framework: it uses the graphics chip, and adds nothing
 * to the app. Called directly, as [MacNotifier] does with notifications.
 */
internal class MacVideoDecoder private constructor(start: CameraVideo.Start) : VideoDecoder {
  /** To be let go of in the end, newest first. */
  private val owned = ArrayDeque<Pointer>()
  private var session: Pointer? = null
  private val format: Pointer
  private var decoded: ImageBitmap? = null

  /** Called from within [decode], before that goes on. What it is also told of times is left out: nothing here needs it. */
  private val output = object : Callback {
    @Suppress("unused") fun callback(self: Pointer?, frame: Pointer?, status: Int, flags: Int, image: Pointer?) {
      if (status == 0 && image != null) decoded = runCatching { copy(image) }.getOrNull()
    }
  }

  init {
    try {
      format = owned("a format") { made ->
        val sets = listOf(start.sequence, start.picture).map { set -> Memory(set.size.toLong()).apply { write(0, set, 0, set.size) } }
        val places = Memory(16).apply { sets.forEachIndexed { at, set -> setPointer(at * 8L, set) } }
        val sizes = Memory(16).apply { sets.forEachIndexed { at, set -> setLong(at * 8L, set.size()) } }
        media.getFunction("CMVideoFormatDescriptionCreateFromH264ParameterSets").invokeInt(arrayOf(null, 2L, places, sizes, LENGTH_BYTES, made)).also { java.lang.ref.Reference.reachabilityFence(sets) }
      }
      val back = Memory(16).apply {
        setPointer(0, com.sun.jna.CallbackReference.getFunctionPointer(output))
        setPointer(8, null)
      }
      session = owned("a session") { toolbox.getFunction("VTDecompressionSessionCreate").invokeInt(arrayOf(null, format, null, asBgra(), back, it)) }
    } catch (e: Throwable) {
      close()
      throw e
    }
  }

  override fun decode(sample: ByteArray): ImageBitmap? {
    val session = session ?: return null
    decoded = null
    val mine = owned.size
    try {
      val block = owned("a block") { media.getFunction("CMBlockBufferCreateWithMemoryBlock").invokeInt(arrayOf(null, null, sample.size.toLong(), null, null, 0L, sample.size.toLong(), ALLOCATE_NOW, it)) }
      if (media.getFunction("CMBlockBufferReplaceDataBytes").invokeInt(arrayOf(sample, block, 0L, sample.size.toLong())) != 0) return null
      val size = Memory(8).apply { setLong(0, sample.size.toLong()) }
      val buffer = owned("a sample") { media.getFunction("CMSampleBufferCreateReady").invokeInt(arrayOf(null, block, format, 1L, 0L, null, 1L, size, it)) }
      // Without the flag for it to work on by itself, it has called [output] by the time it returns.
      toolbox.getFunction("VTDecompressionSessionDecodeFrame").invokeInt(arrayOf(session, buffer, 0, null, null))
      return decoded
    } catch (_: IllegalStateException) {
      return null
    } finally {
      decoded = null
      while (owned.size > mine) release(owned.removeLast())
    }
  }

  override fun close() {
    session?.let { toolbox.getFunction("VTDecompressionSessionInvalidate").invokeVoid(arrayOf(it)) }
    session = null
    while (owned.isNotEmpty()) release(owned.removeLast())
  }

  private fun copy(image: Pointer): ImageBitmap? {
    fun ask(name: String) = video.getFunction(name).invokeLong(arrayOf(image))
    if (video.getFunction("CVPixelBufferLockBaseAddress").invokeInt(arrayOf(image, READ_ONLY)) != 0) return null
    try {
      val width = ask("CVPixelBufferGetWidth").toInt()
      val height = ask("CVPixelBufferGetHeight").toInt()
      val row = ask("CVPixelBufferGetBytesPerRow").toInt()
      val pixels = video.getFunction("CVPixelBufferGetBaseAddress").invokePointer(arrayOf(image)) ?: return null
      return Image.makeRaster(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), pixels.getByteArray(0, row * height), row).toComposeImageBitmap()
    } finally {
      video.getFunction("CVPixelBufferUnlockBaseAddress").invokeInt(arrayOf(image, READ_ONLY))
    }
  }

  /** What to decode to: four bytes for each point, blue first. */
  private fun asBgra(): Pointer {
    val number = owned(foundation.getFunction("CFNumberCreate").invokePointer(arrayOf(null, INT_32, Memory(4).apply { setInt(0, BGRA) })))
    val keys = Memory(8).apply { setPointer(0, video.getGlobalVariableAddress("kCVPixelBufferPixelFormatTypeKey").getPointer(0)) }
    val values = Memory(8).apply { setPointer(0, number) }
    return owned(
      foundation.getFunction("CFDictionaryCreate").invokePointer(
        arrayOf(null, keys, values, 1L, foundation.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"), foundation.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks")),
      ),
    )
  }

  private fun owned(made: Pointer?): Pointer = checkNotNull(made) { "the system made nothing" }.also(owned::addLast)

  private fun owned(what: String, make: (PointerByReference) -> Int): Pointer {
    val made = PointerByReference()
    val status = make(made)
    check(status == 0) { "the system did not make $what: $status" }
    return owned(made.value)
  }

  private fun release(each: Pointer) = foundation.getFunction("CFRelease").invokeVoid(arrayOf(each))

  companion object {
    private const val LENGTH_BYTES = 4
    private const val ALLOCATE_NOW = 1
    private const val READ_ONLY = 1L
    private const val INT_32 = 3L
    private const val BGRA = 0x42475241

    private fun framework(name: String) = NativeLibrary.getInstance("/System/Library/Frameworks/$name.framework/$name")
    private val foundation by lazy { framework("CoreFoundation") }
    private val media by lazy { framework("CoreMedia") }
    private val video by lazy { framework("CoreVideo") }
    private val toolbox by lazy { framework("VideoToolbox") }

    /** Null anywhere but on a Mac, or when the system cannot decode that. */
    fun create(start: CameraVideo.Start): VideoDecoder? {
      if (!System.getProperty("os.name").orEmpty().startsWith("Mac") || Native.POINTER_SIZE != 8) return null
      return runCatching { MacVideoDecoder(start) }.getOrNull()
    }
  }
}
