/*
 * The paths of Projects, Materials, Presets and Machines, the pencil and the marks of a machine below are from Lucide (https://lucide.dev),
 * the icons the web app uses:
 *
 * ISC License
 *
 * Copyright (c) 2026 Lucide Icons and Contributors
 *
 * Permission to use, copy, modify, and/or distribute this software for any
 * purpose with or without fee is hereby granted, provided that the above
 * copyright notice and this permission notice appear in all copies.
 *
 * THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
 * WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR
 * ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
 * WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
 * ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF
 * OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
 */
package app.printdesk.desktop.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/** The app's line icons. They are drawn in one color, which whoever shows one sets with a tint. */
object Icons {
  /** Lucide's "boxes". */
  val projects = line(
    "Projects",
    "M2.97 12.92A2 2 0 0 0 2 14.63v3.24a2 2 0 0 0 .97 1.71l3 1.8a2 2 0 0 0 2.06 0L12 19v-5.5l-5-3-4.03 2.42Z",
    "m7 16.5-4.74-2.85", "m7 16.5 5-3", "M7 16.5v5.17",
    "M12 13.5V19l3.97 2.38a2 2 0 0 0 2.06 0l3-1.8a2 2 0 0 0 .97-1.71v-3.24a2 2 0 0 0-.97-1.71L17 10.5l-5 3Z",
    "m17 16.5-5-3", "m17 16.5 4.74-2.85", "M17 16.5v5.17",
    "M7.97 4.42A2 2 0 0 0 7 6.13v4.37l5 3 5-3V6.13a2 2 0 0 0-.97-1.71l-3-1.8a2 2 0 0 0-2.06 0l-3 1.8Z",
    "M12 8 7.26 5.15", "m12 8 4.74-2.85", "M12 13.5V8",
  )

  /** A list with a clock on it. */
  val jobs = line("Jobs", "M3 5h18", "M3 12h6", "M3 19h6", "M11.5 16a5.25 5.25 0 1 0 10.5 0a5.25 5.25 0 1 0-10.5 0", "M16.75 13.5V16l1.75 1")

  /** Lucide's "spool". */
  val materials = line(
    "Materials",
    "M17 13.44 4.442 17.082A2 2 0 0 0 4.982 21H19a2 2 0 0 0 .558-3.921l-1.115-.32A2 2 0 0 1 17 14.837V7.66",
    "m7 10.56 12.558-3.642A2 2 0 0 0 19.018 3H5a2 2 0 0 0-.558 3.921l1.115.32A2 2 0 0 1 7 9.163v7.178",
  )

  /** Lucide's "sliders-horizontal". */
  val presets = line("Presets", "M10 5H3", "M12 19H3", "M14 3v4", "M16 17v4", "M21 12h-9", "M21 19h-5", "M21 5h-7", "M8 10v4", "M8 12H3")

  /** An arrow going round. */
  val refresh: ImageVector = ImageVector.Builder("Refresh", 13.dp, 13.dp, 16f, 16f).apply {
    for (path in listOf("M13.5 8a5.5 5.5 0 1 1-1.7-4", "M12.5 1.5v3h-3")) {
      addPath(addPathNodes(path), stroke = SolidColor(Ink.text), strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }
  }.build()

  /** Lucide's "bell". */
  val bell = line("Bell", "M10.268 21a2 2 0 0 0 3.464 0", "M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326")

  /** Lucide's "pencil". */
  val pencil = line("Pencil", "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z", "m15 5 4 4")

  /** Lucide's "network". */
  val machines = line(
    "Machines",
    square(16, 16), square(2, 16), square(9, 2),
    "M5 16v-3a1 1 0 0 1 1-1h12a1 1 0 0 1 1 1v3", "M12 12V8",
  )

  /** Lucide's "pause". */
  val pause = line("Pause", "M15 3h3a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1h-3a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1z", "M6 3h3a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1z")

  /** Lucide's "check". */
  val check = line("Check", "M20 6 9 17l-5-5")

  /** Lucide's "triangle-alert". */
  val alert = line("Alert", "m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3", "M12 9v4", "M12 17h.01")

  /** Lucide's "unplug". */
  val unplug = line(
    "Unplug", "m19 5 3-3", "m2 22 3-3", "M6.3 20.3a2.4 2.4 0 0 0 3.4 0L12 18l-6-6-2.3 2.3a2.4 2.4 0 0 0 0 3.4Z", "M7.5 13.5 10 11", "M10.5 16.5 13 14",
    "m12 6 6 6 2.3-2.3a2.4 2.4 0 0 0 0-3.4l-2.6-2.6a2.4 2.4 0 0 0-3.4 0Z",
  )

  val play = line("Play", "M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z")

  /** Lucide's small box, 6 across with its corners rounded by 1. */
  private fun square(x: Int, y: Int) = "M${x + 1} ${y}h4a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-4a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1z"

  /** On Lucide's grid of 24, shown at 16dp; the line is then 1.5dp wide. */
  private fun line(name: String, vararg paths: String): ImageVector = ImageVector.Builder(name, 16.dp, 16.dp, 24f, 24f).apply {
    for (path in paths) addPath(addPathNodes(path), stroke = SolidColor(Color.White), strokeLineWidth = 2.25f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
  }.build()
}

/**
 * The app's mark: the fan of swatches of `desktop/app/icons/printdesk.svg`, with that file's numbers.
 * The icon's dark body is left out, since it is the sidebar's own color, so the fan meets the edges.
 */
val Logo: ImageVector = ImageVector.Builder("Printdesk", 32.dp, (32f * 520 / 624).dp, 624f, 520f).apply {
  val body = SolidColor(Color(0xFF141519))
  // The svg's picture is 1024 across and its fan is scaled about a point; this is the part the fan is in.
  group(translationX = -200f, translationY = -250f) {
    group(pivotX = 512f, pivotY = 505f, scaleX = 0.9f, scaleY = 0.9f, translationY = -21f) {
      for ((degrees, color) in listOf(-36f to 0xFF474D58, -12f to 0xFF728C2E, 12f to 0xFFC8F250, 36f to 0xFFECEDEE)) {
        group(rotate = degrees, pivotX = 512f, pivotY = 720f) {
          addPath(addPathNodes("M468 262h88a46 46 0 0 1 46 46v442a46 46 0 0 1-46 46h-88a46 46 0 0 1-46-46v-442a46 46 0 0 1 46-46z"), fill = SolidColor(Color(color)), stroke = body, strokeLineWidth = 18f)
        }
      }
      addPath(addPathNodes("M478 720a34 34 0 1 0 68 0a34 34 0 1 0-68 0z"), fill = body)
    }
  }
}.build()
