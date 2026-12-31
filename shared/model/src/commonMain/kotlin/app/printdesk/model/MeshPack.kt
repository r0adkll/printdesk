package app.printdesk.model

/** The geometry of the parts of a job that fill one slot: x, y, z in millimetres per vertex, three vertex numbers per triangle. */
class MeshPart(val slotId: String, val vertices: FloatArray, val triangles: IntArray)

/**
 * A job's geometry as bytes, for a client to draw in three dimensions (D84). Little-endian: the
 * mark "PDM1", the number of parts, then for each its slot id (length, UTF-8), its vertex and
 * triangle counts, the vertices as floats and the triangles as ints.
 */
object MeshPack {
  private const val MARK = 0x314D4450

  fun encode(parts: List<MeshPart>): ByteArray {
    val ids = parts.map { it.slotId.encodeToByteArray() }
    val out = ByteArray(8 + parts.indices.sumOf { 12 + ids[it].size + parts[it].vertices.size * 4 + parts[it].triangles.size * 4 })
    var at = 0
    fun int(value: Int) { for (shift in 0..24 step 8) out[at++] = (value ushr shift).toByte() }
    int(MARK)
    int(parts.size)
    parts.forEachIndexed { index, part ->
      int(ids[index].size)
      ids[index].copyInto(out, at)
      at += ids[index].size
      int(part.vertices.size / 3)
      int(part.triangles.size / 3)
      for (value in part.vertices) int(value.toRawBits())
      for (value in part.triangles) int(value)
    }
    return out
  }

  /** Throws [IllegalArgumentException] for bytes that are not a pack. */
  fun decode(bytes: ByteArray): List<MeshPart> {
    var at = 0
    fun int(): Int {
      require(at + 4 <= bytes.size) { "the model is cut short" }
      val value = (bytes[at].toInt() and 255) or (bytes[at + 1].toInt() and 255 shl 8) or (bytes[at + 2].toInt() and 255 shl 16) or (bytes[at + 3].toInt() and 255 shl 24)
      at += 4
      return value
    }
    require(int() == MARK) { "not a model" }
    return List(int()) {
      val length = int()
      require(length >= 0 && at + length <= bytes.size) { "the model is cut short" }
      val slot = bytes.decodeToString(at, at + length)
      at += length
      val vertices = int()
      val triangles = int()
      require(vertices >= 0 && triangles >= 0 && at.toLong() + (vertices.toLong() + triangles) * 12 <= bytes.size) { "the model is cut short" }
      val points = FloatArray(vertices * 3) { Float.fromBits(int()) }
      val corners = IntArray(triangles * 3) { int().also { corner -> require(corner in 0 until vertices) { "the model names a vertex it does not have" } } }
      MeshPart(slot, points, corners)
    }
  }
}
