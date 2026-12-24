#!/usr/bin/env python3
"""构建期导出：block → BlockItem 全量映射 + 24 铜类物品（round 101/102）。

权威来源 = Paper/Mojang 1.21.11 NMS 注册表，经两个探针导出（不手写猜测）：
  - `BlockItemProbe.java`：遍历 BuiltInRegistries.ITEM 的 BlockItem 建立 block→item
    反查，再遍历 BuiltInRegistries.BLOCK 全部 1166 个方块；没有 BlockItem 的方块输出
    `air`（与真实 Block.asItem() = Item.byBlock(block) 回落 Items.AIR 一致）；
  - `CopperItemsProbe.java`（round 102）：导出 3 个 WeatheringCopperItems holder
    （Items.COPPER_BARS/COPPER_CHAIN/COPPER_LANTERN）的 8 个 record 组件顺序与物品名
    （24 个铜类物品不是 Items 字段，是 holder 的 record 组件）。

输出 TSV（入库作为生成输入）：
  - `tools/codegen/gen-block-items/block_items.tsv`：
        # version=1.21.11 blocks=1166 blockitems=1025 air=141
        blockRegistryPath \t itemRegistryPath
  - `tools/codegen/gen-block-items/copper_items.tsv`：
        # version=1.21.11 holders=3 items=24
        holderField \t index \t componentName \t itemRegistryPath

用法：
  python -B -X utf8 tools/codegen/lootgen/export_block_items.py
  python -B -X utf8 tools/codegen/lootgen/export_block_items.py --check
"""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(HERE))
import export_placement_rules as placement  # noqa: E402

PROBE_SRC = HERE / 'probe' / 'BlockItemProbe.java'
COPPER_PROBE_SRC = HERE / 'probe' / 'CopperItemsProbe.java'
DEFAULT_OUT = ROOT / 'tools/codegen/gen-block-items/block_items.tsv'
DEFAULT_COPPER_OUT = ROOT / 'tools/codegen/gen-block-items/copper_items.tsv'
SERVER_CANDIDATES = [
    ROOT / '_testserver/versions/1.21.11/paper-1.21.11.jar',
    Path('J:/MC-chajian/_testserver/versions/1.21.11/paper-1.21.11.jar'),
]
LIB_CANDIDATES = [
    ROOT / '_testserver/libraries',
    Path('J:/MC-chajian/_testserver/libraries'),
]
JDK_BIN_CANDIDATES = [Path('F:/JDK21/jdk-21.0.3+9/bin')]


def first_file(cands):
    for p in cands:
        if Path(p).is_file():
            return str(p)
    return None


def first_dir(cands):
    for p in cands:
        if Path(p).is_dir():
            return str(p)
    return None


def find_tool(name: str) -> str:
    env = os.environ.get(name.upper())
    if env and Path(env).is_file():
        return env
    which = shutil.which(name)
    if which:
        return which
    for d in JDK_BIN_CANDIDATES:
        p = d / (name + ('.exe' if os.name == 'nt' else ''))
        if p.is_file():
            return str(p)
    raise SystemExit(f'{name} not found (set {name.upper()} or put JDK 21 on PATH)')


def run_probe(server_jar: str, libraries: str, probe_src: Path, main_class: str,
              out_name: str, prefix: str) -> str:
    if not probe_src.is_file():
        raise SystemExit(f'missing probe source: {probe_src}')
    work = tempfile.mkdtemp(prefix=prefix)
    try:
        cp = placement.build_classpath(server_jar, libraries, work)
        javac = find_tool('javac')
        java = find_tool('java')
        p = subprocess.run(
            [javac, '-proc:none', '-J-Duser.language=en', '-J-Duser.country=US',
             '-encoding', 'UTF-8', '-cp', cp, '-d', work, str(probe_src)],
            cwd=ROOT, capture_output=True, text=True, encoding='utf-8', errors='replace')
        if p.returncode != 0:
            raise SystemExit('probe compile failed:\n' + (p.stderr or '')[-3000:])
        out = os.path.join(work, out_name)
        p = subprocess.run([java, '-Duser.language=en', '-cp', cp, main_class, out],
                           cwd=ROOT, capture_output=True, text=True,
                           encoding='utf-8', errors='replace', timeout=300)
        if p.returncode != 0:
            raise SystemExit('probe run failed:\n' + (p.stdout or '')[-1500:] + '\n'
                             + (p.stderr or '')[-3000:])
        return Path(out).read_text(encoding='utf-8')
    finally:
        shutil.rmtree(work, ignore_errors=True)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--server-jar', default=None)
    ap.add_argument('--libraries', default=None)
    ap.add_argument('--out', default=str(DEFAULT_OUT))
    ap.add_argument('--copper-out', default=str(DEFAULT_COPPER_OUT))
    ap.add_argument('--check', action='store_true', help='只与现有 TSV 比对，不写文件')
    args = ap.parse_args()
    server = args.server_jar or first_file(SERVER_CANDIDATES)
    libs = args.libraries or first_dir(LIB_CANDIDATES)
    if not server or not libs:
        raise SystemExit('Paper server jar / libraries not found; pass --server-jar / --libraries')
    text = run_probe(server, libs, PROBE_SRC, 'BlockItemProbe', 'block_items.tsv',
                     'mcchajian-blockitems-')
    copper = run_probe(server, libs, COPPER_PROBE_SRC, 'CopperItemsProbe', 'copper_items.tsv',
                       'mcchajian-copperitems-')
    out = Path(args.out)
    cout = Path(args.copper_out)
    if args.check:
        ok = out.is_file() and out.read_text(encoding='utf-8') == text
        ok2 = cout.is_file() and cout.read_text(encoding='utf-8') == copper
        print('CHECK:', 'OK' if (ok and ok2) else 'STALE',
              '(block_items=%s copper_items=%s)' % ('OK' if ok else 'STALE',
                                                    'OK' if ok2 else 'STALE'))
        return 0 if (ok and ok2) else 1
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(text, encoding='utf-8', newline='\n')
    cout.parent.mkdir(parents=True, exist_ok=True)
    cout.write_text(copper, encoding='utf-8', newline='\n')
    lines = [l for l in text.splitlines() if l and not l.startswith('#')]
    clines = [l for l in copper.splitlines() if l and not l.startswith('#')]
    print(f'[export-block-items] {len(lines)} blocks -> {out}')
    print(f'[export-block-items] {len(clines)} copper components -> {cout}')
    return 0


if __name__ == '__main__':
    sys.exit(main())
