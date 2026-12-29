"""Write a job copy of a 3mf with a colorway applied: filament colours and part -> slot mapping.

usage: apply_colorway.py SRC.3mf DST.3mf '{"colours": ["#..."], "parts": {"Stripe 1": 3}}'
The source file is only read.
"""
import json
import sys
import xml.etree.ElementTree as ET
import zipfile

src, dst, spec = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])
zin = zipfile.ZipFile(src)
zout = zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED)
for it in zin.infolist():
    data = zin.read(it.filename)
    if it.filename == "Metadata/project_settings.config":
        j = json.loads(data)
        for i, c in enumerate(spec["colours"]):
            j["filament_colour"][i] = c
        data = json.dumps(j, indent=4).encode()
    elif it.filename == "Metadata/model_settings.config":
        root = ET.fromstring(data)
        for part in root.iter("part"):
            md = {m.get("key"): m for m in part.findall("metadata") if m.get("key")}
            name = md["name"].get("value") if "name" in md else None
            if name in spec["parts"] and "extruder" in md:
                md["extruder"].set("value", str(spec["parts"][name]))
                print(f"  {name}: slot {spec['parts'][name]}")
        data = b'<?xml version="1.0" encoding="UTF-8"?>' + b"\n" + ET.tostring(root)
    zout.writestr(it, data)
zout.close()
