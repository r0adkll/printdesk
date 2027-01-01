package app.printdesk.cli

import app.printdesk.desktop.PresetName
import app.printdesk.desktop.PresetSync
import app.printdesk.desktop.PresetUploader
import app.printdesk.desktop.SyncResult
import app.printdesk.model.Preset
import app.printdesk.model.SavePreset
import app.printdesk.model.SavedPreset
import app.printdesk.presets.PresetKind
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

class PresetSyncTest {
  private val root: File = Files.createTempDirectory("printdesk-cli").toFile()
  private val home = File(root, "home")
  private val user = File(home, "Library/Application Support/BambuStudio/user/12345")
  private val system = File(root, "profiles/BBL")

  @AfterTest fun cleanUp() { root.deleteRecursively() }

  private fun write(base: File, path: String, text: String) = File(base, path).apply { parentFile.mkdirs(); writeText(text) }

  init {
    File(home, "Library/Application Support/BambuStudio/user/default").mkdirs()
    write(root, "profiles/BBL.json", """{"name":"Bambu Lab","version":"02.09.00.89"}""")
    write(system, "process/fdm_process_common.json", """{"name":"fdm_process_common","layer_height":"0.2","wall_loops":"2","instantiation":"false"}""")
    write(system, "process/0.20mm Standard.json", """{"name":"0.20mm Standard","inherits":"fdm_process_common","wall_loops":"3"}""")
    write(system, "machine/P2S 0.4.json", """{"name":"P2S 0.4","nozzle_diameter":["0.4"]}""")
    write(user, "process/Case.json", """{"name":"Case","inherits":"0.20mm Standard","sparse_infill_density":"12%","from":"User"}""")
    write(user, "process/Case.info", "sync_info = \n")
    write(user, "filament/PLA tuned.json", """{"name":"PLA tuned","inherits":"PLA base","filament_flow_ratio":["0.97"]}""")
    write(user, "filament/base/PLA base.json", """{"name":"PLA base","nozzle_temperature":["220"]}""")
    write(user, "filament/Orphan.json", """{"name":"Orphan","inherits":"Gone"}""")
  }

  private val sync = PresetSync(user, system, "BBL 02.09.00.89")

  /** Stands in for a server: remembers what it was sent and versions it the way the server does. */
  private class FakeServer : PresetUploader {
    val received = mutableListOf<SavePreset>()
    var refuse: String? = null
    override fun upload(preset: SavePreset): SavedPreset {
      refuse?.let { throw IllegalStateException(it) }
      val before = received.lastOrNull { it.kind == preset.kind && it.name == preset.name }
      val versions = received.filter { it.kind == preset.kind && it.name == preset.name }.distinctBy { it.flattened }.size
      val changed = before?.flattened != preset.flattened
      received += preset
      return SavedPreset(Preset("id-${preset.name}", preset.kind, preset.name, preset.flavor, if (changed) versions + 1 else versions, preset.systemBase, 0), changed)
    }
  }

  @Test
  fun `a user's own presets are found by kind, without parents or the slicer's side files`() {
    assertEquals(
      listOf(PresetName(PresetKind.PROCESS, "Case"), PresetName(PresetKind.FILAMENT, "Orphan"), PresetName(PresetKind.FILAMENT, "PLA tuned")),
      sync.userPresets(),
    )
  }

  @Test
  fun `a preset is sent both as the slicer stores it and flattened through its parents`() {
    val prepared = sync.prepare(PresetName(PresetKind.PROCESS, "Case"))

    assertEquals(app.printdesk.model.PresetKind.PROCESS, prepared.kind)
    assertEquals("bambu" to "BBL 02.09.00.89", prepared.flavor to prepared.systemBase)
    assertEquals(setOf("name", "inherits", "sparse_infill_density", "from"), prepared.document.keys)
    assertEquals(JsonPrimitive("0.2"), prepared.flattened["layer_height"])
    assertEquals(JsonPrimitive("3"), prepared.flattened["wall_loops"])
    assertEquals(JsonPrimitive("12%"), prepared.flattened["sparse_infill_density"])
    assertTrue("instantiation" !in prepared.flattened)
  }

  @Test
  fun `a built-in preset can be sent by name, and a user's base preset serves as a parent`() {
    val machine = sync.prepare(PresetName(PresetKind.MACHINE, "P2S 0.4"))
    val filament = sync.prepare(PresetName(PresetKind.FILAMENT, "PLA tuned"))

    assertEquals(JsonPrimitive("system"), machine.flattened["from"])
    assertEquals(setOf("name", "inherits", "filament_flow_ratio", "nozzle_temperature", "type", "from"), filament.flattened.keys)
  }

  @Test
  fun `one preset that cannot be flattened or sent does not stop the others`() {
    val server = FakeServer()

    val results = sync.push(sync.userPresets(), server)

    assertEquals(listOf("Case", "PLA tuned"), server.received.map { it.name })
    assertEquals(
      listOf(
        SyncResult.Sent(PresetName(PresetKind.PROCESS, "Case"), 1, true),
        SyncResult.Failed(PresetName(PresetKind.FILAMENT, "Orphan"), "filament preset 'Gone' not found (needed by 'Orphan')"),
        SyncResult.Sent(PresetName(PresetKind.FILAMENT, "PLA tuned"), 1, true),
      ),
      results,
    )
  }

  @Test
  fun `the version of the built-in presets is read from the file beside them`() {
    assertEquals("BBL 02.09.00.89", PresetSync.systemBaseOf(system))
    assertEquals(null, PresetSync.systemBaseOf(File(root, "nowhere/BBL")))
  }

  // The command line

  private fun cli(vararg args: String, env: Map<String, String> = mapOf("HOME" to home.path, "PRINTDESK_TOKEN" to "pd_x"), server: FakeServer = FakeServer()): Pair<Int, List<String>> {
    val lines = mutableListOf<String>()
    val code = run(
      args.toList() + listOf("--system-dir", system.path), env, { lines += it.lines() },
      uploaderFor = { url, token ->
        assertEquals("https://printdesk.test" to "pd_x", url to token)
        server
      },
    )
    return code to lines
  }

  @Test
  fun `list finds the account folder by itself and prints presets by kind`() {
    val (code, lines) = cli("presets", "list")

    assertEquals(0, code)
    assertEquals(listOf("machine (0)", "process (1)", "  Case", "filament (2)", "  Orphan", "  PLA tuned"), lines)
  }

  @Test
  fun `push sends the named presets and says what happened to each`() {
    val server = FakeServer()

    val first = cli("presets", "push", "--server", "https://printdesk.test", "--process", "Case", "--machine", "P2S 0.4", server = server)
    val second = cli("presets", "push", "--server", "https://printdesk.test", "--process", "Case", server = server)

    assertEquals(0, first.first)
    assertEquals(
      listOf("sent       machine  P2S 0.4  (now version 1)", "sent       process  Case  (now version 1)", "2 of 2 presets are on the server, flattened against BBL 02.09.00.89."),
      first.second,
    )
    assertEquals(listOf("unchanged  process  Case  (version 1)", "1 of 1 presets are on the server, flattened against BBL 02.09.00.89."), second.second)
  }

  @Test
  fun `push --all exits with 1 when a preset fails, and still reports the rest`() {
    val (code, lines) = cli("presets", "push", "--server", "https://printdesk.test", "--all")

    assertEquals(1, code)
    assertEquals("FAILED     filament  Orphan: filament preset 'Gone' not found (needed by 'Orphan')", lines[1])
    assertEquals("2 of 3 presets are on the server, flattened against BBL 02.09.00.89. 1 failed.", lines.last())
  }

  @Test
  fun `a refusal from the server is reported per preset`() {
    val (code, lines) = cli("presets", "push", "--server", "https://printdesk.test", "--process", "Case", server = FakeServer().apply { refuse = "the server did not accept the token" })

    assertEquals(1, code)
    assertEquals("FAILED     process  Case: the server did not accept the token", lines.first())
  }

  @Test
  fun `mistakes on the command line are explained`() {
    fun mistake(vararg args: String, env: Map<String, String> = mapOf("HOME" to home.path, "PRINTDESK_TOKEN" to "pd_x")) =
      assertFailsWith<UsageException> { cli(*args, env = env) }.message

    assertEquals("push needs --server, such as --server https://printdesk.example.com", mistake("presets", "push", "--all"))
    assertEquals("set PRINTDESK_TOKEN to an API token for https://printdesk.test", mistake("presets", "push", "--server", "https://printdesk.test", "--all", env = mapOf("HOME" to home.path)))
    assertEquals("nothing to send: pass --all, or name presets with --machine, --process or --filament", mistake("presets", "push", "--server", "https://printdesk.test"))
    assertEquals("unknown command 'presets pull'", mistake("presets", "pull"))
    assertEquals("--server needs a value", mistake("presets", "push", "--server"))
    File(home, "Library/Application Support/BambuStudio/user/67890").mkdirs()
    assertTrue(mistake("presets", "list")!!.contains("presets for 2 accounts"))
  }

  @Test
  fun `--from orca reads OrcaSlicer's folders, and sends its presets as its own`() {
    val data = File(home, "Library/Application Support/OrcaSlicer")
    write(data, "system/ACME.json", """{"version":"02.03"}""")
    write(data, "system/ACME/process/0.20mm Standard.json", """{"name":"0.20mm Standard","wall_loops":"2"}""")
    write(data, "user/default/process/Insert.json", """{"name":"Insert","inherits":"0.20mm Standard","wall_loops":"4"}""")
    val server = FakeServer()
    val lines = mutableListOf<String>()
    fun orca(vararg args: String) = run(args.toList() + listOf("--from", "orca"), mapOf("HOME" to home.path, "PRINTDESK_TOKEN" to "pd_x"), { lines += it.lines() }, { _, _ -> server })

    assertEquals(0, orca("presets", "list"))
    assertEquals(listOf("machine (0)", "process (1)", "  Insert", "filament (0)"), lines)
    lines.clear()
    assertEquals(0, orca("presets", "push", "--server", "https://printdesk.test", "--all"))
    assertEquals("1 of 1 presets are on the server, flattened against ACME 02.03.", lines.last())
    assertEquals("orca" to JsonPrimitive("4"), server.received.single().let { it.flavor to it.flattened["wall_loops"] })
  }

  @Test
  fun `a slicer that is not here or not known is explained`() {
    assertTrue(assertFailsWith<UsageException> { run(listOf("presets", "list", "--from", "orca"), mapOf("HOME" to home.path), {}) }.message!!.startsWith("OrcaSlicer has no printer presets on this Mac yet."))
    assertEquals("--from is bambu or orca, not 'cura'", assertFailsWith<UsageException> { cli("presets", "list", "--from", "cura") }.message)
  }

  @Test
  fun `no arguments prints help`() {
    val lines = mutableListOf<String>()
    assertEquals(0, run(emptyList(), emptyMap(), { lines += it }))
    assertTrue(lines.single().contains("presets push --server URL"))
  }
}
