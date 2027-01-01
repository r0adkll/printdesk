package app.printdesk.presets

import java.io.File
import kotlin.test.Test
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json

/**
 * Opt-in: reads a real OrcaSlicer's presets and writes every built-in one, with what it inherits
 * filled in, to a folder, for comparing with what OrcaSlicer itself makes of them. PRINTDESK_ORCA_SYSTEM
 * is OrcaSlicer's `system` folder and PRINTDESK_ORCA_OUT where to write. Without them it does nothing.
 */
class RealOrcaPresetsTest {
  @Test
  fun `every built-in preset can be read whole`() {
    val system = System.getenv("PRINTDESK_ORCA_SYSTEM")?.let(::File) ?: return
    val out = File(System.getenv("PRINTDESK_ORCA_OUT"))
    val presets = OrcaPresets(File(out, "no-user"), system)
    val flattener = PresetFlattener(presets)

    println("REAL ${presets.systemBase}")
    for (kind in PresetKind.entries) {
      val names = presets.systemNames(kind)
      val failures = names.mapNotNull { name ->
        try {
          val file = File(out, "${kind.key}/${name.replace('/', '_')}.json").apply { parentFile.mkdirs() }
          file.writeText(Json.encodeToString(JsonObject.serializer(), flattener.flatten(kind, name).document))
          null
        } catch (e: Exception) {
          e.message
        }
      }
      println("REAL ${kind.key}: ${names.size} read, ${failures.size} could not be: ${failures.take(5)}")
      check(failures.isEmpty())
    }
  }
}
