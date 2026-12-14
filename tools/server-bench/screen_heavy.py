from pathlib import Path
import hashlib,json,os,shutil,tempfile,re,subprocess,sys
from limited_host import LimitedHost
ROOT=Path(__file__).resolve().parents[2]
base=ROOT/'build/heavy-pack'
rows=json.loads((base/('screened.json' if '--pinned' in sys.argv else 'manifest.json')).read_text())['rows']
by_mod={m['mod']:k for k,m in rows.items()}
def closure(keys):
    todo=list(keys); seen=set(); ids=set()
    while todo:
        k=todo.pop()
        if k in seen: continue
        if k not in rows or rows[k]['mod'] in ids: raise ValueError(k)
        seen.add(k);ids.add(rows[k]['mod']);todo.extend(rows[k]['deps'])
        # Modrinth 依赖项有时缺失；合并 jar 内声明的必需依赖。版本仍由宿主校验。
        for dep in rows[k]['depends']:
            required = 'fabric-api' if dep == 'fabric' else dep
            if required in by_mod and by_mod[required] != k:
                todo.append(by_mod[required])
    return sorted(seen)
def prepare():
    roots=[]
    for k,m in sorted(rows.items(),key=lambda kv:-kv[1]['classes']):
        if not m['root'] or m['classes']<200:continue
        try:closure(roots+[k])
        except ValueError:continue
        roots.append(k)
    print('>=200 Java class candidates:',len(roots),[rows[k]['slug'] for k in roots])
    tests={slug:[k] for k in roots for slug in [rows[k]['slug']] if slug in ('roguelikedungeons','big-globe','biomes-o-plenty','cc-tweaked','farmers-delight-refabricated')}
    tests['large']=roots
    stage=Path(tempfile.mkdtemp(dir=base,prefix='screen-'));print(stage,flush=True)
    for slug,keys in tests.items():
        wd=stage/slug; mods=wd/'mods';mods.mkdir(parents=True)
        for k in closure(keys):
            m=rows[k]; src=base/'jars'/m['file']
            if hashlib.sha512(src.read_bytes()).hexdigest()!=m['sha512']:raise ValueError(src)
            shutil.copy2(src,mods/src.name)
        (wd/'tools/codegen').mkdir(parents=True)
        shutil.copy2(ROOT/'tools/codegen/deps-cp.txt',wd/'tools/codegen')
        env={k:v for k,v in os.environ.items() if k.upper() in ('SYSTEMROOT','PATH','JAVA_HOME','WINDIR','COMSPEC','PATHEXT','NUMBER_OF_PROCESSORS','PROCESSOR_ARCHITECTURE')}
        env.update(ASTRIUM_LITE='1',MCCHAJIAN_SHADOW_CLASSES=str(Path(sys.argv[1]).resolve(strict=True)),TEMP=str(wd),TMP=str(wd),USERPROFILE=str(wd),APPDATA=str(wd),LOCALAPPDATA=str(wd))
        cmd=[str(Path(sys.argv[2]).resolve(strict=True)),'40','--fast','--no-probe','--classes',str(ROOT/'java/rt/build/classes')+';'+str(ROOT/'java/demo/build/classes'),'--mods',str(mods),'--mc-version','1.21.11']
        with (wd/'screen.log').open('wb') as log, LimitedHost(cmd,cwd=wd,env=env,stdout=log,stderr=subprocess.STDOUT,memory=1024,cores=4) as p:
            p.wait(timeout=120)
        text=(wd/'screen.log').read_text(encoding='utf8',errors='replace'); summary=re.findall(r'\[mod\] summary[^\r\n]+',text)
        print(slug,len(keys),len(closure(keys)),p.returncode,p.peak//1048576,summary, 'G1-OK' in text,flush=True)
        if not summary and 'G1-OK' not in text:raise RuntimeError(text[-550:])
if __name__=='__main__':prepare()
