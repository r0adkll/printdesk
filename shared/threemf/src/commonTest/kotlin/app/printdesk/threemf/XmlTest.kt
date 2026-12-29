package app.printdesk.threemf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class XmlTest {

  @Test
  fun `attributes keep their order and entities are decoded`() {
    val root = Xml.parse("""<?xml version="1.0"?><a z="1" b="x &amp; y &lt;3 &#x41;&#66;"><c/></a>""")

    assertEquals(listOf("z", "b"), root.attributes.keys.toList())
    assertEquals("x & y <3 AB", root.attributes["b"])
    assertEquals(1, root.elements("c").size)
  }

  @Test
  fun `comments, declarations and whitespace between elements are ignored`() {
    val root = Xml.parse("\uFEFF<?xml version=\"1.0\"?>\n<!-- hi -->\n<a>\n  <!-- inner -->\n  <b k='v'/>\n</a>\n")

    assertEquals(1, root.children.size)
    assertEquals("v", root.elements("b").single().attributes["k"])
  }

  @Test
  fun `text and CDATA are kept`() {
    val root = Xml.parse("<a><b>1 &lt; 2</b><c><![CDATA[<raw>]]></c></a>")

    assertEquals(XmlText("1 < 2"), root.elements("b").single().children.single())
    assertEquals(XmlText("<raw>"), root.elements("c").single().children.single())
  }

  @Test
  fun `writing then parsing gives the same tree, with special characters escaped`() {
    val original = Xml.parse(Fixtures.modelSettings)

    val written = Xml.write(original)
    val reparsed = Xml.parse(written)

    assertEquals(describe(original), describe(reparsed))
    assertEquals(true, "Lid &amp; Stripes" in written)
  }

  @Test
  fun `a mismatched closing tag is an error`() {
    assertFailsWith<XmlParseException> { Xml.parse("<a><b></a></b>") }
  }

  @Test
  fun `an unterminated document is an error`() {
    assertFailsWith<XmlParseException> { Xml.parse("<a><b/>") }
  }

  private fun describe(element: XmlElement): String =
    element.name + element.attributes.toString() + element.children.joinToString(prefix = "[", postfix = "]") {
      when (it) {
        is XmlElement -> describe(it)
        is XmlText -> "'${it.text}'"
      }
    }
}
