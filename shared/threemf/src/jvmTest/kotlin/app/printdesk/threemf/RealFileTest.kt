package app.printdesk.threemf

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Opt-in check against a real slicer file, which is never committed. Set PRINTDESK_SAMPLE_3MF to a
 * Bambu Studio project file to run it; without the variable the test passes without doing anything.
 */
class RealFileTest {

  private val sample: File? = System.getenv("PRINTDESK_SAMPLE_3MF")?.let(::File)?.takeIf { it.isFile }

  @Test
  fun `a real project reads, becomes a template, and survives a slot rewrite`() {
    val file = sample ?: return
    val archive = ZipIo.read(file.readBytes())
    val project = ThreeMfReader.read(archive)

    println("plates: " + project.plates.map { "${it.index} '${it.name}' ${project.objectsOn(it).map { o -> o.name }}" })
    println("filaments: " + project.filaments.map { "${it.slot} ${it.colour} ${it.preset.take(40)}" })
    assertTrue(project.plates.isNotEmpty())
    assertTrue(project.filaments.isNotEmpty())

    val template = JobFile.toTemplate(archive)
    assertEquals(null, template[ThreeMfArchive.PROJECT_SETTINGS])
    assertEquals(project.plates.map { it.name }, ThreeMfReader.read(template).plates.map { it.name })

    val multiPart = project.objects.firstOrNull { it.parts.size > 1 } ?: return
    val target = multiPart.parts.last()
    println("parts of '${multiPart.name}': " + multiPart.parts.map { "${it.name}=${it.slot}" })
    val (job, unmatched) = JobFile.withPartSlots(archive, mapOf(PartRef(multiPart.name, target.name) to 1))
    assertEquals(emptySet(), unmatched)
    val reread = ThreeMfReader.read(ZipIo.read(ZipIo.write(job)))
    assertEquals(1, reread.objects.first { it.name == multiPart.name }.parts.last().slot)
    assertEquals(project.objects.map { it.overrides }, reread.objects.map { it.overrides })
  }
}
