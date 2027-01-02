package app.printdesk.threemf

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class JobFileTest {

  @Test
  fun `a template drops settings and slicing output but keeps geometry and thumbnails`() {
    val template = JobFile.toTemplate(Fixtures.archive())

    assertEquals(
      listOf(
        "[Content_Types].xml", "3D/3dmodel.model", "3D/Objects/object_1.model",
        ThreeMfArchive.MODEL_SETTINGS, "Metadata/plate_1.png",
      ),
      template.entries.keys.toList(),
    )
  }

  @Test
  fun `making a template leaves the source archive untouched`() {
    val source = Fixtures.archive()
    val before = source.entries.keys.toList()

    JobFile.toTemplate(source)

    assertEquals(before, source.entries.keys.toList())
  }

  @Test
  fun `colours are set by slot and the rest of the settings survive`() {
    val recoloured = JobFile.withColours(Fixtures.archive(), mapOf(1 to "#5E43B7", 3 to "#C8372F"))

    val project = ThreeMfReader.read(recoloured)
    assertEquals(listOf("#5E43B7", "#FFFFFF", "#C8372F"), project.filaments.map { it.colour })
    assertEquals("Bambu Lab P2S 0.4 nozzle", project.printerPreset)
    assertTrue("flush_volumes_matrix" in recoloured.text(ThreeMfArchive.PROJECT_SETTINGS)!!)
  }

  @Test
  fun `a colour for a slot the file does not have is refused`() {
    assertFailsWith<IllegalArgumentException> { JobFile.withColours(Fixtures.archive(), mapOf(4 to "#000000")) }
  }

  @Test
  fun `colours cannot be set on a template until a carrier is added`() {
    val template = JobFile.toTemplate(Fixtures.archive())

    assertFailsWith<IllegalArgumentException> { JobFile.withColours(template, mapOf(1 to "#000000")) }

    val job = JobFile.withCarrier(template, Fixtures.projectSettings.encodeToByteArray())
    val recoloured = JobFile.withColours(job, mapOf(2 to "#161616"))
    assertEquals("#161616", ThreeMfReader.read(recoloured).filaments[1].colour)
  }

  @Test
  fun `part slots are changed where set and added where the part had none`() {
    val (job, unmatched) = JobFile.withPartSlots(
      Fixtures.archive(),
      mapOf(PartRef("11", "8") to 3, PartRef("11", "9") to 2),
    )

    val lid = ThreeMfReader.read(job).objects.single { it.name == "Lid & Stripes" }
    assertEquals(listOf("Lid" to 1, "Stripe 1" to 3, "Stripe 2" to 2), lid.parts.map { it.name to it.slot })
    assertEquals(emptySet(), unmatched)
    assertEquals(mapOf("bottom_surface_pattern" to "concentric"), lid.parts[1].overrides)
  }

  /** What four cubes in four colors came out in one color by (D123). */
  @Test
  fun `an object with one part gets that part's slot itself, as slicers go by nothing else`() {
    val (job, _) = JobFile.withPartSlots(
      JobFile.withEverySlot(Fixtures.archive(), 1),
      mapOf(PartRef("2", "1") to 2, PartRef("20", "19") to 3, PartRef("11", "7") to 1, PartRef("11", "8") to 3, PartRef("11", "9") to 2),
    )
    val objects = ThreeMfReader.read(job).objects
    assertEquals(mapOf("2" to 2, "11" to 1, "20" to 3), objects.associate { it.id to it.slot })
    assertEquals(listOf(1, 3, 2), objects.single { it.id == "11" }.parts.map { it.slot })
  }

  @Test
  fun `references that match no part are reported back`() {
    val missing = PartRef("11", "99")

    val (_, unmatched) = JobFile.withPartSlots(Fixtures.archive(), mapOf(missing to 2))

    assertEquals(setOf(missing), unmatched)
  }

  @Test
  fun `rewriting slots leaves every other entry byte-identical`() {
    val source = Fixtures.archive()

    val (job, _) = JobFile.withPartSlots(source, mapOf(PartRef("11", "7") to 2))

    for ((path, content) in source.entries) {
      if (path != ThreeMfArchive.MODEL_SETTINGS) assertContentEquals(content, job[path], path)
    }
  }

  @Test
  fun `two objects with the same name are addressed separately`() {
    val copy = """<object id="31"><metadata key="name" value="Lid &amp; Stripes"/>""" +
      """<part id="8" subtype="normal_part"><metadata key="name" value="Stripe 1"/>""" +
      """<metadata key="extruder" value="2"/></part></object>"""
    val twin = Fixtures.modelSettings.replaceFirst("<plate>", "$copy<plate>")
    val archive = Fixtures.archive().with(ThreeMfArchive.MODEL_SETTINGS, twin.encodeToByteArray())

    val (job, unmatched) = JobFile.withPartSlots(archive, mapOf(PartRef("31", "8") to 3))

    val objects = ThreeMfReader.read(job).objects
    assertEquals(emptySet(), unmatched)
    assertEquals(3, objects.single { it.id == "31" }.parts.single().slot)
    assertEquals(2, objects.single { it.id == "11" }.parts[1].slot)
  }

  @Test
  fun `layout settings survive the trip through a template`() {
    val source = Fixtures.archive().with(
      ThreeMfArchive.PROJECT_SETTINGS,
      Fixtures.projectSettings.replace("\"version\"", "\"wipe_tower_x\": [\"165\"], \"wipe_tower_y\": [\"203.5\"], \"version\"").encodeToByteArray(),
    )
    val layout = JobFile.layoutSettings(source)

    val job = JobFile.withCarrier(JobFile.toTemplate(source), Fixtures.projectSettings.encodeToByteArray(), layout)

    assertTrue(layout.keys.containsAll(setOf("wipe_tower_x", "wipe_tower_y")))
    assertEquals(layout, JobFile.layoutSettings(job))
    assertEquals("Bambu Lab P2S 0.4 nozzle", ThreeMfReader.read(job).printerPreset)
  }

  @Test
  fun `purge volumes and multiplier are written for every slot pair`() {
    val job = JobFile.withPurge(
      Fixtures.archive(),
      listOf(listOf(0, 486, 576), listOf(170, 0, 297), listOf(210, 338, 0)),
      1.7,
    )

    val text = job.text(ThreeMfArchive.PROJECT_SETTINGS)!!.filterNot { it.isWhitespace() }
    assertTrue("\"flush_volumes_matrix\":[\"0\",\"486\",\"576\",\"170\",\"0\",\"297\",\"210\",\"338\",\"0\"]" in text)
    assertTrue("\"flush_multiplier\":[\"1.7\"]" in text)
  }

  @Test
  fun `a purge matrix of the wrong size is refused`() {
    assertFailsWith<IllegalArgumentException> {
      JobFile.withPurge(Fixtures.archive(), listOf(listOf(0, 1), listOf(1, 0)), 1.0)
    }
    assertFailsWith<IllegalArgumentException> {
      JobFile.withPurge(Fixtures.archive(), listOf(listOf(0, 1, 2), listOf(1, 0)), 1.0)
    }
  }

  /** Plate 1 has object 2 and object 11 twice, and plate 2 has object 20 and object 11 a third time. */
  private val shared = Fixtures.archive()
    .with(
      ThreeMfArchive.MODEL_SETTINGS,
      Fixtures.modelSettings
        .replaceFirst("</model_instance>\n  </plate>", "</model_instance>${instance(1)}</plate>")
        .replaceFirst("<metadata key=\"object_id\" value=\"20\"/>\n    </model_instance>", "<metadata key=\"object_id\" value=\"20\"/></model_instance>${instance(2)}").encodeToByteArray(),
    )
    .with(
      "3D/3dmodel.model",
      """<model><resources><item/></resources><build p:UUID="x"><item objectid="2" transform="1 0 0 0 1 0 0 0 1 10 10 0" printable="1"/><item objectid="11" transform="a" printable="1"/>
        <item objectid="11" transform="b"/><item transform="c" objectid="11" printable="1"/><item objectid="20" transform="d" printable="1"/></build></model>""".encodeToByteArray(),
    )
  private fun instance(number: Int) = """<model_instance><metadata key="object_id" value="11"/><metadata key="instance_id" value="$number"/></model_instance>"""
  private fun ThreeMfArchive.items() = Regex("<item [^>]*>").findAll(text("3D/3dmodel.model")!!).map { it.value }.toList()
  private fun ThreeMfArchive.onPlates() = Xml.parse(text(ThreeMfArchive.MODEL_SETTINGS)!!).elements("plate").map { plate ->
    plate.elements("model_instance").map { each -> each.elements("metadata").first { it.attributes["key"] == "object_id" }.attributes["value"] }
  }

  @Test
  fun `an object left out of a plate is switched off there, and is as it was on another`() {
    assertEquals(listOf(listOf("2", "11", "11"), listOf("20", "11")), shared.onPlates())
    val job = JobFile.withoutObjects(shared, 1, setOf("11"))

    assertEquals(listOf(listOf("2"), listOf("20", "11")), job.onPlates())
    val before = shared.items()
    val after = job.items()
    assertEquals("""<item printable="0" objectid="11" transform="a"/>""", after[1])
    assertEquals("""<item printable="0" objectid="11" transform="b"/>""", after[2])
    assertEquals(listOf(before[0], before[3], before[4]), listOf(after[0], after[3], after[4]))
    // The object itself stays, as what is set for it by number would otherwise go to another.
    assertEquals(listOf("2", "11", "20"), ThreeMfReader.read(job).objects.map { it.id })
    for ((path, content) in shared.entries) if (path != ThreeMfArchive.MODEL_SETTINGS && path != "3D/3dmodel.model") assertContentEquals(content, job[path], path)

    val other = JobFile.withoutObjects(shared, 2, setOf("11"))
    assertEquals(listOf(listOf("2", "11", "11"), listOf("20")), other.onPlates())
    assertEquals(listOf(3), other.items().withIndex().filter { "printable=\"0\"" in it.value }.map { it.index })
  }

  @Test
  fun `nothing left out changes nothing, and what the plate does not have is refused`() {
    assertEquals(shared, JobFile.withoutObjects(shared, 1, emptySet()))
    assertFailsWith<IllegalArgumentException> { JobFile.withoutObjects(shared, 1, setOf("20")) }
    assertFailsWith<IllegalArgumentException> { JobFile.withoutObjects(shared, 3, setOf("11")) }
    // A model that does not place it would print it all the same.
    assertFailsWith<IllegalArgumentException> { JobFile.withoutObjects(Fixtures.archive(), 1, setOf("11")) }
  }
}
