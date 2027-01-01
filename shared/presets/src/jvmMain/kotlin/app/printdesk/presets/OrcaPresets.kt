package app.printdesk.presets

import java.io.File

/**
 * OrcaSlicer's presets: the person's own from [userRoot], laid out as Bambu Studio's are, and the
 * built-in ones of every vendor installed in [systemRoot]. A vendor is one `.opc` file there, or a
 * folder of JSON files after an update from the network and in versions before 2.5 (D114). Filaments
 * of one vendor inherit from another's, so all are looked through. Read-only.
 */
class OrcaPresets(userRoot: File, private val systemRoot: File) : InstalledPresets {
  private val own = DirectoryPresetSource(listOf(userRoot), File(userRoot, "none"))

  private class Vendor(val name: String, val version: String?, val names: (PresetKind) -> Collection<String>, val find: (PresetKind, String) -> SourcedPreset?)

  /** The printer's maker first, and what it shares with others last. */
  private val vendors: List<Vendor> by lazy {
    val files = systemRoot.listFiles().orEmpty()
    val caches = files.filter { it.isFile && it.extension == "opc" }
    val folders = files.filter { it.isDirectory && caches.none { cache -> cache.nameWithoutExtension == it.name } }
    val found = caches.map(OrcaPresetCache::read).map { cache ->
      Vendor(cache.vendor, cache.version, { cache.presets.getValue(it).keys }) { kind, name -> cache.presets.getValue(kind)[name]?.let { SourcedPreset(it, PresetOrigin.SYSTEM) } }
    } + folders.map { folder ->
      val source = DirectoryPresetSource(emptyList(), folder)
      Vendor(folder.name, vendorVersion(folder), source::systemNames, source::find)
    }
    found.sortedWith(compareBy({ it.name == SHARED }, { it.name }))
  }

  /** What is installed, such as "BBL 2.8.0.17, Custom 2.5.0.3". */
  val systemBase: String get() = vendors.joinToString(", ") { listOfNotNull(it.name, it.version).joinToString(" ") }.ifEmpty { "unknown" }

  override fun find(kind: PresetKind, name: String): SourcedPreset? = own.find(kind, name) ?: vendors.firstNotNullOfOrNull { it.find(kind, name) }

  override fun userNames(kind: PresetKind): List<String> = own.userNames(kind)

  override fun systemNames(kind: PresetKind): List<String> = vendors.flatMap { it.names(kind) }.distinct().sortedBy { it.lowercase() }

  companion object {
    /** The filaments every vendor's inherit from. */
    private const val SHARED = "OrcaFilamentLibrary"
  }
}
