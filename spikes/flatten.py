"""Flatten a Bambu Studio preset (user or system) into a full JSON the CLI accepts."""
import json,os,sys,glob
SYS='/Applications/BambuStudio.app/Contents/Resources/profiles/BBL'
UROOT=os.path.expanduser('~/Library/Application Support/BambuStudio/user')
UDIR=[d for d in glob.glob(UROOT+'/*/') if not d.rstrip('/').endswith('default')][0]
def find(kind,name):
    for p in (f'{UDIR}{kind}/{name}.json', f'{UDIR}{kind}/base/{name}.json', f'{SYS}/{kind}/{name}.json'):
        if os.path.exists(p): return p
    raise FileNotFoundError(f'{kind}: {name}')
def load(kind,name,chain):
    p=find(kind,name); j=json.load(open(p)); chain.append((name,'user' if p.startswith(UDIR) else 'system'))
    out={}
    if j.get('inherits'): out.update(load(kind,j['inherits'],chain))
    for inc in j.get('include',[]) or []:
        out.update(load(kind,inc,chain))
    for k,v in j.items():
        if k=='include': continue
        if isinstance(v,list) and 'nil' in v and isinstance(out.get(k),list):
            par=out[k]; v=[(par[i] if i<len(par) else par[-1]) if x=='nil' else x for i,x in enumerate(v)]
        out[k]=v
    return out
def flatten(kind,name,outdir):
    chain=[]; j=load(kind,name,chain)
    j['type']=kind; j['name']=name; j['from']='User' if chain[0][1]=='user' else 'system'
    j.pop('instantiation',None)
    path=os.path.join(outdir,f'{kind}__{name.replace("/","_")}.json')
    json.dump(j,open(path,'w'),indent=1)
    return path,chain,len(j)
if __name__=='__main__':
    outdir=sys.argv[1]; os.makedirs(outdir,exist_ok=True)
    for spec in sys.argv[2:]:
        kind,name=spec.split(':',1)
        p,chain,n=flatten(kind,name,outdir)
        print(f'{kind}: {n} keys <- {" <- ".join(f"{a}[{b}]" for a,b in chain)}')
