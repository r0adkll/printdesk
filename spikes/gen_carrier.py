"""Experiment: build a settings document from flattened presets alone and put it in a stripped file."""
import json, sys, zipfile
src, out, machine, process, mode = sys.argv[1:6]
filaments = sys.argv[6:]
z = zipfile.ZipFile(src)
orig = json.loads(z.read('Metadata/project_settings.config'))
m = json.load(open(machine)); p = json.load(open(process)); fs = [json.load(open(f)) for f in filaments]
ident = {'type', 'name', 'from', 'inherits', 'version', 'setting_id', 'instantiation'}
c = {}
for d in (m, p):
    c.update({k: v for k, v in d.items() if k not in ident})
n = len(fs)
if mode == 'concat':
    keys = set().union(*[set(f) for f in fs]) - ident
    for k in keys:
        vals = [f.get(k) for f in fs]
        if all(isinstance(v, list) for v in vals):
            c[k] = [x for v in vals for x in v]
        elif k == 'filament_id':
            pass
        else:
            c[k] = vals[0]
if mode == 'concat':
    c['filament_self_index'] = [str(i + 1) for i, f in enumerate(fs) for _ in f['filament_extruder_variant']]
c['filament_ids'] = [f.get('filament_id', '') for f in fs]
c['filament_settings_id'] = [f['name'] for f in fs]
c['printer_settings_id'] = m['name']; c['print_settings_id'] = p['name']
c['filament_colour'] = orig['filament_colour'][:n]
c['flush_volumes_matrix'] = orig['flush_volumes_matrix']; c['flush_multiplier'] = orig['flush_multiplier']
c['wipe_tower_x'] = orig['wipe_tower_x']; c['wipe_tower_y'] = orig['wipe_tower_y']
c['curr_bed_type'] = orig['curr_bed_type']
c['from'] = 'project'; c['name'] = 'project_settings'; c['version'] = orig.get('version', '02.09.02.00')
skip = lambda n_: n_ == 'Metadata/slice_info.config' or n_.endswith('.gcode') or n_.endswith('.md5')
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as o:
    for i in z.infolist():
        if skip(i.filename): continue
        data = json.dumps(c, indent=4).encode() if i.filename == 'Metadata/project_settings.config' else zipfile.ZipFile(src).read(i.filename)
        o.writestr(i.filename, data)
print(out, len(c), 'keys')
