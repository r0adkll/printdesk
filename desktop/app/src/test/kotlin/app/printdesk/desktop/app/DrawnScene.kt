package app.printdesk.desktop.app

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** What the cameras of the tests show: a drawn printer whose part grows, as the server's tests have it. */
internal object DrawnScene {
  fun image(number: Int): BufferedImage = BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB).also { image ->
    image.createGraphics().run {
      setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
      color = Color(0x20262B); fillRect(0, 0, 640, 360)
      color = Color(0x2D353C); fillRect(60, 30, 520, 290)
      color = Color(0x59636B); fillRect(120, 290, 400, 12)
      val grown = 20 + number * 2
      color = Color(0x2F9E8F); fillRoundRect(250, 290 - grown, 140, grown, 8, 8)
      val x = 250 + number * 37 % 120
      color = Color(0x8A959E); fillRect(80, 250 - grown, 480, 8)
      color = Color(0xD8DEE3); fillRoundRect(x - 18, 236 - grown, 56, 40, 8, 8)
      color = Color(0xE0A030); fillPolygon(intArrayOf(x + 2, x + 18, x + 10), intArrayOf(276 - grown, 276 - grown, 288 - grown), 3)
      color = Color.WHITE
      font = Font(Font.SANS_SERIF, Font.BOLD, 16); drawString("Simulated camera", 76, 56)
      font = Font(Font.MONOSPACED, Font.PLAIN, 14); drawString("picture $number", 76, 76)
      dispose()
    }
  }

  fun jpeg(number: Int): ByteArray = ByteArrayOutputStream().also { check(ImageIO.write(image(number), "jpeg", it)) }.toByteArray()
}
