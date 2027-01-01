package app.printdesk.desktop

import app.printdesk.model.ownSettings
import app.printdesk.model.Preset
import app.printdesk.model.PresetVersion
import app.printdesk.model.Printer
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SavedPreset
import app.printdesk.model.SlicerId
import app.printdesk.presets.PresetKind
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresetLibraryTest {
  private val root: File = Files.createTempDirectory("printdesk-library").toFile()
  private val user = File(root, "user")
  private val system = File(root, "system/ACME")
  @AfterTest fun cleanUp() { root.deleteRecursively() }

  private fun write(base: File, path: String, json: String) = File(base, "$path.json").apply { parentFile.mkdirs(); writeText(json) }

  /** A made-up slicer install: two machines, a filament in a brand sub-folder, and some of the user's own. */
  init {
    write(system, "machine/fdm_common", """{"name":"fdm_common","nozzle_volume":["107"]}""")
    write(system, "machine/Box 0.4 nozzle", """{"name":"Box 0.4 nozzle","inherits":"fdm_common","instantiation":"true","printer_model":"Box"}""")
    write(system, "machine/Tower 0.4 nozzle", """{"name":"Tower 0.4 nozzle","inherits":"fdm_common","instantiation":"true","printer_model":"Tower"}""")
    write(system, "process/fdm_process", """{"name":"fdm_process","layer_height":"0.2"}""")
    write(system, "process/0.20mm Standard @Box", """{"name":"0.20mm Standard @Box","inherits":"fdm_process","instantiation":"true","compatible_printers":["Box 0.4 nozzle"]}""")
    write(system, "process/0.20mm Standard @Tower", """{"name":"0.20mm Standard @Tower","inherits":"fdm_process","instantiation":"true","compatible_printers":["Tower 0.4 nozzle"]}""")
    write(system, "filament/PLA @base", """{"name":"PLA @base","nozzle_temperature":["220"]}""")
    write(system, "filament/PLA @Box", """{"name":"PLA @Box","inherits":"PLA @base","instantiation":"true","compatible_printers":["Box 0.4 nozzle"]}""")
    write(system, "filament/Brand/Brand PLA @base", """{"name":"Brand PLA @base","inherits":"PLA @base","compatible_printers":["Box 0.4 nozzle","Tower 0.4 nozzle"]}""")
    write(system, "filament/Brand/Brand PLA", """{"name":"Brand PLA","inherits":"Brand PLA @base","instantiation":"true"}""")
    write(user, "machine/Box - no feeder", """{"name":"Box - no feeder","inherits":"Box 0.4 nozzle"}""")
    write(user, "filament/PLA tuned", """{"name":"PLA tuned","inherits":"PLA @Box","nozzle_temperature":["215"]}""")
    write(user, "filament/Orphan", """{"name":"Orphan","inherits":"Gone PLA"}""")
    write(user, "filament/base/Hidden parent", """{"name":"Hidden parent","inherits":"PLA @base"}""")
    File(root, "system/ACME.json").writeText("""{"version":"01.00"}""")
  }

  private val library = PresetLibrary(PresetSync(user, system, "ACME 01.00"))

  @Test
  fun `machines are the user's own first, then the slicer's, without its internal parents`() {
    assertEquals(
      listOf("Box - no feeder" to true, "Box 0.4 nozzle" to false, "Tower 0.4 nozzle" to false),
      library.machines().map { it.name to it.custom },
    )
  }

  @Test
  fun `a machine gets the presets made for it, wherever the slicer keeps them and whoever says so`() {
    val box = library.forMachine("Box 0.4 nozzle")!!

    assertEquals(listOf("0.20mm Standard @Box"), box.process.map { it.name })
    // The user's own, a top-level built-in, and one in a brand folder that inherits its printers.
    assertEquals(listOf("PLA tuned" to true, "Brand PLA" to false, "PLA @Box" to false), box.filaments.map { it.name to it.custom })
    assertEquals(listOf("Brand PLA"), library.forMachine("Tower 0.4 nozzle")!!.filaments.map { it.name })
  }

  @Test
  fun `a user's copy of a machine gets what was made for the machine it copies`() {
    val mine = library.forMachine("Box - no feeder")!!

    assertEquals(listOf("0.20mm Standard @Box"), mine.process.map { it.name })
    assertEquals(listOf("PLA tuned", "Brand PLA", "PLA @Box"), mine.filaments.map { it.name })
    assertNull(library.forMachine("No such machine"))
  }

  @Test
  fun `the user's own presets are listed whether or not they can be read whole`() {
    assertEquals(listOf("Box - no feeder", "Orphan", "PLA tuned"), library.custom().map { it.name })
  }

  private class FakeServer : PresetServer {
    val saved = LinkedHashMap<String, MutableList<SavePreset>>()
    override fun presets() = saved.map { (id, versions) -> Preset(id, versions.last().kind, versions.last().name, versions.last().flavor, versions.size, "ACME 01.00", 0) }
    override fun version(presetId: String, number: Int) = saved.getValue(presetId)[number - 1].let { PresetVersion(number, it.systemBase, 0, it.document, it.flattened) }
    override fun save(preset: SavePreset): SavedPreset {
      val id = "${preset.kind}/${preset.name}"
      val versions = saved.getOrPut(id) { mutableListOf() }
      val changed = versions.lastOrNull()?.let { it.flattened != preset.flattened || it.document != preset.document } ?: true
      if (changed) versions += preset
      return SavedPreset(presets().first { it.id == id }, changed)
    }
    override fun printers() = emptyList<Printer>()
    override fun addPrinter(printer: SavePrinter) = Printer("p", printer.name, printer.model, printer.machinePreset)
    override fun savePrinter(id: String, printer: SavePrinter) = Printer(id, printer.name, printer.model, printer.machinePreset)
  }

  @Test
  fun `a preset is new, then up to date, then changed with the settings that differ`() {
    val server = FakeServer()
    val tuned = LocalPreset(PresetKind.FILAMENT, "PLA tuned", custom = true)
    fun status() = PresetComparison(library, server, server.presets()).status(tuned)

    assertEquals(SyncStatus.New, status())

    server.save(library.prepare(tuned))
    assertEquals(SyncStatus.UpToDate, status())
    assertTrue(PresetComparison(library, server, server.presets()).isOnServer(tuned))

    // Tuned again in the slicer. A fresh library, as after reopening the screen.
    write(user, "filament/PLA tuned", """{"name":"PLA tuned","inherits":"PLA @Box","nozzle_temperature":["225"],"fan_speed":["80"]}""")
    val reread = PresetLibrary(PresetSync(user, system, "ACME 01.00"))
    assertEquals(
      SyncStatus.Changed(listOf(SettingChange("fan_speed", null, "80"), SettingChange("nozzle_temperature", "215", "225"))),
      PresetComparison(reread, server, server.presets()).status(tuned),
    )
  }

  @Test
  fun `a file the slicer rewrote without changing a setting is still up to date`() {
    val server = FakeServer()
    val tuned = LocalPreset(PresetKind.FILAMENT, "PLA tuned", custom = true)
    write(user, "filament/PLA tuned", """{"name":"PLA tuned","inherits":"PLA @Box","nozzle_temperature":["215"],"version":"1.8.0.25"}""")
    server.save(PresetLibrary(PresetSync(user, system, "ACME 01.00")).prepare(tuned))

    // As after the slicer synced with its cloud: stamped anew, in another order, and restating
    // a value it inherits anyway.
    write(user, "filament/PLA tuned", """{"version":"2.9.0.89","nozzle_temperature":["215"],"compatible_printers":["Box 0.4 nozzle"],"inherits":"PLA @Box","name":"PLA tuned","setting_id":"PFUS1234"}""")
    val reread = PresetLibrary(PresetSync(user, system, "ACME 01.00"))
    assertEquals(SyncStatus.UpToDate, PresetComparison(reread, server, server.presets()).status(tuned))

    // A real change beside the rewrite is still found, and only it is named.
    write(user, "filament/PLA tuned", """{"version":"2.9.0.89","nozzle_temperature":["230"],"inherits":"PLA @Box","name":"PLA tuned"}""")
    assertEquals(
      SyncStatus.Changed(listOf(SettingChange("nozzle_temperature", "215", "230"))),
      PresetComparison(PresetLibrary(PresetSync(user, system, "ACME 01.00")), server, server.presets()).status(tuned),
    )
  }

  @Test
  fun `a preset of the owner's sets what its own file sets, and one of the slicer's sets nothing`() {
    val server = FakeServer()
    write(user, "filament/PLA tuned", """{"name":"PLA tuned","inherits":"PLA @Box","nozzle_temperature":["215"],"fan_speed":["80"],"version":"1.8.0.25","filament_settings_id":["PLA tuned"]}""")
    val fresh = PresetLibrary(PresetSync(user, system, "ACME 01.00"))
    val mine = server.save(fresh.prepare(LocalPreset(PresetKind.FILAMENT, "PLA tuned", custom = true)))
    val theirs = server.save(fresh.prepare(LocalPreset(PresetKind.FILAMENT, "PLA @Box", custom = false)))

    assertEquals(listOf("fan_speed", "nozzle_temperature"), server.version(mine.preset.id, mine.preset.latestVersion).ownSettings())
    assertEquals(emptyList(), server.version(theirs.preset.id, theirs.preset.latestVersion).ownSettings())
  }

  @Test
  fun `a preset whose parent is gone is reported, not sent`() {
    val status = PresetComparison(library, FakeServer(), emptyList()).status(LocalPreset(PresetKind.FILAMENT, "Orphan", custom = true))

    assertIs<SyncStatus.Unreadable>(status)
    assertTrue("Gone PLA" in status.reason, status.reason)
  }

  /** OrcaSlicer's data as it was before 2.5, in folders; [OrcaPresets] reads both. */
  private fun orca(): File {
    val data = File(root, "home/Library/Application Support/OrcaSlicer")
    write(data, "system/ACME/machine/Box 0.4 nozzle", """{"name":"Box 0.4 nozzle","instantiation":"true","printer_model":"Box"}""")
    write(data, "system/ACME/filament/PLA @Box", """{"name":"PLA @Box","instantiation":"true","nozzle_temperature":["220"],"compatible_printers":["Box 0.4 nozzle"]}""")
    write(data, "system/ACME", """{"version":"02.03"}""")
    write(data, "user/1234/filament/Old PLA", """{"name":"Old PLA","inherits":"PLA @Box"}""").setLastModified(1_000_000)
    write(data, "user/a-b-c/filament/PLA tuned", """{"name":"PLA tuned","inherits":"PLA @Box","nozzle_temperature":["215"]}""").setLastModified(2_000_000)
    File(data, "user/default").mkdirs()
    return File(root, "home")
  }

  @Test
  fun `OrcaSlicer's presets are its makers' and those of the account that changed one last`() {
    val library = presetLibrary(SlicerId.ORCA, orca())

    assertEquals(SlicerId.ORCA, library.slicer)
    assertEquals("ACME 02.03", library.version)
    assertEquals(listOf("PLA tuned" to true, "PLA @Box" to false), library.forMachine("Box 0.4 nozzle")!!.filaments.map { it.name to it.custom })
    assertEquals("orca", library.prepare(library.custom().single()).flavor)
  }

  @Test
  fun `a preset of one slicer is not taken for the other's of the same name`() {
    val server = FakeServer()
    val orca = PresetLibrary(orcaSync(orca()))
    val tuned = LocalPreset(PresetKind.FILAMENT, "PLA tuned", custom = true)
    server.save(library.prepare(tuned))

    assertEquals(SyncStatus.New, PresetComparison(orca, server, server.presets()).status(tuned))
    assertEquals(SyncStatus.UpToDate, PresetComparison(library, server, server.presets()).status(tuned))
  }

  @Test
  fun `a preset made from one of a maker that is not installed says which one is missing`() {
    val home = orca()
    write(home, "Library/Application Support/OrcaSlicer/user/a-b-c/machine/My Other", """{"name":"My Other","inherits":"Other 0.4 nozzle"}""").setLastModified(2_000_000)
    val library = PresetLibrary(orcaSync(home))
    val status = PresetComparison(library, FakeServer(), emptyList()).status(library.custom().first { it.name == "My Other" })

    assertEquals(
      SyncStatus.Unreadable("It is based on the machine preset 'Other 0.4 nozzle', which OrcaSlicer does not have on this computer. Add the printer it belongs to in OrcaSlicer, then reload."),
      status,
    )
  }

  @Test
  fun `a slicer that is not here is said to be missing`() {
    assertTrue("OrcaSlicer" in assertFailsWith<SlicerNotFound> { presetLibrary(SlicerId.ORCA, File(root, "nobody")) }.message!!)
    assertTrue("Bambu Studio" in assertFailsWith<SlicerNotFound> { presetLibrary(SlicerId.BAMBU, File(root, "nobody"), File(root, "none")) }.message!!)
  }
}
