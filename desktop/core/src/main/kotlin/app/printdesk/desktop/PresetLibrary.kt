package app.printdesk.desktop

import app.printdesk.model.Preset
import app.printdesk.model.PresetVersion
import app.printdesk.model.Printer
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SavedPreset
import app.printdesk.model.SlicerId
import app.printdesk.presets.OrcaPresets
import app.printdesk.presets.PresetKind
import app.printdesk.presets.PresetNotFoundException
import app.printdesk.presets.PresetOrigin
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A preset in the slicer's folders. [custom] is one the user made; the rest ship with the slicer. */
data class LocalPreset(val kind: PresetKind, val name: String, val custom: Boolean) {
  val id get() = PresetName(kind, name)
}

/** The presets that go with one machine preset. */
data class MachinePresets(val machine: LocalPreset, val process: List<LocalPreset>, val filaments: List<LocalPreset>)

/**
 * What the slicer has, arranged for choosing: machine presets, and for each the process and
 * filament presets made for it (D66). Only presets a person can pick in the slicer are listed;
 * its internal parents and templates are not.
 */
class PresetLibrary(private val sync: PresetSync) {
  /** The slicer's built-in presets' release, such as "BBL 02.09.00.93". */
  val version: String get() = sync.systemBase

  /** Whose presets these are. */
  val slicer: SlicerId get() = sync.slicer

  private val source = sync.presets
  private val compatible = HashMap<PresetName, List<String>?>()

  /** Every machine preset that can be printed with: the user's own first, then the slicer's. */
  fun machines(): List<LocalPreset> = pickable(PresetKind.MACHINE)

  /** Every preset the user made, of any kind. */
  fun custom(): List<LocalPreset> = PresetKind.entries.flatMap { kind -> source.userNames(kind).map { LocalPreset(kind, it, custom = true) } }

  /** Null when the slicer has no machine preset of that name. */
  fun forMachine(machineName: String): MachinePresets? {
    val machine = machines().firstOrNull { it.name == machineName } ?: return null
    // A preset made for the built-in machine also fits a user's copy of it.
    val names = try {
      sync.flatten(machine.id).chain.map { it.name }.toSet() + machineName
    } catch (e: Exception) {
      setOf(machineName)
    }
    fun fitting(kind: PresetKind) = pickable(kind).filter { preset -> compatibleWith(preset.id)?.any { it in names } == true }
    return MachinePresets(machine, fitting(PresetKind.PROCESS), fitting(PresetKind.FILAMENT))
  }

  /** The model of printer a machine preset is for, such as "Bambu Lab P2S". Null when it does not say or cannot be read. */
  fun modelOf(machine: LocalPreset): String? = try {
    sync.flatten(machine.id).document.text("printer_model")?.takeIf { it.isNotBlank() }
  } catch (e: Exception) {
    null
  }

  /** What would be sent for [preset]. Throws with the reason when it cannot be read whole. */
  fun prepare(preset: LocalPreset): SavePreset = try {
    sync.prepare(preset.id)
  } catch (e: PresetNotFoundException) {
    if (e.kind == preset.kind && e.name == preset.name) throw e
    val parent = "It is based on the ${e.kind.key} preset '${e.name}', which ${slicer.label} does not have on this computer."
    throw PresetParentMissing(if (slicer == SlicerId.ORCA) "$parent Add the printer it belongs to in OrcaSlicer, then reload." else parent, e)
  }

  private fun pickable(kind: PresetKind): List<LocalPreset> {
    val own = source.userNames(kind)
    val builtIn = source.systemNames(kind).filter { name ->
      name !in own && source.find(kind, name)?.takeIf { it.origin == PresetOrigin.SYSTEM }?.document?.text("instantiation") == "true"
    }
    return own.map { LocalPreset(kind, it, custom = true) } + builtIn.map { LocalPreset(kind, it, custom = false) }
  }

  /** The machine presets a preset says it is for, its parents' say included. Null when it cannot be read. */
  @Synchronized
  private fun compatibleWith(preset: PresetName): List<String>? = compatible.getOrPut(preset) {
    try {
      when (val value = sync.flatten(preset).document["compatible_printers"]) {
        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> listOfNotNull(value.contentOrNull)
        else -> emptyList()
      }
    } catch (e: Exception) {
      null
    }
  }

  private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
}

/** The part of the server that keeps presets and printers. The real one speaks HTTP; tests use a fake. */
interface PresetServer {
  fun presets(): List<Preset>
  fun version(presetId: String, number: Int): PresetVersion
  fun save(preset: SavePreset): SavedPreset
  fun printers(): List<Printer>
  fun addPrinter(printer: SavePrinter): Printer
  fun savePrinter(id: String, printer: SavePrinter): Printer
}

/** One setting that differs between the server's copy and the slicer's. Values are as the slicer writes them. */
data class SettingChange(val key: String, val before: String?, val after: String?)

sealed interface SyncStatus {
  /** The server has never seen it. */
  data object New : SyncStatus
  data object UpToDate : SyncStatus
  data class Changed(val changes: List<SettingChange>) : SyncStatus
  /** The slicer's copy cannot be read whole, usually because a preset it inherits from is gone. */
  data class Unreadable(val reason: String) : SyncStatus
}

/** Compares what the slicer has with what the server has from that slicer. Two slicers may each have a preset of one name. */
class PresetComparison(private val library: PresetLibrary, private val server: PresetServer, onServer: List<Preset>) {
  private val known = onServer.filter { it.flavor == library.slicer.text }.associateBy { it.kind.name to it.name }

  fun isOnServer(preset: LocalPreset) = (preset.kind.name to preset.name) in known

  fun status(preset: LocalPreset): SyncStatus {
    val local = try {
      library.prepare(preset)
    } catch (e: Exception) {
      return SyncStatus.Unreadable(e.message ?: "it could not be read")
    }
    val remote = known[preset.kind.name to preset.name] ?: return SyncStatus.New
    val stored = server.version(remote.id, remote.latestVersion)
    // What counts is what the preset prints with: every setting, with all it inherits filled in.
    // The slicer rewrites its files when it syncs with its cloud, restating or re-stamping them
    // without changing a setting; that is not a change, and there is nothing to send for it.
    val keys = (stored.flattened.keys + local.flattened.keys).filter { it !in BOOKKEEPING && stored.flattened[it] != local.flattened[it] }.sorted()
    if (keys.isEmpty()) return SyncStatus.UpToDate
    return SyncStatus.Changed(keys.map { SettingChange(it, stored.flattened[it]?.shown(), local.flattened[it]?.shown()) })
  }
}

/** What the slicer writes about a preset file itself, which says nothing about how it prints. */
internal val BOOKKEEPING = setOf("version", "from", "setting_id", "base_id", "user_id", "updated_time", "is_custom_defined")

/** What says which preset a file is and what it comes from: not settings either. */
private val IDENTITY = setOf("name", "inherits", "type", "instantiation", "filament_id", "filament_settings_id", "print_settings_id", "printer_settings_id")

/**
 * The settings a preset of the owner's sets itself, over what it inherits: the keys of its own
 * file that are settings. Empty for a preset of the slicer's, which differs from nothing.
 */
fun app.printdesk.model.PresetVersion.ownSettings(): List<String> {
  val mine = (flattened["from"] as? JsonPrimitive)?.contentOrNull.equals("user", ignoreCase = true)
  return if (mine) document.keys.filter { it !in BOOKKEEPING && it !in IDENTITY }.sorted() else emptyList()
}

private fun JsonElement.shown(): String = when (this) {
  is JsonPrimitive -> content
  is JsonArray -> joinToString(", ") { (it as? JsonPrimitive)?.content ?: it.toString() }
  else -> toString()
}

/** A preset cannot be sent whole, because one it inherits from is not installed. The message names it. */
class PresetParentMissing(message: String, cause: Throwable) : Exception(message, cause)

/** The slicer's folders could not be found or made sense of. The message says what to do. */
class SlicerNotFound(message: String) : Exception(message)

/** [slicer]'s presets on this Mac: the ones it ships with, and its owner's own. Throws [SlicerNotFound] when it has none here. */
fun presetLibrary(slicer: SlicerId, home: File, applications: File = File("/Applications")): PresetLibrary = when (slicer) {
  SlicerId.BAMBU -> bambuStudioLibrary(home, File(applications, "BambuStudio.app"))
  SlicerId.ORCA -> PresetLibrary(orcaSync(home))
  else -> throw SlicerNotFound("Printdesk does not know where ${slicer.label} keeps its presets.")
}

/** Finds Bambu Studio's presets on this Mac: the ones it ships with, and the one account's own. */
fun bambuStudioLibrary(home: File, app: File = File("/Applications/BambuStudio.app")): PresetLibrary {
  val system = File(app, "Contents/Resources/profiles/BBL")
  if (!system.isDirectory) throw SlicerNotFound("Bambu Studio was not found at $app.")
  val userRoot = File(home, "Library/Application Support/BambuStudio/user")
  val accounts = userRoot.listFiles { file -> file.isDirectory && file.name != "default" }.orEmpty()
  val user = when (accounts.size) {
    1 -> accounts.single()
    // Never signed in: presets made without an account live under "default".
    0 -> File(userRoot, "default").takeIf { it.isDirectory } ?: throw SlicerNotFound("Bambu Studio has no presets of yours yet. Open it once, then come back.")
    else -> throw SlicerNotFound("Bambu Studio has presets for ${accounts.size} accounts on this Mac, and Printdesk cannot tell which is yours yet.")
  }
  return PresetLibrary(PresetSync(user, system, PresetSync.systemBaseOf(system) ?: "unknown"))
}

/**
 * Finds OrcaSlicer's presets on this Mac. The built-in ones are those of the makers installed in
 * it, which it keeps with its own data and not in the app.
 */
fun orcaSync(home: File, userDir: File? = null, systemDir: File? = null): PresetSync {
  val data = File(home, "Library/Application Support/OrcaSlicer")
  val system = systemDir ?: File(data, "system")
  if (system.listFiles().isNullOrEmpty()) throw SlicerNotFound("OrcaSlicer has no printer presets on this Mac yet. Install it, open it once and choose your printers, then come back.")
  val presets = OrcaPresets(userDir ?: orcaUserFolder(File(data, "user")), system)
  return PresetSync(presets, presets.systemBase, SlicerId.ORCA)
}

/**
 * The folder of [root] whose presets were changed last. OrcaSlicer keeps one for each account ever
 * signed in, of more than one kind, and "default" for none; the one in use is the one being written (D114).
 */
internal fun orcaUserFolder(root: File): File {
  fun changed(folder: File) = folder.walkTopDown().filter { it.isFile && it.extension == "json" }.maxOfOrNull { it.lastModified() } ?: 0
  return root.listFiles { file -> file.isDirectory }.orEmpty().sortedBy { it.name }.maxByOrNull(::changed) ?: File(root, "default")
}
