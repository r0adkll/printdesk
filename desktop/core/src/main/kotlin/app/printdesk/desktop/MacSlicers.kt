package app.printdesk.desktop

import app.printdesk.engine.SlicerInstall
import app.printdesk.engine.SlicerLocator
import app.printdesk.model.SlicerId
import java.io.File

/** Where slicers are on a Mac: in Applications, with what they keep for [home]'s owner in its Library. */
class MacSlicers(private val home: File, private val applications: File = File("/Applications")) : SlicerLocator {
  override fun locate(id: SlicerId): SlicerInstall? = when (id) {
    SlicerId.BAMBU -> installed("BambuStudio")
    SlicerId.ORCA -> installed("OrcaSlicer")
    else -> null
  }

  private fun installed(name: String): SlicerInstall {
    val app = File(applications, "$name.app/Contents")
    return SlicerInstall(File(app, "MacOS/$name"), File(app, "Resources/profiles"), File(home, "Library/Application Support/$name"))
  }
}
