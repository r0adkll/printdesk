package app.printdesk.model

import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable

/**
 * Which slicer a package is made for, by the same word its presets have as their flavor. Plain text
 * when sent and stored, so that an app from before a slicer still reads what names it.
 */
@JvmInline
@Serializable
value class SlicerId(val text: String) {
  /** What people call it. */
  val label: String get() = when (this) {
    BAMBU -> "Bambu Studio"
    ORCA -> "OrcaSlicer"
    else -> text
  }

  override fun toString(): String = text

  companion object {
    val BAMBU = SlicerId("bambu")
    val ORCA = SlicerId("orca")

    /** Every slicer Printdesk knows, the usual one first. */
    val all = listOf(BAMBU, ORCA)
  }
}
