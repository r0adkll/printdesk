package app.printdesk.cli

import app.printdesk.desktop.PresetName
import app.printdesk.desktop.PresetSync
import app.printdesk.desktop.PresetUploader
import app.printdesk.desktop.SyncResult
import app.printdesk.desktop.BambuConnectHandoff
import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.Dispatcher
import app.printdesk.desktop.HttpPrintdeskApi
import app.printdesk.desktop.NoSuch
import app.printdesk.desktop.NotReady
import app.printdesk.desktop.PrintdeskApi
import app.printdesk.desktop.RunRequest
import app.printdesk.desktop.ServerRefusal
import app.printdesk.desktop.MacSlicers
import app.printdesk.desktop.SlicerNotFound
import app.printdesk.desktop.orcaSync
import app.printdesk.desktop.slicerEngines
import app.printdesk.engine.SliceFailed
import app.printdesk.engine.SlicerEngines
import app.printdesk.model.SlicerId
import app.printdesk.presets.OrcaCacheUnreadable
import app.printdesk.presets.PresetKind
import java.io.File
import kotlin.system.exitProcess

private const val USAGE = """printdesk-cli: works with a Printdesk server from the computer that has the slicer.

  printdesk-cli print --server URL --project NAME [--colorway NAME] [--job PLATE]... [--send] [--fresh]
      Slice what a project needs, in the colors of a saved colorway (its defaults when none is
      named), and say how long each plate takes and what it uses. With --send, each sliced file is
      then opened in Bambu Connect, where you pick the printer and start it.
      --job PLATE     slice only the plate of this name; may be given more than once
      --slicer PATH   Bambu Studio's program; default: inside /Applications/BambuStudio.app
      --orca PATH     OrcaSlicer's program; default: inside /Applications/OrcaSlicer.app
      --out DIR       where sliced files are kept; default: ~/Library/Caches/Printdesk
      --fresh         slice again even when an earlier slice of the same plate is there

  printdesk-cli presets list [--from bambu|orca]
      Show your own presets in Bambu Studio, or in OrcaSlicer.

  printdesk-cli presets push --server URL [--from bambu|orca] [--all] [--machine NAME]... [--process NAME]... [--filament NAME]...
      Send presets to the server. --all sends every preset of your own; the named ones may also be
      the slicer's built-in presets, such as a stock machine preset. Sending a preset that has not
      changed adds nothing. The API token is read from the PRINTDESK_TOKEN environment variable.

Where presets are read from (nothing is ever written there):
  --user-dir DIR     your presets; default: the one account folder under
                     ~/Library/Application Support/BambuStudio/user; for OrcaSlicer, the folder
                     under ~/Library/Application Support/OrcaSlicer/user that was changed last
  --system-dir DIR   built-in presets; default: inside /Applications/BambuStudio.app; for
                     OrcaSlicer, ~/Library/Application Support/OrcaSlicer/system
"""

class UsageException(message: String) : Exception(message)

/** Parsed command line: option values by name (repeatable) and the words that are not options. */
class Arguments(args: List<String>, flags: Set<String>) {
  val options = mutableMapOf<String, MutableList<String>>()
  val words = mutableListOf<String>()

  init {
    var i = 0
    while (i < args.size) {
      val arg = args[i]
      when {
        arg in flags -> options.getOrPut(arg) { mutableListOf() }
        arg.startsWith("--") -> {
          val value = args.getOrNull(i + 1)?.takeUnless { it.startsWith("--") } ?: throw UsageException("$arg needs a value")
          options.getOrPut(arg) { mutableListOf() } += value
          i++
        }
        else -> words += arg
      }
      i++
    }
  }

  fun one(name: String): String? = options[name]?.also { if (it.size > 1) throw UsageException("$name was given more than once") }?.firstOrNull()
  fun all(name: String): List<String> = options[name].orEmpty()
  fun has(name: String): Boolean = name in options
}

fun defaultUserDir(home: File): File {
  val root = File(home, "Library/Application Support/BambuStudio/user")
  val accounts = root.listFiles { file -> file.isDirectory && file.name != "default" }.orEmpty()
  return when (accounts.size) {
    1 -> accounts.single()
    0 -> throw UsageException("no Bambu Studio presets were found under $root; pass --user-dir")
    else -> throw UsageException("Bambu Studio has presets for ${accounts.size} accounts under $root; pass --user-dir to choose one")
  }
}

fun main(args: Array<String>) {
  try {
    exitProcess(run(args.toList(), System.getenv(), System.out::println))
  } catch (e: UsageException) {
    System.err.println(e.message)
    System.err.println("Run 'printdesk-cli' with no arguments for help.")
    exitProcess(2)
  }
}

/** Returns the exit code: 0 when everything asked for was done, 1 when a preset could not be sent. */
fun run(
  args: List<String>,
  env: Map<String, String>,
  out: (String) -> Unit,
  uploaderFor: (String, String) -> PresetUploader = ::HttpUploader,
  printing: Printing = Printing(),
): Int {
  val parsed = Arguments(args, flags = setOf("--all", "--send", "--fresh"))
  if (parsed.words.isEmpty()) {
    out(USAGE)
    return 0
  }
  if (parsed.words == listOf("print")) return print(parsed, env, out, printing)
  if (parsed.words.first() != "presets" || parsed.words.size != 2) throw UsageException("unknown command '${parsed.words.joinToString(" ")}'")

  val from = parsed.one("--from") ?: SlicerId.BAMBU.text
  val slicer = SlicerId.all.firstOrNull { it.text == from } ?: throw UsageException("--from is ${SlicerId.all.joinToString(" or ")}, not '$from'")
  val sync = if (slicer == SlicerId.ORCA) orca(parsed, env) else bambuStudio(parsed, env)

  return when (parsed.words[1]) {
    "list" -> {
      val presets = sync.userPresets()
      for (kind in PresetKind.entries) {
        val names = presets.filter { it.kind == kind }
        out("${kind.key} (${names.size})")
        names.forEach { out("  ${it.name}") }
      }
      0
    }
    "push" -> {
      val server = parsed.one("--server") ?: throw UsageException("push needs --server, such as --server https://printdesk.example.com")
      val token = env["PRINTDESK_TOKEN"]?.takeIf { it.isNotBlank() } ?: throw UsageException("set PRINTDESK_TOKEN to an API token for $server")
      val named = PresetKind.entries.flatMap { kind -> parsed.all("--${kind.key}").map { PresetName(kind, it) } }
      val chosen = ((if (parsed.has("--all")) sync.userPresets() else emptyList()) + named).distinct()
      if (chosen.isEmpty()) throw UsageException("nothing to send: pass --all, or name presets with --machine, --process or --filament")

      val results = sync.push(chosen, uploaderFor(server, token))
      for (result in results) {
        val what = "${result.preset.kind.key}  ${result.preset.name}"
        out(
          when (result) {
            is SyncResult.Sent -> if (result.newVersion) "sent       $what  (now version ${result.version})" else "unchanged  $what  (version ${result.version})"
            is SyncResult.Failed -> "FAILED     $what: ${result.reason}"
          },
        )
      }
      val failed = results.count { it is SyncResult.Failed }
      out("${results.size - failed} of ${results.size} presets are on the server, flattened against ${sync.systemBase}." + if (failed > 0) " $failed failed." else "")
      if (failed > 0) 1 else 0
    }
    else -> throw UsageException("unknown command 'presets ${parsed.words[1]}'")
  }
}

private fun home(env: Map<String, String>) = File(env["HOME"] ?: System.getProperty("user.home"))

private fun bambuStudio(parsed: Arguments, env: Map<String, String>): PresetSync {
  val userDir = parsed.one("--user-dir")?.let(::File) ?: defaultUserDir(home(env))
  val systemDir = File(parsed.one("--system-dir") ?: "/Applications/BambuStudio.app/Contents/Resources/profiles/BBL")
  if (!userDir.isDirectory) throw UsageException("$userDir is not a folder")
  if (!systemDir.isDirectory) throw UsageException("$systemDir is not a folder; is Bambu Studio installed? Pass --system-dir")
  val systemBase = PresetSync.systemBaseOf(systemDir) ?: throw UsageException("could not read the version of the built-in presets beside $systemDir")
  return PresetSync(userDir, systemDir, systemBase)
}

private fun orca(parsed: Arguments, env: Map<String, String>): PresetSync {
  val dirs = listOf("--user-dir", "--system-dir").map { option -> parsed.one(option)?.let(::File)?.also { if (!it.isDirectory) throw UsageException("$it is not a folder") } }
  return try {
    orcaSync(home(env), userDir = dirs[0], systemDir = dirs[1])
  } catch (e: SlicerNotFound) {
    throw UsageException("${e.message} Or pass --system-dir.")
  } catch (e: OrcaCacheUnreadable) {
    throw UsageException(e.message ?: "OrcaSlicer's built-in presets could not be read")
  }
}

/** What `print` is made of, so tests can stand in for the server, the slicer and Bambu Connect. */
class Printing(
  val api: (server: String, token: String) -> PrintdeskApi = ::HttpPrintdeskApi,
  /** The slicers for someone's home folder, with the programs to run in place of the installed ones. */
  val slicers: (home: File, programs: Map<SlicerId, File>) -> SlicerEngines = { home, programs -> slicerEngines(MacSlicers(home), programs) },
  val driver: DispatchDriver = BambuConnectHandoff(),
)

private fun duration(seconds: Long) = if (seconds >= 3600) "${seconds / 3600}h ${"%02d".format(seconds % 3600 / 60)}m" else "${seconds / 60}m"

private fun print(parsed: Arguments, env: Map<String, String>, out: (String) -> Unit, printing: Printing): Int {
  val server = parsed.one("--server") ?: throw UsageException("print needs --server, such as --server https://printdesk.example.com")
  val project = parsed.one("--project") ?: throw UsageException("print needs --project, the project's name")
  val token = env["PRINTDESK_TOKEN"]?.takeIf { it.isNotBlank() } ?: throw UsageException("set PRINTDESK_TOKEN to an API token for $server")
  val programs = listOfNotNull(parsed.one("--slicer")?.let { SlicerId.BAMBU to File(it) }, parsed.one("--orca")?.let { SlicerId.ORCA to File(it) }).toMap()
  val home = home(env)
  val workRoot = File(parsed.one("--out") ?: File(home, "Library/Caches/Printdesk").path)

  val dispatcher = Dispatcher(printing.api(server, token), printing.slicers(home, programs), workRoot, reuse = !parsed.has("--fresh"))
  val sliced = try {
    dispatcher.prepare(RunRequest(project, parsed.one("--colorway"), parsed.all("--job")), out)
  } catch (e: NotReady) {
    out("Not ready to print. Still to set up:")
    e.reasons.forEach { out("  - $it") }
    return 1
  } catch (e: NoSuch) {
    out(e.message ?: "not found")
    return 1
  } catch (e: SliceFailed) {
    out(e.message ?: "slicing failed")
    return 1
  } catch (e: ServerRefusal) {
    out("The server refused: ${e.message}")
    return 1
  }

  out("")
  for (job in sliced) {
    out("${job.job.jobName} on ${job.job.printer.name}: ${duration(job.printSeconds)}" + if (job.rearranged) " (parts were placed again to fit this printer)" else "")
    job.job.filaments.sortedBy { it.position }.forEachIndexed { i, filament ->
      out("  ${filament.position}. ${filament.slot}: ${filament.color.name} (${filament.material}), ${"%.1f".format(java.util.Locale.ROOT, job.grams[i])} g")
    }
    job.job.warnings.forEach { out("  note: $it") }
    out("  ${job.file}")
  }
  if (parsed.has("--send")) {
    out("")
    for (job in sliced) {
      printing.driver.send(job)
      out("Opened ${job.job.jobName} in ${printing.driver.name}. Load the filaments in the order above, choose ${job.job.printer.name}, and start it there.")
    }
  } else {
    out("")
    out("Nothing was sent. Run again with --send to open ${if (sliced.size == 1) "it" else "these"} in ${printing.driver.name}.")
  }
  return 0
}
