package app.printdesk.desktop

import app.printdesk.engine.SlicerInstall
import app.printdesk.engine.slicerEngines
import app.printdesk.model.SlicerId
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacSlicersTest {
  private val slicers = MacSlicers(File("/Users/someone"))

  @Test
  fun `Bambu Studio is in Applications, and its presets in the home folder`() {
    assertEquals(
      SlicerInstall(
        File("/Applications/BambuStudio.app/Contents/MacOS/BambuStudio"),
        File("/Applications/BambuStudio.app/Contents/Resources/profiles"),
        File("/Users/someone/Library/Application Support/BambuStudio"),
      ),
      slicers.locate(SlicerId.BAMBU),
    )
    assertNull(slicers.locate(SlicerId("other")))
  }

  @Test
  fun `OrcaSlicer is beside it, with a Library folder of its own`() {
    assertEquals(
      SlicerInstall(
        File("/Applications/OrcaSlicer.app/Contents/MacOS/OrcaSlicer"),
        File("/Applications/OrcaSlicer.app/Contents/Resources/profiles"),
        File("/Users/someone/Library/Application Support/OrcaSlicer"),
      ),
      slicers.locate(SlicerId.ORCA),
    )
  }

  @Test
  fun `the registry has an engine for each slicer that has a place here`() {
    assertEquals(listOf(SlicerId.BAMBU, SlicerId.ORCA), slicerEngines(slicers).ids)
    assertTrue(slicerEngines({ null }).ids.isEmpty())
  }
}
