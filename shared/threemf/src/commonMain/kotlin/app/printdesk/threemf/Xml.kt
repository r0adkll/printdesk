package app.printdesk.threemf

/**
 * A small XML tree, enough for the config files inside a Bambu-flavored 3mf: elements, attributes
 * and text. Attribute and child order are kept so a parse followed by a write changes nothing that
 * a slicer cares about.
 */
sealed interface XmlNode

data class XmlText(val text: String) : XmlNode

class XmlElement(
  val name: String,
  val attributes: MutableMap<String, String> = LinkedHashMap(),
  val children: MutableList<XmlNode> = mutableListOf(),
) : XmlNode {

  fun elements(name: String): List<XmlElement> =
    children.filterIsInstance<XmlElement>().filter { it.name == name }

  /** Depth-first walk over this element and everything below it. */
  fun descendants(): Sequence<XmlElement> = sequence {
    yield(this@XmlElement)
    for (child in children) {
      if (child is XmlElement) yieldAll(child.descendants())
    }
  }
}

class XmlParseException(message: String) : Exception(message)

object Xml {

  fun parse(source: String): XmlElement = Parser(source).parseDocument()

  fun write(root: XmlElement): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    writeElement(root, 0)
  }

  private fun StringBuilder.writeElement(element: XmlElement, depth: Int) {
    val indent = "  ".repeat(depth)
    append(indent).append('<').append(element.name)
    for ((key, value) in element.attributes) {
      append(' ').append(key).append("=\"").append(escape(value)).append('"')
    }
    val meaningful = element.children.filter { it is XmlElement || (it is XmlText && it.text.isNotBlank()) }
    if (meaningful.isEmpty()) {
      append("/>\n")
      return
    }
    if (meaningful.all { it is XmlText }) {
      append('>')
      meaningful.forEach { append(escape((it as XmlText).text)) }
      append("</").append(element.name).append(">\n")
      return
    }
    append(">\n")
    for (child in meaningful) {
      when (child) {
        is XmlElement -> writeElement(child, depth + 1)
        is XmlText -> append(indent).append("  ").append(escape(child.text.trim())).append('\n')
      }
    }
    append(indent).append("</").append(element.name).append(">\n")
  }

  internal fun escape(value: String): String = buildString(value.length) {
    for (c in value) {
      when (c) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        else -> append(c)
      }
    }
  }

  internal fun unescape(value: String): String {
    if ('&' !in value) return value
    return buildString(value.length) {
      var i = 0
      while (i < value.length) {
        val c = value[i]
        val end = if (c == '&') value.indexOf(';', i) else -1
        if (end == -1) {
          append(c)
          i++
          continue
        }
        val entity = value.substring(i + 1, end)
        val replacement = when {
          entity == "amp" -> "&"
          entity == "lt" -> "<"
          entity == "gt" -> ">"
          entity == "quot" -> "\""
          entity == "apos" -> "'"
          entity.startsWith("#x") -> entity.drop(2).toIntOrNull(16)?.let(::codePoint)
          entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let(::codePoint)
          else -> null
        }
        if (replacement == null) {
          append(c)
          i++
        } else {
          append(replacement)
          i = end + 1
        }
      }
    }
  }

  private fun codePoint(code: Int): String =
    if (code < 0x10000) {
      code.toChar().toString()
    } else {
      val offset = code - 0x10000
      charArrayOf((0xD800 + (offset shr 10)).toChar(), (0xDC00 + (offset and 0x3FF)).toChar()).concatToString()
    }

  private class Parser(private val s: String) {
    private var i = 0

    fun parseDocument(): XmlElement {
      skipMisc()
      if (i >= s.length) throw XmlParseException("no root element")
      val root = parseElement()
      skipMisc()
      return root
    }

    /** Skips whitespace, the XML declaration, comments and doctype between top-level nodes. */
    private fun skipMisc() {
      while (i < s.length) {
        when {
          s[i].isWhitespace() || s[i] == '\uFEFF' -> i++
          s.startsWith("<?", i) -> i = indexAfter("?>")
          s.startsWith("<!--", i) -> i = indexAfter("-->")
          s.startsWith("<!", i) -> i = indexAfter(">")
          else -> return
        }
      }
    }

    private fun indexAfter(token: String): Int {
      val at = s.indexOf(token, i)
      if (at == -1) throw XmlParseException("unterminated '$token' section at $i")
      return at + token.length
    }

    private fun parseElement(): XmlElement {
      expect('<')
      val element = XmlElement(readName())
      while (true) {
        skipWhitespace()
        if (i >= s.length) throw XmlParseException("unterminated tag <${element.name}>")
        if (s.startsWith("/>", i)) {
          i += 2
          return element
        }
        if (s[i] == '>') {
          i++
          break
        }
        val key = readName()
        skipWhitespace()
        expect('=')
        skipWhitespace()
        val quote = s.getOrNull(i)
        if (quote != '"' && quote != '\'') throw XmlParseException("attribute '$key' has no quoted value at $i")
        val end = s.indexOf(quote, i + 1)
        if (end == -1) throw XmlParseException("unterminated value for attribute '$key'")
        element.attributes[key] = unescape(s.substring(i + 1, end))
        i = end + 1
      }
      while (true) {
        if (i >= s.length) throw XmlParseException("missing </${element.name}>")
        when {
          s.startsWith("</", i) -> {
            i += 2
            val closing = readName()
            if (closing != element.name) throw XmlParseException("expected </${element.name}> but found </$closing>")
            skipWhitespace()
            expect('>')
            return element
          }
          s.startsWith("<!--", i) -> i = indexAfter("-->")
          s.startsWith("<![CDATA[", i) -> {
            val end = s.indexOf("]]>", i)
            if (end == -1) throw XmlParseException("unterminated CDATA")
            element.children += XmlText(s.substring(i + 9, end))
            i = end + 3
          }
          s.startsWith("<?", i) -> i = indexAfter("?>")
          s[i] == '<' -> element.children += parseElement()
          else -> {
            val end = s.indexOf('<', i).let { if (it == -1) s.length else it }
            val text = s.substring(i, end)
            if (text.isNotBlank()) element.children += XmlText(unescape(text))
            i = end
          }
        }
      }
    }

    private fun readName(): String {
      val start = i
      while (i < s.length && !s[i].isWhitespace() && s[i] !in "=/>") i++
      if (i == start) throw XmlParseException("expected a name at $start")
      return s.substring(start, i)
    }

    private fun skipWhitespace() {
      while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun expect(c: Char) {
      if (s.getOrNull(i) != c) throw XmlParseException("expected '$c' at $i")
      i++
    }
  }
}
