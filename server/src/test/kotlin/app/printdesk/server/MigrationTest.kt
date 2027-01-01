package app.printdesk.server

import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SavePrinter
import app.printdesk.status.SaveMachine
import app.printdesk.status.TestMachine
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class MigrationTest {
  /** Puts the color table back the way the first release made it, with its data, and marks the database as that release's. */
  private fun backToFirstRelease(dir: File) {
    DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
      connection.createStatement().use { statement ->
        statement.executeUpdate("ALTER TABLE color RENAME TO color_now")
        statement.executeUpdate("CREATE TABLE color (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE, hex TEXT NOT NULL, material_id TEXT REFERENCES material(id), created_at INTEGER NOT NULL)")
        statement.executeUpdate("INSERT INTO color SELECT id, name, hex, material_id, created_at FROM color_now")
        statement.executeUpdate("DROP TABLE color_now")
        statement.executeUpdate("DROP TABLE machine")
        statement.executeUpdate("PRAGMA user_version = 1")
      }
    }
  }

  @Test
  fun `a database from the first release keeps its colors, and then lets two materials share a name`() {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val first = ServerGraph(Config(dir, 0), { TEST_NOW })
      val pla = first.settings.saveMaterial(null, SaveMaterial("PLA Basic", "PLA"))!!
      val petg = first.settings.saveMaterial(null, SaveMaterial("PETG HF", "PETG"))!!
      val black = first.options.createColor(SaveColor("Black", "#000000", pla.id))
      val loose = first.options.createColor(SaveColor("Teal", "#008080"))
      first.close()
      backToFirstRelease(dir)

      val upgraded = ServerGraph(Config(dir, 0), { TEST_NOW })
      try {
        assertEquals(listOf(black, loose), upgraded.options.colors())
        val second = upgraded.options.createColor(SaveColor("Black", "#101010", petg.id))
        // Compared without order: two colors of one name sort by their ids, which are random.
        assertEquals(setOf("Black" to pla.id, "Black" to petg.id, "Teal" to null), upgraded.options.colors().map { it.name to it.materialId }.toSet())
        assertEquals(petg.id, second.materialId)
      } finally {
        upgraded.close()
      }
      // And it opens again without being upgraded twice.
      ServerGraph(Config(dir, 0), { TEST_NOW }).also { assertEquals(3, it.options.colors().size) }.close()
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `a database from before machines keeps its printers, and then takes machines`() = runBlocking {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      val before = ServerGraph(Config(dir, 0), { TEST_NOW })
      val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
      before.close()
      DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
        connection.createStatement().use {
          it.executeUpdate("DROP TABLE machine")
          it.executeUpdate("PRAGMA user_version = 2")
        }
      }

      FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
        val config = Config(dir, 0, secrets = Secrets.fromText(Secrets.newKey()))
        val upgraded = ServerGraph(config, { TEST_NOW }, printerStatus = FakeNetwork("192.0.2.10" to printer))
        try {
          assertEquals(listOf(p1s), upgraded.settings.printers())
          assertEquals(emptyList(), upgraded.machines.list().machines)
          val machine = upgraded.machines.save(null, SaveMachine("Left", p1s.id, "192.0.2.10", TEST_SERIAL, TEST_CODE))
          assertEquals(listOf(machine), upgraded.machines.list().machines)
          assertFailsWith<InUseException> { upgraded.settings.deletePrinter(p1s.id) }
        } finally {
          upgraded.close()
        }
      }
    } finally {
      dir.deleteRecursively()
    }
    Unit
  }

  @Test
  fun `a machine from before issuers were checked says so, and is read as before`() = runBlocking {
    val dir = Files.createTempDirectory("printdesk-migrate").toFile()
    try {
      // Its issuer is one the check would refuse, which must not matter any more.
      FakePrinter(issued = Issued.BY_ITSELF, onRequest = listOf(FULL_REPORT)).use { printer ->
        val network = FakeNetwork("192.0.2.10" to printer)
        val config = Config(dir, 0, secrets = Secrets.fromText(Secrets.newKey()))
        val before = ServerGraph(config, { TEST_NOW }, printerStatus = network)
        val p1s = before.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
        val shown = before.machines.test(TestMachine("192.0.2.10", TEST_SERIAL, TEST_CODE)).fingerprint
        val machine = before.machines.save(null, SaveMachine("Left", p1s.id, "192.0.2.10", TEST_SERIAL, TEST_CODE, shown))!!
        before.close()
        DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
          connection.createStatement().use {
            it.executeUpdate("ALTER TABLE machine DROP COLUMN issuer_verified")
            it.executeUpdate("PRAGMA user_version = 3")
          }
        }

        val upgraded = ServerGraph(config, { TEST_NOW }, printerStatus = network)
        try {
          assertEquals(listOf(machine.copy(issuerVerified = null)), upgraded.machines.list().machines)
          assertNull(upgraded.machines.status(machine.id)!!.problem)
          assertNull(upgraded.machines.list().machines.single().issuerVerified)
        } finally {
          upgraded.close()
        }
      }
    } finally {
      dir.deleteRecursively()
    }
    Unit
  }
}
