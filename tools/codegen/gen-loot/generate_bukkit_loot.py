#!/usr/bin/env python3
"""Bind the Paper LootTables key metadata to the existing runtime's vanilla loot index."""
from __future__ import annotations

import argparse
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
SOURCE = ROOT / 'java/rt/src/org/bukkit/loot/LootTables.java'


def generate(api: Path) -> str:
    # Read only constant identifiers and resource locations, never table JSON content.
    dump = subprocess.run(['javap', '-J-Xmx128m', '-J-XX:ActiveProcessorCount=2',
                           '-J-XX:TieredStopAtLevel=1', '-classpath', str(api), '-c', '-p',
                           'org.bukkit.loot.LootTables'], text=True, stdout=subprocess.PIPE, check=True).stdout
    entries = re.findall(r'// String ([A-Z0-9_]+)\n[^\n]*\n[^\n]*// String ([a-z0-9_./-]+)\n', dump)
    names = re.findall(r'public static final org\.bukkit\.loot\.LootTables ([A-Z0-9_]+);', dump)
    if len(entries) != 224 or names != [name for name, _ in entries] or len(set(names)) != len(names):
        raise ValueError('Unexpected Paper 1.21.11 LootTables class layout')
    if len({key for _, key in entries}) != len(entries):
        raise ValueError('Duplicate loot table keys')
    with ZipFile(ROOT / 'java/rt/resources/vanilla-data.zip') as archive:
        absent = [key for _, key in entries if 'data/minecraft/loot_table/' + key + '.json' not in archive.NameToInfo]
        if absent:
            raise ValueError(f'Unresolved loot table resources: {absent}')
    bindings = ',\n'.join(f'    {name}("{key}")' for name, key in entries)
    return '''// Generated key metadata for protocol 774 by tools/codegen/gen-loot/generate_bukkit_loot.py.
package org.bukkit.loot;

import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;

public enum LootTables implements Keyed {
''' + bindings + ''';

    private final NamespacedKey key;
    LootTables(String path) { key = NamespacedKey.minecraft(path); }

    @Override public NamespacedKey getKey() { return key; }
    public LootTable getLootTable() { return Bukkit.getLootTable(key); }
}
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--api', type=Path, help='Paper 1.21.11 API jar')
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    if args.api is None:
        import os
        cp = (ROOT / 'tools/codegen/deps-cp.txt').read_text(encoding='utf-8-sig').strip().strip('"')
        args.api = next(Path(path) for path in cp.split(os.pathsep) if Path(path).name.startswith('paper-api-'))
    source = generate(args.api)
    if args.check:
        if SOURCE.read_text(encoding='utf8') != source:
            raise SystemExit('Generated LootTables.java differs')
    else:
        SOURCE.parent.mkdir(parents=True, exist_ok=True)
        SOURCE.write_text(source, encoding='utf8', newline='\n')
    print('Checked 224 Paper LootTables identifiers against the runtime loot index')


if __name__ == '__main__':
    main()
