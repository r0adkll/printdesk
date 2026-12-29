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
}
