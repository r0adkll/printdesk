package app.printdesk.server

import app.printdesk.engine.ProcessRunner
import app.printdesk.engine.SliceFailed
import app.printdesk.engine.SlicerInstall
import app.printdesk.engine.SlicerLocator
import app.printdesk.model.SlicerId
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import org.slf4j.LoggerFactory

/**
 * Slicers in a folder of the server's own (D115), one folder each: `run` starts it, whatever that
 * takes, `version` names its release, and `resources/profiles` has its presets. One that is not there
 * is a slicer this server does not have.
 */
class ServerSlicers(private val folder: File) : SlicerLocator {
  override fun locate(id: SlicerId): SlicerInstall? {
    val own = File(folder, FOLDERS[id] ?: return null)
    val run = File(own, "run").takeIf { it.canExecute() } ?: return null
    return SlicerInstall(run, File(own, "resources/profiles"), null, File(own, "version").takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null })
  }

  private companion object {
    val FOLDERS = mapOf(SlicerId.BAMBU to "bambu-studio", SlicerId.ORCA to "orca-slicer")
  }
}

/**
 * Runs slicers on a server (D115): each in a process group of its own, which is killed whole when it is
 * done, takes longer than [timeout] or is interrupted. A slicer is started through others, such as the
 * display it draws on, and killing only the first of them leaves the slicer running. It is given
 * nothing of the server's environment, where the secrets are, and no network where the system lets
 * the server take that away.
 */
class SlicerProcesses(private val timeout: Duration) : ProcessRunner {
  private val log = LoggerFactory.getLogger(SlicerProcesses::class.java)
  private val grouped = File(SETSID).canExecute()
  private val before: List<String> by lazy {
    val cutOff = listOf("/usr/bin/unshare", "--user", "--map-current-user", "--net", "--")
    val canCutOff = grouped && runCatching { ProcessBuilder(cutOff + "/bin/true").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0 }.getOrDefault(false)
    log.info(if (canCutOff) "slicers run without a network" else "this system does not let the server take the network from the slicers it runs")
    (if (grouped) listOf(SETSID) else emptyList()) + if (canCutOff) cutOff else emptyList()
  }

  override fun run(command: List<String>, log: File): Int {
    val folder = log.absoluteFile.parentFile
    val builder = ProcessBuilder(before + command).directory(folder).redirectErrorStream(true).redirectOutput(log).redirectInput(File("/dev/null"))
    builder.environment().apply {
      clear()
      put("PATH", "/usr/local/bin:/usr/bin:/bin")
      put("LANG", "C.UTF-8")
      put("HOME", File(folder, "home").apply { mkdirs() }.path)
      put("TMPDIR", File(folder, "tmp").apply { mkdirs() }.path)
    }
    val process = builder.start()
    try {
      if (!process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)) throw SliceFailed("the slicer was stopped because it took longer than ${timeout.inWholeMinutes} minutes")
      val exit = process.exitValue()
      if (exit == KILLED) throw SliceFailed("the system stopped the slicer, most likely because the server has too little memory for this plate")
      return exit
    } finally {
      end(process)
    }
  }

  private fun end(process: Process) {
    // Waited for even when interrupted, as its folder is deleted next.
    val interrupted = Thread.interrupted()
    val others = process.descendants().toList()
    // The shell's own kill takes a group; it says so when there is none left.
    if (grouped) ProcessBuilder("/bin/sh", "-c", "kill -KILL -- -${process.pid()}").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor()
    (others + process.toHandle()).forEach { it.destroyForcibly() }
    process.waitFor(5, TimeUnit.SECONDS)
    if (interrupted) Thread.currentThread().interrupt()
  }

  private companion object {
    const val SETSID = "/usr/bin/setsid"
    const val KILLED = 137
  }
}
