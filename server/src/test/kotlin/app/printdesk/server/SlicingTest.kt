package app.printdesk.server

import app.printdesk.engine.SliceFailed
import app.printdesk.engine.SliceSource
import app.printdesk.engine.SlicedJob
import app.printdesk.engine.SlicerEngine
import app.printdesk.engine.SlicerEngines
import app.printdesk.live.LiveMessage
import app.printdesk.live.NotificationKind
import app.printdesk.model.PlateEstimate
import app.printdesk.model.PlateOnPrinter
import app.printdesk.model.EstimateRequest
import app.printdesk.model.AdjustmentValue
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.JobChoice
import app.printdesk.model.JobPackage
import app.printdesk.model.OptionKind
import app.printdesk.model.PlateCopies
import app.printdesk.model.PresetKind
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.Printer
import app.printdesk.model.ProjectOption
import app.printdesk.model.ReportSlice
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SavePrintStatus
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SaveSlicing
import app.printdesk.model.SliceOn
import app.printdesk.model.SliceRecord
import app.printdesk.model.SlicerId
import app.printdesk.model.Slicing
import app.printdesk.model.SlotChoice
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The server's own slicing (D115), with a slicer that only pretends. */
class SlicingTest {
  /** Writes a file that is different each time, as Bambu Studio's are. */
  private class FakeEngine(override val id: SlicerId = SlicerId.BAMBU) : SlicerEngine {
    val folders = CopyOnWriteArrayList<File>()
    val stopped = CopyOnWriteArrayList<String>()
    /** While set, slicing waits for it, and can be interrupted there as with a real slicer. */
    @Volatile var hold: CountDownLatch? = null
    @Volatile var fail: String? = null
    @Volatile var grams = 10.0
    override val identity get() = "fake"

    override fun slice(job: JobPackage, source: SliceSource, workDir: File): SlicedJob {
      workDir.mkdirs()
      folders += workDir
      assertTrue(source.file(job.file).isNotEmpty())
      assertEquals("0.2", (source.flattenedPreset(job.process)["layer_height"] as JsonPrimitive).content)
      assertEquals(listOf("layer_height"), source.ownSettings(job.process))
      try {
        hold?.await()
      } catch (e: InterruptedException) {
        stopped += job.printer.name
        throw e
      }
      fail?.let { throw SliceFailed(it) }
      val file = File(workDir, "out.gcode.3mf").apply { writeText("slice ${folders.size} for ${job.printer.name}") }
      return SlicedJob(job, file, 600, listOf(grams), rearranged = true)
    }
  }

  private class Scene(val server: TestServer, val engine: FakeEngine, val projectId: String, val p1s: Printer, val p2s: Printer) {
    val graph get() = server.graph
    val sliced = File(graph.config.dataDir, "sliced")
    fun kept() = sliced.walk().filter { it.isFile }.toList()

    suspend fun create(copies: Int = 1, on: SliceOn? = SliceOn.SERVER, printer: Printer = p1s, engine: SlicerId? = null): PrintJob {
      val request = CreatePrintJob(projectId, "Job", copies, listOf(PlateCopies("Case", listOf(CopiesOn(copies, printerId = printer.id)))), engines = engine?.let { mapOf("Case" to it) }.orEmpty(), sliceOn = on)
      return send("post", "/jobs", CreatePrintJob.serializer(), request).job()
    }

    suspend fun <T> send(method: String, path: String, serializer: KSerializer<T>, body: T): HttpResponse {
      val text = Json.encodeToString(serializer, body)
      val url = "/api/v1$path"
      return if (method == "post") server.client.post(url) { contentType(ContentType.Application.Json); setBody(text) } else server.client.put(url) { contentType(ContentType.Application.Json); setBody(text) }
    }

    fun PrintJob.path(at: Int = 0) = "/api/v1/jobs/$id/prints/${prints[at].id}"
    suspend fun PrintJob.reslice(on: String? = "server", at: Int = 0) = server.client.post(path(at) + "/reslice" + on?.let { "?on=$it" }.orEmpty())
    suspend fun PrintJob.move(to: Printer) = send("put", path().removePrefix("/api/v1") + "/machine", SavePrintMachine.serializer(), SavePrintMachine(printerId = to.id)).job()
    suspend fun PrintJob.set(status: PrintStatus, at: Int = 0) = send("put", path(at).removePrefix("/api/v1") + "/status", SavePrintStatus.serializer(), SavePrintStatus(status)).job()
    fun PrintJob.now() = graph.printJobs.get(id)!!
    suspend fun PrintJob.once(status: PrintStatus) = eventually { now().takeIf { job -> job.prints.all { it.status == status } } }
  }

  private fun scene(clock: () -> Long = System::currentTimeMillis, engine: FakeEngine = FakeEngine(), block: suspend Scene.() -> Unit) = withServer(clock = clock, slicers = SlicerEngines(engine)) {
    val plate = """<config><object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="1"/><part id="10" subtype="normal_part"><metadata key="name" value="Case"/></part></object>""" +
      """<plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate></config>"""
    val upload = ZipIo.write(ThreeMfArchive(linkedMapOf(
      ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":["a"],"filament_colour":["#000000"]}""".encodeToByteArray(),
      ThreeMfArchive.MODEL_SETTINGS to plate.encodeToByteArray(),
      "3D/3dmodel.model" to "<model/>".encodeToByteArray(),
    )))
    val project = graph.projects.confirm(graph.imports.create("a.3mf", upload).id, ConfirmImport("Pocket Case", listOf(SlotChoice(1, "Body")), listOf(JobChoice(1, "Case"))))!!
    fun preset(kind: PresetKind, name: String, vararg settings: Pair<String, String>): String {
      val own = JsonObject(settings.associate { (key, value) -> key to JsonPrimitive(value) })
      val all = JsonObject(own + mapOf("name" to JsonPrimitive(name), "from" to JsonPrimitive("User"), "nozzle_diameter" to JsonArray(listOf(JsonPrimitive("0.4")))))
      return graph.settings.savePreset(SavePreset(kind, name, "bambu", "1", own, all)).preset.id
    }
    val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S", preset(PresetKind.MACHINE, "P1S")))!!
    val p2s = graph.settings.savePrinter(null, SavePrinter("P2S", "Bambu Lab P2S", preset(PresetKind.MACHINE, "P2S")))!!
    fun both(id: String) = mapOf(p1s.id to id, p2s.id to id)
    val pla = graph.settings.saveMaterial(null, SaveMaterial("PLA", "PLA", both(preset(PresetKind.FILAMENT, "PLA"))))!!
    val black = graph.options.createColor(SaveColor("Black", "#000000", pla.id))
    graph.options.saveOptions(project, SaveOptions(listOf(ProjectOption("Color", OptionKind.COLOR, slot = "Body", allowedColors = listOf(black.id), defaultColor = black.id))))
    val recipe = graph.settings.saveRecipe(null, SaveRecipe("Case", both(preset(PresetKind.PROCESS, "Case", "layer_height" to "0.2"))))!!
    graph.settings.saveJobRecipes(graph.projects.get(project.id)!!, SaveJobRecipes(mapOf("Case" to recipe.id)))
    Scene(this, engine, project.id, p1s, p2s).block()
  }

  private companion object {
    suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
    suspend fun HttpResponse.job() = also { assertTrue(it.status.value < 300, it.bodyAsText()) }.read(PrintJob.serializer())
    fun ByteArray.hash(name: String) = MessageDigest.getInstance(name).digest(this).joinToString("") { "%02x".format(it) }
  }

  @Test
  fun `a print asked of the server is sliced there once for all its copies, and its file can be had by name`() = scene {
    val job = create(copies = 3).once(PrintStatus.READY)

    assertEquals(1, engine.folders.size)
    assertFalse(engine.folders.single().exists())
    val slice = job.prints.map { it.slice }.distinct().single()!!
    assertEquals(listOf(600L, 10.0, "the server"), listOf(slice.seconds, slice.grams, slice.slicedOn))
    assertTrue(job.prints.all { it.sliceOn == SliceOn.SERVER })
    // This recipe crosses walls. What became of the adjustment is kept with each print.
    assertEquals(listOf(AdjustmentOutcome.NOT_APPLICABLE), slice.adjustments?.map { it.outcome })

    val answer = server.client.get(job.path(1) + "/sliced")
    val bytes = answer.readRawBytes()
    assertEquals("slice 1 for P1S", bytes.decodeToString())
    assertEquals(listOf(bytes.hash("SHA-256"), bytes.hash("MD5"), bytes.size.toLong()), listOf(slice.fingerprint, slice.file?.md5, slice.file?.sizeBytes))
    assertEquals("attachment; filename=\"Pocket Case - Case ${job.prints[1].code}.gcode.3mf\"", answer.headers[HttpHeaders.ContentDisposition])
    val record = server.client.get(job.path() + "/slice").read(SliceRecord.serializer())
    assertEquals(listOf(true, "Case", "P1S"), listOf(record.rearranged, record.job.jobName, record.job.printer.name))
    assertEquals(HttpStatusCode.Unauthorized, server.anonymous.get(job.path() + "/sliced").status)

    // The same again is not sliced again.
    create().once(PrintStatus.READY)
    assertEquals(1, engine.folders.size)
  }

  @Test
  fun `a job that says nothing of who slices is a desktop's, and the server leaves it alone`() = scene {
    val job = create(on = null)
    create(on = SliceOn.SERVER).once(PrintStatus.READY)

    assertEquals(listOf(PrintStatus.SLICING, SliceOn.DESKTOP), job.now().prints.single().let { listOf(it.status, it.sliceOn) })
    assertEquals(1, engine.folders.size)
  }

  @Test
  fun `a plate that cannot be sliced fails for every copy with the slicer's words, and is tried again when asked`() = scene {
    engine.fail = "parts are over the edge"
    val job = create(copies = 2).once(PrintStatus.FAILED)
    assertEquals(listOf("Parts are over the edge"), job.prints.map { it.message }.distinct())
    assertEquals(1, engine.folders.size)
    assertFalse(engine.folders.single().exists())

    engine.fail = null
    job.reslice().job()
    eventually { job.now().prints[0].takeIf { it.status == PrintStatus.READY } }
    assertEquals(PrintStatus.FAILED, job.now().prints[1].status)
  }

  @Test
  fun `a plate the server could not slice is told of once, and a desktop's failure or a restart not at all`() = scene {
    val listener = graph.live.join(null) {}
    fun told() = generateSequence { listener.queue.tryReceive().getOrNull() }.map { LiveMessage.decode(it)!! }.toList().filterIsInstance<LiveMessage.Notification>()
    suspend fun failed(copies: Int): Pair<PrintJob, LiveMessage.Notification> {
      val job = create(copies).once(PrintStatus.FAILED)
      return job to eventually { told().takeIf { it.isNotEmpty() } }.single()
    }
    engine.fail = "it does not fit"
    val (two, both) = failed(copies = 2)
    assertEquals(NotificationKind.SLICE_FAILED, both.kind)
    assertEquals(listOf(two.id, "Case", null, null, null), listOf(both.jobId, both.plateName, both.printId, both.copy, both.machineName))
    assertEquals("Could not be sliced for P1S: It does not fit", both.message)
    val (one, its) = failed(copies = 1)
    assertEquals(listOf(one.prints.single().id, 1), listOf(its.printId, its.copy))

    // Asked again and failed again is another failure.
    one.reslice()
    assertEquals(NotificationKind.SLICE_FAILED, eventually { told().takeIf { it.isNotEmpty() } }.single().kind)

    // Where a desktop slices, it says so itself.
    val desk = create(on = SliceOn.DESKTOP)
    graph.printJobs.reportSliceFailure(desk.id, desk.prints.single().id, ReportSliceFailure(p1s.id, "does not fit"))
    one.set(PrintStatus.READY)
    one.set(PrintStatus.FAILED)
    assertEquals(emptyList(), told())

    // What was being sliced as the server stopped waits for it, and has not failed.
    engine.fail = null
    engine.hold = CountDownLatch(1)
    val waiting = create()
    eventually { engine.folders.lastOrNull()?.takeIf { it.exists() } }
    graph.slicing.stop()
    assertEquals(PrintStatus.SLICING, waiting.now().status)
    assertEquals(emptyList(), told())
  }

  @Test
  fun `others writing at the same time do not hold up the queue`() = scene {
    engine.fail = "parts are over the edge"
    coroutineScope {
      // Every request writes down that its token was used.
      val others = List(4) { launch(Dispatchers.Default) { while (true) server.client.get("/api/v1/slicing") } }
      repeat(15) { create().once(PrintStatus.FAILED) }
      others.forEach { it.cancel() }
    }
  }

  @Test
  fun `slicing again runs the slicer, once for the copies asked for together`() = scene {
    val job = create(copies = 2).once(PrintStatus.READY)
    val before = job.prints[0].slice!!.fingerprint
    val gate = CountDownLatch(1).also { engine.hold = it }
    job.reslice(at = 0).job()
    job.reslice(at = 1).job()
    gate.countDown()
    val after = job.once(PrintStatus.READY)

    assertEquals(2, engine.folders.size)
    assertNotEquals(before, after.prints.map { it.slice!!.fingerprint }.distinct().single())
  }

  @Test
  fun `a print that is moved, taken over or deleted while it is sliced stops its slicer`() = scene {
    engine.hold = CountDownLatch(1)
    suspend fun started(count: Int) = eventually { engine.folders.size.takeIf { it == count } }
    suspend fun stopped(count: Int) = eventually { engine.stopped.size.takeIf { it == count } }

    val job = create()
    started(1)
    job.move(p2s)
    stopped(1)
    started(2)
    assertEquals(PrintStatus.SLICING, job.now().prints.single().status)

    assertEquals(SliceOn.DESKTOP, job.reslice("desktop").job().prints.single().sliceOn)
    stopped(2)
    val report = ReportSlice(p2s.id, PrintSlice(60, 1.0, listOf(1.0), "a".repeat(64), "desk"))
    assertEquals(PrintStatus.READY, send("put", job.path().removePrefix("/api/v1") + "/slice", ReportSlice.serializer(), report).job().status)

    val other = create()
    started(3)
    graph.printJobs.delete(other.id)
    stopped(3)
    val last = create()
    started(4)
    assertTrue(graph.deleteProject(projectId))
    stopped(4)
    assertNull(graph.printJobs.get(last.id))
    eventually { engine.folders.none { it.exists() }.takeIf { it } }
    assertEquals(emptyList(), kept())
  }

  @Test
  fun `a desktop from before there was a choice can still report a print that is the server's`() = scene {
    engine.hold = CountDownLatch(1)
    val job = create()
    eventually { engine.folders.size.takeIf { it == 1 } }

    val report = ReportSlice(p1s.id, PrintSlice(60, 1.0, listOf(1.0), "a".repeat(64), "desk"))
    val ready = send("put", job.path().removePrefix("/api/v1") + "/slice", ReportSlice.serializer(), report).job().prints.single()

    assertEquals(listOf(PrintStatus.READY, SliceOn.DESKTOP), listOf(ready.status, ready.sliceOn))
    eventually { engine.stopped.size.takeIf { it == 1 } }
    assertEquals(ready, job.now().prints.single())
  }

  @Test
  fun `no more are sliced at once than is set`() = scene {
    val gate = CountDownLatch(1).also { engine.hold = it }
    val first = create()
    val second = create(printer = p2s)
    eventually { engine.folders.size.takeIf { it == 1 } }
    delay(100)
    assertEquals(1, engine.folders.size)

    assertEquals(2, send("put", "/slicing", SaveSlicing.serializer(), SaveSlicing(true, 2)).read(Slicing.serializer()).concurrency)
    eventually { engine.folders.size.takeIf { it == 2 } }
    gate.countDown()
    first.once(PrintStatus.READY)
    second.once(PrintStatus.READY)
    val refused = send("put", "/slicing", SaveSlicing.serializer(), SaveSlicing(true, 0))
    assertEquals("the server can slice from 1 to 4 plates at once", refused.read(ApiError.serializer()).error)
  }

  @Test
  fun `what the server cannot slice fails at once and says why`() = scene {
    val orca = create(engine = SlicerId.ORCA).once(PrintStatus.FAILED)
    assertEquals("This server does not have OrcaSlicer.", orca.prints.single().message)

    send("put", "/slicing", SaveSlicing.serializer(), SaveSlicing(false, 1))
    assertEquals("Slicing on the server is switched off.", create().once(PrintStatus.FAILED).prints.single().message)
    assertEquals(emptyList(), engine.folders)
    val state = server.client.get("/api/v1/slicing").read(Slicing.serializer())
    assertEquals(listOf(false, listOf(SlicerId.BAMBU)), listOf(state.enabled, state.engines.map { it.engine }))
  }

  @Test
  fun `a print left slicing when the server stopped is taken up at the next start`() = scene {
    graph.slicing.stop()
    val job = create()
    delay(50)
    assertEquals(PrintStatus.SLICING, job.now().status)

    graph.slicing.start(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO))

    job.once(PrintStatus.READY)
  }

  @Test
  fun `a slice far lighter than the last is refused, also when sliced again, until a person accepts the weight`() = scene {
    create().once(PrintStatus.READY)
    engine.grams = 1.0
    val job = create(copies = 1)
    // The same as before, so the earlier file serves. Only a slice that is made can be too light.
    assertEquals(10.0, job.once(PrintStatus.READY).prints.single().slice!!.grams)

    graph.settings.saveRecipe(graph.settings.recipes().single().id, SaveRecipe("Case", graph.settings.recipes().single().presets))
    graph.db.slicedFileQueries.all().executeAsList().single().let { graph.db.slicedFileQueries.byFingerprint(it).executeAsOne() }.let { row ->
      graph.db.slicedFileQueries.insert(row.fingerprint, row.size_bytes, row.md5, row.created_at, "made from something else", row.weighing, row.grams, row.record_json)
    }
    val light = create().once(PrintStatus.FAILED)
    assertTrue(light.prints.single().message!!.endsWith("Something is probably missing from it. If it is right, accept the lower weight."), light.prints.single().message)
    assertTrue(light.prints.single().tooLight)
    light.reslice().job()
    eventually { light.now().prints.single().takeIf { it.status == PrintStatus.FAILED && it.tooLight } }

    server.client.post(light.path() + "/reslice?on=server&anyWeight=true").job().prints.single().let { assertFalse(it.tooLight) }
    assertEquals(1.0, light.once(PrintStatus.READY).prints.single().slice!!.grams)
  }

  @Test
  fun `a plate is estimated from the last slice of exactly the same, and from no other`() = scene {
    suspend fun estimate(printer: Printer = p1s, plate: String = "Case", adjustments: Map<String, AdjustmentValue> = emptyMap(), engines: Map<String, SlicerId> = emptyMap(), choices: Map<String, String> = emptyMap()) =
      send("post", "/projects/$projectId/estimates", EstimateRequest.serializer(), EstimateRequest(listOf(PlateOnPrinter(plate, printer.id)), choices = choices, adjustments = adjustments, engines = engines))
        .read(ListSerializer(PlateEstimate.serializer())).singleOrNull()
    val stored = File(graph.config.dataDir, "files")
    val filesBefore = stored.walk().count { it.isFile }
    assertNull(estimate())
    assertEquals(filesBefore, stored.walk().count { it.isFile })

    create().once(PrintStatus.READY)
    val first = assertNotNull(estimate())
    assertEquals(PlateEstimate("Case", p1s.id, 600, 10.0, first.slicedAtEpochMillis), first)
    assertEquals(1, engine.folders.size)
    // Another printer, slicer, plate or color.
    assertEquals(listOf(null, null, null), listOf(estimate(p2s), estimate(engines = mapOf("Case" to SlicerId.ORCA)), estimate(plate = "Lid")))
    val red = graph.options.createColor(SaveColor("Red", "#FF0000", graph.settings.materials().single().id))
    val black = graph.options.colors().first { it.name == "Black" }
    graph.options.saveOptions(graph.projects.get(projectId)!!, SaveOptions(listOf(ProjectOption("Color", OptionKind.COLOR, slot = "Body", allowedColors = listOf(black.id, red.id), defaultColor = black.id))))
    assertEquals(first, estimate())
    assertNull(estimate(choices = mapOf("Color" to red.id)))
    // This recipe crosses walls, so the adjustment makes no difference to it.
    assertEquals(first, estimate(adjustments = mapOf("route-layer-starts" to AdjustmentValue.OFF)))

    // The newest counts, whatever it weighs.
    engine.grams = 11.0
    create().once(PrintStatus.READY).reslice()
    assertEquals(11.0, eventually { estimate()?.takeIf { it.grams != 10.0 } }.grams)

    // A recipe that was tuned since is another.
    val case = graph.settings.presets().first { it.kind == PresetKind.PROCESS }
    val own = JsonObject(mapOf("layer_height" to JsonPrimitive("0.2"), "reduce_crossing_wall" to JsonPrimitive("1")))
    graph.settings.savePreset(SavePreset(PresetKind.PROCESS, case.name, "bambu", "1", own, JsonObject(own + mapOf("name" to JsonPrimitive(case.name), "from" to JsonPrimitive("User")))))
    assertNull(estimate())
  }

  @Test
  fun `a file goes with the last job that has it`() = scene {
    val first = create().once(PrintStatus.READY)
    val second = create().once(PrintStatus.READY)
    assertEquals(first.prints.single().slice, second.prints.single().slice)

    graph.printJobs.delete(first.id)
    assertEquals(1, kept().size)
    graph.printJobs.delete(second.id)
    assertEquals(emptyList(), kept())
  }

  @Test
  fun `a file is deleted 30 days after its job is over, which is said, and the print can be sliced again`() {
    var now = TEST_NOW
    val day = 24L * 60 * 60 * 1000
    scene({ now }) {
      val job = create(copies = 2).once(PrintStatus.READY)
      job.set(PrintStatus.DONE, 0)
      now += 40 * day
      // A copy is still to be printed.
      assertEquals(0, graph.slicedFiles.sweep())
      job.set(PrintStatus.CANCELLED, 1)
      now += 29 * day
      assertEquals(0, graph.slicedFiles.sweep())
      now += 2 * day
      assertEquals(1, graph.slicedFiles.sweep())

      assertEquals(emptyList(), kept())
      val swept = job.now()
      assertEquals(listOf(600L, 600L), swept.prints.map { it.slice?.seconds })
      assertTrue(swept.prints.all { it.slice?.file == null })
      assertEquals("the server has no sliced file of print ${job.prints[0].code}", server.client.get(job.path() + "/sliced").read(ApiError.serializer()).error)

      job.reslice().job()
      assertNotNull(eventually { job.now().prints[0].slice }.file)
    }
  }

  @Test
  fun `a desktop sends the file it sliced, and no other is taken for it`() = scene {
    val bytes = ByteArray(300_000) { (it % 251).toByte() }
    val job = create(on = SliceOn.DESKTOP)
    suspend fun upload(body: ByteArray) = server.client.put(job.path() + "/sliced") { setBody(body) }
    assertEquals(HttpStatusCode.Conflict, upload(bytes).status)
    send("put", job.path().removePrefix("/api/v1") + "/slice", ReportSlice.serializer(), ReportSlice(p1s.id, PrintSlice(60, 1.0, listOf(1.0), bytes.hash("SHA-256"), "desk"))).job()

    assertEquals(HttpStatusCode.UnprocessableEntity, upload(byteArrayOf(1)).status)
    assertEquals(emptyList(), kept())
    assertEquals(bytes.hash("MD5"), upload(bytes).job().prints.single().slice?.file?.md5)
    assertContentEquals(bytes, server.client.get(job.path() + "/sliced").readRawBytes())
    // What it was made from is made up again, since the desktop does not say.
    assertEquals("Case", server.client.get(job.path() + "/slice").read(SliceRecord.serializer()).job.jobName)
  }

  @Test
  fun `files and what is known of them are put right on starting`() = scene {
    val job = create().once(PrintStatus.READY)
    val file = kept().single()
    val stray = File(sliced, "ab/${"c".repeat(62)}").apply { parentFile.mkdirs(); writeText("stray") }

    graph.slicedFiles.reconcile()
    assertTrue(file.exists() && !stray.exists())
    file.delete()
    graph.slicedFiles.reconcile()

    assertNull(job.now().prints.single().slice!!.file)
  }

  @Test
  fun `who slices again must be the server or a desktop`() = scene {
    val job = create().once(PrintStatus.READY)

    assertEquals("on must be 'server' or 'desktop', not 'moon'", job.reslice("moon").read(ApiError.serializer()).error)
    assertEquals(SliceOn.DESKTOP, job.reslice(null).job().prints.single().sliceOn)
    job.reslice("server").job()
    job.once(PrintStatus.READY)
    // Asked to be sliced anew, so the slice from before does not do, whoever is asked in the end.
    assertEquals(2, engine.folders.size)
  }
}
