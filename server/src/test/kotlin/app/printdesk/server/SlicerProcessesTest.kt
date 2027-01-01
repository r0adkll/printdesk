package app.printdesk.server

import app.printdesk.engine.SliceFailed
import app.printdesk.model.SlicerId
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class SlicerProcessesTest {
  private val folder = Files.createTempDirectory("printdesk-processes").toFile()
  @AfterTest fun cleanUp() { folder.deleteRecursively() }

  private val log = File(folder, "slicer.log")
  private fun sh(script: String) = listOf("/bin/sh", "-c", script)

  /** A starter that waits for the program it started, as a display does for a slicer. Both write down their process numbers. */
  private val nested = sh("echo $$ > outer; sh -c 'echo $$ > inner; sleep 60; true' & wait; true")

  private fun pid(name: String): Long? = File(folder, name).takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
  private fun isAlive(name: String) = ProcessHandle.of(pid(name)!!).map { it.isAlive }.orElse(false)
  private fun until(what: String, condition: () -> Boolean) {
    repeat(500) { if (condition()) return else Thread.sleep(10) }
    throw AssertionError("not within five seconds: $what")
  }

  @Test
  fun `a slicer gets its exit code back, works in its own folder, and sees nothing of the server's environment`() {
    val exit = SlicerProcesses(1.minutes).run(sh("env; pwd; exit 3"), log)

    assertEquals(3, exit)
    val said = log.readLines()
    val names = said.filter { "=" in it }.map { it.substringBefore("=") }.toSet()
    assertEquals(emptySet(), names - setOf("PATH", "LANG", "HOME", "TMPDIR", "PWD", "OLDPWD", "SHLVL", "_", "__CF_USER_TEXT_ENCODING"))
    assertTrue("HOME=${folder.absolutePath}/home" in said, "$said")
    assertEquals(folder.canonicalPath, File(said.last()).canonicalPath)
  }

  @Test
  fun `one that takes too long is stopped with all it started`() {
    val failure = assertFailsWith<SliceFailed> { SlicerProcesses(1500.milliseconds).run(nested, log) }

    assertTrue(failure.message!!.startsWith("the slicer was stopped because it took longer than"), failure.message)
    until("both are gone") { !isAlive("outer") && !isAlive("inner") }
  }

  @Test
  fun `one that is called off is stopped with all it started`() {
    var thrown: Throwable? = null
    val running = thread { thrown = runCatching { SlicerProcesses(1.minutes).run(nested, log) }.exceptionOrNull() }
    until("both have started") { pid("outer") != null && pid("inner") != null }

    running.interrupt()
    running.join(10_000)

    assertFalse(running.isAlive)
    assertTrue(thrown is InterruptedException, "$thrown")
    until("both are gone") { !isAlive("outer") && !isAlive("inner") }
  }

  @Test
  fun `one the system killed is put down to too little memory`() {
    val failure = assertFailsWith<SliceFailed> { SlicerProcesses(1.minutes).run(sh("exit 137"), log) }

    assertEquals("the system stopped the slicer, most likely because the server has too little memory for this plate", failure.message)
  }

  @Test
  fun `slicers are found by their folders, each with its release`() {
    assertNull(ServerSlicers(folder).locate(SlicerId.BAMBU))
    val own = File(folder, "orca-slicer").apply { mkdirs() }
    File(own, "run").apply { writeText("#!/bin/sh"); setExecutable(true) }
    assertNull(ServerSlicers(folder).locate(SlicerId.ORCA)!!.version)
    File(own, "version").writeText("2.5.5\n")

    val found = ServerSlicers(folder).locate(SlicerId.ORCA)!!
    assertEquals(listOf("2.5.5", File(own, "run"), File(own, "resources/profiles")), listOf(found.version, found.binary, found.systemPresets))
    assertNull(ServerSlicers(folder).locate(SlicerId("next")))
  }
}
