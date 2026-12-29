package app.printdesk.threemf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ThreeMfReaderTest {

  private val project = ThreeMfReader.read(Fixtures.archive())

  @Test
  fun `plates list their objects and keep only real settings`() {
    assertEquals(listOf("Case - Standard", "Inserts"), project.plates.map { it.name })
    assertEquals(listOf("Case_Body.stl", "Lid & Stripes"), project.objectsOn(project.plates[0]).map { it.name })
    assertEquals(emptyMap(), project.plates[0].settings)
    assertEquals(
      mapOf("bed_type" to "High Temp Plate", "print_sequence" to "by object"),
      project.plates[1].settings,
    )
  }

  @Test
  fun `parts carry their own slot, or none when they follow the object`() {
    val lid = project.objects.single { it.name == "Lid & Stripes" }

    assertEquals(1, lid.slot)
    assertEquals(listOf("Lid" to 1, "Stripe 1" to 2, "Stripe 2" to null), lid.parts.map { it.name to it.slot })
  }

  @Test
  fun `overrides exclude names, slots and mesh bookkeeping`() {
    val lid = project.objects.single { it.name == "Lid & Stripes" }
    val insert = project.objects.single { it.name == "Inserts_Lid.stl" }

    assertEquals(mapOf("top_shell_layers" to "0"), insert.overrides)
    assertEquals(emptyMap(), lid.parts[0].overrides)
    assertEquals(mapOf("bottom_surface_pattern" to "concentric"), lid.parts[1].overrides)
  }

  @Test
  fun `filaments are numbered from one with preset, colour and type`() {
    assertEquals(
      listOf(
        Filament(1, "Bambu PLA Basic", "#FEC600", "PLA"),
        Filament(2, "Bambu PLA Matte", "#FFFFFF", "PLA"),
        Filament(3, "OVERTURE TPU Basic", "#000000", "TPU"),
      ),
      project.filaments,
    )
    assertEquals("Bambu Lab P2S 0.4 nozzle", project.printerPreset)
    assertEquals("0.20mm Standard @BBL P2S", project.processPreset)
    assertEquals("Textured PEI Plate", project.bedType)
  }

  @Test
  fun `a template without a settings document still reads its geometry`() {
    val template = ThreeMfReader.read(JobFile.toTemplate(Fixtures.archive()))

    assertEquals(2, template.plates.size)
    assertEquals(emptyList(), template.filaments)
    assertNull(template.printerPreset)
  }
}
