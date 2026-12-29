"""Render a product preview straight from a Bambu 3mf: one object, its parts coloured by filament slot.

usage: render_preview.py FILE.3mf OBJECT_NAME OUT.svg '{"1": "#161616", "2": "#8E9089"}' [top|iso]

Pure standard library. Reads the file, writes an SVG. Flat shading, painter's sort: good enough
to prove the data is all there; the app itself would use a real 3D view with a depth buffer.
"""
import json
import math
import sys
import xml.etree.ElementTree as ET
import zipfile

NS = {"m": "http://schemas.microsoft.com/3dmanufacturing/core/2015/02",
      "p": "http://schemas.microsoft.com/3dmanufacturing/production/2015/06"}
PATH = "{%s}path" % NS["p"]


def load_parts(path, object_name):
    z = zipfile.ZipFile(path)
    settings = ET.fromstring(z.read("Metadata/model_settings.config"))
    target = None
    for o in settings.findall("object"):
        md = {m.get("key"): m.get("value") for m in o.findall("metadata") if m.get("key")}
        if md.get("name") == object_name:
            target = (o, md)
            break
    if target is None:
        raise SystemExit(f"no object named {object_name!r}")
    o, md = target
    slots = {}
    for part in o.findall("part"):
        pm = {m.get("key"): m.get("value") for m in part.findall("metadata") if m.get("key")}
        slots[part.get("id")] = (pm.get("name"), pm.get("extruder") or md.get("extruder") or "1")
    root = ET.fromstring(z.read("3D/3dmodel.model"))
    obj = root.find(f".//m:object[@id='{o.get('id')}']", NS)
    cache, parts = {}, []
    for comp in obj.findall("m:components/m:component", NS):
        sub = comp.get(PATH).lstrip("/")
        if sub not in cache:
            cache[sub] = ET.fromstring(z.read(sub))
        mesh = cache[sub].find(f".//m:object[@id='{comp.get('objectid')}']/m:mesh", NS)
        t = [float(x) for x in (comp.get("transform") or "1 0 0 0 1 0 0 0 1 0 0 0").split()]
        verts = []
        for v in mesh.findall("m:vertices/m:vertex", NS):
            x, y, zz = float(v.get("x")), float(v.get("y")), float(v.get("z"))
            verts.append((x * t[0] + y * t[3] + zz * t[6] + t[9],
                          x * t[1] + y * t[4] + zz * t[7] + t[10],
                          x * t[2] + y * t[5] + zz * t[8] + t[11]))
        tris = [(int(tr.get("v1")), int(tr.get("v2")), int(tr.get("v3")))
                for tr in mesh.findall("m:triangles/m:triangle", NS)]
        name, slot = slots.get(comp.get("objectid"), ("?", "1"))
        parts.append((name, slot, verts, tris))
    return parts


def shade(hex_colour, k):
    r, g, b = (int(hex_colour[i:i + 2], 16) for i in (1, 3, 5))
    return "#%02x%02x%02x" % tuple(max(0, min(255, round(c * k))) for c in (r, g, b))


def render(parts, colours, view, size=720):
    rz, rx = {"top": (0.0, 0.0), "bottom": (0.0, math.pi)}.get(view, (math.radians(-32), math.radians(-56)))
    cz, sz, cx, sx = math.cos(rz), math.sin(rz), math.cos(rx), math.sin(rx)

    def rot(p):
        x, y, z = p
        x, y = x * cz - y * sz, x * sz + y * cz
        return x, y * cx - z * sx, y * sx + z * cx

    light = (-0.35, 0.45, 0.82)
    polys, xs, ys = [], [], []
    for name, slot, verts, tris in parts:
        rv = [rot(v) for v in verts]
        base = colours.get(str(slot), "#888888")
        # parts that sit in the same plane as the lid face (logo, stripes) must win ties
        bias = 0.0 if name == "Lid" else 0.02
        for a, b, c in tris:
            p, q, r = rv[a], rv[b], rv[c]
            ux, uy, uz = q[0] - p[0], q[1] - p[1], q[2] - p[2]
            vx, vy, vz = r[0] - p[0], r[1] - p[1], r[2] - p[2]
            nx, ny, nz = uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx
            ln = math.sqrt(nx * nx + ny * ny + nz * nz)
            if ln == 0 or nz <= 0:
                continue  # degenerate or facing away
            longest = max(ux * ux + uy * uy + uz * uz, vx * vx + vy * vy + vz * vz)
            if ln < 1e-3 * longest or nz / ln > 0.995:
                nx, ny, nz, ln = 0.0, 0.0, 1.0, 1.0  # slivers have noisy normals; treat as facing us
            k = 0.52 + 0.5 * max(0.0, (nx * light[0] + ny * light[1] + nz * light[2]) / ln)
            depth = (p[2] + q[2] + r[2]) / 3 + bias
            polys.append((depth, [(p[0], p[1]), (q[0], q[1]), (r[0], r[1])], shade(base, k)))
            xs += [p[0], q[0], r[0]]
            ys += [p[1], q[1], r[1]]
    polys.sort(key=lambda t: t[0])
    x0, x1, y0, y1 = min(xs), max(xs), min(ys), max(ys)
    pad = 0.07 * max(x1 - x0, y1 - y0)
    s = size / (max(x1 - x0, y1 - y0) + 2 * pad)
    w = h = size
    ox, oy = (size - (x1 - x0) * s) / 2, (size - (y1 - y0) * s) / 2
    out = [f'<svg xmlns="http://www.w3.org/2000/svg" shape-rendering="crispEdges" viewBox="0 0 {w:.0f} {h:.0f}" width="{w:.0f}" height="{h:.0f}">']
    for _, pts, col in polys:
        d = " ".join(f"{(x - x0) * s + ox:.1f},{(y1 - y) * s + oy:.1f}" for x, y in pts)
        out.append(f'<polygon points="{d}" fill="{col}" stroke="{col}" stroke-width="0.9"/>')
    out.append("</svg>")
    return "\n".join(out), len(polys)


if __name__ == "__main__":
    src, name, dst, colours = sys.argv[1], sys.argv[2], sys.argv[3], json.loads(sys.argv[4])
    view = sys.argv[5] if len(sys.argv) > 5 else "top"
    parts = load_parts(src, name)
    svg, n = render(parts, colours, view)
    open(dst, "w").write(svg)
    print(f"{dst.split('/')[-1]}: {[(p[0], 'slot ' + p[1], len(p[3])) for p in parts]} -> {n} faces, {len(svg) // 1024} KB")
