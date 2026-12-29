package app.printdesk.threemf

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ZipIoTest {

  @Test
  fun `an archive survives a zip round trip with entries in order`() {
    val archive = Fixtures.archive()

    val reread = ZipIo.read(ZipIo.write(archive))

    assertEquals(archive.entries.keys.toList(), reread.entries.keys.toList())
    for ((path, content) in archive.entries) assertContentEquals(content, reread[path], path)
  }

  @Test
  fun `written bytes do not depend on when the archive is written`() {
    val bytes = ZipIo.write(Fixtures.archive())

    val stamps = buildList {
      java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
        while (true) add((zip.nextEntry ?: break).timeLocal)
      }
    }

    assertEquals(setOf(java.time.LocalDateTime.of(1980, 1, 1, 0, 0)), stamps.toSet())
  }
}
