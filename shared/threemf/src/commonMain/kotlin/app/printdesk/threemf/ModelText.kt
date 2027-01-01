package app.printdesk.threemf

/**
 * One mesh as it stands in the text of a model file. [vertices] holds x, y, z in the mesh's own
 * frame; [triangles] three vertex numbers each; [tags] where each `<triangle>` starts in the file.
 */
internal class MeshText(val vertices: FloatArray, val triangles: IntArray, val tags: IntArray)

/**
 * Reads meshes straight from a model file's bytes, remembering where each triangle is written, so
 * that one attribute can be changed and every other byte left as it was. One pass, no tree: these
 * files run to tens of megabytes.
 */
internal object ModelText {
  private const val LT = '<'.code.toByte()
  private const val GT = '>'.code.toByte()
  private const val SLASH = '/'.code.toByte()
  private const val EQUALS = '='.code.toByte()
  private const val QUOTE = '"'.code.toByte()
  private const val APOSTROPHE = '\''.code.toByte()

  /** The meshes of the objects in [ids], by object id. */
  fun meshes(bytes: ByteArray, ids: Set<String>): Map<String, MeshText> {
    val out = HashMap<String, MeshText>()
    var current: String? = null
    val vertices = Floats()
    val triangles = Ints()
    val tags = Ints()
    var at = 0
    while (true) {
      at = indexOf(bytes, LT, at)
      if (at < 0) return out
      when {
        bytes.has("<!--", at) -> { at = after(bytes, "-->", at); continue }
        bytes.has("<![CDATA[", at) -> { at = after(bytes, "]]>", at); continue }
        bytes.has("<?", at) -> { at = after(bytes, "?>", at); continue }
      }
      val end = tagEnd(bytes, at)
      if (bytes.isTag("object", at)) {
        var id: String? = null
        attributes(bytes, at, end) { name, nameEnd, value, valueEnd -> if (bytes.reads("id", name, nameEnd)) id = bytes.decodeToString(value, valueEnd) }
        current = id?.takeIf { it in ids }
      } else if (bytes.has("</object>", at)) {
        current?.let { out[it] = MeshText(vertices.take(), triangles.take(), tags.take()) }
        current = null
      } else if (current != null && bytes.isTag("vertex", at)) {
        var x = Float.NaN; var y = Float.NaN; var z = Float.NaN
        attributes(bytes, at, end) { name, nameEnd, value, valueEnd ->
          if (nameEnd - name == 1) {
            val number = bytes.decodeToString(value, valueEnd).toFloatOrNull() ?: Float.NaN
            when (bytes[name].toInt().toChar()) { 'x' -> x = number; 'y' -> y = number; 'z' -> z = number }
          }
        }
        if (x.isNaN() || y.isNaN() || z.isNaN()) throw XmlParseException("a vertex at $at is not three numbers")
        vertices.add(x); vertices.add(y); vertices.add(z)
      } else if (current != null && bytes.isTag("triangle", at)) {
        var a = -1; var b = -1; var c = -1
        attributes(bytes, at, end) { name, nameEnd, value, valueEnd ->
          if (nameEnd - name == 2 && bytes[name].toInt().toChar() == 'v') {
            val number = bytes.decodeToString(value, valueEnd).toIntOrNull() ?: -1
            when (bytes[name + 1].toInt().toChar()) { '1' -> a = number; '2' -> b = number; '3' -> c = number }
          }
        }
        val count = vertices.size / 3
        if (a !in 0 until count || b !in 0 until count || c !in 0 until count) throw XmlParseException("the triangle at $at points at a vertex that is not there")
        triangles.add(a); triangles.add(b); triangles.add(c)
        tags.add(at)
      }
      at = end
    }
  }

  /**
   * [bytes] with the [attribute] of some tags changed. [values] gives, for where a tag starts, what
   * the attribute is to say, or null for it to go. Nothing else is touched.
   */
  fun withAttribute(bytes: ByteArray, attribute: String, values: Map<Int, String?>): ByteArray {
    class Edit(val from: Int, val to: Int, val text: ByteArray)
    val edits = ArrayList<Edit>()
    for ((tag, value) in values.entries.sortedBy { it.key }) {
      val end = tagEnd(bytes, tag)
      var found = false
      attributes(bytes, tag, end) { name, nameEnd, start, valueEnd ->
        if (bytes.reads(attribute, name, nameEnd)) {
          found = true
          if (value != null) {
            edits += Edit(start, valueEnd, value.encodeToByteArray())
          } else {
            // With the space before it, as if it had never been written.
            var from = name
            while (isSpace(bytes[from - 1])) from--
            edits += Edit(from, valueEnd + 1, ByteArray(0))
          }
        }
      }
      if (!found && value != null) {
        var to = end - 1
        if (bytes[to - 1] == SLASH) to--
        while (isSpace(bytes[to - 1])) to--
        edits += Edit(to, to, " $attribute=\"$value\"".encodeToByteArray())
      }
    }
    val out = ByteArray(bytes.size + edits.sumOf { it.text.size - (it.to - it.from) })
    var read = 0
    var write = 0
    for (edit in edits) {
      bytes.copyInto(out, write, read, edit.from)
      write += edit.from - read
      edit.text.copyInto(out, write)
      write += edit.text.size
      read = edit.to
    }
    bytes.copyInto(out, write, read, bytes.size)
    return out
  }

  /** Whether the tag starting at [tag] has [attribute]. */
  fun has(bytes: ByteArray, tag: Int, attribute: String): Boolean {
    var found = false
    attributes(bytes, tag, tagEnd(bytes, tag)) { name, nameEnd, _, _ -> if (bytes.reads(attribute, name, nameEnd)) found = true }
    return found
  }

  /** Calls [visit] with where each attribute's name starts and ends and where its value does, inside the quotes. */
  private inline fun attributes(bytes: ByteArray, tag: Int, end: Int, visit: (Int, Int, Int, Int) -> Unit) {
    var i = tag + 1
    while (i < end && !isSpace(bytes[i]) && bytes[i] != GT) i++
    while (i < end) {
      while (i < end && isSpace(bytes[i])) i++
      if (i >= end || bytes[i] == SLASH || bytes[i] == GT) return
      val name = i
      while (i < end && bytes[i] != EQUALS && !isSpace(bytes[i])) i++
      val nameEnd = i
      while (i < end && bytes[i] != QUOTE && bytes[i] != APOSTROPHE) i++
      if (i >= end) return
      val close = indexOf(bytes, bytes[i], i + 1)
      if (close < 0 || close >= end) return
      visit(name, nameEnd, i + 1, close)
      i = close + 1
    }
  }

  /** Just past the `>` that closes the tag starting at [at]; one inside quotes does not close it. */
  private fun tagEnd(bytes: ByteArray, at: Int): Int {
    var i = at + 1
    while (i < bytes.size) {
      when (val b = bytes[i]) {
        GT -> return i + 1
        QUOTE, APOSTROPHE -> i = indexOf(bytes, b, i + 1).also { if (it < 0) throw XmlParseException("unterminated value in the tag at $at") }
      }
      i++
    }
    throw XmlParseException("unterminated tag at $at")
  }

  private fun indexOf(bytes: ByteArray, wanted: Byte, from: Int): Int {
    for (i in from until bytes.size) if (bytes[i] == wanted) return i
    return -1
  }

  private fun after(bytes: ByteArray, token: String, from: Int): Int {
    for (i in from..bytes.size - token.length) if (bytes.has(token, i)) return i + token.length
    throw XmlParseException("unterminated '$token' section at $from")
  }

  private fun ByteArray.has(text: String, at: Int): Boolean {
    if (at + text.length > size) return false
    for (i in text.indices) if (this[at + i] != text[i].code.toByte()) return false
    return true
  }

  private fun ByteArray.reads(text: String, from: Int, to: Int) = to - from == text.length && has(text, from)

  /** True for an opening tag of exactly this [name]: `<object ` but not `<objects>`. */
  private fun ByteArray.isTag(name: String, at: Int): Boolean {
    if (!has(name, at + 1)) return false
    val next = getOrNull(at + 1 + name.length) ?: return false
    return isSpace(next) || next == GT || next == SLASH
  }

  private fun isSpace(b: Byte) = b == 32.toByte() || b in 9..13

  private class Floats {
    private var held = FloatArray(1024)
    var size = 0
      private set
    fun add(value: Float) { if (size == held.size) held = held.copyOf(size * 2); held[size++] = value }
    fun take() = held.copyOf(size).also { size = 0 }
  }

  private class Ints {
    private var held = IntArray(1024)
    private var size = 0
    fun add(value: Int) { if (size == held.size) held = held.copyOf(size * 2); held[size++] = value }
    fun take() = held.copyOf(size).also { size = 0 }
  }
}
