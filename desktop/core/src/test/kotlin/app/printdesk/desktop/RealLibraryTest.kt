package app.printdesk.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** Runs only when pointed at a real slicer install; prints what it finds, and keeps nothing. */
class RealLibraryTest {
  @Test
  fun `a real OrcaSlicer lists its machines and what goes with them, quickly`() {
    val home = System.getenv("PRINTDESK_ORCA_HOME")?.let(::File)?.takeIf { it.isDirectory } ?: return
    val started = System.nanoTime()
    val library = PresetLibrary(orcaSync(home))
    println("REAL orca ${library.version}: machines ${library.machines().count { it.custom }} custom, ${library.machines().count { !it.custom }} built in")
    for (name in System.getenv("PRINTDESK_REAL_MACHINES").orEmpty().split(";").filter { it.isNotBlank() }) {
      val found = library.forMachine(name)
      println("REAL orca $name: process ${found?.process?.size}; filaments ${found?.filaments?.size}")
    }
    println("REAL orca custom ${library.custom().size}, unreadable ${library.custom().count { runCatching { library.prepare(it) }.isFailure }}; took %.1f s".format((System.nanoTime() - started) / 1e9))
  }

  @Test
  fun `a real install lists machines and what goes with them, quickly`() {
    val user = System.getenv("PRINTDESK_USER_PRESETS")?.let(::File)?.takeIf { it.isDirectory } ?: return
    val system = System.getenv("PRINTDESK_SYSTEM_PRESETS")?.let(::File)?.takeIf { it.isDirectory } ?: return
    val library = PresetLibrary(PresetSync(user, system, PresetSync.systemBaseOf(system) ?: "unknown"))

    val started = System.nanoTime()
    val machines = library.machines()
    println("REAL machines: ${machines.count { it.custom }} custom, ${machines.count { !it.custom }} built in")
    for (name in System.getenv("PRINTDESK_REAL_MACHINES").orEmpty().split(";").filter { it.isNotBlank() }) {
      val found = library.forMachine(name)
      println("REAL $name: process ${found?.process?.count { it.custom }} custom + ${found?.process?.count { !it.custom }} built in; filaments ${found?.filaments?.count { it.custom }} custom + ${found?.filaments?.count { !it.custom }} built in")
    }
    val unreadable = library.custom().mapNotNull { preset -> runCatching { library.prepare(preset) }.exceptionOrNull()?.let { "${preset.name}: ${it.message}" } }
    println("REAL custom: ${library.custom().size}, unreadable: $unreadable")
    val seconds = (System.nanoTime() - started) / 1e9
    println("REAL took %.1f s".format(seconds))
    assertTrue(seconds < 30, "listing took $seconds s")
  }
}
