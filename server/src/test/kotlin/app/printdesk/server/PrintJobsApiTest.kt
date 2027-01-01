package app.printdesk.server

import app.printdesk.model.Adjustment
import app.printdesk.model.AdjustmentValue
import app.printdesk.model.Adjustments
import app.printdesk.model.AddVersion
import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.JobChoice
import app.printdesk.model.OptionKind
import app.printdesk.model.PlateCopies
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintJobSlot
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SavePrintStatus
import app.printdesk.model.SavePrinter
import app.printdesk.model.ShapeChoice
import app.printdesk.model.SlotChoice
import app.printdesk.model.StatusSource
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class PrintJobsApiTest {
  private val slice = PrintSlice(3600, 12.5, listOf(10.0, 2.5), "a".repeat(64), "desk")

  /** Three plates of one object each: a case with a logo in a second filament, a lid and a spare lid. */
  private val upload = run {
    fun plate(at: Int, name: String, extra: String = "") =
      """<object id="$at"><metadata key="name" value="$name"/><metadata key="extruder" value="1"/><part id="${at}0" subtype="normal_part"><metadata key="name" value="$name"/></part>$extra</object>""" to
        """<plate><metadata key="plater_id" value="$at"/><model_instance><metadata key="object_id" value="$at"/></model_instance></plate>"""
    val logo = """<part id="11" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>"""
    val plates = listOf(plate(1, "Case", logo), plate(2, "Lid"), plate(3, "Flat lid"))
    ZipIo.write(
      ThreeMfArchive(
        linkedMapOf(
          ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":["a","b"],"filament_colour":["#000000","#FFFFFF"]}""".encodeToByteArray(),
          ThreeMfArchive.MODEL_SETTINGS to "<config>${plates.joinToString("") { it.first }}${plates.joinToString("") { it.second }}</config>".encodeToByteArray(),
        ),
      ),
    )
  }

  /** A project with a color for each slot and a choice of lid, two printers, and two machines of the first. */
  private inner class Scene(val server: TestServer) {
    val graph get() = server.graph
    private val pla = graph.settings.saveMaterial(null, SaveMaterial("PLA Basic", "PLA"))!!
    val black = graph.options.createColor(SaveColor("Black", "#101010", pla.id))
    val gold = graph.options.createColor(SaveColor("Gold", "#C9A24A", pla.id))
    val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
    val p2s = graph.settings.savePrinter(null, SavePrinter("P2S", "Bambu Lab P2S"))!!
    val options = listOf(
      ProjectOption("Case color", OptionKind.COLOR, slot = "Body", allowedColors = listOf(black.id, gold.id), defaultColor = black.id),
      ProjectOption("Logo color", OptionKind.COLOR, slot = "Logo", allowedColors = listOf(black.id, gold.id), defaultColor = gold.id),
      ProjectOption("Lid", OptionKind.SHAPE, choices = listOf(ShapeChoice("Round", listOf("Lid")), ShapeChoice("Flat", listOf("Flat lid"))), defaultChoice = "Round"),
    )
    val project = project("Pocket Case")

    init {
      // Put in directly: adding a machine through the API connects to it.
      addMachine("left", "Left", p1s.id, "01P00A000000000")
      addMachine("right", "Right", p1s.id, "01P00A000000001")
    }

    fun project(name: String): Project {
      val made = graph.projects.confirm(
        graph.imports.create("a.3mf", upload).id,
        ConfirmImport(name, listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo")), listOf(JobChoice(1, "Case"), JobChoice(2, "Lid"), JobChoice(3, "Flat lid"))),
      )!!
      graph.options.saveOptions(made, SaveOptions(options))
      return graph.projects.get(made.id)!!
    }

    private fun addMachine(id: String, name: String, printerId: String, serial: String) =
      graph.db.machineQueries.insertMachine(id, name, printerId, "192.0.2.10", serial, "", "", TEST_NOW, null)

    fun on(machine: String, count: Int = 1) = CopiesOn(count, machineId = machine)
    fun request(
      name: String = "For the shop", quantity: Int = 1, plates: List<PlateCopies> = listOf(PlateCopies("Case", listOf(on("left", quantity)))),
      colorway: String? = null, choices: Map<String, String> = emptyMap(), projectId: String = project.id,
    ) = CreatePrintJob(projectId, name, quantity, plates, colorway, choices)

    suspend fun create(request: CreatePrintJob = request()) =
      post("/jobs", CreatePrintJob.serializer(), request).also { assertEquals(HttpStatusCode.Created, it.status, it.bodyAsText()) }.job()

    suspend fun get(path: String) = server.client.get("/api/v1$path")
    suspend fun delete(path: String) = server.client.delete("/api/v1$path")
    suspend fun post(path: String) = server.client.post("/api/v1$path")
    suspend fun <T> post(path: String, serializer: KSerializer<T>, body: T) =
      server.client.post("/api/v1$path") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
    suspend fun <T> put(path: String, serializer: KSerializer<T>, body: T) =
      server.client.put("/api/v1$path") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }

    suspend fun list(query: String = "") = get("/jobs$query").also { assertEquals(HttpStatusCode.OK, it.status, it.bodyAsText()) }.read(ListSerializer(PrintJob.serializer()))
    fun PrintJob.path(at: Int = 0) = "/jobs/$id/prints/${prints[at].id}"
    suspend fun PrintJob.set(status: PrintStatus, at: Int = 0) = put("${path(at)}/status", SavePrintStatus.serializer(), SavePrintStatus(status)).job()
    suspend fun PrintJob.sliced(at: Int = 0, printerId: String = prints[at].printerId) =
      put("${path(at)}/slice", ReportSlice.serializer(), ReportSlice(printerId, slice))
  }

  private fun scene(clock: () -> Long = { TEST_NOW }, block: suspend Scene.() -> Unit) = withServer(clock = clock) { Scene(this).block() }

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun HttpResponse.job() = also { assertTrue(it.status.value < 300, it.bodyAsText()) }.read(PrintJob.serializer())
  private suspend fun HttpResponse.refused(status: HttpStatusCode, reason: String) {
    assertEquals(reason, read(ApiError.serializer()).error)
    assertEquals(status, this.status, reason)
  }

  @Test
  fun `a job keeps what its adjustments were set to, and takes only those there are`() = scene {
    assertEquals(Adjustments.all, get("/adjustments").read(ListSerializer(Adjustment.serializer())))
    val off = mapOf("route-layer-starts" to AdjustmentValue.OFF)
    val job = create(request().copy(adjustments = off))
    assertEquals(off, job.adjustments)
    assertEquals(off, get("/jobs/${job.id}").job().adjustments)
    assertEquals(off, put("/jobs/${job.id}", SavePrintJob.serializer(), SavePrintJob("Renamed")).job().adjustments)
    assertEquals(emptyMap(), create().adjustments)

    for ((wrong, why) in listOf(mapOf("nope" to AdjustmentValue.ON) to "there is no adjustment 'nope'", mapOf("route-layer-starts" to AdjustmentValue("MAYBE")) to "adjustment 'route-layer-starts' can be ON or OFF, not 'MAYBE'")) {
      val refused = post("/jobs", CreatePrintJob.serializer(), request().copy(adjustments = wrong))
      assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
      assertEquals(why, refused.read(ApiError.serializer()).error)
    }
  }

  @Test
  fun `a job has a print for each copy of each plate, in the project's order, each with its code and machine`() = scene {
    val request = request(
      quantity = 3,
      // Not in the project's order, which the prints are in all the same.
      plates = listOf(PlateCopies("Lid", listOf(CopiesOn(3, printerId = p2s.id))), PlateCopies("Case", listOf(on("left", 2), on("right")))),
    ).copy(name = " For the shop ", note = "Gift wrap", orderRef = " ")

    val job = create(request)

    assertTrue(Regex("PD-[2-9A-HJKMNP-Z]{6}").matches(job.code), job.code)
    assertEquals(
      listOf("1 Case 1 P1S Left", "2 Case 2 P1S Left", "3 Case 3 P1S Right", "4 Lid 1 P2S null", "5 Lid 2 P2S null", "6 Lid 3 P2S null"),
      job.prints.map { "${it.code.removePrefix("${job.code}-")} ${it.plateName} ${it.copy} ${it.printerName} ${it.machineName}" },
    )
    assertEquals(project.versions.single().jobs[0].id, job.prints[0].plateId)
    assertTrue(job.prints.all { it.status == PrintStatus.SLICING && it.slice == null })
    assertEquals(listOf("For the shop", "Gift wrap", null), listOf(job.name, job.note, job.orderRef))
    assertEquals(listOf("Pocket Case", project.versions.single().id, 1), listOf(job.projectName, job.versionId, job.versionNumber))
    assertEquals(PrintStatus.SLICING, job.status)
    assertEquals(PrintStatus.entries.associateWith { if (it == PrintStatus.SLICING) 6 else 0 }, job.counts)
    assertEquals(job, get("/jobs/${job.id}").job())
    assertEquals(listOf(job), list())
  }

  @Test
  fun `the overall status and the counts are sent, not left for the reader to work out`() = scene {
    val text = post("/jobs", CreatePrintJob.serializer(), request()).bodyAsText()

    assertTrue("\"status\":\"SLICING\",\"counts\":{\"SLICING\":1,\"READY\":0" in text, text)
  }

  @Test
  fun `its choices and colors stay as they were when colorways, defaults and colors change`() = scene {
    val colorway = graph.options.createColorway(project, SaveColorway("Midas", mapOf("Case color" to gold.id, "Logo color" to gold.id, "Lid" to "Flat")))
    val plates = listOf(PlateCopies("Case", listOf(on("left"))), PlateCopies("Flat lid", listOf(on("left"))))
    val job = create(request(plates = plates, colorway = colorway.id, choices = mapOf("Logo color" to black.id)))

    assertEquals(mapOf("Case color" to gold.id, "Logo color" to black.id, "Lid" to "Flat"), job.choices)
    assertEquals(listOf(PrintJobSlot("Body", gold.id, "Gold", "PLA Basic", "#C9A24A"), PrintJobSlot("Logo", black.id, "Black", "PLA Basic", "#101010")), job.slots)
    assertEquals(listOf(colorway.id, "Midas"), listOf(job.colorwayId, job.colorwayName))

    val byDefault = create()
    assertEquals(mapOf("Case color" to black.id, "Logo color" to gold.id, "Lid" to "Round"), byDefault.choices)

    assertEquals(HttpStatusCode.NoContent, delete("/projects/${project.id}/colorways/${colorway.id}").status)
    put("/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(options.take(2).map { it.copy(allowedColors = listOf(black.id), defaultColor = black.id) }))
    assertEquals(HttpStatusCode.NoContent, delete("/colors/${gold.id}").status)
    assertEquals(listOf(job, byDefault).toSet(), list().toSet())
  }

  @Test
  fun `only slots of the plates in the job are kept, and only those need a color`() = scene {
    graph.options.saveOptions(project, SaveOptions(options - options[1]))

    assertEquals(listOf("Body"), create(request(plates = listOf(PlateCopies("Lid", listOf(on("left")))))).slots.map { it.slot })
    post("/jobs", CreatePrintJob.serializer(), request())
      .refused(HttpStatusCode.UnprocessableEntity, "slot 'Logo' has no color: choose the material it is printed in")
  }

  @Test
  fun `a job that makes no sense is refused with the reason, and nothing is saved`() = scene {
    fun case(vararg copies: CopiesOn) = listOf(PlateCopies("Case", copies.toList()))
    val cases = mapOf(
      request(name = " ") to "a job needs a name",
      request(name = "x".repeat(101)) to "a job's name can be at most 100 characters",
      request(quantity = 0) to "the quantity must be from 1 to 50",
      request(quantity = 51) to "the quantity must be from 1 to 50",
      request(projectId = "nope") to "the job is for a project that does not exist",
      request(colorway = "nope") to "this project has no such colorway",
      request(choices = mapOf("Lid" to "Square")) to "'Lid' has no choice 'Square'",
      request(plates = emptyList()) to "choose at least one plate to print",
      request(plates = listOf(PlateCopies("Insert", listOf(on("left"))))) to "this project has no plate named 'Insert'",
      request(plates = listOf(PlateCopies("Flat lid", listOf(on("left"))))) to "these choices leave plate 'Flat lid' out",
      request(plates = case(on("left")) + case(on("right"))) to "plate 'Case' is listed more than once",
      request(quantity = 3, plates = case(on("left", 2))) to "plate 'Case' has 2 copies given to machines, and the job is for 3",
      request(quantity = 2, plates = case(on("left"))) to "plate 'Case' has 1 copy given to machines, and the job is for 2",
      request(quantity = 1, plates = case()) to "plate 'Case' has 0 copies given to machines, and the job is for 1",
      request(quantity = 2, plates = case(on("left", 2), on("right", 0))) to "plate 'Case' has a machine with no copies, or with more than the job's 2",
      request(plates = case(on("nope"))) to "plate 'Case' is given a machine that does not exist",
      request(plates = case(CopiesOn(1, printerId = "nope"))) to "plate 'Case' is given a printer that does not exist",
      request(plates = case(CopiesOn(1))) to "plate 'Case' needs a machine or a printer",
      request(plates = case(CopiesOn(1, "left", p2s.id))) to "plate 'Case' is given machine 'Left' and a printer it is not one of",
    )
    for ((request, reason) in cases) post("/jobs", CreatePrintJob.serializer(), request).refused(HttpStatusCode.UnprocessableEntity, reason)
    assertEquals(emptyList(), list())
  }

  @Test
  fun `a code is never given out twice, not even after its job is deleted`() = scene {
    val codes = ArrayDeque(listOf("PD-AAAAAA", "PD-AAAAAA", "PD-BBBBBB", "PD-AAAAAA", "PD-BBBBBB", "PD-CCCCCC"))
    val jobs = PrintJobs(graph.db, graph.clock, graph.projects, graph.options, graph.settings, newCode = codes::removeFirst)

    val first = jobs.create(request())
    assertTrue(jobs.delete(first.id))

    assertEquals(listOf("PD-AAAAAA", "PD-BBBBBB", "PD-CCCCCC"), listOf(first.code, jobs.create(request()).code, jobs.create(request()).code))
  }

  @Test
  fun `its details can be changed, and nothing else of it`() {
    var now = TEST_NOW
    scene({ now }) {
      val job = create(request().copy(note = "Gift wrap", orderRef = "1001"))
      now += 1000

      val saved = put("/jobs/${job.id}", SavePrintJob.serializer(), SavePrintJob("Renamed", orderRef = "1002")).job()

      assertEquals(job.copy(name = "Renamed", note = null, orderRef = "1002", updatedAtEpochMillis = now), saved)
      put("/jobs/${job.id}", SavePrintJob.serializer(), SavePrintJob("")).refused(HttpStatusCode.UnprocessableEntity, "a job needs a name")
      put("/jobs/nope", SavePrintJob.serializer(), SavePrintJob("x")).refused(HttpStatusCode.NotFound, "no such job")
    }
  }

  @Test
  fun `a print goes from sliced to sent, and its job says so`() {
    var now = TEST_NOW
    scene({ now }) {
      val job = create(request(quantity = 2))
      now += 1000

      val ready = job.sliced().job()
      assertEquals(listOf(PrintStatus.READY, PrintStatus.SLICING), ready.prints.map { it.status })
      assertEquals(slice, ready.prints[0].slice)
      assertEquals(listOf(PrintStatus.READY, now), listOf(ready.status, ready.updatedAtEpochMillis))
      job.sliced().refused(HttpStatusCode.Conflict, "print ${job.prints[0].code} is not waiting to be sliced: its status is ready")

      val sent = post("${job.path()}/sent").job()
      assertEquals(listOf(PrintStatus.SENT, now), sent.prints[0].let { listOf(it.status, it.sentAtEpochMillis) })
      now += 1000
      assertEquals(now, post("${job.path()}/sent").job().prints[0].sentAtEpochMillis)
      post("${job.path(1)}/sent").refused(HttpStatusCode.Conflict, "print ${job.prints[1].code} cannot be sent: its status is slicing")

      val done = job.set(PrintStatus.DONE)
      assertEquals(listOf(PrintStatus.DONE, StatusSource.MANUAL, now), done.prints[0].let { listOf(it.status, it.statusSource, it.finishedAtEpochMillis) })
      assertEquals(PrintStatus.SLICING, done.status)
      assertEquals(done, get("/jobs/${job.id}").job())
    }
  }

  @Test
  fun `a print that could not be sliced says why, and can be sliced again`() = scene {
    val job = create()

    val failed = put("${job.path()}/slice-failure", ReportSliceFailure.serializer(), ReportSliceFailure(p1s.id, "too tall")).job()
    assertEquals(listOf(PrintStatus.FAILED, "too tall"), failed.prints.single().let { listOf(it.status, it.message) })
    assertEquals(PrintStatus.FAILED, failed.status)

    assertEquals(job, post("${job.path()}/reslice").job())
  }

  @Test
  fun `a slice with numbers that cannot be is refused`() = scene {
    val job = create()
    val cases = mapOf(
      slice.copy(fingerprint = "abc") to "the sliced file's fingerprint is not a SHA-256",
      slice.copy(seconds = -1) to "a slice cannot take less than no time or filament",
      slice.copy(filamentGrams = listOf(-1.0)) to "a slice cannot take less than no time or filament",
      slice.copy(slicedOn = " ") to "say which computer has the sliced file",
    )
    for ((bad, reason) in cases) {
      put("${job.path()}/slice", ReportSlice.serializer(), ReportSlice(p1s.id, bad)).refused(HttpStatusCode.UnprocessableEntity, reason)
    }
    put("${job.path()}/slice-failure", ReportSliceFailure.serializer(), ReportSliceFailure(p1s.id, " ")).refused(HttpStatusCode.UnprocessableEntity, "say why it could not be sliced")
    assertEquals(job, get("/jobs/${job.id}").job())
  }

  @Test
  fun `a print can be moved until it is sent, and is sliced again for another printer`() = scene {
    val job = create()
    job.sliced().job()
    suspend fun move(to: SavePrintMachine) = put("${job.path()}/machine", SavePrintMachine.serializer(), to)

    val beside = move(SavePrintMachine("right")).job().prints.single()
    assertEquals(listOf("Right", PrintStatus.READY, slice), listOf(beside.machineName, beside.status, beside.slice))

    val elsewhere = move(SavePrintMachine(printerId = p2s.id)).job().prints.single()
    assertEquals(listOf("P2S", null, PrintStatus.SLICING, null), listOf(elsewhere.printerName, elsewhere.machineId, elsewhere.status, elsewhere.slice))
    job.sliced(printerId = p1s.id).refused(HttpStatusCode.Conflict, "print ${job.prints[0].code} is now for P2S, so a slice for another printer is of no use to it")

    move(SavePrintMachine("nope")).refused(HttpStatusCode.UnprocessableEntity, "print ${job.prints[0].code} is given a machine that does not exist")
    job.sliced(printerId = p2s.id).job()
    post("${job.path()}/sent").job()
    move(SavePrintMachine("left")).refused(HttpStatusCode.Conflict, "print ${job.prints[0].code} cannot be moved: its status is sent")
  }

  @Test
  fun `a print keeps the names of a machine and printer that are deleted, and follows a rename until then`() = scene {
    val job = create(request(quantity = 2, plates = listOf(PlateCopies("Case", listOf(on("left"), CopiesOn(1, printerId = p2s.id))))))
    put("/printers/${p2s.id}", SavePrinter.serializer(), SavePrinter("P2S upstairs", "Bambu Lab P2S"))
    assertEquals("P2S upstairs", get("/jobs/${job.id}").job().prints[1].printerName)

    assertEquals(HttpStatusCode.NoContent, delete("/printers/${p2s.id}").status)
    assertEquals(HttpStatusCode.NoContent, delete("/machines/left").status)

    val after = get("/jobs/${job.id}").job()
    assertEquals(job.prints.map { it.machineName }, after.prints.map { it.machineName })
    assertEquals(listOf("P1S", "P2S"), after.prints.map { it.printerName })
    assertEquals(p2s.id, after.prints[1].printerId)
  }

  @Test
  fun `jobs are listed newest first, by project, by whether they are active, and a page at a time`() {
    var now = TEST_NOW
    scene({ now++ }) {
      val other = project("Other Case")
      val jobs = (1..5).map { create(request(name = "Job $it", projectId = if (it == 3) other.id else project.id)) }
      jobs[0].set(PrintStatus.DONE)
      jobs[1].set(PrintStatus.CANCELLED)
      jobs[2].set(PrintStatus.ATTENTION)
      suspend fun names(query: String = "") = list(query).map { it.name.removePrefix("Job ").toInt() }

      assertEquals(listOf(5, 4, 3, 2, 1), names())
      assertEquals(listOf(3), names("?projectId=${other.id}"))
      assertEquals(listOf(5, 4, 3), names("?active=true"))
      assertEquals(listOf(2, 1), names("?active=false"))
      assertEquals(listOf(5, 4), names("?limit=2"))
      assertEquals(listOf(3, 2), names("?limit=2&before=${jobs[3].id}"))
      assertEquals(listOf(4), names("?limit=1&before=${jobs[4].id}&active=true&projectId=${project.id}"))
      assertEquals(emptyList(), names("?projectId=nope"))

      get("/jobs?active=maybe").refused(HttpStatusCode.UnprocessableEntity, "active must be 'true' or 'false'")
      get("/jobs?limit=many").refused(HttpStatusCode.UnprocessableEntity, "limit must be a number")
      get("/jobs?limit=201").refused(HttpStatusCode.UnprocessableEntity, "limit must be from 1 to 200")
      get("/jobs?before=nope").refused(HttpStatusCode.UnprocessableEntity, "the job to list from is no longer there")
    }
  }

  @Test
  fun `jobs made at the same moment are each listed once across pages`() = scene {
    val made = (1..5).map { create().id }.toSet()
    val first = list("?limit=3")
    val rest = list("?limit=3&before=${first.last().id}")

    assertEquals(made, (first + rest).map { it.id }.toSet())
    assertEquals(5, first.size + rest.size)
  }

  @Test
  fun `a job can be deleted whatever its prints are doing`() = scene {
    val job = create()
    job.set(PrintStatus.PRINTING)

    assertEquals(HttpStatusCode.NoContent, delete("/jobs/${job.id}").status)
    delete("/jobs/${job.id}").refused(HttpStatusCode.NotFound, "no such job")
    get("/jobs/${job.id}").refused(HttpStatusCode.NotFound, "no such job")
    post("${job.path()}/sent").refused(HttpStatusCode.NotFound, "no such print")
  }

  @Test
  fun `a print is only found under its own job`() = scene {
    val job = create()
    val other = create()

    post("/jobs/${other.id}/prints/${job.prints[0].id}/reslice").refused(HttpStatusCode.NotFound, "no such print")
  }

  @Test
  fun `deleting a project takes its jobs, and leaves those of others`() = scene {
    val other = create(request(projectId = project("Other Case").id))
    create()

    assertEquals(HttpStatusCode.NoContent, delete("/projects/${project.id}").status)

    assertEquals(listOf(other), list())
  }

  @Test
  fun `a job stays with its version when the project gets another`() = scene {
    val job = create()
    val slots = listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo"))
    val draft = graph.imports.create("b.3mf", upload)
    graph.projects.addVersion(project, AddVersion(draft.id, slots, listOf(JobChoice(1, "Case"), JobChoice(2, "Lid"), JobChoice(3, "Flat lid"))))

    val newer = create()

    assertEquals(job, get("/jobs/${job.id}").job())
    assertEquals(listOf(1, 2), listOf(job.versionNumber, newer.versionNumber))
    assertNotEquals(job.prints[0].plateId, newer.prints[0].plateId)
  }

  @Test
  fun `jobs need a token or a session like everything else`() = scene {
    assertEquals(HttpStatusCode.Unauthorized, server.anonymous.get("/api/v1/jobs").status)
    assertEquals(HttpStatusCode.Unauthorized, server.anonymous.post("/api/v1/jobs").status)
  }
}
