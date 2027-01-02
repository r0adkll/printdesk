"""Has a running server slice a small made-up model with each slicer, through its API, and looks at what comes out.

smoke.py <server> <slicer>=<release>=<its profiles/BBL folder> ...      with an API token in PRINTDESK_TOKEN
"""
import hashlib, io, json, os, pathlib, re, sys, time, urllib.error, urllib.request, zipfile, zlib

SERVER, TOKEN = sys.argv[1].rstrip("/"), os.environ["PRINTDESK_TOKEN"]
PRESETS = {"MACHINE": ("machine", "Bambu Lab P1S 0.4 nozzle"), "PROCESS": ("process", "0.20mm Standard @BBL X1C"), "FILAMENT": ("filament", "Bambu PLA Basic @BBL P1S 0.4 nozzle")}


def ask(method, path, body=None, raw=False):
    data = body if isinstance(body, bytes) else None if body is None else json.dumps(body).encode()
    headers = {"Authorization": f"Bearer {TOKEN}", "Content-Type": "application/octet-stream" if isinstance(body, bytes) else "application/json"}
    try:
        with urllib.request.urlopen(urllib.request.Request(SERVER + "/api/v1" + path, data, headers, method=method), timeout=60) as r: answer = r.read()
    except urllib.error.HTTPError as e: sys.exit(f"{method} {path}: {e.code} {e.read().decode()[:500]}")
    return answer if raw else json.loads(answer)


def check(ok, what):
    if not ok: sys.exit(f"WRONG: {what}")
    print(f"  ok: {what}", flush=True)


def flatten(folder, kind, name):
    """A preset with all it inherits filled in, as the desktop app sends it."""
    own = json.loads((folder / kind / f"{name}.json").read_text())
    whole = flatten(folder, kind, own["inherits"]) if own.get("inherits") else {}
    for other in own.get("include", []): whole.update({k: v for k, v in flatten(folder, kind, other).items() if k not in ("name", "type", "from", "instantiation")})
    whole.update(own)
    for k in ("inherits", "include"): whole.pop(k, None)
    return whole


def model():
    """Two boxes on one plate, each of one part and in a color of its own, as a slicer's project."""
    def box(w, h):
        v = [(x, y, z) for z in (0, h) for y in (-w, w) for x in (-w, w)]
        return v, [(0, 2, 1), (1, 2, 3), (4, 5, 6), (5, 7, 6), (0, 1, 4), (1, 5, 4), (2, 6, 3), (3, 6, 7), (0, 4, 2), (2, 4, 6), (1, 3, 5), (3, 7, 5)]
    objects = items = settings = on_plate = ""
    for n, ((v, t), x, y) in enumerate([(box(15, 20), 128, 110), (box(7, 10), 128, 160)], 1):
        objects += f'<object id="{n + 10}" type="model"><mesh><vertices>' + "".join('<vertex x="%g" y="%g" z="%g"/>' % p for p in v) + "</vertices><triangles>" + "".join('<triangle v1="%d" v2="%d" v3="%d"/>' % p for p in t) + "</triangles></mesh></object>" + f'<object id="{n}" type="model"><components><component objectid="{n + 10}"/></components></object>'
        items += f'<item objectid="{n}" transform="1 0 0 0 1 0 0 0 1 {x} {y} 0" printable="1"/>'
        settings += f'<object id="{n}"><metadata key="name" value="Box {n}"/><metadata key="extruder" value="{n}"/><part id="{n + 10}" subtype="normal_part"><metadata key="name" value="Box {n}"/></part></object>'
        on_plate += f'<model_instance><metadata key="object_id" value="{n}"/><metadata key="instance_id" value="0"/></model_instance>'
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/></Types>')
        z.writestr("_rels/.rels", '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>')
        z.writestr("Metadata/project_settings.config", json.dumps({"filament_settings_id": ["PLA", "PLA"], "filament_colour": ["#00AE42", "#FFFFFF"]}))
        z.writestr("3D/3dmodel.model", '<?xml version="1.0" encoding="UTF-8"?><model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02" xmlns:BambuStudio="http://schemas.bambulab.com/package/2021"><metadata name="Application">BambuStudio-02.09.02.65</metadata><metadata name="BambuStudio:3mfVersion">1</metadata><resources>' + objects + "</resources><build>" + items + "</build></model>")
        z.writestr("Metadata/model_settings.config", '<?xml version="1.0" encoding="UTF-8"?><config>' + settings + '<plate><metadata key="plater_id" value="1"/><metadata key="plater_name" value="Boxes"/><metadata key="locked" value="false"/>' + on_plate + "</plate></config>")
    return out.getvalue()


def picture(png):
    """Width, height, and how many different rows a PNG's picture has: a blank one has hardly any."""
    at, packed = 8, b""
    while at < len(png):
        size, kind = int.from_bytes(png[at:at + 4], "big"), png[at + 4:at + 8]
        if kind == b"IDAT": packed += png[at + 8:at + 8 + size]
        at += size + 12
    width, height, rows = int.from_bytes(png[16:20], "big"), int.from_bytes(png[20:24], "big"), zlib.decompress(packed)
    step = len(rows) // height
    return width, height, len({rows[y * step:(y + 1) * step] for y in range(height)})


def slice_with(engine, release, folder):
    print(f"{engine} {release}", flush=True)
    has = {each["engine"]: each.get("version") for each in ask("GET", "/slicing")["engines"]}
    check(has.get(engine) == release, f"the server has {engine} {release}")
    ids = {}
    for kind, (subfolder, name) in PRESETS.items():
        flat = flatten(folder, subfolder, name)
        ids[kind] = ask("POST", "/presets", {"kind": kind, "name": name, "flavor": engine, "systemBase": release, "document": {"name": name, "from": "system"}, "flattened": flat})["preset"]["id"]
    at = lambda preset: {"presets": {printer["id"]: preset}} if engine == "bambu" else {"enginePresets": {engine: {printer["id"]: preset}}}
    printer = ask("POST", "/printers", {"name": f"P1S {engine}", "model": "Bambu Lab P1S", **({"machinePreset": ids["MACHINE"]} if engine == "bambu" else {"enginePresets": {engine: ids["MACHINE"]}})})
    material = ask("POST", "/materials", {"name": f"PLA {engine}", "type": "PLA", **at(ids["FILAMENT"])})
    colors = {slot: ask("POST", "/colors", {"name": f"{name} {engine}", "hex": code, "materialId": material["id"]})["id"] for slot, name, code in (("Body", "Green", "#00AE42"), ("Lid", "White", "#FFFFFF"))}
    recipe = ask("POST", "/recipes", {"name": f"Standard {engine}", "engine": engine, **at(ids["PROCESS"])})
    draft = ask("POST", "/imports?name=boxes.3mf", model())
    project = ask("POST", f"/imports/{draft['id']}/confirm", {"projectName": f"Boxes {engine}", "slots": [{"filamentSlot": 1, "name": "Body"}, {"filamentSlot": 2, "name": "Lid"}], "jobs": [{"plateIndex": 1, "name": "Boxes"}]})["id"]
    ask("PUT", f"/projects/{project}/options", {"options": [{"name": f"{slot} color", "kind": "COLOR", "slot": slot, "allowedColors": [color], "defaultColor": color} for slot, color in colors.items()]})
    ask("PUT", f"/projects/{project}/recipes", {"jobs": {"Boxes": recipe["id"]}})
    began = time.time()
    job = ask("POST", "/jobs", {"projectId": project, "name": "Smoke", "quantity": 2, "sliceOn": "SERVER", "plates": [{"plate": "Boxes", "copies": [{"count": 2, "printerId": printer["id"]}]}]})
    while any(each["status"] == "SLICING" for each in job["prints"]):
        if time.time() - began > 600: sys.exit("WRONG: not sliced within ten minutes")
        time.sleep(1)
        job = ask("GET", f"/jobs/{job['id']}")
    for each in job["prints"]: check(each["status"] == "READY", f"{each['code']} is ready after {time.time() - began:.0f} s ({each.get('message')})")
    each = job["prints"][0]
    file = ask("GET", f"/jobs/{job['id']}/prints/{each['id']}/sliced", raw=True)
    check(hashlib.sha256(file).hexdigest() == each["slice"]["fingerprint"] and hashlib.md5(file).hexdigest() == each["slice"]["file"]["md5"], f"its file is the one the server tells of, {len(file)} bytes, {each['slice']['seconds']} s and {each['slice']['grams']} g")
    with zipfile.ZipFile(io.BytesIO(file)) as z:
        gcode = z.read("Metadata/plate_1.gcode").decode(errors="replace")
        check(gcode.count("\nG1 ") > 500, f"its G-code has {gcode.count(chr(10) + 'G1 ')} moves")
        used = re.findall(r'<filament id="(\d+)"', z.read("Metadata/slice_info.config").decode())
        check(used == ["1", "2"] and {"T0", "T1"} <= set(re.findall(r"^T\d+", gcode, re.M)), f"it prints each box in its own color (filaments {used})")
        check("Metadata/plate_1.png" in z.namelist(), "it has a picture of the plate")
        width, height, rows = picture(z.read("Metadata/plate_1.png"))
        check(width >= 128 and height >= 128 and rows > 20, f"which is {width} x {height} and not blank ({rows} different rows)")
    ask("DELETE", f"/jobs/{job['id']}", raw=True)


ask("PUT", "/slicing", {"enabled": True, "concurrency": 1})
for each in sys.argv[2:]:
    engine, release, folder = each.split("=", 2)
    slice_with(engine, release, pathlib.Path(folder))
print("all is well")
