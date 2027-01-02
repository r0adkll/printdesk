package app.printdesk.server

/*
 * Just enough of H.264 to pass a camera's video on without decoding it (D121): putting RTP packets
 * back together (RFC 6184), and reading the picture's size (ITU-T H.264, 7.3.2.1).
 */

internal const val NAL_SLICE = 1
internal const val NAL_IDR = 5
internal const val NAL_SPS = 7
internal const val NAL_PPS = 8

internal val ByteArray.nalType get() = if (isEmpty()) 0 else this[0].toInt() and 0x1F

/** One picture, as the pieces it came in. [rtpTime] is in ninety-thousandths of a second from anywhere. */
internal class AccessUnit(val nals: List<ByteArray>, val rtpTime: Long) {
  /**
   * Whether a decoder can begin here. Some encoders never send an IDR picture after the first, but put the
   * parameter sets before each picture that stands on its own.
   */
  val isKey: Boolean get() = nals.any { it.nalType == NAL_IDR } || (nals.any { it.nalType == NAL_SPS } && nals.any { it.nalType == NAL_SLICE })
}

/** Puts pictures together from RTP packets in the order they were sent, which TCP sees to. */
internal class H264Packets(private val finished: (AccessUnit) -> Unit) {
  private val nals = mutableListOf<ByteArray>()
  private var size = 0
  private var time = 0L
  private var sequence = -1
  private val fragment = java.io.ByteArrayOutputStream()
  private var hasFragment = false
  /** Set when something was missed, as what follows cannot be decoded until a picture stands on its own. */
  private var isBroken = false

  fun take(packet: ByteArray) {
    if (packet.size < 12 || packet[0].toInt() and 0xC0 != 0x80) return
    val first = packet[0].toInt() and 0xFF
    var at = 12 + 4 * (first and 0x0F)
    if (first and 0x10 != 0) {
      if (at + 4 > packet.size) return
      at += 4 + 4 * packet.short(at + 2)
    }
    val end = packet.size - if (first and 0x20 != 0) packet.last().toInt() and 0xFF else 0
    if (at >= end) return
    val isLast = packet[1].toInt() and 0x80 != 0
    val number = packet.short(2)
    val stamp = (packet.short(4).toLong() shl 16) or packet.short(6).toLong()
    if (sequence >= 0 && number != (sequence + 1) and 0xFFFF) lose()
    sequence = number
    if (nals.isNotEmpty() && stamp != time) finish()
    time = stamp

    when (val type = packet[at].toInt() and 0x1F) {
      in 1..23 -> add(packet.copyOfRange(at, end))
      24 -> { // several in one
        at++
        while (at + 2 < end) {
          val length = packet.short(at)
          at += 2
          if (length == 0 || at + length > end) return lose()
          add(packet.copyOfRange(at, at + length))
          at += length
        }
      }
      28 -> { // one in several
        if (at + 2 > end) return
        val head = packet[at + 1].toInt()
        if (head and 0x80 != 0) {
          fragment.reset()
          fragment.write((packet[at].toInt() and 0xE0) or (head and 0x1F))
          hasFragment = true
        }
        if (!hasFragment) return
        fragment.write(packet, at + 2, end - at - 2)
        if (size + fragment.size() > MAX_PICTURE) return lose()
        if (head and 0x40 != 0) {
          hasFragment = false
          add(fragment.toByteArray())
        }
      }
      else -> if (type != 0) lose()
    }
    if (isLast && nals.isNotEmpty()) finish()
  }

  private fun add(nal: ByteArray) {
    // Where an encoder neither marks the last packet of a picture nor moves its clock on: the first slice of the next begins with a 1.
    if (nal.startsPicture() && nals.any { it.nalType == NAL_SLICE || it.nalType == NAL_IDR }) finish()
    size += nal.size
    if (size > MAX_PICTURE || nals.size >= MAX_NALS) return lose()
    nals += nal
  }

  private fun ByteArray.startsPicture() = (nalType == NAL_SLICE || nalType == NAL_IDR) && this.size > 1 && this[1].toInt() and 0x80 != 0

  private fun lose() {
    nals.clear()
    size = 0
    hasFragment = false
    isBroken = true
  }

  private fun finish() {
    val unit = AccessUnit(nals.toList(), time)
    nals.clear()
    size = 0
    if (unit.isKey) isBroken = false
    if (!isBroken) finished(unit)
  }

  private fun ByteArray.short(at: Int) = ((this[at].toInt() and 0xFF) shl 8) or (this[at + 1].toInt() and 0xFF)

  private companion object {
    const val MAX_PICTURE = 4 * 1024 * 1024
    const val MAX_NALS = 1000
  }
}

/** What a sequence parameter set says that a player has to know. */
internal class VideoShape(val codec: String, val width: Int, val height: Int) {
  companion object {
    /** Null when [sps] makes no sense. */
    fun of(sps: ByteArray): VideoShape? = try {
      if (sps.size < 4) null else read(sps)
    } catch (_: IndexOutOfBoundsException) {
      null
    }

    private fun read(sps: ByteArray): VideoShape? {
      val profile = sps[1].toInt() and 0xFF
      val bits = Bits(sps.withoutEscapes(), 4)
      bits.number()
      var chroma = 1
      var isSplit = false
      if (profile in WITH_CHROMA) {
        chroma = bits.number()
        if (chroma == 3) isSplit = bits.bit()
        bits.number()
        bits.number()
        bits.bit()
        if (bits.bit()) repeat(if (chroma == 3) 12 else 8) { if (bits.bit()) bits.skipScaling(if (it < 6) 16 else 64) }
      }
      bits.number()
      when (bits.number()) {
        0 -> bits.number()
        1 -> {
          bits.bit()
          bits.number()
          bits.number()
          val count = bits.number()
          if (count > 255) return null
          repeat(count) { bits.number() }
        }
      }
      bits.number()
      bits.bit()
      val across = bits.number() + 1
      val down = bits.number() + 1
      val isProgressive = bits.bit()
      if (!isProgressive) bits.bit()
      bits.bit()
      var width = across * 16
      var height = down * 16 * if (isProgressive) 1 else 2
      if (bits.bit()) {
        val isPlain = chroma == 0 || isSplit
        val unitX = if (isPlain || chroma == 3) 1 else 2
        val unitY = (if (isPlain || chroma != 1) 1 else 2) * if (isProgressive) 1 else 2
        width -= (bits.number() + bits.number()) * unitX
        height -= (bits.number() + bits.number()) * unitY
      }
      if (width !in 16..8192 || height !in 16..8192) return null
      return VideoShape("avc1.%02X%02X%02X".format(profile, sps[2].toInt() and 0xFF, sps[3].toInt() and 0xFF), width, height)
    }

    private val WITH_CHROMA = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

    /** A 3 is put after two zeros, so that the data never looks like the start of the next piece. */
    private fun ByteArray.withoutEscapes(): ByteArray {
      val out = java.io.ByteArrayOutputStream(size)
      var zeros = 0
      for (byte in this) {
        if (zeros >= 2 && byte.toInt() == 3) {
          zeros = 0
          continue
        }
        zeros = if (byte.toInt() == 0) zeros + 1 else 0
        out.write(byte.toInt())
      }
      return out.toByteArray()
    }
  }

  private class Bits(private val bytes: ByteArray, start: Int) {
    private var at = start * 8

    fun bit(): Boolean {
      val bit = (bytes[at shr 3].toInt() shr (7 - (at and 7))) and 1
      at++
      return bit == 1
    }

    /** An unsigned Exp-Golomb number. */
    fun number(): Int {
      var zeros = 0
      while (!bit()) if (++zeros > 31) throw IndexOutOfBoundsException()
      var value = 1L
      repeat(zeros) { value = value shl 1 or if (bit()) 1 else 0 }
      return (value - 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun signed(): Int = number().let { if (it % 2 == 0) -(it / 2) else it / 2 + 1 }

    fun skipScaling(count: Int) {
      var last = 8
      var next = 8
      repeat(count) {
        if (next != 0) next = (last + signed() + 256) % 256
        if (next != 0) last = next
      }
    }
  }
}
