package app.printdesk.threemf

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

object ZipIo {

  /**
   * Reads through the zip's central directory. Slicer files contain stored (uncompressed) entries
   * with trailing data descriptors, which a streaming reader cannot parse.
   */
  fun read(file: File): ThreeMfArchive {
    val entries = LinkedHashMap<String, ByteArray>()
    ZipFile(file).use { zip ->
      for (entry in zip.entries()) {
        if (!entry.isDirectory) entries[entry.name] = zip.getInputStream(entry).use { it.readBytes() }
      }
    }
    return ThreeMfArchive(entries)
  }

  fun read(bytes: ByteArray): ThreeMfArchive {
    val temp = File.createTempFile("printdesk", ".3mf")
    try {
      temp.writeBytes(bytes)
      return read(temp)
    } finally {
      temp.delete()
    }
  }

  fun write(archive: ThreeMfArchive): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      for ((path, content) in archive.entries) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(content)
        zip.closeEntry()
      }
    }
    return out.toByteArray()
  }
}
