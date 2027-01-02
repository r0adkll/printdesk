package app.printdesk.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json

class PlatePartsTest {
  private val body = PlatePart("Body insert", 1, "1")
  private val lid = PlatePart("Lid insert", 1, "2")
  private val clips = listOf(PlatePart("Clip", 1, "3"), PlatePart("Clip", 2, "4"))

  private fun print(parts: PlateParts?, plate: String = "Inserts", copy: Int = 1) =
    JobPrint("id", "PD-TEST1-1", "j", plate, copy, "p1s", "P1S", null, null, PrintStatus.READY, StatusSource.DESKTOP, null, null, null, null, null, null, parts = parts)

  @Test
  fun `one part is named and several are counted`() {
    assertEquals("Lid insert only", PlateParts(listOf(lid), listOf(body)).words)
    assertEquals("2 of 4 parts", PlateParts(clips, listOf(body, lid)).words)
    assertEquals("Inserts", print(null).plateWords)
    assertEquals("Inserts · Lid insert only", print(PlateParts(listOf(lid), listOf(body))).plateWords)
  }

  @Test
  fun `a part is numbered only when another has its name, also when that one is left out`() {
    val one = PlateParts(listOf(clips[1]), listOf(clips[0], lid))
    assertEquals("Clip (2) only", one.words)
    assertEquals("Prints Clip (2). Leaves out Clip (1), Lid insert.", one.about)
  }

  @Test
  fun `a print among several copies says which it is before what it has`() {
    val parts = PlateParts(listOf(lid), listOf(body))
    assertEquals("Inserts · Lid insert only", print(parts).nameOf(1))
    assertEquals("Inserts 2 of 3 · Lid insert only", print(parts, copy = 2).nameOf(3))
  }

  @Test
  fun `a file's name has the part when there is room, and how many there are when not`() {
    assertEquals("Inserts", print(null).plateForFile())
    assertEquals("Inserts - Lid insert only", print(PlateParts(listOf(lid), listOf(body))).plateForFile())
    val long = PlatePart("A lid insert with a name that goes on and on", 1, "9")
    assertEquals("Inserts - 1 of 2 parts", print(PlateParts(listOf(long), listOf(body))).plateForFile())
    val both = print(PlateParts(listOf(long), listOf(body)), plate = "A plate with a name that goes on and on and on").plateForFile()
    assertEquals("A plate with a name that - 1 of 2 parts", both)
  }

  @Test
  fun `a plate with only some parts has their filaments and no others`() {
    val plate = Job("j", 1, "Inserts", emptyMap(), listOf(JobPart("a", "1", "10", "x", "x", "s1", emptyMap()), JobPart("b", "2", "20", "y", "y", "s2", emptyMap())), listOf(JobObject("1", "Body insert", 1), JobObject("2", "Lid insert", 1)))
    val lidOnly = plate.only(PlateParts(listOf(lid), listOf(body)))
    assertEquals(listOf("s2"), lidOnly.parts.map { it.slotId })
    assertEquals(listOf("Lid insert"), lidOnly.objects.map { it.name })
    assertEquals(plate, plate.only(null))
  }

  @Test
  fun `a request from before parts could be chosen asks for the whole plate, and one for that says nothing of them`() {
    val old = """{"plate":"Inserts","copies":[{"count":1,"printerId":"p1s"}]}"""
    val read = Json.decodeFromString(PlateCopies.serializer(), old)
    assertNull(read.parts)
    assertEquals(old, Json.encodeToString(PlateCopies.serializer(), read))
  }
}
