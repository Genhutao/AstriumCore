"""Download server-compatible gameplay candidates from Modrinth; never execute jars here."""
import hashlib,json,sys,time,zipfile,urllib.request,urllib.parse,urllib.error,re,shutil
from pathlib import Path
from collections import deque

base=Path(__file__).resolve().parents[2]/'build/heavy-pack'
base.mkdir(exist_ok=True,parents=True)
mc='1.21.11'
loader='fabric'
def get(url,cap):
    import os,subprocess
    if os.name=='nt':
        if urllib.parse.urlparse(url).hostname not in ('api.modrinth.com','cdn.modrinth.com') or not url.startswith('https://'):
            raise ValueError('unexpected source')
        curl=Path(os.environ['SystemRoot'])/'System32'/'curl.exe'
        result=subprocess.run([str(curl),'-q','--silent','--show-error','--fail','--globoff','--retry','2','--max-time','150','--max-filesize',str(cap),'-A','Genhutao/AstriumCore-test/1.0 (github.com/Genhutao/AstriumCore)',url],capture_output=True)
        if result.returncode or len(result.stdout)>cap:raise IOError(result.stderr[:240])
        return result.stdout
    for n in range(4):
        try:
            req=urllib.request.Request(url,headers={'User-Agent':'Genhutao/AstriumCore-test/1.0 (github.com/Genhutao/AstriumCore)'})
            with urllib.request.urlopen(req,timeout=35) as resp:
                if urllib.parse.urlparse(resp.url).hostname not in ('api.modrinth.com','cdn.modrinth.com'): raise ValueError('unexpected source')
                raw=resp.read(cap+1)
                if len(raw)>cap: raise ValueError('size cap')
                return raw
        except (TimeoutError,urllib.error.URLError) as e:
            if n==3 or getattr(e,'code',None) in (400,403,404): raise
            time.sleep(2**n)
def api(path,**params):
    url='https://api.modrinth.com/v2/'+path+'?'+urllib.parse.urlencode(params)
    file=base/(hashlib.sha256(url.encode()).hexdigest()+'.json')
    if not file.exists():
        raw=get(url,16<<20); json.loads(raw);file.write_bytes(raw);time.sleep(.3)
    return json.loads(file.read_bytes())
def search():
    cats=['adventure','magic','technology','worldgen','mobs','equipment','food','transportation','decoration','game-mechanics']
    seen={}
    for offset in range(0,500,100):
        data=api('search',facets=json.dumps([['project_type:mod'],['versions:'+mc],['categories:'+loader],['server_side:required','server_side:optional'],['categories:'+c for c in cats],['categories!=library']]),limit=100,offset=offset,index='downloads')
        for h in data['hits']:
            if not set(h['categories']) & {'library','optimization','utility','storage' }:
                seen[h['slug']]=[h['project_id'],h['title'],h['description'],h['categories']]
        if offset+100>=data['total_hits']:break
    (base/'catalog.json').write_text(json.dumps(seen,indent=1,ensure_ascii=False),encoding='utf-8')
    print(len(seen),'projects',flush=True);print(' '.join(seen),flush=True)

def select(pr,vid):
    if not re.fullmatch('[a-zA-Z0-9_-]+',pr):raise ValueError(pr)
    if vid:
        if not re.fullmatch('[a-zA-Z0-9_-]+',vid):raise ValueError(vid)
        choices=[api('version/'+vid)]
    else: choices=api('project/'+pr+'/version',loaders=json.dumps([loader]),game_versions=json.dumps([mc]))
    choices=[v for v in choices if mc in v['game_versions'] and loader in v['loaders'] and v['files']]
    if not choices: raise ValueError('no matching release')
    v=next((x for x in choices if x['version_type']=='release'),choices[0]); f=next((x for x in v['files'] if x['primary']),v['files'][0]);return v,f

def fetch():
    catalog=json.loads((base/'catalog.json').read_text(encoding='utf8'))
    queue=deque((catalog[s][0],None,s,True) for s in (base/'selected.txt').read_text().split());rows={}; failures=[]
    dest=base/'jars';dest.mkdir(exist_ok=True)
    used=0
    while queue:
        pr,vid,slug,root=queue.popleft()
        if pr in rows:
            if vid and rows[pr]['version']!=vid:failures.append([pr,slug,'version conflict '+vid])
            continue
        try:
            v,f=select(pr,vid); url=f['url']; name=f['filename']; sha=f['hashes']['sha512']
            if not url.startswith('https://cdn.modrinth.com/data/') or not re.fullmatch(r'[A-Za-z0-9.+_ ()\[\]-]+\.jar',name) or v['project_id']!=pr: raise ValueError('source or filename')
            path=dest/(pr+'-'+name)
            if used+f['size']>3*1024**3 or shutil.disk_usage(base).free<2*1024**3: raise ValueError('disk budget')
            raw=path.read_bytes() if path.exists() else get(url,192<<20)
            if len(raw)!=f['size'] or hashlib.sha512(raw).hexdigest()!=sha:raise ValueError('SHA512 mismatch')
            if not path.exists():path.write_bytes(raw)
            with zipfile.ZipFile(path) as z:
                meta=z.getinfo('fabric.mod.json'); assert meta.file_size < 2**20
                m=json.loads(z.read(meta).decode('utf-8-sig')); assert m.get('environment')!='client'
                classes=sum(s.endswith('.class') for s in z.namelist()); data=sum(s.startswith('data/') for s in z.namelist())
            deps=[]
            for dep in v['dependencies']:
                if dep['dependency_type']!='required': continue
                p=dep.get('project_id');ver=dep.get('version_id')
                if not p and ver:p=api('version/'+ver)['project_id']
                if not p:failures.append([pr,slug,'unresolved dependency']);continue
                deps.append(p);queue.append((p,ver,p,False))
            used+=len(raw);rows[pr]=dict(slug=slug,root=root,version=v['id'],url=url,sha512=sha,file=path.name,bytes=len(raw),classes=classes,data=data,mod=m['id'],depends=m.get('depends',{}),deps=deps)
            print(slug,m['id'],len(raw),classes,data,flush=True)
        except Exception as e:
            failures.append([pr,slug,str(e)]);print('FAIL',slug,repr(e),flush=True)
        (base/'manifest.json').write_text(json.dumps(dict(rows=rows,failures=failures),indent=2))
    print('root',sum(r['root'] for r in rows.values()),'total',len(rows),'errors',len(failures),'bytes',used)
def replay():
    """Restore only the screened jars from their pinned official release IDs."""
    pinned=json.loads((Path(__file__).resolve().parents[2]/'docs/audits/heavy-pack-manifest.json').read_bytes())['artifacts']
    dest=base/'jars';dest.mkdir(exist_ok=True)
    for pr,m in pinned.items():
        v,f=select(pr,m['version'])
        if (v['project_id']!=pr or v['id']!=m['version'] or f['url']!=m['url'] or
                not f['url'].startswith('https://cdn.modrinth.com/data/'+pr+'/') or
                f['hashes']['sha512']!=m['sha512'] or m['file']!=pr+'-'+f['filename'] or
                not re.fullmatch(r'[A-Za-z0-9.+_ ()\[\]-]+\.jar',m['file'])):
            raise ValueError('release metadata mismatch: '+pr)
        path=dest/m['file']
        raw=path.read_bytes() if path.exists() else get(m['url'],192<<20)
        if len(raw)!=m['bytes'] or hashlib.sha512(raw).hexdigest()!=m['sha512']:
            raise ValueError('file mismatch: '+pr)
        if not path.exists():path.write_bytes(raw)
    (base/'screened.json').write_text(json.dumps(dict(rows=pinned),indent=2))
    print('Verified pinned jars:',len(pinned))

if __name__=='__main__':
    if sys.argv[1:] == ['replay']:replay()
    elif sys.argv[1:] == ['fetch']:fetch()
    else:search()
