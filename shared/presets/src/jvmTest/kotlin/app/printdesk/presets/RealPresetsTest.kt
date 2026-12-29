package app.printdesk.presets

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Opt-in comparison with the Python spike's flattener on a real Bambu Studio install. Set
 * PRINTDESK_USER_PRESETS (the account folder under BambuStudio/user), PRINTDESK_SYSTEM_PRESETS
 * (profiles/BBL inside the app) and PRINTDESK_SPIKE_PRESETS (a folder of `<kind>__<name>.json`
 * files written by spikes/flatten.py). Without them the test passes without doing anything.
 */
class RealPresetsTest {

  @Test
  fun `flattening real presets gives exactly what the spike gave`() {
    val user = dir("PRINTDESK_USER_PRESETS") ?: return
    val system = dir("PRINTDESK_SYSTEM_PRESETS") ?: return
    val expectedDir = dir("PRINTDESK_SPIKE_PRESETS") ?: return
    val flattener = PresetFlattener(DirectoryPresetSource(listOf(user), system))

    val expectedFiles = expectedDir.listFiles { f -> f.name.endsWith(".json") && "__" in f.name }.orEmpty()
    check(expectedFiles.isNotEmpty()) { "no spike presets in $expectedDir" }
    for (file in expectedFiles.sortedBy { it.name }) {
      val (kindKey, name) = file.name.removeSuffix(".json").split("__", limit = 2)
      val kind = PresetKind.entries.first { it.key == kindKey }
      val expected = Json.parseToJsonElement(file.readText()).jsonObject

      val actual = flattener.flatten(kind, name)

      println("${kind.key} '$name': ${actual.document.size} keys via ${actual.chain.size} presets")
      assertEquals(expected.keys.sorted(), actual.document.keys.sorted(), "keys of $name")
      for (key in expected.keys) assertEquals(expected[key], actual.document[key], "$name: $key")
    }
  }

  private fun dir(variable: String): File? = System.getenv(variable)?.let(::File)?.takeIf { it.isDirectory }
}
