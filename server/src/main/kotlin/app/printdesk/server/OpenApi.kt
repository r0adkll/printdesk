package app.printdesk.server

import app.printdesk.live.LiveMessage
import app.printdesk.model.AddCatalogColors
import app.printdesk.model.AddVersion
import app.printdesk.model.AddedCatalogColors
import app.printdesk.model.CatalogBrand
import app.printdesk.model.CatalogLine
import app.printdesk.model.CatalogLinePlan
import app.printdesk.model.CatalogStatus
import app.printdesk.model.CatalogType
import app.printdesk.model.AddedVersion
import app.printdesk.model.Adjustment
import app.printdesk.model.ApiError
import app.printdesk.model.ApiToken
import app.printdesk.model.Color
import app.printdesk.model.Colorway
import app.printdesk.model.ConfirmImport
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.CreateToken
import app.printdesk.model.CreatedToken
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobPackage
import app.printdesk.model.MachinePrint
import app.printdesk.model.Material
import app.printdesk.model.Me
import app.printdesk.model.Preset
import app.printdesk.model.PresetVersion
import app.printdesk.model.EstimateRequest
import app.printdesk.model.PlateEstimate
import app.printdesk.model.PreviewRequest
import app.printdesk.model.PrintJob
import app.printdesk.model.Printer
import app.printdesk.model.Project
import app.printdesk.model.Recipe
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SaveProjectName
import app.printdesk.model.SaveProjectOrder
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SavePrintStatus
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SaveSlicing
import app.printdesk.model.SavedPreset
import app.printdesk.model.SignInOptions
import app.printdesk.model.SliceRecord
import app.printdesk.model.Slicing
import app.printdesk.live.CameraMessage
import app.printdesk.status.Camera
import app.printdesk.status.LanSendPlan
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
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The API described as an OpenAPI 3.1 document (D19). Types come from the same serializers the
 * routes use, so a field cannot be described one way and sent another. The list of operations is
 * kept by hand; a test fails when it and the routes disagree, and when `docs/openapi.json` is stale.
 */
object OpenApi {

  class Operation(
    val method: String,
    val path: String,
    val summary: String,
    val body: KSerializer<*>? = null,
    val response: KSerializer<*>? = null,
    /** The status of a normal answer. */
    val status: Int = 200,
    /** Other statuses this operation can answer with, beyond the ones implied by its shape. */
    val alsoAnswers: Map<Int, String> = emptyMap(),
    /** The bodies of those of [alsoAnswers] that say more than [ApiError]. */
    val errorBodies: Map<Int, KSerializer<*>> = emptyMap(),
    val binaryBody: Boolean = false,
    val binaryResponse: Boolean = false,
    val query: List<String> = emptyList(),
    /** Query parameters that can be left out. */
    val optionalQuery: List<String> = emptyList(),
    /** A second normal answer, such as 200 beside 201. */
    val alsoOk: Int? = null,
    /** True when no session or token is needed. */
    val open: Boolean = false,
  )

  private fun <T> list(serializer: KSerializer<T>) = ListSerializer(serializer)
  private const val P = "/api/v1"
  private const val NO_KEY = "The server has no usable PRINTDESK_SECRET_KEY"
  private const val NOT_NOW = "The print's status does not allow it"
  private const val NOT_READ = "The machine's status could not be read, so nothing was saved"

  private const val PRINT = "$P/jobs/{id}/prints/{print}"

  val operations: List<Operation> = listOf(
    Operation("GET", "/auth/options", "How a person can sign in to this server", response = SignInOptions.serializer(), open = true),
    Operation("GET", "$P/openapi.json", "This document"),
    Operation("GET", "$P/me", "Who the server thinks is calling", response = Me.serializer()),

    Operation("GET", "$P/tokens", "List API tokens, without their secrets", response = list(ApiToken.serializer())),
    Operation("POST", "$P/tokens", "Make an API token; the secret is returned only here", CreateToken.serializer(), CreatedToken.serializer(), 201, mapOf(403 to "Only a signed-in person can manage tokens")),
    Operation("DELETE", "$P/tokens/{id}", "Revoke an API token", status = 204, alsoAnswers = mapOf(403 to "Only a signed-in person can manage tokens")),

    Operation("POST", "$P/imports", "Upload a slicer file and get a draft to review", response = ImportDraft.serializer(), status = 201, alsoAnswers = mapOf(400 to "The file's name is missing", 413 to "The file is too large", 422 to "The file is not a slicer project"), binaryBody = true, query = listOf("name")),
    Operation("GET", "$P/imports", "List import drafts, newest first", response = list(ImportDraft.serializer())),
    Operation("GET", "$P/imports/{id}", "One import draft", response = ImportDraft.serializer()),
    Operation("GET", "$P/imports/{id}/plates/{plate}/thumbnail", "The slicer's picture of one plate of the uploaded file (PNG)", binaryResponse = true),
    Operation("POST", "$P/imports/{id}/confirm", "Turn a draft into a new project", ConfirmImport.serializer(), Project.serializer(), 201, mapOf(409 to "The draft was already confirmed")),

    Operation("GET", "$P/projects", "List projects, in the order they were put in", response = list(Project.serializer())),
    Operation("PUT", "$P/projects/order", "Put the projects in another order, for everyone; names each project once", SaveProjectOrder.serializer(), list(Project.serializer()), alsoAnswers = mapOf(409 to "A project was added or deleted since the list was read")),
    Operation("GET", "$P/projects/{id}", "One project with its versions, options, colorways and recipes", response = Project.serializer()),
    Operation("POST", "$P/projects/{id}/versions", "Confirm a draft as the project's next version", AddVersion.serializer(), AddedVersion.serializer(), 201, mapOf(409 to "The draft was already confirmed")),
    Operation("PUT", "$P/projects/{id}/name", "Rename a project; no other may have the name, ignoring case", SaveProjectName.serializer(), Project.serializer()),
    Operation("PUT", "$P/projects/{id}/options", "Replace the project's options", SaveOptions.serializer(), Project.serializer()),
    Operation("PUT", "$P/projects/{id}/recipes", "Replace which recipe each job prints with", SaveJobRecipes.serializer(), Project.serializer()),
    Operation("PUT", "$P/projects/{id}/seams", "Choose the corner one object's seam is hidden at, or clear it", SaveJobSeam.serializer(), Project.serializer()),
    Operation("POST", "$P/projects/{id}/colorways", "Save a colorway", SaveColorway.serializer(), Colorway.serializer(), 201),
    Operation("PUT", "$P/projects/{id}/colorways/{colorway}", "Change a colorway", SaveColorway.serializer(), Colorway.serializer()),
    Operation("DELETE", "$P/projects/{id}", "Delete a project with its versions, options and colorways, and the jobs made from it", status = 204),
    Operation("DELETE", "$P/projects/{id}/colorways/{colorway}", "Delete a colorway", status = 204),
    Operation("GET", "$P/projects/{id}/jobs/{job}/thumbnail", "The slicer's picture of the plate a job prints (PNG)", binaryResponse = true),
    Operation("POST", "$P/projects/{id}/preview", "A picture of the project in the colours of some choices (PNG)", PreviewRequest.serializer(), binaryResponse = true),
    Operation("GET", "$P/projects/{id}/jobs/{job}/mesh", "The geometry of one job, a part at a time with its slot, packed for drawing in three dimensions; with only, just the objects with those ids, separated by commas", binaryResponse = true, optionalQuery = listOf("only")),
    Operation("POST", "$P/projects/{id}/jobs/{job}/preview", "A picture of one job in the colours of some choices (PNG)", PreviewRequest.serializer(), binaryResponse = true),
    Operation("POST", "$P/projects/{id}/estimates", "What plates came to when the server last sliced them exactly as they would be now; those it never did are left out", EstimateRequest.serializer(), list(PlateEstimate.serializer())),
    Operation("POST", "$P/projects/{id}/resolve", "What a set of choices would print, and what is missing", ResolveRequest.serializer(), Resolution.serializer()),
    Operation("POST", "$P/projects/{id}/jobs/{job}/package", "Build the job file and name the presets to slice it with", ResolveRequest.serializer(), JobPackage.serializer()),

    Operation("GET", "$P/catalog", "What the server has of the filament catalog", response = CatalogStatus.serializer()),
    Operation("POST", "$P/catalog/refresh", "Fetch the filament catalog now", response = CatalogStatus.serializer(), alsoAnswers = mapOf(502 to "The catalog could not be fetched, or fetching is turned off")),
    Operation("GET", "$P/catalog/brands", "Filament makers, with what each has of one kind of plastic when given", response = list(CatalogBrand.serializer()), query = listOf("type")),
    Operation("GET", "$P/catalog/types", "Kinds of plastic, among one maker's lines when given", response = list(CatalogType.serializer()), query = listOf("brand")),
    Operation("GET", "$P/catalog/lines", "Filament lines, narrowed by maker, kind of plastic and words", response = list(CatalogLine.serializer()), query = listOf("brand", "type", "search")),
    Operation("GET", "$P/catalog/lines/{id}", "One line's colors, set against what the server already has", response = CatalogLinePlan.serializer()),
    Operation("POST", "$P/catalog/lines/{id}/colors", "Add colors of a line, making its material when there is none", AddCatalogColors.serializer(), AddedCatalogColors.serializer()),

    Operation("GET", "$P/colors", "List colors", response = list(Color.serializer())),
    Operation("POST", "$P/colors", "Add a color", SaveColor.serializer(), Color.serializer(), 201),
    Operation("PUT", "$P/colors/{id}", "Change a color", SaveColor.serializer(), Color.serializer()),
    Operation("DELETE", "$P/colors/{id}", "Delete a color nothing offers", status = 204, alsoAnswers = mapOf(409 to "Something still uses the color")),

    Operation("GET", "$P/presets", "List presets", response = list(Preset.serializer())),
    Operation("POST", "$P/presets", "Store a preset pulled from a slicer; unchanged settings add no version", SavePreset.serializer(), SavedPreset.serializer(), 201, alsoOk = 200),
    Operation("GET", "$P/presets/{id}/versions/{number}", "One version of a preset, with its settings", response = PresetVersion.serializer()),

    Operation("GET", "$P/printers", "List printers", response = list(Printer.serializer())),
    Operation("POST", "$P/printers", "Add a printer", SavePrinter.serializer(), Printer.serializer(), 201),
    Operation("PUT", "$P/printers/{id}", "Change a printer", SavePrinter.serializer(), Printer.serializer()),
    Operation("DELETE", "$P/printers/{id}", "Delete a printer and the presets materials and recipes had for it", status = 204, alsoAnswers = mapOf(409 to "Machines are still of the printer")),
    Operation("GET", "$P/printers/{id}/status", "Every machine of a printer as the server last heard it, each with its state or why there is none", response = list(MachineStatus.serializer()), alsoAnswers = mapOf(503 to NO_KEY)),

    Operation("GET", "$P/machines", "List machines, the physical printers on the network, without their access codes", response = Machines.serializer()),
    Operation("POST", "$P/machines", "Read a machine's status and, only if that worked, add it. A certificate from no known authority is refused unless its fingerprint is accepted", SaveMachine.serializer(), Machine.serializer(), 201, mapOf(502 to NOT_READ, 503 to NO_KEY), mapOf(502 to MachineNotRead.serializer())),
    Operation("POST", "$P/machines/test", "Connect to a machine once and say how far it got; stores nothing. A certificate from no known authority stops it unless its fingerprint is accepted", TestMachine.serializer(), MachineTest.serializer()),
    Operation("GET", "$P/machines/ended-prints", "The last prints that were done or stopped on each machine, newest first. At most 3 for each, or limit up to 20", response = list(MachinePrint.serializer()), alsoAnswers = mapOf(422 to "The limit makes no sense"), optionalQuery = listOf("limit")),
    Operation("PUT", "$P/machines/{id}", "Change a machine; another address, serial or access code is tried first", SaveMachine.serializer(), Machine.serializer(), alsoAnswers = mapOf(409 to "The stored access code cannot be decrypted, so it must be sent again", 502 to NOT_READ, 503 to NO_KEY), errorBodies = mapOf(502 to MachineNotRead.serializer())),
    Operation("DELETE", "$P/machines/{id}", "Delete a machine", status = 204),
    Operation("GET", "$P/machines/{id}/lan-send", "Whether the server may send prints straight to a machine over the local network, and whether the machine says it would take them. Asks the machine nothing", response = LanSending.serializer()),
    Operation("PUT", "$P/machines/{id}/lan-send", "Allow or stop sending prints straight to a machine. It works only with a printer in LAN-only mode with Developer Mode on, which costs it Bambu's cloud, the Handy app and Bambu Connect", SaveLanSending.serializer(), LanSending.serializer()),
    Operation("GET", "$P/machines/{id}/camera", "Whether a machine's camera may be looked through, how that stands and what it takes. Contacts nothing", response = Camera.serializer()),
    Operation("PUT", "$P/machines/{id}/camera", "Switch a machine's camera on or off. It is off until switched on. Switching it off ends what is being watched and forgets the last picture", SaveCamera.serializer(), Camera.serializer()),
    Operation("POST", "$P/machines/{id}/camera/test", "Connect to the camera once, also after the printer refused it, and answer how that went", response = Camera.serializer()),
    Operation("GET", "$P/machines/{id}/camera/still", "The newest picture of the camera. The server takes another when that is more than two minutes old. The header Printdesk-Taken-At says when it was taken, in milliseconds since 1970", binaryResponse = true, alsoAnswers = mapOf(409 to "There is no picture; the error says why")),
    Operation("GET", "$P/machines/{id}/camera/live", "Watch the camera over a WebSocket. Each text frame is one CameraMessage, and the binary frames are the pictures; see docs/CAMERAS.md", response = CameraMessage.serializer(), status = 101, alsoAnswers = mapOf(403 to "A browser session used from a page that is not this server's own")),
    Operation("GET", "$P/machines/{id}/status", "A machine as the server last heard it: its state, or why there is none", response = MachineStatus.serializer(), alsoAnswers = mapOf(503 to NO_KEY)),

    Operation("GET", "$P/materials", "List materials", response = list(Material.serializer())),
    Operation("POST", "$P/materials", "Add a material", SaveMaterial.serializer(), Material.serializer(), 201),
    Operation("PUT", "$P/materials/{id}", "Change a material", SaveMaterial.serializer(), Material.serializer()),
    Operation("DELETE", "$P/materials/{id}", "Delete a material no color is made of", status = 204, alsoAnswers = mapOf(409 to "A color is still made of the material")),

    Operation("GET", "$P/recipes", "List recipes", response = list(Recipe.serializer())),
    Operation("POST", "$P/recipes", "Add a recipe", SaveRecipe.serializer(), Recipe.serializer(), 201),
    Operation("PUT", "$P/recipes/{id}", "Change a recipe", SaveRecipe.serializer(), Recipe.serializer()),
    Operation("DELETE", "$P/recipes/{id}", "Delete a recipe no job prints with", status = 204, alsoAnswers = mapOf(409 to "A job still prints with the recipe")),

    Operation("GET", "$P/adjustments", "What Printdesk can set on top of the presets when slicing, with its default, its explanation and the plates it is for", response = list(Adjustment.serializer())),
    Operation("GET", "$P/jobs", "List jobs, the requests to print a project, newest first. Active ones have a print that is neither done nor cancelled. At most 50, or limit up to 200; for the next page, before is the last job's id", response = list(PrintJob.serializer()), alsoAnswers = mapOf(422 to "A filter makes no sense; the error says why"), optionalQuery = listOf("projectId", "active", "limit", "before")),
    Operation("POST", "$P/jobs", "Make a job: a print for each copy of each plate, waiting to be sliced", CreatePrintJob.serializer(), PrintJob.serializer(), 201),
    Operation("GET", "$P/jobs/{id}", "One job with its prints", response = PrintJob.serializer()),
    Operation("PUT", "$P/jobs/{id}", "Change a job's name, note and order reference; nothing else of it can be changed", SavePrintJob.serializer(), PrintJob.serializer()),
    Operation("DELETE", "$P/jobs/{id}", "Delete a job and its prints", status = 204),
    Operation("GET", "$PRINT/package", "Build the job file of a print and name the presets to slice it with: from the version and colors its job was made with, for its printer", response = JobPackage.serializer(), alsoAnswers = mapOf(422 to "Something it was made with is gone, or its settings are incomplete; the error says what")),
    Operation("PUT", "$PRINT/machine", "Give a print another machine or printer before it is sent; for another printer it is sliced again", SavePrintMachine.serializer(), PrintJob.serializer(), alsoAnswers = mapOf(409 to NOT_NOW)),
    Operation("PUT", "$PRINT/slice", "Report that a print was sliced, which makes it ready", ReportSlice.serializer(), PrintJob.serializer(), alsoAnswers = mapOf(409 to "$NOT_NOW, or it is now for another printer")),
    Operation("PUT", "$PRINT/slice-failure", "Report that a print could not be sliced", ReportSliceFailure.serializer(), PrintJob.serializer(), alsoAnswers = mapOf(409 to "$NOT_NOW, or it is now for another printer")),
    Operation("POST", "$PRINT/reslice", "Ask for a print that is ready, failed or over to be sliced again, on the server or a desktop (the default); one that is waiting to be sliced changes hands. With anyWeight=true the server takes it even if it is far lighter than an earlier slice", response = PrintJob.serializer(), alsoAnswers = mapOf(409 to NOT_NOW, 422 to "on is neither 'server' nor 'desktop'"), optionalQuery = listOf("on", "anyWeight")),
    Operation("GET", "$PRINT/slice", "What a sliced print's file was made from, for the check before sending", response = SliceRecord.serializer(), alsoAnswers = mapOf(422 to "The file came from a desktop, and what its job was made with is gone")),
    Operation("GET", "$PRINT/sliced", "A print's sliced file, named for the print. Not there when it was sliced elsewhere, or its job was over 30 days ago", binaryResponse = true),
    Operation("PUT", "$PRINT/sliced", "Send the file a desktop sliced a print to, after its report", response = PrintJob.serializer(), alsoAnswers = mapOf(409 to "The print is not sliced", 422 to "The file is not the one that was reported, or is too large"), binaryBody = true),
    Operation("POST", "$PRINT/send-lan", "Send a ready print straight to its machine and start it. Goes on after the answer: the print's lanSend says how far it is, its status becomes SENT or PRINTING once the machine began, and otherwise its message says why not. Asked again meanwhile, it does nothing more", SendOverLan.serializer(), PrintJob.serializer(), 202, mapOf(409 to "Something speaks against sending it now; the error says what")),
    Operation("POST", "$PRINT/send-lan/check", "What sending a print straight to its machine would do now: the trays it would use, and all that speaks against it. Does nothing", SendOverLan.serializer(), LanSendPlan.serializer()),
    Operation("POST", "$PRINT/sent", "Report that a ready print was sent, or sent again", response = PrintJob.serializer(), alsoAnswers = mapOf(409 to NOT_NOW)),
    Operation("PUT", "$PRINT/status", "Set a print's status by hand, whatever it was", SavePrintStatus.serializer(), PrintJob.serializer()),

    Operation("GET", "$P/live", "Listen for changes over a WebSocket. Each text frame the server sends is one LiveMessage; see docs/LIVE.md", response = LiveMessage.serializer(), status = 101, alsoAnswers = mapOf(403 to "A browser session used from a page that is not this server's own")),

    Operation("GET", "$P/slicing", "Whether the server slices, how many plates at once, and the slicers it has", response = Slicing.serializer()),
    Operation("PUT", "$P/slicing", "Switch the server's slicing on or off, and say how many plates it slices at once, from 1 to 4", SaveSlicing.serializer(), Slicing.serializer()),

    Operation("GET", "$P/files/{hash}", "A stored file by its content hash", binaryResponse = true),
  )

  private val pretty = Json { prettyPrint = true; prettyPrintIndent = "  " }

  /** The document as text, formatted the same way every time so it can be compared with the stored copy. */
  fun text(): String = pretty.encodeToString(JsonObject.serializer(), document()) + "\n"

  fun document(): JsonObject {
    val schemas = sortedMapOf<String, JsonObject>()
    val error = ref(ApiError.serializer().descriptor, schemas)
    fun errorAnswer(description: String, body: JsonObject = error) = buildJsonObject {
      put("description", description)
      putJsonObject("content") { putJsonObject("application/json") { put("schema", body) } }
    }

    val paths = sortedMapOf<String, MutableMap<String, JsonObject>>()
    for (op in operations) {
      val pathParameters = Regex("\\{([^}]+)}").findAll(op.path).map { it.groupValues[1] }.toList()
      val item = buildJsonObject {
        put("operationId", operationId(op))
        if (op.open) put("security", JsonArray(emptyList()))
        put("summary", op.summary)
        if (pathParameters.isNotEmpty() || op.query.isNotEmpty() || op.optionalQuery.isNotEmpty()) {
          putJsonArray("parameters") {
            for (name in pathParameters) add(parameter(name, "path"))
            for (name in op.query) add(parameter(name, "query"))
            for (name in op.optionalQuery) add(parameter(name, "query", required = false))
          }
        }
        if (op.body != null || op.binaryBody) {
          putJsonObject("requestBody") {
            put("required", true)
            putJsonObject("content") {
              if (op.binaryBody) {
                putJsonObject("application/octet-stream") { put("schema", binary) }
              } else {
                putJsonObject("application/json") { put("schema", ref(op.body!!.descriptor, schemas)) }
              }
            }
          }
        }
        putJsonObject("responses") {
          val answers = sortedMapOf<Int, JsonObject>()
          val ok = buildJsonObject {
            put("description", if (op.status == 101) "The connection is now a WebSocket" else "OK")
            when {
              op.binaryResponse -> putJsonObject("content") { putJsonObject("application/octet-stream") { put("schema", binary) } }
              op.response != null -> putJsonObject("content") { putJsonObject("application/json") { put("schema", ref(op.response.descriptor, schemas)) } }
              op.status != 204 -> putJsonObject("content") { putJsonObject("application/json") { put("schema", JsonObject(emptyMap())) } }
            }
          }
          answers[op.status] = ok
          op.alsoOk?.let { answers[it] = ok }
          if (!op.open) answers[401] = errorAnswer("No session and no API token")
          if (pathParameters.isNotEmpty()) answers[404] = errorAnswer("No such thing")
          if (op.body != null) {
            answers[400] = errorAnswer("The body could not be read")
            answers[422] = errorAnswer("The request does not make sense here; the error says why")
          }
          for ((status, description) in op.alsoAnswers) {
            answers[status] = errorAnswer(description, op.errorBodies[status]?.let { ref(it.descriptor, schemas) } ?: error)
          }
          for ((status, answer) in answers) put(status.toString(), answer)
        }
      }
      paths.getOrPut(op.path) { sortedMapOf() }[op.method.lowercase()] = item
    }

    return buildJsonObject {
      put("openapi", "3.1.0")
      putJsonObject("info") {
        put("title", "Printdesk")
        put("version", "1")
        put("description", "Every operation needs a browser session cookie or an API token sent as a bearer token.")
        putJsonObject("license") {
          put("name", "AGPL-3.0-only")
          put("identifier", "AGPL-3.0-only")
        }
      }
      // Relative, so the document is right wherever the server is reached.
      putJsonArray("servers") { add(buildJsonObject { put("url", "/") }) }
      putJsonArray("security") {
        add(buildJsonObject { put("token", JsonArray(emptyList())) })
        add(buildJsonObject { put("session", JsonArray(emptyList())) })
      }
      putJsonObject("paths") { for ((path, methods) in paths) put(path, JsonObject(methods)) }
      putJsonObject("components") {
        putJsonObject("securitySchemes") {
          putJsonObject("token") { put("type", "http"); put("scheme", "bearer") }
          putJsonObject("session") { put("type", "apiKey"); put("in", "cookie"); put("name", "printdesk_session") }
        }
        putJsonObject("schemas") { for ((name, schema) in schemas) put(name, schema) }
      }
    }
  }

  /** A stable name for generated clients: `GET /api/v1/projects/{id}` is `getProjectsById`. */
  private fun operationId(op: Operation): String = op.method.lowercase() + op.path.removePrefix(P).split('/').filter { it.isNotEmpty() }
    .joinToString("") { segment ->
      val parameter = segment.startsWith("{")
      val words = segment.trim('{', '}').split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
      (if (parameter) "By" else "") + words.joinToString("") { it.replaceFirstChar(Char::uppercase) }
    }

  private val binary = buildJsonObject { put("type", "string"); put("format", "binary") }

  private fun parameter(name: String, where: String, required: Boolean = true) = buildJsonObject {
    put("name", name)
    put("in", where)
    put("required", required)
    putJsonObject("schema") { put("type", "string") }
  }

  /** The schema for [descriptor]; named types are added to [schemas] and referred to. */
  @OptIn(ExperimentalSerializationApi::class)
  private fun ref(descriptor: SerialDescriptor, schemas: MutableMap<String, JsonObject>): JsonObject {
    val schema = nonNull(descriptor, schemas)
    if (!descriptor.isNullable) return schema
    return buildJsonObject { put("anyOf", buildJsonArray { add(schema); add(buildJsonObject { put("type", "null") }) }) }
  }

  @OptIn(ExperimentalSerializationApi::class)
  private fun nonNull(descriptor: SerialDescriptor, schemas: MutableMap<String, JsonObject>): JsonObject {
    val serialName = descriptor.serialName.removeSuffix("?")
    if (serialName == "kotlinx.serialization.json.JsonObject") {
      return buildJsonObject { put("type", "object"); put("additionalProperties", true) }
    }
    // A value class is sent as what it holds.
    if (descriptor.isInline) return nonNull(descriptor.getElementDescriptor(0), schemas)
    return when (descriptor.kind) {
      PrimitiveKind.STRING, PrimitiveKind.CHAR -> buildJsonObject { put("type", "string") }
      PrimitiveKind.BOOLEAN -> buildJsonObject { put("type", "boolean") }
      PrimitiveKind.INT, PrimitiveKind.SHORT, PrimitiveKind.BYTE -> buildJsonObject { put("type", "integer"); put("format", "int32") }
      PrimitiveKind.LONG -> buildJsonObject { put("type", "integer"); put("format", "int64") }
      PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> buildJsonObject { put("type", "number") }
      StructureKind.LIST -> buildJsonObject { put("type", "array"); put("items", ref(descriptor.getElementDescriptor(0), schemas)) }
      StructureKind.MAP -> buildJsonObject { put("type", "object"); put("additionalProperties", ref(descriptor.getElementDescriptor(1), schemas)) }
      SerialKind.ENUM -> named(serialName, schemas) {
        buildJsonObject { put("type", "string"); put("enum", JsonArray((0 until descriptor.elementsCount).map { JsonPrimitive(descriptor.getElementName(it)) })) }
      }
      StructureKind.CLASS, StructureKind.OBJECT -> named(serialName, schemas) {
        buildJsonObject {
          put("type", "object")
          putJsonObject("properties") {
            for (i in 0 until descriptor.elementsCount) put(descriptor.getElementName(i), ref(descriptor.getElementDescriptor(i), schemas))
          }
          // Everything is required: the server always sends every field, and that is what readers
          // of this document generate types for. When sending, a field with a default may be left out.
          put("required", JsonArray((0 until descriptor.elementsCount).map { JsonPrimitive(descriptor.getElementName(it)) }))
        }
      }
      PolymorphicKind.SEALED -> named(serialName, schemas) {
        val kinds = descriptor.getElementDescriptor(1)
        buildJsonObject {
          putJsonArray("oneOf") { for (i in 0 until kinds.elementsCount) add(kindOf(serialName, kinds.getElementDescriptor(i), schemas)) }
        }
      }
      else -> JsonObject(emptyMap())
    }
  }

  /** One of the types of a sealed one, told apart from the others by its `type`. Named after both. */
  @OptIn(ExperimentalSerializationApi::class)
  private fun kindOf(parent: String, descriptor: SerialDescriptor, schemas: MutableMap<String, JsonObject>): JsonObject =
    named(parent + descriptor.serialName.replaceFirstChar(Char::uppercase), schemas) {
      val fields = (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }
      buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
          putJsonObject("type") { put("type", "string"); put("const", descriptor.serialName) }
          for ((i, name) in fields.withIndex()) put(name, ref(descriptor.getElementDescriptor(i), schemas))
        }
        put("required", JsonArray((listOf("type") + fields).map(::JsonPrimitive)))
      }
    }

  private fun named(serialName: String, schemas: MutableMap<String, JsonObject>, build: () -> JsonObject): JsonObject {
    val name = serialName.substringAfterLast('.')
    if (name !in schemas) {
      schemas[name] = JsonObject(emptyMap()) // placeholder, so a type that contains itself does not loop
      schemas[name] = build()
    }
    return buildJsonObject { put("\$ref", "#/components/schemas/$name") }
  }
}
