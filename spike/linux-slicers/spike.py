"""Runs the spike's experiments for one slicer. Usage: spike.py <bambu|orca> <step>"""
import hashlib, io, json, math, os, pathlib, re, shutil, subprocess, sys, time, zipfile

HERE = pathlib.Path(__file__).resolve().parent
SLICER, STEP = sys.argv[1], sys.argv[2]
OUT = pathlib.Path(os.environ.get("OUT", "out")).resolve() / SLICER
IN = OUT / "in"
PROFILES = pathlib.Path(os.environ.get("PROFILES", "profiles")).resolve() / "resources/profiles/BBL"
SETUPS = {"bambu": [("thumbs", "cage"), ("thumbs-weston", "weston")], "orca": [("thumbs", "xvfb")]}[SLICER]   # image, display
BASE = "eclipse-temurin:21-jre-noble"


def say(text=""):
    print(text, flush=True)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as f: f.write(text + "\n")


# ---- inputs -----------------------------------------------------------------
def flatten(kind, name):
    d = json.loads((PROFILES / kind / f"{name}.json").read_text())
    out = flatten(kind, d["inherits"]) if d.get("inherits") else {}
    for i in d.get("include", []): out.update({k: v for k, v in flatten(kind, i).items() if k not in ("name", "type", "from", "instantiation")})
    out.update(d)
    for k in ("inherits", "include"): out.pop(k, None)
    return out


def box(x0, y0, z0, x1, y1, z1, inward=False):
    v = [(x, y, z) for z in (z0, z1) for y in (y0, y1) for x in (x0, x1)]
    t = [(0, 2, 1), (1, 2, 3), (4, 5, 6), (5, 7, 6), (0, 1, 4), (1, 5, 4), (2, 6, 3), (3, 6, 7), (0, 4, 2), (2, 4, 6), (1, 3, 5), (3, 7, 5)]
    return v, [(a, c, b) for a, b, c in t] if inward else t


def join(*meshes):
    v, t = [], []
    for mv, mt in meshes:
        t += [tuple(i + len(v) for i in tri) for tri in mt]; v += mv
    return v, t


def bumpy(n=420, r=45):
    """A rippled ball with about 2*n*n/2 triangles, so that slicing takes a while."""
    m = n // 2; v = [(0, 0, 0)]
    def p(i, j):
        a, b = math.pi * i / m, 2 * math.pi * j / n
        q = r * (1 + 0.04 * math.sin(24 * b) * math.sin(18 * a))
        return (q * math.sin(a) * math.cos(b), q * math.sin(a) * math.sin(b), r - q * math.cos(a))
    for i in range(1, m): v += [p(i, j) for j in range(n)]
    v.append((0, 0, 2 * r)); top = len(v) - 1
    at = lambda i, j: 1 + (i - 1) * n + j % n
    t = []
    for j in range(n):
        t.append((0, at(1, j + 1), at(1, j))); t.append((top, at(m - 1, j), at(m - 1, j + 1)))
        for i in range(1, m - 1): t += [(at(i, j), at(i, j + 1), at(i + 1, j)), (at(i, j + 1), at(i + 1, j + 1), at(i + 1, j))]
    return v, t


def threemf(path, parts, project=None, plain=False):
    """parts: [(mesh, x, y, filament)]. `plain` leaves out everything that is the slicer's own; `project` is its settings document."""
    objects = items = settings = instances = ""
    for n, ((v, t), x, y, filament) in enumerate(parts, 1):
        objects += f'<object id="{n}" type="model"><mesh><vertices>' + "".join('<vertex x="%.4f" y="%.4f" z="%.4f"/>' % p for p in v)
        objects += "</vertices><triangles>" + "".join('<triangle v1="%d" v2="%d" v3="%d"/>' % p for p in t) + "</triangles></mesh></object>\n"
        items += f'<item objectid="{n}" transform="1 0 0 0 1 0 0 0 1 {x} {y} 0" printable="1"/>'
        settings += f'<object id="{n}"><metadata key="name" value="part{n}"/><metadata key="extruder" value="{filament}"/></object>'
        instances += f'<model_instance><metadata key="object_id" value="{n}"/><metadata key="instance_id" value="0"/></model_instance>'
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/><Default Extension="png" ContentType="image/png"/></Types>')
        z.writestr("_rels/.rels", '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Target="/3D/3dmodel.model" Id="rel-1" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/></Relationships>')
        if project: z.writestr("Metadata/project_settings.config", json.dumps(project, indent=1))
        mine = "" if plain else '<metadata name="Application">BambuStudio-02.09.02.65</metadata><metadata name="BambuStudio:3mfVersion">1</metadata>'
        z.writestr("3D/3dmodel.model", '<?xml version="1.0" encoding="UTF-8"?><model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02" xmlns:BambuStudio="http://schemas.bambulab.com/package/2021">' + mine + '<resources>\n' + objects + "</resources><build>" + items + "</build></model>")
        if not plain: z.writestr("Metadata/model_settings.config", '<?xml version="1.0" encoding="UTF-8"?><config>' + settings + f'<plate><metadata key="plater_id" value="1"/><metadata key="plater_name" value=""/><metadata key="locked" value="false"/>{instances}</plate></config>')


def step_inputs():
    IN.mkdir(parents=True, exist_ok=True)
    presets = {"machine": ("machine", "Bambu Lab P1S 0.4 nozzle"), "process": ("process", "0.20mm Standard @BBL X1C"),
               "filament1": ("filament", "Bambu PLA Basic @BBL P1S 0.4 nozzle"), "filament2": ("filament", "Bambu PLA Matte @BBL P1S 0.4 nozzle")}
    for file, (kind, name) in presets.items():
        flat = flatten(kind, name); (IN / f"{file}.json").write_text(json.dumps(flat, indent=1))
        say(f"- `{file}.json`: {name}, {len(flat)} settings")
    hollow = join(box(-20, -20, 0, 20, 20, 40), box(-15, -15, 5, 15, 15, 35, inward=True))
    small = box(-7.5, -7.5, 0, 7.5, 7.5, 15)
    one = [(hollow, 128, 110, 1), (small, 128, 160, 1)]
    threemf(IN / "plain.3mf", one, plain=True)
    threemf(IN / "raw.3mf", one)   # says it is Bambu Studio's, but has no settings document
    # The slicer itself writes the settings document that a real project carries.
    def project(filaments):
        w = go(f"in-plain-{filaments}", "plain.3mf", filaments=filaments, full=filaments == 1)
        with zipfile.ZipFile(w / "out.gcode.3mf") as z: p = json.loads(z.read("Metadata/project_settings.config"))
        if filaments == 2: p.update(filament_colour=["#00AE42", "#FFFFFF"], flush_volumes_matrix=["0", "280", "280", "0"], flush_volumes_vector=["140"] * 4)
        return p
    single, double = project(1), project(2)
    threemf(IN / "one.3mf", one, single)
    threemf(IN / "two.3mf", [(hollow, 128, 110, 1), (small, 128, 160, 2)], double)
    threemf(IN / "heavy.3mf", [(bumpy(), 128, 128, 1)], single)
    threemf(IN / "outside.3mf", [(hollow, 250, 110, 1), (small, 128, 160, 1)], single)


# ---- images -----------------------------------------------------------------
def sh(cmd, **kw): return subprocess.run(cmd, shell=isinstance(cmd, str), capture_output=True, text=True, **kw)


def size(image): return int(sh(["docker", "image", "inspect", "-f", "{{.Size}}", image]).stdout)


def packed(image): return int(sh(f"docker save {image} | gzip -6 | wc -c").stdout)


def step_images():
    sh(["docker", "pull", "-q", BASE]); b, bz = size(BASE), packed(BASE)
    say(f"| image | build s | size MB | over base MB | gzip over base MB |\n|---|---|---|---|---|\n| base | | {b/1e6:.0f} | | ({bz/1e6:.0f} in all) |")
    for target in ["slice"] + [image for image, _ in SETUPS]:
        t = time.time()
        r = subprocess.run(["docker", "build", "--progress=plain", "--target", target, "-t", f"{SLICER}:{target}", "-f", str(HERE / f"Dockerfile.{SLICER}"), str(HERE)], capture_output=True, text=True)
        (OUT / f"build-{target}.log").write_text(r.stdout + r.stderr)
        if r.returncode: say(f"| {target} | FAILED | | | |"); print(r.stderr[-3000:]); continue
        i = f"{SLICER}:{target}"
        say(f"| {target} | {time.time()-t:.0f} | {size(i)/1e6:.0f} | {(size(i)-b)/1e6:.0f} | {(packed(i)-bz)/1e6:.0f} |")
    binary = "bambu-studio" if SLICER == "bambu" else "orca-slicer"
    missing = sh(["docker", "run", "--rm", "-e", "LD_LIBRARY_PATH=/opt/slicer/bin:/opt/slicer/lib/orca-runtime", f"{SLICER}:slice", "bash", "-c", f"ldd /opt/slicer/bin/{binary} | grep 'not found'"])
    say(f"\nlibraries not found: `{missing.stdout.strip() or 'none'}`")
    h = sh(["docker", "run", "--rm", "--read-only", "--tmpfs", "/tmp", "-e", "HOME=/tmp", f"{SLICER}:slice", "/opt/slicer/AppRun", "--help"])
    (OUT / "help.txt").write_text(h.stdout + h.stderr)
    say(f"`--help`: exit {h.returncode}, first line `{(h.stdout + h.stderr).strip().splitlines()[:1]}`")
    say("\n```\n" + sh(["docker", "history", "--format", "{{.Size}}  {{.CreatedBy}}", f"{SLICER}:thumbs"]).stdout[:1800] + "```")
    say("\npackages added: `" + sh(["docker", "run", "--rm", f"{SLICER}:thumbs", "bash", "-c", "dpkg-query -W | wc -l"]).stdout.strip() + "` in thumbs, `" + sh(["docker", "run", "--rm", BASE, "bash", "-c", "dpkg-query -W | wc -l"]).stdout.strip() + "` in base")


# ---- slicing ----------------------------------------------------------------
def prepare(name, job, filaments=1):
    w = OUT / name; shutil.rmtree(w, ignore_errors=True)
    for d in ("home", "tmp", "data"): (w / d).mkdir(parents=True)
    shutil.copy(job, w / "job.3mf")
    for f in ["machine", "process"] + [f"filament{n}" for n in range(1, filaments + 1)]: shutil.copy(IN / f"{f}.json", w)
    return w


def script(at, filaments=1, arrange=False, wrap=None, extra=(), kill=None, older=False):
    """The shell line that slices in the folder `at`, in the shape Printdesk uses."""
    cmd = ["/opt/slicer/AppRun"] + (["--datadir", f"{at}/data", *([] if older else ["--allow-newer-file"])] if SLICER == "orca" else []) + ["--slice", "1"]
    if arrange: cmd += ["--arrange", "1"]
    cmd += ["--load-settings", f"{at}/machine.json;{at}/process.json", "--load-filaments", ";".join(f"{at}/filament{n}.json" for n in range(1, filaments + 1))]
    cmd += ["--export-3mf", "out.gcode.3mf", "--outputdir", at, *extra, f"{at}/job.3mf"]
    line = " ".join(f"'{c}'" for c in cmd)
    line = f"/usr/bin/time -v -o {at}/time.txt " + (f"timeout -k 5 {kill} " if kill else "") + line
    if wrap in ("weston", "cage"): line = f"/spike/with-{wrap}.sh env LD_PRELOAD=/opt/osmesa-glew.so:libOSMesa.so.8 " + line
    if wrap == "xvfb": line = "xvfb-run -a -s '-screen 0 1280x1024x24' " + line
    return f"cd {at}; HOME={at}/home TMPDIR={at}/tmp {line} >{at}/stdout.log 2>{at}/stderr.log; echo $? >{at}/exit.txt"


def docker(mounts, line, image="slice", flags=()):
    vol = [a for host, at in mounts for a in ("-v", f"{host}:{at}")]
    return ["docker", "run", "--rm", "--network", "none", "--read-only", "--tmpfs", "/tmp", "--user", "1001:1001", "-v", "/usr/bin/time:/usr/bin/time:ro", "-v", f"{HERE}:/spike:ro", *vol, *flags, f"{SLICER}:{image}", "bash", "-c", line]


def pictures(w):
    from PIL import Image
    f = w / "out.gcode.3mf"; found = {}
    if not f.exists(): return found
    with zipfile.ZipFile(f) as z:
        for n in z.namelist():
            if n.endswith(".png"):
                data = z.read(n); (w / pathlib.Path(n).name).write_bytes(data)
                try: im = Image.open(io.BytesIO(data)).convert("RGBA")
                except Exception as e: found[n] = f"unreadable ({e})"; continue
                colours = len(im.getcolors(1 << 24)); solid = sum(c for c, p in im.getcolors(1 << 24) if p[3]) / (im.width * im.height)
                found[n] = f"{im.width}x{im.height} {colours} colours {solid:.0%} drawn" + (" BLANK" if colours < 2 else "")
    return found


def gcode(w):
    """A hash of the G-code without comments, which hold the time it was made."""
    try:
        with zipfile.ZipFile(w / "out.gcode.3mf") as z: text = z.read("Metadata/plate_1.gcode").decode(errors="replace")
    except Exception: return None
    return hashlib.sha256("\n".join(l for l in text.splitlines() if not l.startswith(";")).encode()).hexdigest()[:12], text


def report(w, wall=None, full=False):
    t = (w / "time.txt").read_text() if (w / "time.txt").exists() else ""
    rss = re.search(r"Maximum resident.*: (\d+)", t); el = re.search(r"Elapsed.*: ([\d:.]+)", t)
    code = (w / "exit.txt").read_text().strip() if (w / "exit.txt").exists() else "none"
    say(f"\n**{w.name}**: exit {code}, {el.group(1) if el else '?'} elapsed, peak {int(rss.group(1))/1024 if rss else 0:.0f} MB" + (f", {wall:.1f}s with the container" if wall else ""))
    r = w / "result.json"
    if r.exists():
        j = json.loads(r.read_text()); plates = j.get("sliced_plates") or [{}]
        say(f"- result.json: return_code {j.get('return_code')} `{j.get('error_string')}`; keys {sorted(j)}; plate keys {sorted(plates[0])}" if full else f"- result.json: return_code {j.get('return_code')} `{j.get('error_string')}`, main_predication {plates[0].get('main_predication')}")
    else: say("- result.json: absent")
    g = gcode(w)
    if g: say(f"- gcode {g[0]}, {len(g[1])/1e6:.1f} MB, tool changes {len(re.findall(r'^T[0-9]', g[1], re.M))}, tower lines {g[1].count('WIPE_TOWER_START') + g[1].count('FEATURE: Prime tower')}")
    err = [l for l in ((w / "stderr.log").read_text(errors="replace") + (w / "stdout.log").read_text(errors="replace")).splitlines() if re.search(r"error|fail|glfw|opengl|glew|thumbnail", l, re.I)]
    for l in err[:12]: say(f"  - `{l[:220]}`")
    if full:
        if (w / "out.gcode.3mf").exists():
            with zipfile.ZipFile(w / "out.gcode.3mf") as z:
                say("- members: " + ", ".join(f"{i.filename} ({i.file_size})" for i in z.infolist()))
                if "Metadata/slice_info.config" in z.namelist(): say("```xml\n" + z.read("Metadata/slice_info.config").decode()[:2500] + "\n```")
        say("- files left: " + ", ".join(sorted(str(p.relative_to(w)) for p in w.rglob("*") if p.is_file())))


def go(name, job="one.3mf", image="slice", flags=(), full=False, filaments=1, **kw):
    job = job if isinstance(job, pathlib.Path) else IN / job
    w = prepare(name, job, filaments); t = time.time()
    r = sh(docker([(w, "/work")], script("/work", filaments, **kw), image, flags))
    if r.returncode or r.stderr: say(f"docker: {r.returncode} `{r.stderr[-400:]}`")
    report(w, time.time() - t, full)
    for n, p in pictures(w).items(): say(f"  - {n}: {p}")
    return w


def step_slice():
    go("slice", full=True)
    go("slice-heavy", "heavy.3mf")


def reuse(source, name, keep_pictures):
    """A project as the slicer itself writes it, made from a sliced file by taking out the G-code."""
    with zipfile.ZipFile(source) as z, zipfile.ZipFile(IN / name, "w", zipfile.ZIP_DEFLATED) as o:
        for i in z.infolist():
            if "gcode" in i.filename or i.filename.endswith("slice_info.config") or (i.filename.endswith(".png") and not keep_pictures): continue
            o.writestr(i.filename, z.read(i))
    return IN / name


def step_thumbs():
    debug = ("--debug", "3")
    go("t-none", extra=debug)
    good = None
    for image, wrap in SETUPS:
        w = go(f"t-{wrap}", image=image, wrap=wrap, extra=debug)
        if (w / "plate_1.png").exists() and not good: good = (w, image, wrap)
    go("t-none-arrange", arrange=True, extra=debug)
    if not good: say("\nno setup drew pictures"); return
    (OUT / "good.json").write_text(json.dumps(good[1:])); say(f"\nworking setup: {good[1:]}")
    go("t-display-arrange", image=good[1], wrap=good[2], arrange=True)
    made = good[0] / "out.gcode.3mf"
    go("t-saved-pictures-none", reuse(made, "with-pictures.3mf", True))
    go("t-saved-pictures-none-arrange", IN / "with-pictures.3mf", arrange=True)
    go("t-saved-nopictures-none", reuse(made, "without-pictures.3mf", False))


def setup():
    f = OUT / "good.json"
    return json.loads(f.read_text()) if f.exists() else ("slice", None)


def step_parallel():
    image, wrap = setup(); alone = gcode(OUT / "slice-heavy"); say(f"alone: {alone and alone[0]}")
    ws = [prepare(f"p-apart-{n}", IN / "heavy.3mf") for n in "ab"]; t = time.time()
    ps = [subprocess.Popen(docker([(w, "/work")], script("/work", wrap=wrap), image)) for w in ws]
    for p in ps: p.wait()
    say(f"two containers: {time.time()-t:.1f}s")
    for w in ws: report(w); say(f"  - {len(pictures(w))} pictures")
    ws = [prepare(f"p-together-{n}", IN / "heavy.3mf") for n in "ab"]; t = time.time()
    line = " & ".join("(" + script(f"/w{n}", wrap=wrap) + ")" for n in "ab") + " & wait"
    subprocess.run(docker([(ws[0], "/wa"), (ws[1], "/wb")], line, image))
    say(f"\none container: {time.time()-t:.1f}s")
    for w in ws: report(w); say(f"  - {len(pictures(w))} pictures")


def step_limits():
    image, wrap = setup()
    for mem in ("1g", "768m", "512m"):
        go(f"l-{mem}", "heavy.3mf", image=image, wrap=wrap, flags=("--memory", mem, "--memory-swap", mem, "--cpus", "1"))
    el = re.search(r"Elapsed.*: (\d+):([\d.]+)", (OUT / "slice-heavy/time.txt").read_text())
    secs = int(el.group(1)) * 60 + float(el.group(2))
    for share in (0.3, 0.7):
        go(f"l-kill-{share}", "heavy.3mf", image=image, wrap=wrap, kill=f"{secs*share:.1f}", full=True)


def step_two():
    image, wrap = setup()
    go("two", "two.3mf", image=image, wrap=wrap, filaments=2, full=True)
    go("two-arrange", "two.3mf", image=image, wrap=wrap, filaments=2, arrange=True)


def step_errors():
    if SLICER == "orca": go("e-not-allowed-newer", "one.3mf", older=True)
    go("e-raw", "raw.3mf"); go("e-outside", "outside.3mf"); go("e-outside-arrange", "outside.3mf", arrange=True)
    w = prepare("e-no-preset", IN / "one.3mf"); (w / "process.json").unlink()
    sh(docker([(w, "/work")], script("/work"))); report(w)


def step_both():
    sh(["docker", "pull", "-q", BASE])
    for n, t in (("bambu", "slice"), ("bambu", "thumbs"), ("orca", "slice")): subprocess.run(["docker", "build", "-q", "--target", t, "-t", f"{n}:{t}", "-f", str(HERE / f"Dockerfile.{n}"), str(HERE)], check=True)
    subprocess.run(["docker", "build", "-q", "-t", "both", "-f", str(HERE / "Dockerfile.both"), str(HERE)], check=True)
    say(f"both slicers with displays: {(size('both')-size(BASE))/1e6:.0f} MB over base, {(packed('both')-packed(BASE))/1e6:.0f} MB gzip over base")
    say("```\n" + sh(["docker", "history", "--format", "{{.Size}}  {{.CreatedBy}}", "both"]).stdout[:1500] + "```")
    # This job's slicer, run from the image that holds both.
    subprocess.run(["docker", "tag", "both", f"{SLICER}:both"], check=True)
    wrap = SETUPS[0][1]; folder = {"bambu": "bambu-studio", "orca": "orca-slicer"}[SLICER]
    w = prepare("both-two", IN / "two.3mf", 2)
    sh(docker([(w, "/work")], script("/work", 2, wrap=wrap).replace("/opt/slicer/", f"/opt/{folder}/"), "both")); report(w)
    for n, p in pictures(w).items(): say(f"  - {n}: {p}")
    # A caller that stops only the process it started: does the slicer behind the display wrapper stop too?
    alive = "for p in /proc/[0-9]*; do echo -n \"$(cat $p/comm 2>/dev/null) \"; done; echo"
    for signal in ("TERM", "KILL"):
        w = prepare(f"stop-{signal}", IN / "heavy.3mf")
        inner = script("/work", wrap=wrap).split("; ", 1)[1].rsplit("; echo", 1)[0].replace("HOME=", "env HOME=", 1)
        line = f"cd /work; {inner} & p=$!; sleep 6; echo -n 'before: '; {alive}; kill -{signal} $p; sleep 3; echo -n 'after: '; {alive}"
        say(f"\n{signal} to the wrapper only:\n```\n" + sh(docker([(w, "/work")], line, "thumbs")).stdout + "```")


say(f"\n## {SLICER}: {STEP}\n")
OUT.mkdir(parents=True, exist_ok=True)
globals()[f"step_{STEP}"]()
