package app.printdesk.desktop

import app.printdesk.model.Color
import app.printdesk.model.Material
import kotlin.math.abs
import kotlin.math.roundToInt

/** Every word typed must be found in the color's name, its material's name or type, or its shade (D81). */
fun Color.matches(material: Material?, query: String): Boolean {
  val hay = "$name ${material?.name.orEmpty()} ${material?.type.orEmpty()} $hex".lowercase()
  return query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.all { it in hay }
}

/** Where a shade sits around the color wheel, greys after every hue, each from dark to light. */
fun shadeOrder(hex: String): Double {
  val n = hex.removePrefix("#").toIntOrNull(16) ?: return 2000.0
  val (r, g, b) = listOf(n shr 16 and 255, n shr 8 and 255, n and 255).map { it / 255.0 }
  val max = maxOf(r, g, b)
  val min = minOf(r, g, b)
  val light = (max + min) / 2
  val d = max - min
  if (d < 0.08) return 1000 + light
  val hue = when (max) { r -> ((g - b) / d + 6) % 6; g -> (b - r) / d + 2; else -> (r - g) / d + 4 }
  return (hue * 4).roundToInt() * 10 + abs(light)
}
