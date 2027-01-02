package app.printdesk.live

/**
 * Takes a camera's video (D121) out of the fragmented MP4 the server sends it in, for a decoder that wants
 * H.264 itself. Each piece is whole, as the server sends them. Both answer null for what is not such a piece.
 */
object CameraVideo {
  /** What a decoder needs before any picture: its parameter sets, and the size. */
  class Start(val sequence: ByteArray, val picture: ByteArray, val width: Int, val height: Int)

  fun start(bytes: ByteArray): Start? {
    // The boxes before `avc1`'s own are behind fixed fields, so that a search is simpler than going down the tree.
    val table = find(bytes, "stsd", 0) ?: return null
    val entry = find(bytes, "avc1", table) ?: return null
    val config = find(bytes, "avcC", entry) ?: return null
    return try {
      val width = bytes.short(entry + 24)
      val height = bytes.short(entry + 26)
      if (bytes[config + 5].toInt() and 0x1F != 1) return null
      val sequence = bytes.behindLength(config + 6)
      val at = config + 8 + sequence.size
      if (bytes[at].toInt() != 1) return null
      Start(sequence, bytes.behindLength(at + 1), width, height)
    } catch (_: IndexOutOfBoundsException) {
      null
    }
  }

  /** One picture, whose parts are each behind four bytes of length. */
  fun sample(bytes: ByteArray): ByteArray? {
    var at = 0
    while (at + 8 <= bytes.size) {
      val size = (bytes.short(at) shl 16) or bytes.short(at + 2)
      if (size < 8 || size > bytes.size - at) return null
      if (bytes.isAt(at + 4, "mdat")) return bytes.copyOfRange(at + 8, at + size).takeIf { it.isNotEmpty() }
      at += size
    }
    return null
  }

  /** Where what is in the first box of that [type] after [from] begins. */
  private fun find(bytes: ByteArray, type: String, from: Int): Int? = (from..bytes.size - 4).firstOrNull { bytes.isAt(it, type) }?.plus(4)

  private fun ByteArray.isAt(at: Int, type: String) = type.indices.all { this[at + it].toInt() == type[it].code }
  private fun ByteArray.short(at: Int) = ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)
  private fun ByteArray.behindLength(at: Int): ByteArray = short(at).let { if (at + 2 + it > size) throw IndexOutOfBoundsException() else copyOfRange(at + 2, at + 2 + it) }
}
