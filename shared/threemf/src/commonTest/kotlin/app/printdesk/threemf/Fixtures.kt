package app.printdesk.threemf

/** A two-plate project shaped like a real colorway file: a multi-part lid and a TPU insert. */
object Fixtures {

  val modelSettings = """
    <?xml version="1.0" encoding="UTF-8"?>
    <config>
      <object id="2">
        <metadata key="name" value="Case_Body.stl"/>
        <metadata key="extruder" value="1"/>
        <part id="1" subtype="normal_part">
          <metadata key="name" value="Case_Body.stl"/>
          <metadata key="matrix" value="1 0 0 0 0 1 0 0 0 0 1 0 0 0 0 1"/>
        </part>
      </object>
      <object id="11">
        <metadata key="name" value="Lid &amp; Stripes"/>
        <metadata key="extruder" value="1"/>
        <part id="7" subtype="normal_part">
          <metadata key="name" value="Lid"/>
          <metadata key="source_file" value="Lid.3mf"/>
          <metadata key="extruder" value="1"/>
        </part>
        <part id="8" subtype="normal_part">
          <metadata key="name" value="Stripe 1"/>
          <metadata key="extruder" value="2"/>
          <metadata key="bottom_surface_pattern" value="concentric"/>
        </part>
        <part id="9" subtype="normal_part">
          <metadata key="name" value="Stripe 2"/>
        </part>
      </object>
      <object id="20">
        <metadata key="name" value="Inserts_Lid.stl"/>
        <metadata key="extruder" value="3"/>
        <metadata key="top_shell_layers" value="0"/>
        <part id="19" subtype="normal_part">
          <metadata key="name" value="Inserts_Lid.stl"/>
        </part>
      </object>
      <plate>
        <metadata key="plater_id" value="1"/>
        <metadata key="plater_name" value="Case - Standard"/>
        <metadata key="locked" value="false"/>
        <metadata key="filament_maps" value="1 1 1"/>
        <model_instance>
          <metadata key="object_id" value="2"/>
          <metadata key="instance_id" value="0"/>
        </model_instance>
        <model_instance>
          <metadata key="object_id" value="11"/>
          <metadata key="instance_id" value="0"/>
        </model_instance>
      </plate>
      <plate>
        <metadata key="plater_id" value="2"/>
        <metadata key="plater_name" value="Inserts"/>
        <metadata key="bed_type" value="High Temp Plate"/>
        <metadata key="print_sequence" value="by object"/>
        <model_instance>
          <metadata key="object_id" value="20"/>
        </model_instance>
      </plate>
    </config>
  """.trimIndent()

  val projectSettings = """
    {
      "printer_settings_id": "Bambu Lab P2S 0.4 nozzle",
      "print_settings_id": "0.20mm Standard @BBL P2S",
      "curr_bed_type": "Textured PEI Plate",
      "version": "02.09.02.65",
      "filament_settings_id": ["Bambu PLA Basic", "Bambu PLA Matte", "OVERTURE TPU Basic"],
      "filament_colour": ["#FEC600", "#FFFFFF", "#000000"],
      "filament_type": ["PLA", "PLA", "TPU"],
      "flush_volumes_matrix": ["0", "486", "170", "0"]
    }
  """.trimIndent()

  fun archive(): ThreeMfArchive = ThreeMfArchive(
    linkedMapOf(
      "[Content_Types].xml" to "<Types/>".encodeToByteArray(),
      "3D/3dmodel.model" to "<model/>".encodeToByteArray(),
      "3D/Objects/object_1.model" to "<model><mesh/></model>".encodeToByteArray(),
      ThreeMfArchive.PROJECT_SETTINGS to projectSettings.encodeToByteArray(),
      ThreeMfArchive.MODEL_SETTINGS to modelSettings.encodeToByteArray(),
      ThreeMfArchive.SLICE_INFO to "<config/>".encodeToByteArray(),
      "Metadata/plate_1.gcode" to "G28".encodeToByteArray(),
      "Metadata/plate_1.gcode.md5" to "abc".encodeToByteArray(),
      "Metadata/filament_settings_1.config" to "{}".encodeToByteArray(),
      "Metadata/plate_1.png" to byteArrayOf(1, 2, 3),
    ),
  )
}
