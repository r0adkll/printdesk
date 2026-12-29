import zipfile,json,sys,hashlib,re,os
import xml.etree.ElementTree as ET
def inspect(p, verbose=True):
    z=zipfile.ZipFile(p); names=z.namelist()
    out={'file':os.path.basename(p)}
    ps=json.loads(z.read('Metadata/project_settings.config')) if 'Metadata/project_settings.config' in names else {}
    for k in ('printer_settings_id','print_settings_id','filament_settings_id','filament_colour','filament_type','curr_bed_type','version'):
        out[k]=ps.get(k)
    out['different_settings_to_system']=ps.get('different_settings_to_system')
    out['inherits_group']=ps.get('inherits_group')
    # mesh hashes
    meshes={}
    for n in names:
        if n.endswith('.model'):
            meshes[n]=(hashlib.md5(z.read(n)).hexdigest()[:8], z.getinfo(n).file_size)
    out['meshes']=meshes
    ms=z.read('Metadata/model_settings.config').decode() if 'Metadata/model_settings.config' in names else ''
    objs=[];plates=[]
    if ms:
        r=ET.fromstring(ms)
        for o in r.findall('object'):
            md={m.get('key'):m.get('value') for m in o.findall('metadata') if m.get('key')}
            parts=[]
            for pt in o.findall('part'):
                pm={m.get('key'):m.get('value') for m in pt.findall('metadata') if m.get('key')}
                parts.append({'name':pm.get('name'),'subtype':pt.get('subtype'),'extruder':pm.get('extruder'),
                              'over':{k:v for k,v in pm.items() if k not in ('name','matrix','source_file','source_object_id','source_volume_id','source_offset_x','source_offset_y','source_offset_z','extruder','mesh_shared')}})
            objs.append({'id':o.get('id'),'name':md.get('name'),'extruder':md.get('extruder'),
                         'over':{k:v for k,v in md.items() if k not in('name','extruder')},'parts':parts})
        for pl in r.findall('plate'):
            md={m.get('key'):m.get('value') for m in pl.findall('metadata') if m.get('key')}
            inst=[]
            for mi in pl.findall('model_instance'):
                d={m.get('key'):m.get('value') for m in mi.findall('metadata')}
                inst.append(d.get('object_id'))
            plates.append({'id':md.get('plater_id'),'name':md.get('plater_name'),'objects':inst,
                           'other':{k:v for k,v in md.items() if k not in('plater_id','plater_name','thumbnail_file','thumbnail_no_light_file','top_file','pick_file','pattern_bbox_file','gcode_file')}})
    out['objects']=objs; out['plates']=plates
    out['has_gcode']=[n for n in names if n.endswith('.gcode')]
    return out
if __name__=='__main__':
    for p in sys.argv[1:]:
        o=inspect(p)
        print('=====',o['file'])
        print(' printer:',o['printer_settings_id'],'| process:',o['print_settings_id'],'| bed:',o['curr_bed_type'],'| ver:',o['version'])
        print(' filaments:',list(zip(o['filament_settings_id'] or [],o['filament_colour'] or [])))
        print(' diff_to_system:',o['different_settings_to_system'])
        print(' meshes:',o['meshes'])
        id2={ob['id']:ob for ob in o['objects']}
        for pl in o['plates']:
            print(f"  plate {pl['id']} {pl['name']!r} {pl['other']}")
            for oid in pl['objects']:
                ob=id2.get(oid)
                if not ob: print('     ?',oid); continue
                print(f"     obj {ob['name']!r} ext={ob['extruder']} over={ob['over']}")
                for pt in ob['parts']:
                    if len(ob['parts'])>1 or pt['over'] or pt['extruder']:
                        print(f"        part {pt['name']!r} {pt['subtype']} ext={pt['extruder']} over={pt['over']}")
        placed={oid for pl in o['plates'] for oid in pl['objects']}
        un=[ob['name'] for ob in o['objects'] if ob['id'] not in placed]
        if un: print('  off-plate:',un)
        if o['has_gcode']: print('  gcode:',o['has_gcode'])
