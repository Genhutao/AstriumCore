from pathlib import Path
import hashlib,json,os,shutil,tempfile,re,subprocess,sys
from limited_host import LimitedHost
ROOT=Path(__file__).resolve().parents[2]
base=ROOT/'build/heavy-pack'
# 位置参数保持原用法：<shadow-classes> <host> [--pinned]；新增可选：
#   --named-shadow <dir>         设置 MCCHAJIAN_SHADOW_DIR（旧 named 树，供样例/纯库）
#   --intermediary-shadow <dir>  设置 MCCHAJIAN_SHADOW_DIR_INTERMEDIARY（新 Fabric 树）
# 若第一个位置参数本身就是 classes-real-intermediary，则自动把
# MCCHAJIAN_SHADOW_CLASSES 与 MCCHAJIAN_SHADOW_DIR_INTERMEDIARY 都指向它，named 仍用环境或默认旧树。
_raw=list(sys.argv[1:])
_PINNED='--pinned' in _raw
def _opt(name):
    if name in _raw:
        i=_raw.index(name)
        if i+1>=len(_raw): raise SystemExit(f'{name} needs a value')
        v=_raw[i+1]; del _raw[i:i+2]; return v
    return None
_named_shadow=_opt('--named-shadow')
_inter_shadow=_opt('--intermediary-shadow')
_single=_opt('--only')  # one verified root closure, or the combined pack ('large')
_classes=_opt('--classes')
_require_roots='--require-roots' in _raw
if _require_roots: _raw.remove('--require-roots')
_INIT_STUBS='--init-stubs' in _raw or os.environ.get('ASTRIUM_INIT_STUBS')=='1'
if '--init-stubs' in _raw: _raw.remove('--init-stubs')
if _PINNED and '--pinned' in _raw: _raw.remove('--pinned')
if _require_roots and _INIT_STUBS: raise SystemExit('--require-roots requires strict mode (no init stubs)')
if len(_raw)!=2: raise SystemExit('usage: screen_heavy.py <shadow-classes> <host> [--pinned] [--named-shadow DIR] [--intermediary-shadow DIR] [--only SLUG|large] [--classes DIR] [--require-roots]')
_shadow_arg, _host_arg = _raw[0], _raw[1]
rows=json.loads((base/('screened.json' if _PINNED else 'manifest.json')).read_text())['rows']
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
    if _single:
        if _single != 'large':
            tests = {rows[k]['slug']: [k] for k in roots if rows[k]['slug'] == _single}
            if not tests:
                raise SystemExit('unknown root slug: ' + _single)
        else:
            tests = {'large': roots}
    classes = Path(_classes).resolve(strict=True) if _classes else ROOT/'java/rt/build/classes'
    stage=Path(tempfile.mkdtemp(dir=base,prefix='screen-'));print(stage,flush=True)
    unsuccessful = []
    for slug,keys in tests.items():
        wd=stage/slug; mods=wd/'mods';mods.mkdir(parents=True)
        for k in closure(keys):
            m=rows[k]; src=base/'jars'/m['file']
            if hashlib.sha512(src.read_bytes()).hexdigest()!=m['sha512']:raise ValueError(src)
            shutil.copy2(src,mods/src.name)
        (wd/'tools/codegen').mkdir(parents=True)
        # 真实 Fabric 模组/模块引用 Minecraft 自带的运行时库（DFU / Mojang logging / authlib），
        # 它们不在仓库 deps-cp.txt（Paper API 开发依赖）里，但真实服务端 classpath 一定有。
        # 宿主从 cwd 的 tools/codegen/deps-cp.txt 追加 classpath：这里在 staging 副本后追加本地
        # _testserver/libraries 中对应 jar（只读发现；缺失则不追加，不伪造）。
        deps = (ROOT/'tools/codegen/deps-cp.txt').read_text(encoding='utf-8').strip().strip('"')
        lib_root = Path(os.environ.get('ASTRIUM_MC_LIBRARIES', 'J:/MC-chajian/_testserver/libraries'))
        extra = []
        # Real Fabric/Paper server runtime libraries (not just MC's own): netty for
        # networking, guava/gson/fastutil/slf4j/brigadier for mod+DFU code.  Read-only
        # discovery from _testserver/libraries; missing groups are skipped.
        for group in ('com/mojang/datafixerupper', 'com/mojang/logging', 'com/mojang/authlib',
                      'com/mojang/brigadier', 'io/netty', 'com/google/guava',
                      'com/google/code/gson', 'org/slf4j', 'it/unimi/dsi/fastutil'):
            extra.extend(sorted(str(p) for p in (lib_root/group).glob('**/*.jar')))
        if extra:
            deps = deps + ';' + ';'.join(extra)
        (wd/'tools/codegen/deps-cp.txt').write_text(deps, encoding='utf-8')
        env={k:v for k,v in os.environ.items() if k.upper() in ('SYSTEMROOT','PATH','JAVA_HOME','WINDIR','COMSPEC','PATHEXT','NUMBER_OF_PROCESSORS','PROCESSOR_ARCHITECTURE','_JAVA_OPTIONS','JAVA_TOOL_OPTIONS')}
        named = _named_shadow or os.environ.get('ASTRIUM_NAMED_SHADOW_DIR')
        inter = _inter_shadow or os.environ.get('ASTRIUM_INTERMEDIARY_SHADOW_DIR')
        if not inter and Path(_shadow_arg).name == 'classes-real-intermediary':
            inter = _shadow_arg
        env.update(ASTRIUM_LITE='1',MCCHAJIAN_SHADOW_CLASSES=str(Path(_shadow_arg).resolve(strict=True)),TEMP=str(wd),TMP=str(wd),USERPROFILE=str(wd),APPDATA=str(wd),LOCALAPPDATA=str(wd))
        if named:
            env['MCCHAJIAN_SHADOW_DIR']=str(Path(named).resolve(strict=True))
        if inter:
            env['MCCHAJIAN_SHADOW_DIR_INTERMEDIARY']=str(Path(inter).resolve(strict=True))
        if _INIT_STUBS:
            env['MCCHAJIAN_COMPAT_INITSTUBS']='1'
        cmd=[str(Path(_host_arg).resolve(strict=True)),'40','--fast','--no-probe','--classes',str(classes)+';'+str(ROOT/'java/demo/build/classes'),'--mods',str(mods),'--mc-version','1.21.11']
        with (wd/'screen.log').open('wb') as log, LimitedHost(cmd,cwd=wd,env=env,stdout=log,stderr=subprocess.STDOUT,memory=1024,cores=4) as p:
            # 第 155 轮（round 112）：4 核/1GiB 限速 + 并发 heavy 时 host 启动可 >120s；
            # 准备超时放宽到 300s（属探针抗负载瞬态，不改变判定标准）。
            p.wait(timeout=300)
        text=(wd/'screen.log').read_text(encoding='utf8',errors='replace'); summary=re.findall(r'\[mod\] summary[^\r\n]+',text)
        print(slug,len(keys),len(closure(keys)),p.returncode,p.peak//1048576,summary, 'G1-OK' in text,flush=True)
        if p.returncode != 0 or not summary or 'G1-OK' not in text: raise RuntimeError(text[-550:])
        # A mod can complete one entrypoint and fail a later one. Never count that as success.
        initialized = set(re.findall(r'^\[mod\] init id=(\S+)', text, re.M))
        failed = set(re.findall(r'^\[mod\] FAILED id=(\S+)', text, re.M))
        ok = [rows[k]['slug'] for k in keys if rows[k]['mod'] in (initialized - failed)]
        missing = [rows[k]['slug'] for k in keys if rows[k]['slug'] not in ok]
        print('diagnostic' if _INIT_STUBS else 'strict', f'root-init={len(ok)}/{len(keys)}',
              'ok=', ok, 'failed-or-missing=', missing, flush=True)
        unsuccessful.extend(missing)
    if _require_roots and unsuccessful:
        raise SystemExit('strict root initialization incomplete: ' + ', '.join(sorted(set(unsuccessful))))
if __name__=='__main__':prepare()
