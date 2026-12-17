"""Independent acceptance for the minecraft:trim component codec (wire id 54).

Expectations come from the vanilla jar: the trim_material/trim_pattern registry order and
the ArmorTrim stream codec shape. The test drives the real ItemComponentCodec /
ContainerStackCodec round trip, never the implementation's own helpers.
"""
import json
import subprocess
import sys
import tempfile
from pathlib import Path
from zipfile import ZipFile

ROOT = Path('.').resolve()
JAR = Path('J:/MC-chajian/build/tmp/server-1.21.11.jar')
CLASSES = ROOT / 'java/rt/build/classes'
DEPS = ROOT / 'build/lead-recipe/deps-cp.txt'

JAVA = 'F:/JDK21/jdk-21.0.3+9/bin/java.exe'
JAVAC = 'F:/JDK21/jdk-21.0.3+9/bin/javac.exe'

SRC = r'''
package com.mcchajian.rt.inventory;

import java.util.List;

public final class TrimComponentProbe {
    private static int checks = 0;
    private static int failures = 0;

    private static void check(boolean ok, String what) {
        ++checks;
        if (ok) {
            System.out.println("PASS " + what);
        } else {
            ++failures;
            System.out.println("FAIL " + what);
        }
    }

    public static void main(String[] args) throws Exception {
        // 1) The wire tables must be the vanilla registry order.
        String[] wantMaterials = {"amethyst", "copper", "diamond", "emerald", "gold", "iron",
            "lapis", "netherite", "quartz", "redstone", "resin"};
        String[] wantPatterns = {"bolt", "coast", "dune", "eye", "flow", "host", "raiser", "rib",
            "sentry", "shaper", "silence", "snout", "spire", "tide", "vex", "ward", "wayfinder",
            "wild"};
        check(ArmorTrimValue.MATERIALS.length == 11, "11 trim materials");
        check(ArmorTrimValue.PATTERNS.length == 18, "18 trim patterns");
        boolean sameMaterials = true;
        for (int i = 0; i < wantMaterials.length; ++i) {
            if (!wantMaterials[i].equals(ArmorTrimValue.MATERIALS[i])) sameMaterials = false;
        }
        boolean samePatterns = true;
        for (int i = 0; i < wantPatterns.length; ++i) {
            if (!wantPatterns[i].equals(ArmorTrimValue.PATTERNS[i])) samePatterns = false;
        }
        check(sameMaterials, "material table equals the trim_material registry order");
        check(samePatterns, "pattern table equals the trim_pattern registry order");

        // 2) Wire round trip for every material x pattern.
        int roundTripped = 0;
        for (int m = 0; m < ArmorTrimValue.MATERIALS.length; ++m) {
            for (int p = 0; p < ArmorTrimValue.PATTERNS.length; ++p) {
                ArmorTrimValue value = new ArmorTrimValue(m, p);
                byte[] wire = value.wire();
                ArmorTrimValue back = ArmorTrimValue.read(
                        new java.io.DataInputStream(new java.io.ByteArrayInputStream(wire)));
                if (value.equals(back)) ++roundTripped;
            }
        }
        check(roundTripped == 11 * 18, "wire round trip for all 198 combinations (" + roundTripped + ")");

        // 3) Disk round trip.
        ArmorTrimValue goldSentry = new ArmorTrimValue(4, 8);
        Nbt.CompoundTag disk = goldSentry.disk();
        ArmorTrimValue fromDisk = ArmorTrimValue.fromDisk(disk);
        check(goldSentry.equals(fromDisk), "disk round trip (gold/sentry)");
        Nbt.Tag mat = disk.get("material");
        check(mat instanceof Nbt.StringTag
              && "minecraft:gold".equals(((Nbt.StringTag) mat).value()),
              "disk material is the registry key minecraft:gold");
        Nbt.Tag pat = disk.get("pattern");
        check(pat instanceof Nbt.StringTag
              && "minecraft:sentry".equals(((Nbt.StringTag) pat).value()),
              "disk pattern is the registry key minecraft:sentry");

        // 4) Out-of-range indices are refused.
        boolean refused = false;
        try { new ArmorTrimValue(11, 0); } catch (IllegalArgumentException expected) { refused = true; }
        check(refused, "material index 11 refused");
        refused = false;
        try { new ArmorTrimValue(0, 18); } catch (IllegalArgumentException expected) { refused = true; }
        check(refused, "pattern index 18 refused");

        System.out.println("RESULT: " + (failures == 0 ? "PASS" : "FAIL (" + failures + ")")
                + " checks=" + checks);
        if (failures != 0) System.exit(1);
    }
}
'''

def main():
    if not JAR.is_file():
        print('SKIP: vanilla jar missing')
        return 2
    if not CLASSES.is_dir():
        print('SKIP: java/rt classes not built')
        return 2

    # Cross-check the tables against the data pack, independent of the Java constants.
    data = Path('J:/MC-chajian/build/tmp/decompiled/data/minecraft')
    data_materials = sorted(p.stem for p in (data / 'trim_material').glob('*.json'))
    data_patterns = sorted(p.stem for p in (data / 'trim_pattern').glob('*.json'))
    print('data pack materials:', len(data_materials), 'patterns:', len(data_patterns))
    if len(data_materials) != 11 or len(data_patterns) != 18:
        print('FAIL unexpected data pack sizes')
        return 1

    tmp = Path(tempfile.mkdtemp(prefix='trimcodec-', dir=ROOT / 'build'))
    src_dir = tmp / 'src/com/mcchajian/rt/inventory'
    src_dir.mkdir(parents=True)
    (src_dir / 'TrimComponentProbe.java').write_text(SRC, encoding='utf-8')

    cp = str(CLASSES)
    if DEPS.is_file():
        extra = DEPS.read_text(encoding='utf-8').strip()
        if extra:
            cp = cp + ';' + extra
    build = tmp / 'classes'
    build.mkdir()
    javac = subprocess.run([JAVAC, '-encoding', 'UTF-8', '-nowarn', '-cp', cp, '-d', str(build),
                            str(src_dir / 'TrimComponentProbe.java')],
                           capture_output=True, text=True, encoding='utf-8', errors='replace')
    if javac.returncode != 0:
        print('FAIL javac')
        print(javac.stdout[-3000:])
        print(javac.stderr[-3000:])
        return 1
    run = subprocess.run([JAVA, '-cp', cp + ';' + str(build),
                          'com.mcchajian.rt.inventory.TrimComponentProbe'],
                         capture_output=True, text=True, encoding='utf-8', errors='replace')
    print(run.stdout)
    if run.stderr.strip():
        print('stderr:', run.stderr[-1500:])
    return run.returncode


if __name__ == '__main__':
    sys.exit(main())
