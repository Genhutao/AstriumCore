"""Independent acceptance for InventoryBridge.smithingTrimPayload (task-224).

Expectations come from the ORIGINAL 1.21.11 data pack (trim_material/, trim_pattern/)
and the shipped native wire tables in native/src/net/tags_data.cpp — never from the
implementation under test.

Usage (repo root):
  python3 tools/server-bench/smithing_trim_probe.py
"""
from __future__ import annotations

import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DATA = Path('J:/MC-chajian/build/tmp/decompiled/data/minecraft')
JAVA = r'F:\JDK21\jdk-21.0.3+9\bin\java.exe'
SCRATCH = ROOT / 'build/smithing-trim-probe/java'


def wire_table(tags: str, name: str) -> list[str]:
    m = re.search(re.escape(name) + r'\[\]\s*=\s*\{(.*?)\n\};', tags, re.S)
    if not m:
        raise AssertionError('missing wire table ' + name)
    return [x.split(':', 1)[1] for x in re.findall(r'"(minecraft:[^"]+)"', m.group(1))]


PROBE = r'''
import com.mcchajian.rt.inventory.InventoryBridge;
import com.mcchajian.rt.inventory.Nbt;
import com.mcchajian.rt.inventory.Nbt.CompoundTag;
import com.mcchajian.rt.inventory.Nbt.IntTag;
import com.mcchajian.rt.inventory.Nbt.StringTag;
import com.mcchajian.rt.inventory.Nbt.Tag;

public class TrimProbe {
    static int failures = 0;

    /** Item stack disk NBT: TAG_COMPOUND + UTF "" + compound payload. */
    static byte[] namedRoot(CompoundTag body) {
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
            out.writeByte(Nbt.TAG_COMPOUND);
            out.writeUTF("");
            body.writePayload(out);
            out.flush();
            return bytes.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void check(String what, boolean ok, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + (detail.isEmpty() ? "" : " (" + detail + ")"));
        if (!ok) failures++;
    }

    static String str(CompoundTag c, String n) {
        Tag t = c.get(n);
        return t instanceof StringTag s ? s.value() : null;
    }

    public static void main(String[] args) {
        int mats = InventoryBridge.smithingTrimMaterialCount();
        int pats = InventoryBridge.smithingTrimPatternCount();
        check("counts 11 materials / 18 patterns", mats == 11 && pats == 18, mats + "/" + pats);

        // (a) the full material x pattern grid is accepted on a real armour base
        int ok = 0, refused = 0;
        for (int m = 0; m < mats; m++) {
            for (int p = 0; p < pats; p++) {
                byte[] r = InventoryBridge.smithingTrimPayload("minecraft:iron_chestplate", null, m, p);
                if (r == null || r.length == 0) refused++; else ok++;
            }
        }
        check("full grid accepted", ok == mats * pats && refused == 0, "ok=" + ok + " refused=" + refused);

        // (b) same trim twice is a no-op (empty array), not a refusal
        byte[] first = InventoryBridge.smithingTrimPayload("minecraft:iron_chestplate", null, 5, 3);
        byte[] again = InventoryBridge.smithingTrimPayload("minecraft:iron_chestplate", first, 5, 3);
        check("same trim is a no-op", again != null && again.length == 0,
                again == null ? "null" : "len=" + again.length);

        // (c) a different trim replaces the component
        byte[] other = InventoryBridge.smithingTrimPayload("minecraft:iron_chestplate", first, 0, 0);
        check("different trim replaces", other != null && other.length > 0,
                other == null ? "null" : "len=" + other.length);

        // (d) bad indices are refused, never substituted
        check("out-of-range material refused",
                InventoryBridge.smithingTrimPayload("minecraft:iron_chestplate", null, mats, 0) == null, "");
        check("out-of-range pattern refused",
                InventoryBridge.smithingTrimPayload("minecraft:iron_chestplate", null, 0, pats) == null, "");
        check("negative material refused",
                InventoryBridge.smithingTrimPayload("minecraft:iron_chestplate", null, -1, 0) == null, "");

        // (e) non-trimmable bases are refused
        check("sword refused",
                InventoryBridge.smithingTrimPayload("minecraft:diamond_sword", null, 0, 0) == null, "");
        check("null base refused",
                InventoryBridge.smithingTrimPayload(null, null, 0, 0) == null, "");
        check("turtle helmet accepted",
                InventoryBridge.smithingTrimPayload("minecraft:turtle_helmet", null, 1, 1) != null, "");

        // (f) other components survive and the written ids are the requested ones
        CompoundTag comps = new CompoundTag();
        comps.putInt("minecraft:damage", 42);
        comps.put("minecraft:custom_name", new CompoundTag());
        // Item stack disk payloads are NAMED roots: TAG_COMPOUND + UTF "" + payload.
        byte[] before = namedRoot(new CompoundTag().put("components", comps));
        byte[] after = InventoryBridge.smithingTrimPayload("minecraft:diamond_chestplate", before, 3, 2);
        if (after == null) {
            check("preserve other components", false, "refused");
        } else {
            CompoundTag out = (CompoundTag) ((CompoundTag) Nbt.fromNamedBytes(after)).get("components");
            boolean damage = ((IntTag) out.get("minecraft:damage")).value() == 42;
            boolean name = out.get("minecraft:custom_name") != null;
            CompoundTag trim = (CompoundTag) out.get("minecraft:trim");
            check("preserve other components", damage && name, "damage=" + damage + " name=" + name);
            check("writes requested material/pattern",
                    "minecraft:emerald".equals(str(trim, "material"))
                            && "minecraft:dune".equals(str(trim, "pattern")),
                    str(trim, "material") + " " + str(trim, "pattern"));
        }

        // (g) a malformed payload is refused, not repaired
        check("malformed payload refused",
                InventoryBridge.smithingTrimPayload("minecraft:iron_chestplate",
                        new byte[] {1, 2, 3}, 0, 0) == null, "");

        System.out.println("RESULT: " + (failures == 0 ? "PASS" : "FAIL " + failures));
        if (failures != 0) System.exit(1);
    }
}
'''


def main() -> int:
    materials = sorted(p.stem for p in (DATA / 'trim_material').glob('*.json'))
    patterns = sorted(p.stem for p in (DATA / 'trim_pattern').glob('*.json'))
    print(f'original data pack: {len(materials)} materials, {len(patterns)} patterns')
    if not materials or not patterns:
        print('SKIP: original data pack not available at ' + str(DATA))
        return 2

    tags = (ROOT / 'native/src/net/tags_data.cpp').read_text(encoding='utf-8')
    if wire_table(tags, 'kCoreEntries2') != patterns:
        print('FAIL pattern wire table does not match the original data pack')
        return 1
    if wire_table(tags, 'kCoreEntries3') != materials:
        print('FAIL material wire table does not match the original data pack')
        return 1
    print('PASS wire tables match the original data pack (order included)')

    SCRATCH.mkdir(parents=True, exist_ok=True)
    src = SCRATCH / 'TrimProbe.java'
    src.write_text(PROBE, encoding='utf-8')
    deps_file = ROOT / 'build/lead-recipe/deps-cp.txt'
    deps = deps_file.read_text(encoding='utf8').strip() if deps_file.is_file() else ''
    cp = ';'.join([str(ROOT / 'java/rt/build/classes'), deps, str(SCRATCH)])
    c = subprocess.run(['javac', '-J-Duser.language=en', '-encoding', 'UTF-8', '--release', '21',
                        '-proc:none', '-cp', cp, '-d', str(SCRATCH), str(src)],
                       capture_output=True, text=True, errors='replace')
    if c.returncode != 0:
        print('javac failed:\n' + (c.stdout or '') + (c.stderr or ''))
        return 1
    r = subprocess.run([JAVA, '-Duser.language=en', '-Dfile.encoding=UTF-8', '-cp', cp, 'TrimProbe'],
                       capture_output=True, text=True, errors='replace')
    print((r.stdout or '') + (r.stderr or ''))
    return r.returncode


if __name__ == '__main__':
    sys.exit(main())
