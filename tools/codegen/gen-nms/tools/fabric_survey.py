#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""Fabric API 最小面调研（P2-02 离线资产勘察）。

只读本地已有的文件，不联网：

  1) 扫描本地 Fabric 模组 jar 的常量池，统计它们真正引用的
     ``net/fabricmc/fabric/api/**`` 类（Top-N 依据）；
     同时统计 ``net/minecraft/class_*`` / ``net/minecraft/src/C_*``
     引用，证明真实 Fabric 模组是 **intermediary** 命名的（P2-03 依据）。
  2) 从本地 Fabric API bundle jar（META-INF/jars/ 里 47 个模块）里提取
     被引用类的真实签名：super / interfaces / fields / methods 描述符。

用法：
    python tools/codegen/gen-nms/tools/fabric_survey.py \
        --mods-dir "E:/MC/PCL/.minecraft/versions/1.21.1-Fabric 0.16.14/mods" \
        --fabric-jar "E:/MC/PCL/.minecraft/versions/1.21.5-Fabric_0.16.13/mods/fabric-api-0.119.9+1.21.5.jar" \
        --out tools/codegen/gen-nms/reports/91-fabric-api-survey.tsv

输出列：fabric_class, mod_jars_referencing, present_in_local_api_jar, super, interfaces,
        fields, methods  （fields/methods 是高亮签名，分号分隔）
"""
import argparse
import collections
import io
import json
import os
import struct
import sys
import zipfile

FABRIC_PREFIX = "net/fabricmc/"
MC_CLASS_PREFIXES = ("net/minecraft/",)


# ---------------------------------------------------------------- class file reader
class ClassFile(object):
    """Minimal, dependency-free .class reader: constant pool + member descriptors."""

    def __init__(self, data):
        if data[:4] != b"\xca\xfe\xba\xbe":
            raise ValueError("not a class file")
        self.data = data
        (_, _, _, cp_count) = struct.unpack(">IHHH", data[:10])
        self.offset = 10
        self.utf8 = {}
        self.class_name_idx = {}
        self._parse_cp(cp_count)

    def _u1(self):
        v = self.data[self.offset]
        self.offset += 1
        return v

    def _u2(self):
        v = struct.unpack(">H", self.data[self.offset:self.offset + 2])[0]
        self.offset += 2
        return v

    def _u4(self):
        v = struct.unpack(">I", self.data[self.offset:self.offset + 4])[0]
        self.offset += 4
        return v

    def _parse_cp(self, cp_count):
        i = 1
        while i < cp_count:
            tag = self._u1()
            if tag == 1:
                ln = self._u2()
                raw = self.data[self.offset:self.offset + ln]
                self.offset += ln
                self.utf8[i] = raw.decode("utf-8", "replace")
            elif tag == 7:
                self.class_name_idx[i] = self._u2()
            elif tag in (8, 19, 20, 16):
                self._u2()
            elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
                self._u4()
            elif tag in (5, 6):
                self._u4()
                i += 1
            elif tag == 15:
                self._u1()
                self._u2()
            else:
                raise ValueError("unknown constant pool tag %d at index %d" % (tag, i))
            i += 1
        self.cp_end = self.offset

    def utf8_at(self, idx):
        return self.utf8.get(idx)

    def class_at(self, idx):
        if idx == 0:
            return None
        return self.utf8.get(self.class_name_idx.get(idx))

    def _skip_attributes(self, count):
        for _ in range(count):
            self._u2()
            ln = self._u4()
            self.offset += ln

    def members(self):
        """Returns (super, interfaces, fields, methods); each member = (name, desc, access)."""
        self.offset = self.cp_end
        access = self._u2()
        this_class = self._u2()
        super_idx = self._u2()
        interfaces = []
        for _ in range(self._u2()):
            interfaces.append(self.class_at(self._u2()))
        fields = []
        for _ in range(self._u2()):
            facc = self._u2()
            name = self.utf8_at(self._u2())
            desc = self.utf8_at(self._u2())
            self._skip_attributes(self._u2())
            fields.append((name, desc, facc))
        methods = []
        for _ in range(self._u2()):
            macc = self._u2()
            name = self.utf8_at(self._u2())
            desc = self.utf8_at(self._u2())
            self._skip_attributes(self._u2())
            methods.append((name, desc, macc))
        return self.class_at(this_class), self.class_at(super_idx), interfaces, fields, methods


def referenced_fabric_classes(data):
    """All net/fabricmc/** class names referenced by a class file's constant pool."""
    names = set()
    try:
        cf = ClassFile(data)
    except Exception:
        return names
    for txt in cf.utf8.values():
        if txt.startswith(FABRIC_PREFIX) and "(" not in txt and ";" not in txt:
            names.add(txt)
    return names


def referenced_mc_names(data):
    """Intermediary / SRG / named Minecraft references in a class file constant pool."""
    out = {"intermediary": set(), "srg": set(), "named": set()}
    try:
        cf = ClassFile(data)
    except Exception:
        return out
    for txt in cf.utf8.values():
        if "(" in txt or ";" in txt or txt.startswith("["):
            continue
        if not txt.startswith("net/minecraft/"):
            continue
        simple = txt[len("net/minecraft/"):]
        if simple.startswith("class_"):
            out["intermediary"].add(txt)
        elif simple.startswith("src/C_") or "C_" in simple.split("/")[0]:
            out["srg"].add(txt)
        else:
            out["named"].add(txt)
    return out


# ---------------------------------------------------------------- fabric api jar index
def build_api_index(fabric_jar):
    """class-ish name -> ClassFile metadata for every nested module jar."""
    index = {}
    with zipfile.ZipFile(fabric_jar) as bundle:
        for name in bundle.namelist():
            if not (name.startswith("META-INF/jars/") and name.endswith(".jar")):
                continue
            import io as _io
            nested = zipfile.ZipFile(_io.BytesIO(bundle.read(name)))
            for entry in nested.namelist():
                if not entry.endswith(".class"):
                    continue
                try:
                    raw = nested.read(entry)
                    cf = ClassFile(raw)
                except Exception:
                    continue
                index[entry[:-6]] = cf
    return index


def describe(cf, include_inherited_candidates=None):
    this_class, super_name, interfaces, fields, methods = cf.members()
    fields_str = ";".join(
        "%s:%s" % (n, d) for (n, d, a) in fields if not n.startswith("$"))
    methods_str = ";".join(
        "%s%s" % (n, d) for (n, d, a) in methods if not n.startswith("<"))
    return {
        "class": this_class,
        "super": super_name,
        "interfaces": interfaces,
        "fields": fields_str,
        "methods": methods_str,
    }


def iter_mod_jars(mods_dir):
    if not os.path.isdir(mods_dir):
        return
    for entry in sorted(os.listdir(mods_dir)):
        if entry.lower().endswith(".jar"):
            yield os.path.join(mods_dir, entry)


def scan_mods(mods_dir):
    refs = collections.Counter()
    refs_by_mod = collections.Counter()
    mc = {"intermediary": set(), "srg": set(), "named": set()}
    mods = 0
    for jar in iter_mod_jars(mods_dir):
        try:
            z = zipfile.ZipFile(jar)
        except Exception:
            continue
        mods += 1
        jrefs = set()
        for entry in z.namelist():
            if not entry.endswith(".class") or entry.startswith("META-INF/"):
                continue
            try:
                data = z.read(entry)
            except Exception:
                continue
            f = referenced_fabric_classes(data)
            jrefs.update(f)
            m = referenced_mc_names(data)
            for k in mc:
                mc[k].update(m[k])
        for cls in jrefs:
            refs[cls] += 1
            refs_by_mod[os.path.basename(jar)] += 1
    return refs, refs_by_mod, mc, mods


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument("--mods-dir", action="append", default=[])
    ap.add_argument("--fabric-jar", action="append", default=[])
    ap.add_argument("--out", required=True)
    ap.add_argument("--top", type=int, default=40)
    args = ap.parse_args(argv)

    all_refs = collections.Counter()
    mods = 0
    mc = {"intermediary": set(), "srg": set(), "named": set()}
    for mods_dir in args.mods_dir:
        refs, refs_by_mod, m, n = scan_mods(mods_dir)
        all_refs.update(refs)
        mc["intermediary"].update(m["intermediary"])
        mc["srg"].update(m["srg"])
        mc["named"].update(m["named"])
        mods += n

    api_index = {}
    for jar in args.fabric_jar:
        index = build_api_index(jar)
        # keep the largest/newest module definition for a duplicate class name
        for name, cf in index.items():
            api_index.setdefault(name, cf)

    rows = []
    for cls, count in all_refs.most_common():
        info = None
        cf = api_index.get(cls)
        if cf is not None:
            info = describe(cf)
        rows.append({
            "fabric_class": cls,
            "mod_jars_referencing": count,
            "present_in_local_api_jar": bool(info),
            "super": info["super"] if info else "",
            "interfaces": ",".join(info["interfaces"]) if info else "",
            "fields": info["fields"] if info else "",
            "methods": info["methods"] if info else "",
        })

    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with io.open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("# Fabric API minimal-surface survey (offline: local mod jars + local Fabric API jar)\n")
        f.write("# mods scanned: %d   referenced net/fabricmc classes: %d\n" % (mods, len(rows)))
        f.write("# intermediary MC refs: %d   srg refs: %d   named refs: %d\n"
                % (len(mc["intermediary"]), len(mc["srg"]), len(mc["named"])))
        f.write("# columns: fabric_class\tmod_jars_referencing\tpresent_in_local_api_jar\tsuper\tinterfaces\tfields\tmethods\n")
        for r in rows:
            f.write("\t".join([
                r["fabric_class"],
                str(r["mod_jars_referencing"]),
                "1" if r["present_in_local_api_jar"] else "0",
                r["super"] or "",
                r["interfaces"] or "",
                r["fields"] or "",
                r["methods"] or "",
            ]) + "\n")

    summary = {
        "mods_scanned": mods,
        "referenced_fabric_classes": len(rows),
        "intermediary_refs": len(mc["intermediary"]),
        "srg_refs": len(mc["srg"]),
        "named_refs": len(mc["named"]),
        "top": [{"class": r["fabric_class"], "mods": r["mod_jars_referencing"],
                 "in_local_api_jar": r["present_in_local_api_jar"]} for r in rows[:args.top]],
    }
    print(json.dumps(summary, indent=2, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
