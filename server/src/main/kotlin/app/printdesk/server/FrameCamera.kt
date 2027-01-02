package app.printdesk.server

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/*
 * The camera of the P1 and A1 series (D121): TLS on port 6000, where the client signs in with one
 * packet of 80 bytes and the printer then sends JPEG pictures, each behind 16 bytes that begin with
 * its size. All numbers are little-endian. From OpenBambuAPI's `video.md`, and written from that.
 */

private const val NAME_BYTES = 32
private const val HEADER_BYTES = 16

/** Real ones are around 100 kB. */
private const val MAX_PICTURE_BYTES = 4 * 1024 * 1024

internal fun signInPacket(accessCode: String, username: String = "bblp"): ByteArray {
  fun field(text: String) = text.encodeToByteArray().also { require(it.size <= NAME_BYTES) { "too long for a camera's sign-in" } }.copyOf(NAME_BYTES)
  return ByteBuffer.allocate(16 + 2 * NAME_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    .putInt(2 * NAME_BYTES).putInt(0x3000).putInt(0).putInt(0)
    .put(field(username)).put(field(accessCode)).array()
}

/** Passes on pictures until the connection ends. */
internal fun CameraConnection.pictures(seen: (CameraPart) -> Unit): CameraProblem {
  val packet = try {
    signInPacket(target.accessCode)
  } catch (_: IllegalArgumentException) {
    return CameraProblem(CameraProblem.Kind.REFUSED, "The access code is longer than a camera takes.")
  }
  val socket = open()
  socket.outputStream.run { write(packet); flush() }
  signedIn()
  // The one who watches over the connection knows best how long a picture can take.
  socket.soTimeout = 0
  val input = DataInputStream(socket.inputStream)
  val header = ByteArray(HEADER_BYTES)
  var count = 0
  while (true) {
    try {
      input.readFully(header)
    } catch (e: IOException) {
      // There is no answer to the sign-in, good or bad. A printer that does not want it hangs up.
      if (count == 0 && !isGivenUp) return CameraProblem(CameraProblem.Kind.TURNED_AWAY, "The printer ended the camera's connection right after the sign-in.")
      throw e
    }
    val size = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt()
    if (size !in 4..MAX_PICTURE_BYTES) return notPictures()
    val picture = ByteArray(size)
    try {
      input.readFully(picture)
    } catch (_: EOFException) {
      throw IOException("the connection ended within a picture")
    }
    if (picture[0] != 0xFF.toByte() || picture[1] != 0xD8.toByte()) return notPictures()
    count++
    hasPicture()
    seen(CameraPart.Picture(picture))
  }
}

private fun notPictures() = CameraProblem(CameraProblem.Kind.NOT_SUPPORTED, "The camera sends something Printdesk does not know how to show.")
