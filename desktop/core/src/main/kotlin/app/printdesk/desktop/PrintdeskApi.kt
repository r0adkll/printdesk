package app.printdesk.desktop

import app.printdesk.engine.SliceSource
import app.printdesk.model.Adjustment
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SavePrintStatus
import app.printdesk.model.AddCatalogColors
import app.printdesk.model.AddedCatalogColors
import app.printdesk.model.ApiError
import app.printdesk.model.CatalogBrand
import app.printdesk.model.CatalogLine
import app.printdesk.model.CatalogLinePlan
import app.printdesk.model.CatalogStatus
import app.printdesk.model.CatalogType
import app.printdesk.model.Color
import app.printdesk.model.Colorway
import app.printdesk.model.ProjectOption
import app.printdesk.model.Recipe
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SaveOptions
import app.printdesk.model.SaveProjectName
import app.printdesk.model.SaveProjectOrder
import app.printdesk.model.MachinePrint
import app.printdesk.model.Material
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import app.printdesk.model.EstimateRequest
import app.printdesk.model.JobPackage
import app.printdesk.model.PlateEstimate
import app.printdesk.model.PresetRef
import app.printdesk.model.Preset
import app.printdesk.model.PresetVersion
import app.printdesk.model.ownSettings
import app.printdesk.model.Printer
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SavedPreset
import app.printdesk.model.SliceOn
import app.printdesk.model.SliceRecord
import app.printdesk.model.Slicing
import app.printdesk.model.PreviewRequest
import app.printdesk.model.Project
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.status.LanSendPlan
import app.printdesk.status.Camera
import app.printdesk.status.LanSending
import app.printdesk.status.Machine
import app.printdesk.status.MachineNotRead
import app.printdesk.status.MachineStatus
import app.printdesk.status.MachineTest
import app.printdesk.status.Machines
import app.printdesk.status.SaveCamera
import app.printdesk.status.SaveLanSending
import app.printdesk.status.SaveMachine
import app.printdesk.status.SendOverLan
import app.printdesk.status.TestMachine
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** The server said no. The message is its own explanation. */
open class ServerRefusal(
  val status: Int,
  message: String,
  /** The whole answer, for a caller that knows what more it holds. */
  internal val body: String? = null,
) : Exception(message)

/** The part of the server a dispatch needs. The real one speaks HTTP; tests use a fake. */
interface PrintdeskApi : SliceSource {
  fun projects(): List<Project>
  fun resolve(projectId: String, request: ResolveRequest): Resolution
  fun jobPackage(projectId: String, jobId: String, request: ResolveRequest): JobPackage

  /** A PNG of the project, or of one job, in the colours the request gives. Null when there is nothing to draw. */
  fun preview(projectId: String, jobId: String?, request: ResolveRequest): ByteArray? = null
  /** A job's geometry as a [app.printdesk.model.MeshPack], or null when the server has none or is too old to send it. */
  fun mesh(projectId: String, jobId: String, only: Set<String>? = null): ByteArray? = null

  /**
   * Has the server read every machine of a printer (D96), which can take it some seconds. Empty
   * when the printer has none, null when the server is too old to have machines.
   */
  fun machineStatuses(printerId: String): List<MachineStatus>? = emptyList()
}

class HttpPrintdeskApi(server: String, private val token: String) : PrintdeskApi, PresetServer, MaterialServer, ProjectEditor, MachineServer, JobServer {
  private val base = server.trimEnd('/') + "/api/v1"
  private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
  private val json = Json { ignoreUnknownKeys = true }

  override fun projects() = get("/projects", ListSerializer(Project.serializer()))
  override fun resolve(projectId: String, request: ResolveRequest) = post("/projects/$projectId/resolve", request, Resolution.serializer())
  override fun jobPackage(projectId: String, jobId: String, request: ResolveRequest) = post("/projects/$projectId/jobs/$jobId/package", request, JobPackage.serializer())
  override fun file(hash: String): ByteArray = send(request("/files/$hash").GET().build(), HttpResponse.BodyHandlers.ofByteArray())
  override fun flattenedPreset(ref: PresetRef) = get("/presets/${ref.presetId}/versions/${ref.version}", PresetVersion.serializer()).flattened
  override fun ownSettings(ref: PresetRef): List<String> = get("/presets/${ref.presetId}/versions/${ref.version}", PresetVersion.serializer()).ownSettings()

  override fun mesh(projectId: String, jobId: String, only: Set<String>?): ByteArray? = try {
    send(request("/projects/$projectId/jobs/$jobId/mesh" + only?.let { "?only=" + URLEncoder.encode(it.sorted().joinToString(","), Charsets.UTF_8) }.orEmpty()).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
  } catch (e: ServerRefusal) {
    if (e.status == 404) null else throw e
  }

  override fun machineStatuses(printerId: String): List<MachineStatus>? = try {
    get("/printers/$printerId/status", ListSerializer(MachineStatus.serializer()))
  } catch (e: ServerRefusal) {
    if (e.status == 404) null else throw e
  }

  override fun machines(): Machines? = try {
    get("/machines", Machines.serializer())
  } catch (e: ServerRefusal) {
    if (e.status == 404) null else throw e
  }

  override fun endedPrints(): List<MachinePrint>? = try {
    get("/machines/ended-prints", ListSerializer(MachinePrint.serializer()))
  } catch (e: ServerRefusal) {
    if (e.status == 404) null else throw e
  }

  override fun machineStatus(id: String) = get("/machines/$id/status", MachineStatus.serializer())
  override fun testMachine(machine: TestMachine) = send("/machines/test", TestMachine.serializer(), machine, MachineTest.serializer())
  override fun saveMachine(id: String?, machine: SaveMachine): Machine = try {
    send(id?.let { "/machines/$it" } ?: "/machines", SaveMachine.serializer(), machine, Machine.serializer(), put = id != null)
  } catch (e: ServerRefusal) {
    throw if (e.status == 502) notRead(e) ?: e else e
  }

  override fun deleteMachine(id: String) = delete("/machines/$id")
  override fun lanSending(id: String): LanSending? = try {
    get("/machines/$id/lan-send", LanSending.serializer())
  } catch (e: ServerRefusal) {
    if (e.status == 404) null else throw e
  }
  override fun switchLanSending(id: String, on: Boolean) = send("/machines/$id/lan-send", SaveLanSending.serializer(), SaveLanSending(on), LanSending.serializer(), put = true)

  override fun camera(id: String): Camera? = try {
    get("/machines/$id/camera", Camera.serializer())
  } catch (e: ServerRefusal) {
    if (e.status == 404) null else throw e
  }
  override fun switchCamera(id: String, on: Boolean) = send("/machines/$id/camera", SaveCamera.serializer(), SaveCamera(on), Camera.serializer(), put = true)
  override fun testCamera(id: String): Camera =
    json.decodeFromString(Camera.serializer(), send(request("/machines/$id/camera/test").POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()))
  override fun cameraStill(id: String): CameraPicture {
    val response = http.send(request("/machines/$id/camera/still").GET().build(), HttpResponse.BodyHandlers.ofByteArray())
    if (response.statusCode() == 200) return CameraPicture(response.body(), response.headers().firstValue("Printdesk-Taken-At").orElse(null)?.toLongOrNull(), null)
    val why = refusal(response.statusCode(), response.body().decodeToString())
    if (response.statusCode() == 409) return CameraPicture(null, null, why.message) else throw why
  }

  /** Null when the 502 is not the server's own, such as one from a proxy in front of it. */
  private fun notRead(refusal: ServerRefusal): MachineUnread? = try {
    refusal.body?.let { json.decodeFromString(MachineNotRead.serializer(), it) }?.let { MachineUnread(it.error, it.test) }
  } catch (_: Exception) {
    null
  }

  override fun printJobs(projectId: String?, active: Boolean?, limit: Int, before: String?) =
    get("/jobs" + query("projectId" to projectId, "active" to active?.toString(), "limit" to "$limit", "before" to before), ListSerializer(PrintJob.serializer()))
  override fun printJob(id: String): PrintJob? = try {
    get("/jobs/$id", PrintJob.serializer())
  } catch (e: ServerRefusal) {
    if (e.status == 404) null else throw e
  }
  override fun adjustments(): List<Adjustment> = try {
    get("/adjustments", ListSerializer(Adjustment.serializer()))
  } catch (e: ServerRefusal) {
    if (e.status == 404) emptyList() else throw e
  }
  override fun estimates(projectId: String, request: EstimateRequest): List<PlateEstimate> = try {
    send("/projects/$projectId/estimates", EstimateRequest.serializer(), request, ListSerializer(PlateEstimate.serializer()))
  } catch (e: ServerRefusal) {
    if (e.status == 404) emptyList() else throw e
  }
  override fun createPrintJob(job: CreatePrintJob) = send("/jobs", CreatePrintJob.serializer(), job, PrintJob.serializer())
  override fun savePrintJob(id: String, details: SavePrintJob) = send("/jobs/$id", SavePrintJob.serializer(), details, PrintJob.serializer(), put = true)
  override fun deletePrintJob(id: String) = delete("/jobs/$id")
  override fun printPackage(jobId: String, printId: String) = get("/jobs/$jobId/prints/$printId/package", JobPackage.serializer())
  override fun savePrintMachine(jobId: String, printId: String, machine: SavePrintMachine) =
    send("/jobs/$jobId/prints/$printId/machine", SavePrintMachine.serializer(), machine, PrintJob.serializer(), put = true)
  override fun reportSlice(jobId: String, printId: String, report: ReportSlice): PrintJob {
    fun report(said: ReportSlice) = send("/jobs/$jobId/prints/$printId/slice", ReportSlice.serializer(), said, PrintJob.serializer(), put = true)
    return try {
      report(report)
    } catch (e: ServerRefusal) {
      // A server from before D119 refuses what it does not know of.
      if (e.status == 400 && report.slice.adjustments != null) report(report.copy(slice = report.slice.copy(adjustments = null))) else throw e
    }
  }
  override fun reportSliceFailure(jobId: String, printId: String, report: ReportSliceFailure) =
    send("/jobs/$jobId/prints/$printId/slice-failure", ReportSliceFailure.serializer(), report, PrintJob.serializer(), put = true)
  // Said only when it is the server, which one too old to slice is never asked to.
  override fun reslicePrint(jobId: String, printId: String, on: SliceOn, anyWeight: Boolean) =
    postNothing("/jobs/$jobId/prints/$printId/reslice" + query("on" to "server".takeIf { on == SliceOn.SERVER }, "anyWeight" to "true".takeIf { anyWeight }))
  override fun slicing(): Slicing? = try {
    get("/slicing", Slicing.serializer())
  } catch (e: ServerRefusal) {
    if (e.status == 404) null else throw e
  }
  override fun sliceRecord(jobId: String, printId: String) = get("/jobs/$jobId/prints/$printId/slice", SliceRecord.serializer())
  override fun downloadSliced(jobId: String, printId: String, into: File) {
    // A refusal is an answer of its own, which is not to end up in the file.
    send(request("/jobs/$jobId/prints/$printId/sliced", FILE_WAIT).GET().build()) { answer ->
      if (answer.statusCode() in 200..299) HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofFile(into.toPath())) { "" } else HttpResponse.BodySubscribers.ofString(Charsets.UTF_8)
    }
  }
  override fun uploadSliced(jobId: String, printId: String, file: File) {
    send(request("/jobs/$jobId/prints/$printId/sliced", FILE_WAIT).header("Content-Type", "application/octet-stream").PUT(HttpRequest.BodyPublishers.ofFile(file.toPath())).build(), HttpResponse.BodyHandlers.ofString())
  }
  override fun markPrintSent(jobId: String, printId: String) = postNothing("/jobs/$jobId/prints/$printId/sent")
  override fun savePrintStatus(jobId: String, printId: String, status: PrintStatus) =
    send("/jobs/$jobId/prints/$printId/status", SavePrintStatus.serializer(), SavePrintStatus(status), PrintJob.serializer(), put = true)

  override fun checkSendOverLan(jobId: String, printId: String, how: SendOverLan) =
    send("/jobs/$jobId/prints/$printId/send-lan/check", SendOverLan.serializer(), how, LanSendPlan.serializer())
  override fun sendOverLan(jobId: String, printId: String, how: SendOverLan) =
    send("/jobs/$jobId/prints/$printId/send-lan", SendOverLan.serializer(), how, PrintJob.serializer())

  private fun postNothing(path: String): PrintJob =
    json.decodeFromString(PrintJob.serializer(), send(request(path).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()))

  override fun preview(projectId: String, jobId: String?, request: ResolveRequest): ByteArray? {
    val body = json.encodeToString(PreviewRequest.serializer(), PreviewRequest(colorway = request.colorway, choices = request.choices))
    val path = "/projects/$projectId" + (jobId?.let { "/jobs/$it" } ?: "") + "/preview"
    return try {
      send(request(path).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray())
    } catch (e: ServerRefusal) {
      if (e.status == 404) null else throw e
    }
  }

  override fun presets() = get("/presets", ListSerializer(Preset.serializer()))
  override fun version(presetId: String, number: Int) = get("/presets/$presetId/versions/$number", PresetVersion.serializer())
  override fun save(preset: SavePreset) = send("/presets", SavePreset.serializer(), preset, SavedPreset.serializer())
  override fun printers() = get("/printers", ListSerializer(Printer.serializer()))
  override fun addPrinter(printer: SavePrinter) = send("/printers", SavePrinter.serializer(), printer, Printer.serializer())
  override fun savePrinter(id: String, printer: SavePrinter) = send("/printers/$id", SavePrinter.serializer(), printer, Printer.serializer(), put = true)

  override fun colors() = get("/colors", ListSerializer(Color.serializer()))
  override fun saveColor(id: String?, color: SaveColor) = send(id?.let { "/colors/$it" } ?: "/colors", SaveColor.serializer(), color, Color.serializer(), put = id != null)
  override fun deleteColor(id: String) = delete("/colors/$id")
  override fun materials() = get("/materials", ListSerializer(Material.serializer()))
  override fun saveMaterial(id: String?, material: SaveMaterial) = send(id?.let { "/materials/$it" } ?: "/materials", SaveMaterial.serializer(), material, Material.serializer(), put = id != null)
  override fun deleteMaterial(id: String) = delete("/materials/$id")

  override fun project(id: String) = get("/projects/$id", Project.serializer())
  override fun renameProject(projectId: String, name: String) = send("/projects/$projectId/name", SaveProjectName.serializer(), SaveProjectName(name), Project.serializer(), put = true)
  override fun orderProjects(ids: List<String>) = send("/projects/order", SaveProjectOrder.serializer(), SaveProjectOrder(ids), ListSerializer(Project.serializer()), put = true)
  override fun saveOptions(projectId: String, options: List<ProjectOption>) = send("/projects/$projectId/options", SaveOptions.serializer(), SaveOptions(options), Project.serializer(), put = true)
  override fun saveJobRecipes(projectId: String, jobs: Map<String, String>) = send("/projects/$projectId/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(jobs), Project.serializer(), put = true)
  override fun saveSeam(projectId: String, seam: SaveJobSeam) = send("/projects/$projectId/seams", SaveJobSeam.serializer(), seam, Project.serializer(), put = true)
  override fun saveColorway(projectId: String, id: String?, colorway: SaveColorway) =
    send("/projects/$projectId/colorways" + (id?.let { "/$it" } ?: ""), SaveColorway.serializer(), colorway, Colorway.serializer(), put = id != null)
  override fun deleteColorway(projectId: String, id: String) = delete("/projects/$projectId/colorways/$id")
  override fun recipes() = get("/recipes", ListSerializer(Recipe.serializer()))
  override fun saveRecipe(id: String, recipe: SaveRecipe) = send("/recipes/$id", SaveRecipe.serializer(), recipe, Recipe.serializer(), put = true)

  override fun catalogStatus() = get("/catalog", CatalogStatus.serializer())
  override fun refreshCatalog(): CatalogStatus =
    json.decodeFromString(CatalogStatus.serializer(), send(request("/catalog/refresh", Duration.ofSeconds(120)).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()))
  override fun catalogBrands(type: String?) = get("/catalog/brands" + query("type" to type), ListSerializer(CatalogBrand.serializer()))
  override fun catalogTypes(brand: String?) = get("/catalog/types" + query("brand" to brand), ListSerializer(CatalogType.serializer()))
  override fun catalogLines(brand: String?, type: String?, search: String?) =
    get("/catalog/lines" + query("brand" to brand, "type" to type, "search" to search), ListSerializer(CatalogLine.serializer()))
  override fun catalogLine(id: String) = get("/catalog/lines/$id", CatalogLinePlan.serializer())
  override fun addCatalogColors(lineId: String, colors: List<String>) =
    send("/catalog/lines/$lineId/colors", AddCatalogColors.serializer(), AddCatalogColors(colors), AddedCatalogColors.serializer())

  private fun query(vararg pairs: Pair<String, String?>): String {
    val set = pairs.filter { !it.second.isNullOrBlank() }
    return if (set.isEmpty()) "" else set.joinToString("&", "?") { (key, value) -> "$key=" + URLEncoder.encode(value, Charsets.UTF_8) }
  }

  private fun delete(path: String) {
    send(request(path).DELETE().build(), HttpResponse.BodyHandlers.ofString())
  }

  private fun <B, T> send(path: String, bodySerializer: KSerializer<B>, body: B, serializer: KSerializer<T>, put: Boolean = false): T {
    val text = HttpRequest.BodyPublishers.ofString(json.encodeToString(bodySerializer, body))
    val request = request(path).header("Content-Type", "application/json").let { if (put) it.PUT(text) else it.POST(text) }.build()
    return json.decodeFromString(serializer, send(request, HttpResponse.BodyHandlers.ofString()))
  }

  private fun request(path: String, wait: Duration = Duration.ofSeconds(60)) = HttpRequest.newBuilder(URI.create(base + path)).timeout(wait).header("Authorization", "Bearer $token")

  private companion object {
    /** A sliced file can be a hundred MB and more. */
    val FILE_WAIT: Duration = Duration.ofMinutes(10)
  }

  private fun <T> get(path: String, serializer: KSerializer<T>): T =
    json.decodeFromString(serializer, send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString()))

  private fun <T> post(path: String, body: ResolveRequest, serializer: KSerializer<T>): T {
    val request = request(path).header("Content-Type", "application/json")
      .POST(HttpRequest.BodyPublishers.ofString(json.encodeToString(ResolveRequest.serializer(), body))).build()
    return json.decodeFromString(serializer, send(request, HttpResponse.BodyHandlers.ofString()))
  }

  private fun <T> send(request: HttpRequest, handler: HttpResponse.BodyHandler<T>): T {
    val response = http.send(request, handler)
    if (response.statusCode() in 200..299) return response.body()
    throw refusal(response.statusCode(), response.body().let { if (it is ByteArray) it.decodeToString() else it.toString() })
  }

  private fun refusal(status: Int, body: String): ServerRefusal {
    val said = try {
      json.decodeFromString(ApiError.serializer(), body).error
    } catch (e: Exception) {
      "the server answered $status"
    }
    return ServerRefusal(status, if (status == 401) "the server did not accept the token" else said, body)
  }
}
