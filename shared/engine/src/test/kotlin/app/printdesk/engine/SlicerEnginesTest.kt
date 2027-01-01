package app.printdesk.engine

import app.printdesk.model.SlicerId
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class SlicerEnginesTest {
  private class Engine(override val id: SlicerId) : SlicerEngine {
    override fun slice(job: app.printdesk.model.JobPackage, source: SliceSource, workDir: File) = error("not run here")
  }

  @Test
  fun `a package's slicer is found by its id`() {
    val bambu = Engine(SlicerId.BAMBU)
    val other = Engine(SlicerId("other"))
    val engines = SlicerEngines(bambu, other)

    assertSame(bambu, engines[insertPlate.engine])
    assertSame(other, engines[SlicerId("other")])
    assertEquals(listOf(SlicerId.BAMBU, SlicerId("other")), engines.ids)
  }

  @Test
  fun `a slicer there is no engine for is a failure that says so`() {
    val failure = assertFailsWith<SliceFailed> { SlicerEngines(Engine(SlicerId.BAMBU))[SlicerId("next")] }

    assertEquals("This version of Printdesk cannot slice with next. Update it, or choose another slicer.", failure.message)
  }

  @Test
  fun `two engines for one slicer are a mistake`() {
    assertFailsWith<IllegalArgumentException> { SlicerEngines(Engine(SlicerId.BAMBU), Engine(SlicerId.BAMBU)) }
  }
}
