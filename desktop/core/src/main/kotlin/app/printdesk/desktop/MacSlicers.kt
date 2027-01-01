package app.printdesk.desktop

import app.printdesk.engine.BambuStudioCli
import app.printdesk.engine.SlicerEngine
import app.printdesk.engine.SlicerEngines
import app.printdesk.engine.SlicerInstall
import app.printdesk.engine.SlicerLocator
import app.printdesk.model.SlicerId
import java.io.File

/** Where slicers are on a Mac: in Applications, with what they keep for [home]'s owner in its Library. */
class MacSlicers(private val home: File, private val applications: File = File("/Applications")) : SlicerLocator {
  override fun locate(id: SlicerId): SlicerInstall? = when (id) {
    SlicerId.BAMBU -> File(applications, "BambuStudio.app/Contents").let { app ->
      SlicerInstall(File(app, "MacOS/BambuStudio"), File(app, "Resources/profiles"), File(home, "Library/Application Support/BambuStudio"))
    }
    else -> null
  }
}

/** Every slicer Printdesk can run, as [locator] finds them. [programs] are other copies of them to run, by slicer. */
fun slicerEngines(locator: SlicerLocator, programs: Map<SlicerId, File> = emptyMap()): SlicerEngines {
  fun engine(id: SlicerId, make: (SlicerInstall) -> SlicerEngine): SlicerEngine? =
    locator.locate(id)?.let { found -> make(programs[id]?.let { found.copy(binary = it) } ?: found) }
  return SlicerEngines(listOfNotNull(engine(SlicerId.BAMBU, ::BambuStudioCli)))
}
