package app.printdesk.server

import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.PackageAdjustment
import app.printdesk.model.AdjustmentValue
import app.printdesk.model.ConfirmImport
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.JobChoice
import app.printdesk.model.JobSeam
import app.printdesk.model.OptionKind
import app.printdesk.model.PlateCopies
import app.printdesk.model.PresetKind
import app.printdesk.model.PrintSlice
import app.printdesk.model.ProjectOption
import app.printdesk.model.ReportSlice
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SaveSlicing
import app.printdesk.model.SeamCorner
import app.printdesk.model.SliceOn
import app.printdesk.model.SlicerId
import app.printdesk.model.SlotChoice
import app.printdesk.status.SaveMachine
import app.printdesk.status.TestMachine
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.sql.Statement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class MigrationTest {
  /** Puts the color table back the way the first release made it, with its data, and marks the database as that release's. */
  private fun backToFirstRelease(dir: File) {
    DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
      connection.createStatement().use { statement ->
        statement.backToOneSlicer()
        statement.executeUpdate("ALTER TABLE color RENAME TO color_now")
        statement.executeUpdate("CREATE TABLE color (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE, hex TEXT NOT NULL, material_id TEXT REFERENCES material(id), created_at INTEGER NOT NULL)")
        statement.executeUpdate("INSERT INTO color SELECT id, name, hex, material_id, created_at FROM color_now")
        statement.executeUpdate("DROP TABLE color_now")
        statement.executeUpdate("DROP TABLE machine")
        statement.executeUpdate("DROP TABLE job_seam")
        statement.executeUpdate("ALTER TABLE project DROP COLUMN position")
        statement.executeUpdate("DROP TABLE template_shapes")
        statement.dropJobs()
        statement.executeUpdate("PRAGMA user_version = 1")
      }
    }
  }

  /** What there was before a printer could have presets for more than one slicer. */
  private fun Statement.backToOneSlicer() {
    backToDesktopSlicing()
    executeUpdate("ALTER TABLE printer ADD COLUMN machine_preset TEXT REFERENCES preset(id)")
    executeUpdate("UPDATE printer SET machine_preset = (SELECT preset_id FROM printer_preset WHERE printer_id = printer.id AND flavor = 'bambu')")
    executeUpdate("DROP TABLE printer_preset")
    for (owner in listOf("material", "recipe")) {
      executeUpdate("ALTER TABLE ${owner}_preset RENAME TO preset_now")
      executeUpdate("CREATE TABLE ${owner}_preset (${owner}_id TEXT NOT NULL REFERENCES $owner(id), printer_id TEXT NOT NULL REFERENCES printer(id), preset_id TEXT NOT NULL REFERENCES preset(id), PRIMARY KEY (${owner}_id, printer_id))")
      executeUpdate("INSERT INTO ${owner}_preset SELECT ${owner}_id, printer_id, preset_id FROM preset_now WHERE flavor = 'bambu'")
      executeUpdate("DROP TABLE preset_now")
    }
    executeUpdate("ALTER TABLE recipe DROP COLUMN engine")
    executeUpdate("ALTER TABLE print_job DROP COLUMN engines_json")
  }

  /** What there was before the server could slice. */
  private fun Statement.backToDesktopSlicing() {
    backToNoLanSending()
    executeUpdate("ALTER TABLE print_job_print DROP COLUMN slice_on")
    for (column in listOf("slice_afresh_at", "slice_any_weight", "too_light")) executeUpdate("ALTER TABLE print_job_print DROP COLUMN $column")
    for (table in listOf("sliced_file", "server_setting")) executeUpdate("DROP TABLE $table")
  }

  /** What there was before the server could send a print to a machine. */
  private fun Statement.backToNoLanSending() {
    backToNoCameras()
    executeUpdate("DROP TABLE machine_end")
    executeUpdate("ALTER TABLE print_job_print DROP COLUMN adjustments_json")
    executeUpdate("ALTER TABLE print_job_print DROP COLUMN sent_over_lan")
    executeUpdate("ALTER TABLE machine DROP COLUMN lan_send_ended")
    executeUpdate("ALTER TABLE machine DROP COLUMN lan_send")
    executeUpdate("DROP TABLE lan_start")
  }

  /** What there was before the server could show a machine's camera. */
  private fun Statement.backToNoCameras() {
    backToWholePlates()
    executeUpdate("ALTER TABLE machine DROP COLUMN camera_ended")
    executeUpdate("ALTER TABLE machine DROP COLUMN camera")
  }

  /** What there was before a job could have only some parts of a plate. */
  private fun Statement.backToWholePlates() {
    executeUpdate("ALTER TABLE print_job DROP COLUMN parts_json")
  }

  /** The tables of jobs, which every database older than them lacks. */
  private fun Statement.dropJobs() {
    for (table in listOf("print_job_print", "print_job", "print_job_code")) executeUpdate("DROP TABLE $table")
  }

  @Test
  fun `a database from the first release keeps its colors, and then lets two materials share a name`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val first = ServerGraph(Config(dir, 0), { TEST_NOW })
      val pla = first.settings.saveMaterial(null, SaveMaterial("PLA Basic", "PLA"))!!
      val petg = first.settings.saveMaterial(null, SaveMaterial("PETG HF", "PETG"))!!
      val black = first.options.createColor(SaveColor("Black", "#000000", pla.id))
      val loose = first.options.createColor(SaveColor("Teal", "#008080"))
      first.close()
      backToFirstRelease(dir)

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(listOf(black, loose), upgraded.options.colors())
        val second = upgraded.options.createColor(SaveColor("Black", "#101010", petg.id))
        // Compared without order: two colors of one name sort by their ids, which are random.
        assertEquals(setOf("Black" to pla.id, "Black" to petg.id, "Teal" to null), upgraded.options.colors().map { it.name to it.materialId }.toSet())
        assertEquals(petg.id, second.materialId)
      } finally {
        upgraded.close()
      }
      // And it opens again without being upgraded twice.
      ServerGraph(Config(dir, 0), { TEST_NOW }).also { assertEquals(3, it.options.colors().size) }.close()
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `a database from before machines keeps its printers, and then takes machines`() = runBlocking {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToOneSlicer()
          it.executeUpdate("DROP TABLE machine")
          it.executeUpdate("DROP TABLE job_seam")
          it.executeUpdate("ALTER TABLE project DROP COLUMN position")
          it.executeUpdate("DROP TABLE template_shapes")
          it.dropJobs()
          it.executeUpdate("PRAGMA user_version = 2")
        }
      }

      FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
        val config = Config(dir, 0, secrets = Secrets.fromText(Secrets.newKey()))
        val upgraded = ServerGraph(config, { TEST_NOW }, printerStatus = FakeNetwork("192.0.2.10" to printer))
        try {
          assertEquals(listOf(p1s), upgraded.settings.printers())
          assertEquals(emptyList(), upgraded.machines.list().machines)
          val machine = upgraded.machines.save(null, SaveMachine("Left", p1s.id, "192.0.2.10", TEST_SERIAL, TEST_CODE))
          assertEquals(listOf(machine), upgraded.machines.list().machines)
          assertFailsWith<InUseException> { upgraded.settings.deletePrinter(p1s.id) }
        } finally {
          upgraded.close()
        }
      }
    } finally {
      dir.deleteRecursively()
    }
    Unit
  }

  @Test
  fun `a machine from before issuers were checked says so, and is read as before`() = runBlocking {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      // Its issuer is one the check would refuse, which must not matter any more.
      FakePrinter(issued = Issued.BY_ITSELF, onRequest = listOf(FULL_REPORT)).use { printer ->
        val network = FakeNetwork("192.0.2.10" to printer)
        val config = Config(dir, 0, secrets = Secrets.fromText(Secrets.newKey()))
        val before = ServerGraph(config, { TEST_NOW }, printerStatus = network)
        val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
        val shown = before.machines.test(TestMachine("192.0.2.10", TEST_SERIAL, TEST_CODE)).fingerprint
        val machine = before.machines.save(null, SaveMachine("Left", p1s.id, "192.0.2.10", TEST_SERIAL, TEST_CODE, shown))!!
        before.close()
        DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
          connection.createStatement().use {
            it.backToOneSlicer()
            it.executeUpdate("ALTER TABLE machine DROP COLUMN issuer_verified")
            it.executeUpdate("DROP TABLE job_seam")
            it.executeUpdate("ALTER TABLE project DROP COLUMN position")
            it.executeUpdate("DROP TABLE template_shapes")
            it.dropJobs()
            it.executeUpdate("PRAGMA user_version = 3")
          }
        }

        val upgraded = ServerGraph(config, { TEST_NOW }, printerStatus = network)
        try {
          assertEquals(listOf(machine.copy(issuerVerified = null)), upgraded.machines.list().machines)
          upgraded.machines.startWatching()
          assertNull(upgraded.machines.status(machine.id)!!.problem)
          assertNull(upgraded.machines.list().machines.single().issuerVerified)
        } finally {
          upgraded.close()
        }
      }
    } finally {
      dir.deleteRecursively()
    }
    Unit
  }

  @Test
  fun `a database from before seam corners keeps its projects, and then takes corners`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val draft = before.imports.create("a.3mf", BareMeshUpload.bytes)
      val project = before.projects.confirm(draft.id, ConfirmImport("Thing", listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate"))))!!
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToOneSlicer()
          it.executeUpdate("DROP TABLE job_seam")
          it.executeUpdate("ALTER TABLE project DROP COLUMN position")
          it.executeUpdate("DROP TABLE template_shapes")
          it.dropJobs()
          it.executeUpdate("PRAGMA user_version = 4")
        }
      }

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        // Outlines are worked out again for what was imported before there were any.
        assertEquals(project, upgraded.projects.get(project.id))
        val name = project.versions.single().jobs.single().objects.single().also { assertNotNull(it.shape) }.name
        upgraded.seams.save(project, SaveJobSeam("Plate", name, corner = SeamCorner.LOW_X_LOW_Y))
        assertEquals(listOf(JobSeam("Plate", name, 1, SeamCorner.LOW_X_LOW_Y)), upgraded.projects.get(project.id)!!.seams)
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `projects from before they had an order of their own keep the one they were listed in`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      fun ServerGraph.add(name: String) =
        projects.confirm(imports.create("a.3mf", BareMeshUpload.bytes).id, ConfirmImport(name, listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate"))))!!
      // Two can share a name, as import left them before it checked (D102); those went by their ids.
      val added = listOf("pocket", "Zebra", "apple", "Pocket 2", "Banana").map { before.add(it) }.map { project ->
        if (project.name != "Pocket 2") return@map project
        before.db.projectQueries.renameProject("Pocket", project.id)
        project.copy(name = "Pocket")
      }
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToOneSlicer()
          it.executeUpdate("ALTER TABLE project DROP COLUMN position")
          it.dropJobs()
          it.executeUpdate("PRAGMA user_version = 5")
        }
      }

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(added.sortedWith(compareBy({ it.name.lowercase() }, { it.id })), upgraded.projects.list())
        upgraded.add("aardvark")
        assertEquals(listOf("apple", "banana", "pocket", "pocket", "zebra", "aardvark"), upgraded.projects.list().map { it.name.lowercase() })
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `a database from before jobs keeps its projects, and then takes jobs`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val project = before.projects.confirm(before.imports.create("a.3mf", BareMeshUpload.bytes).id, ConfirmImport("Thing", listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate"))))!!
      val color = before.options.createColor(SaveColor("Black", "#000000"))
      before.options.saveOptions(project, SaveOptions(listOf(ProjectOption("Main", OptionKind.COLOR, slot = "Main", allowedColors = listOf(color.id), defaultColor = color.id))))
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToOneSlicer()
          it.dropJobs()
          it.executeUpdate("PRAGMA user_version = 6")
        }
      }

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(listOf(project.id), upgraded.projects.list().map { it.id })
        assertEquals(emptyList(), upgraded.printJobs.list())
        val job = upgraded.printJobs.create(CreatePrintJob(project.id, "First", 2, listOf(PlateCopies("Plate", listOf(CopiesOn(2, printerId = p1s.id))))))
        val print = job.prints.first()
        upgraded.printJobs.reportSlice(job.id, print.id, ReportSlice(p1s.id, PrintSlice(60, 1.5, listOf(1.5), "a".repeat(64), "desk")))
        val sent = upgraded.printJobs.markSent(job.id, print.id)!!
        assertEquals(listOf(sent), upgraded.printJobs.list(project.id, active = true))
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `jobs from before adjustments have none set, and new ones keep theirs`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val project = before.projects.confirm(before.imports.create("a.3mf", BareMeshUpload.bytes).id, ConfirmImport("Thing", listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate"))))!!
      val color = before.options.createColor(SaveColor("Black", "#000000"))
      before.options.saveOptions(project, SaveOptions(listOf(ProjectOption("Main", OptionKind.COLOR, slot = "Main", allowedColors = listOf(color.id), defaultColor = color.id))))
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
      val request = CreatePrintJob(project.id, "First", 1, listOf(PlateCopies("Plate", listOf(CopiesOn(1, printerId = p1s.id)))))
      val job = before.printJobs.create(request)
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToOneSlicer()
          it.executeUpdate("ALTER TABLE print_job DROP COLUMN adjustments_json")
          it.executeUpdate("PRAGMA user_version = 7")
        }
      }

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(job, upgraded.printJobs.get(job.id))
        assertEquals(emptyMap(), upgraded.printJobs.get(job.id)!!.adjustments)
        val off = mapOf("route-layer-starts" to AdjustmentValue.OFF)
        assertEquals(off, upgraded.printJobs.get(upgraded.printJobs.create(request.copy(adjustments = off)).id)!!.adjustments)
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `all there was before a second slicer is for Bambu Studio, and another slicer's presets then go beside it`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      fun preset(graph: ServerGraph, kind: PresetKind, flavor: String) =
        graph.settings.savePreset(SavePreset(kind, "One name", flavor, "1", JsonObject(emptyMap()), JsonObject(mapOf("name" to JsonPrimitive("One name"))))).preset.id
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S", preset(before, PresetKind.MACHINE, "bambu")))!!
      val bare = before.settings.savePrinter(null, SavePrinter("X1C", "Bambu Lab X1C"))!!
      val pla = before.settings.saveMaterial(null, SaveMaterial("PLA", "PLA", mapOf(p1s.id to preset(before, PresetKind.FILAMENT, "bambu"))))!!
      val recipe = before.settings.saveRecipe(null, SaveRecipe("Case", mapOf(p1s.id to preset(before, PresetKind.PROCESS, "bambu"))))!!
      val project = before.projects.confirm(before.imports.create("a.3mf", BareMeshUpload.bytes).id, ConfirmImport("Thing", listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate"))))!!
      val color = before.options.createColor(SaveColor("Black", "#000000", pla.id))
      before.options.saveOptions(project, SaveOptions(listOf(ProjectOption("Main", OptionKind.COLOR, slot = "Main", allowedColors = listOf(color.id), defaultColor = color.id))))
      val job = before.printJobs.create(CreatePrintJob(project.id, "First", 1, listOf(PlateCopies("Plate", listOf(CopiesOn(1, printerId = p1s.id))))))
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToOneSlicer()
          it.executeUpdate("PRAGMA user_version = 8")
        }
      }

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        val settings = upgraded.settings
        assertEquals(listOf(p1s, bare), settings.printers())
        assertEquals(pla, settings.material(pla.id))
        assertEquals(recipe, settings.recipe(recipe.id))
        assertEquals(SlicerId.BAMBU, settings.recipe(recipe.id)!!.engine)
        assertEquals(job, upgraded.printJobs.get(job.id))

        val orca = mapOf(SlicerId.ORCA to preset(upgraded, PresetKind.MACHINE, "orca"))
        assertEquals(p1s.copy(enginePresets = orca), settings.savePrinter(p1s.id, SavePrinter("P1S", "Bambu Lab P1S", p1s.machinePreset, orca)))
        val process = mapOf(SlicerId.ORCA to mapOf(p1s.id to preset(upgraded, PresetKind.PROCESS, "orca")))
        assertEquals(recipe.copy(engine = SlicerId.ORCA, enginePresets = process), settings.saveRecipe(recipe.id, SaveRecipe("Case", recipe.presets, SlicerId.ORCA, process)))
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `prints from before the server could slice stay a desktop's, and can then be handed to the server`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val project = before.projects.confirm(before.imports.create("a.3mf", BareMeshUpload.bytes).id, ConfirmImport("Thing", listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate"))))!!
      val color = before.options.createColor(SaveColor("Black", "#000000"))
      before.options.saveOptions(project, SaveOptions(listOf(ProjectOption("Main", OptionKind.COLOR, slot = "Main", allowedColors = listOf(color.id), defaultColor = color.id))))
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
      val job = before.printJobs.create(CreatePrintJob(project.id, "First", 2, listOf(PlateCopies("Plate", listOf(CopiesOn(2, printerId = p1s.id))))))
      val sliced = before.printJobs.reportSlice(job.id, job.prints[0].id, ReportSlice(p1s.id, PrintSlice(60, 1.5, listOf(1.5), "a".repeat(64), "desk")))!!
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToDesktopSlicing()
          it.executeUpdate("PRAGMA user_version = 9")
        }
      }

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(sliced, upgraded.printJobs.get(job.id))
        assertEquals(emptyList(), upgraded.printJobs.forServer())
        upgraded.printJobs.sliceAgain(job.id, job.prints[1].id, SliceOn.SERVER)
        assertEquals(listOf(job.prints[1].id), upgraded.printJobs.forServer().map { it.printId })
        assertEquals(1, upgraded.slicing.save(SaveSlicing(true, 1)).concurrency)
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `what was adjusted in a print is filled in from the slices the server still has`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val project = before.projects.confirm(before.imports.create("a.3mf", BareMeshUpload.bytes).id, ConfirmImport("Thing", listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate"))))!!
      val color = before.options.createColor(SaveColor("Black", "#000000"))
      before.options.saveOptions(project, SaveOptions(listOf(ProjectOption("Main", OptionKind.COLOR, slot = "Main", allowedColors = listOf(color.id), defaultColor = color.id))))
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
      val job = before.printJobs.create(CreatePrintJob(project.id, "First", 2, listOf(PlateCopies("Plate", listOf(CopiesOn(2, printerId = p1s.id))))))
      val made = listOf("a", "b").mapIndexed { at, each -> PrintSlice(60, 1.5, listOf(1.5), each.repeat(64), "desk").also { before.printJobs.reportSlice(job.id, job.prints[at].id, ReportSlice(p1s.id, it)) } }
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.executeUpdate("INSERT INTO sliced_file (fingerprint, size_bytes, md5, created_at, record_json) VALUES ('${made[0].fingerprint}', 1, 'm', 0, '{\"job\":{\"adjustments\":[{\"id\":\"route-layer-starts\",\"outcome\":\"APPLIED\"}]}}')")
          it.backToNoCameras()
          it.executeUpdate("ALTER TABLE print_job_print DROP COLUMN adjustments_json")
          it.executeUpdate("PRAGMA user_version = 13")
        }
      }

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(listOf(listOf(PackageAdjustment("route-layer-starts", AdjustmentOutcome.APPLIED)), null), upgraded.printJobs.get(job.id)!!.prints.map { it.slice!!.adjustments })
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `a job from before parts could be chosen prints all of its plates`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val project = before.projects.confirm(before.imports.create("a.3mf", BareMeshUpload.bytes).id, ConfirmImport("Thing", listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate"))))!!
      val color = before.options.createColor(SaveColor("Black", "#000000"))
      before.options.saveOptions(project, SaveOptions(listOf(ProjectOption("Main", OptionKind.COLOR, slot = "Main", allowedColors = listOf(color.id), defaultColor = color.id))))
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
      val job = before.printJobs.create(CreatePrintJob(project.id, "First", 1, listOf(PlateCopies("Plate", listOf(CopiesOn(1, printerId = p1s.id))))))
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToWholePlates()
          it.executeUpdate("PRAGMA user_version = 15")
        }
      }
      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(job, upgraded.printJobs.get(job.id))
        assertEquals(listOf(null), upgraded.printJobs.get(job.id)!!.prints.map { it.parts })
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `no machine from before cameras has its camera switched on`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
      before.db.machineQueries.insertMachine("left", "Left", p1s.id, "192.0.2.10", TEST_SERIAL, "", "", TEST_NOW, null)
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.backToNoCameras()
          it.executeUpdate("PRAGMA user_version = 14")
        }
      }
      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(listOf(false), upgraded.machines.list().machines.map { it.camera })
      } finally {
        upgraded.close()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  /** An STL of one tetrahedron, which the server wraps as a slicer file. */
  private object BareMeshUpload {
    val bytes: ByteArray = run {
      val corners = listOf("0 0 0", "20 0 0", "0 20 0", "0 0 20")
      val faces = listOf(listOf(0, 2, 1), listOf(0, 1, 3), listOf(1, 2, 3), listOf(2, 0, 3))
      ("solid a\n" + faces.joinToString("") { face -> "facet normal 0 0 0\nouter loop\n" + face.joinToString("") { "vertex ${corners[it]}\n" } + "endloop\nendfacet\n" } + "endsolid a\n").encodeToByteArray()
    }
  }
}
