package app.printdesk.server

import java.io.ByteArrayOutputStream

/**
 * Writes H.264 as fragmented MP4 (ISO/IEC 14496-12 and -15), which browsers take in pieces through
 * Media Source Extensions: one [start], and then a [fragment] for each picture. Nothing is decoded
 * or encoded, so this costs next to nothing.
 */
internal object Mp4 {
  /** Ticks to a second, as in RTP. */
  const val SECOND = 90_000

  fun start(shape: VideoShape, sps: ByteArray, pps: ByteArray): ByteArray {
    val matrix = ints(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)
    val avcC = box("avcC", bytes(1, sps[1].toInt(), sps[2].toInt(), sps[3].toInt(), 0xFF, 0xE1), short(sps.size), sps, bytes(1), short(pps.size), pps)
    val avc1 = box(
      "avc1", ByteArray(6), short(1), ByteArray(16), short(shape.width), short(shape.height), ints(0x480000, 0x480000, 0), short(1), ByteArray(32), short(0x18), short(0xFFFF), avcC,
    )
    val table = box("stbl", box("stsd", ints(0, 1), avc1), box("stts", ints(0, 0)), box("stsc", ints(0, 0)), box("stsz", ints(0, 0, 0)), box("stco", ints(0, 0)))
    val media = box(
      "mdia",
      box("mdhd", ints(0, 0, 0, SECOND, 0, 0x55C40000)),
      box("hdlr", ints(0, 0), "vide".encodeToByteArray(), ByteArray(12), bytes(0)),
      box("minf", box("vmhd", ints(1, 0, 0)), box("dinf", box("dref", ints(0, 1), box("url ", ints(1)))), table),
    )
    return box("ftyp", "iso5".encodeToByteArray(), ints(0x200), "iso5iso6avc1mp41".encodeToByteArray()) + box(
      "moov",
      box("mvhd", ints(0, 0, 0, SECOND, 0, 0x10000, 0x1000000, 0, 0), matrix, ByteArray(24), ints(2)),
      box("trak", box("tkhd", ints(3, 0, 0, 1, 0, 0, 0, 0, 0, 0), matrix, ints(shape.width shl 16, shape.height shl 16)), media),
      box("mvex", box("trex", ints(0, 1, 1, 0, 0, 0))),
    )
  }

  /** One picture, whose [sample] is as [sample] makes it, at [time] for [duration]. */
  fun fragment(number: Int, time: Long, duration: Int, sample: ByteArray, isKey: Boolean): ByteArray {
    fun moof(offset: Int) = box(
      "moof",
      box("mfhd", ints(0, number)),
      box(
        "traf",
        box("tfhd", ints(0x020000, 1)),
        box("tfdt", ints(0x01000000, (time shr 32).toInt(), time.toInt())),
        // The flags say what it takes to decode: nothing else, or the pictures before.
        box("trun", ints(0x000701, 1, offset, duration, sample.size, if (isKey) 0x02000000 else 0x01010000)),
      ),
    )
    return moof(moof(0).size + 8) + box("mdat", sample)
  }

  /** The pieces of a picture that a decoder needs, each behind its length. */
  fun sample(nals: List<ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
    for (nal in nals) if (nal.nalType == NAL_SLICE || nal.nalType == NAL_IDR) {
      out.write(ints(nal.size))
      out.write(nal)
    }
  }.toByteArray()

  private fun box(type: String, vararg parts: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
    out.write(ints(8 + parts.sumOf { it.size }))
    out.write(type.encodeToByteArray())
    parts.forEach(out::write)
  }.toByteArray()

  private fun ints(vararg values: Int) = ByteArray(values.size * 4) { (values[it / 4] shr (24 - it % 4 * 8)).toByte() }
  private fun short(value: Int) = bytes(value shr 8, value)
  private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}

/**
 * Turns pictures into what viewers are sent. It holds each picture until the next, to know how long it is shown.
 *
 * Times go by when pictures arrive, as some printers' clocks stand still or jump by hours. The printer's
 * clock is used only for the small steps between, where it agrees with that.
 */
internal class VideoPieces(private val seen: (CameraPart) -> Unit, private val now: () -> Long = ::ticks) {
  private var sps: ByteArray? = null
  private var pps: ByteArray? = null
  private var number = 0
  private var hasStarted = false
  private var held: Held? = null

  private class Held(val sample: ByteArray, val isKey: Boolean, val time: Long, val rtpTime: Long)

  /** From the printer's description, before any picture. */
  fun parameters(nals: List<ByteArray>) = nals.forEach(::keep)

  private fun keep(nal: ByteArray): Boolean {
    val old = if (nal.nalType == NAL_SPS) sps else pps
    if (old != null && old.contentEquals(nal)) return false
    when (nal.nalType) {
      NAL_SPS -> sps = nal
      NAL_PPS -> pps = nal
      else -> return false
    }
    return true
  }

  /** False when the video cannot be shown, for what its parameters say. */
  fun take(unit: AccessUnit): Boolean {
    val isNew = unit.nals.count { (it.nalType == NAL_SPS || it.nalType == NAL_PPS) && keep(it) } > 0
    val sample = Mp4.sample(unit.nals)
    if (sample.isEmpty()) return true
    if (!hasStarted && !unit.isKey) return true
    val time = held?.let { timeAfter(it, unit.rtpTime) } ?: now()
    held?.let { pass(it, (time - it.time).toInt()) }
    held = null
    if (!hasStarted || isNew) {
      val sps = sps ?: return true
      val pps = pps ?: return true
      val shape = VideoShape.of(sps) ?: return false
      seen(CameraPart.VideoStart(Mp4.start(shape, sps, pps), shape.codec, shape.width, shape.height))
      hasStarted = true
    }
    held = Held(sample, unit.isKey, time, unit.rtpTime)
    return true
  }

  private fun timeAfter(last: Held, rtpTime: Long): Long {
    val arrived = now()
    val step = (rtpTime - last.rtpTime) and 0xFFFFFFFFL
    val told = last.time + step
    return if (step in 1..5L * Mp4.SECOND && told in arrived - TRUSTED..arrived + TRUSTED) told else maxOf(arrived, last.time + SHORTEST)
  }

  private fun pass(held: Held, duration: Int) = seen(CameraPart.VideoPicture(Mp4.fragment(++number, held.time, duration, held.sample, held.isKey), held.isKey, held.sample, duration))

  private companion object {
    /** How far the printer's clock may be from ours before it is not believed. */
    const val TRUSTED = Mp4.SECOND / 2
    const val SHORTEST = Mp4.SECOND / 100

    /** The same for every connection, so that a viewer's clock runs on over a break. */
    val began = System.nanoTime()

    fun ticks(): Long = Mp4.SECOND + (System.nanoTime() - began) / 1_000 * 9 / 100
  }
}
