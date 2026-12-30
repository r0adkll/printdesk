package app.printdesk.cli

import app.printdesk.presets.PresetKind
import java.io.File
import kotlin.system.exitProcess

private const val USAGE = """printdesk-cli: copies slicer presets to a Printdesk server.

  printdesk-cli presets list
      Show your own presets in Bambu Studio.

  printdesk-cli presets push --server URL [--all] [--machine NAME]... [--process NAME]... [--filament NAME]...
      Send presets to the server. --all sends every preset of your own; the named ones may also be
      Bambu Studio's built-in presets, such as a stock machine preset. Sending a preset that has not
      changed adds nothing. The API token is read from the PRINTDESK_TOKEN environment variable.

Where presets are read from (nothing is ever written there):
  --user-dir DIR     your presets; default: the one account folder under
                     ~/Library/Application Support/BambuStudio/user
  --system-dir DIR   built-in presets; default: inside /Applications/BambuStudio.app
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
fun run(args: List<String>, env: Map<String, String>, out: (String) -> Unit, uploaderFor: (String, String) -> PresetUploader = ::HttpUploader): Int {
  val parsed = Arguments(args, flags = setOf("--all"))
  if (parsed.words.isEmpty()) {
    out(USAGE)
    return 0
  }
  if (parsed.words.first() != "presets" || parsed.words.size != 2) throw UsageException("unknown command '${parsed.words.joinToString(" ")}'")

  val userDir = parsed.one("--user-dir")?.let(::File) ?: defaultUserDir(File(env["HOME"] ?: System.getProperty("user.home")))
  val systemDir = File(parsed.one("--system-dir") ?: "/Applications/BambuStudio.app/Contents/Resources/profiles/BBL")
  if (!userDir.isDirectory) throw UsageException("$userDir is not a folder")
  if (!systemDir.isDirectory) throw UsageException("$systemDir is not a folder; is Bambu Studio installed? Pass --system-dir")
  val systemBase = PresetSync.systemBaseOf(systemDir) ?: throw UsageException("could not read the version of the built-in presets beside $systemDir")
  val sync = PresetSync(userDir, systemDir, systemBase)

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
      out("${results.size - failed} of ${results.size} presets are on the server, flattened against $systemBase." + if (failed > 0) " $failed failed." else "")
      if (failed > 0) 1 else 0
    }
    else -> throw UsageException("unknown command 'presets ${parsed.words[1]}'")
  }
}
