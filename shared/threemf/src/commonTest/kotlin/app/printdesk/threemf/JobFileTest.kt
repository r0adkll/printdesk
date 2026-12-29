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
      mapOf(PartRef("Lid & Stripes", "Stripe 1") to 3, PartRef("Lid & Stripes", "Stripe 2") to 2),
    )

    val lid = ThreeMfReader.read(job).objects.single { it.name == "Lid & Stripes" }
    assertEquals(listOf("Lid" to 1, "Stripe 1" to 3, "Stripe 2" to 2), lid.parts.map { it.name to it.slot })
    assertEquals(emptySet(), unmatched)
    assertEquals(mapOf("bottom_surface_pattern" to "concentric"), lid.parts[1].overrides)
  }

  @Test
  fun `references that match no part are reported back`() {
    val missing = PartRef("Lid & Stripes", "Stripe 9")

    val (_, unmatched) = JobFile.withPartSlots(Fixtures.archive(), mapOf(missing to 2))

    assertEquals(setOf(missing), unmatched)
  }

  @Test
  fun `rewriting slots leaves every other entry byte-identical`() {
    val source = Fixtures.archive()

    val (job, _) = JobFile.withPartSlots(source, mapOf(PartRef("Lid & Stripes", "Lid") to 2))

    for ((path, content) in source.entries) {
      if (path != ThreeMfArchive.MODEL_SETTINGS) assertContentEquals(content, job[path], path)
    }
  }
}
