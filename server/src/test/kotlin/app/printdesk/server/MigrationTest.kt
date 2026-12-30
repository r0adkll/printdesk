package app.printdesk.server

import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

class MigrationTest {
  /** Puts the color table back the way the first release made it, with its data, and marks the database as that release's. */
  private fun backToFirstRelease(dir: File) {
    DriverManager.getConnection("jdbc:sqlite:${File(dir, "db/printdesk.db").path}").use { connection ->
      connection.createStatement().use { statement ->
        statement.executeUpdate("ALTER TABLE color RENAME TO color_now")
        statement.executeUpdate("CREATE TABLE color (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL UNIQUE COLLATE NOCASE, hex TEXT NOT NULL, material_id TEXT REFERENCES material(id), created_at INTEGER NOT NULL)")
        statement.executeUpdate("INSERT INTO color SELECT id, name, hex, material_id, created_at FROM color_now")
        statement.executeUpdate("DROP TABLE color_now")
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
}
