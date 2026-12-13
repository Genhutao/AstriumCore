#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""TSRG2 (Forge/MCPConfig) -> Tiny v2 转换器。

用途
    Forge 的 MCPConfig 发布的 joined.tsrg 同时含 obf 名、SRG 名和 **Mojang 官方 id**。
    Fabric 的 intermediary 命名规则正是：
        类   net/minecraft/class_<id>
        方法 method_<id>
        字段 field_<id>
    （id 与 SRG 的 C_<id>_ / m_<id>_ / f_<id>_ 同源）

    因此从一份 joined.tsrg 可以**同时推导出 intermediary 与 SRG 两套命名空间**，
    不需要单独下载 intermediary 映射文件。

输出
    Tiny v2，命名空间顺序：obf, intermediary, srg

用法
    python tools/maps/tsrg2_to_tiny.py <joined.tsrg> <out.tiny>

TSRG2 格式（本转换器处理的子集）
    tsrg2 obf srg id
    <obfClass> <srgClass> <classId>              # 无缩进
    \t<obfField> <srgField> <fieldId>            # 1 个 tab
    \t<obfMethod> <descriptor> <srgMethod> <methodId>
    \t\tstatic                                    # 2 个 tab，属于上一条成员
    \t\t<index> <obfParam> <srgParam> <paramId>   # 2 个 tab，参数（本转换器忽略）
"""
import sys


def intermediary_class_from_srg(srg: str) -> str:
    """从 SRG 类名推导 intermediary 类名。

    TSRG 的 srg 名形如：
        net/minecraft/src/C_182768_                -> net/minecraft/class_182768
        net/minecraft/src/C_182768_$C_398378_      -> net/minecraft/class_182768$class_398378
    嵌套类必须保留 `$`（JVM 二进制名），不能拉平成独立顶层类，
    否则与生产 Fabric 模组引用的名字不一致（运行时 LinkageError）。
    """
    prefix = "net/minecraft/src/"
    if not srg.startswith(prefix):
        # 未混淆的类（obf 名本身就是可读名，如 net/minecraft/server/MinecraftServer、
        # com/mojang/blaze3d/...）：intermediary 保持原名，不能再加 net/minecraft/ 前缀，
        # 否则会产出 net/minecraft/net/minecraft/... 这种错误二进制名（LinkageError）。
        return srg
    body = srg[len(prefix):]
    segs = []
    for seg in body.split("$"):
        if seg.startswith("C_") and seg.endswith("_"):
            segs.append("class_" + seg[2:-1])
        else:
            segs.append(seg)  # 非 C_ 形式（理论上不出现）原样保留
    return "net/minecraft/" + "$".join(segs)


def intermediary_member(prefix: str, member_id: str) -> str:
    return f"{prefix}_{member_id}"


def convert(src: str, dst: str) -> int:
    classes = 0
    methods = 0
    fields = 0
    skipped = 0

    with open(src, "r", encoding="utf-8", errors="replace") as fin, \
            open(dst, "w", encoding="utf-8", newline="\n") as fout:
        header = fin.readline()
        if not header.startswith("tsrg2"):
            raise SystemExit(f"不是 TSRG2 文件（首行={header[:60]!r}）")
        # tsrg2 obf srg id  ->  tiny 2 0 obf intermediary srg
        fout.write("tiny\t2\t0\tobf\tintermediary\tsrg\n")

        for raw in fin:
            line = raw.rstrip("\n")
            if not line:
                continue

            if not line.startswith("\t"):
                # 类行：<obf> <srg> <id>
                parts = line.split(" ")
                if len(parts) < 3:
                    skipped += 1
                    continue
                obf, srg, cid = parts[0], parts[1], parts[2]
                if not cid.isdigit():
                    skipped += 1
                    continue
                fout.write(f"c\t{obf}\t{intermediary_class_from_srg(srg)}\t{srg}\n")
                classes += 1
                continue

            if line.startswith("\t\t"):
                continue  # static 标记 / 参数行：Tiny v2 的静态性由 desc/字段判定，参数忽略

            parts = line[1:].split(" ")  # 去 1 个 tab
            if len(parts) == 3 and parts[1].startswith(("f_", "C_")) or \
                    (len(parts) == 3 and parts[2].isdigit() and "(" not in parts[1]):
                # 字段行：<obf> <srgField> <id>
                obf, srg, mid = parts[0], parts[1], parts[2]
                if not mid.isdigit():
                    skipped += 1
                    continue
                # Tiny v2 字段行需要描述符；tsrg2 不提供字段类型，用空描述符占位
                fout.write(f"\tf\t\t{obf}\t{intermediary_member('field', mid)}\t{srg}\n")
                fields += 1
                continue

            if len(parts) == 4:
                # 方法行：<obf> <desc> <srgMethod> <id>
                obf, desc, srg, mid = parts
                if not mid.isdigit():
                    skipped += 1
                    continue
                fout.write(f"\tm\t{desc}\t{obf}\t{intermediary_member('method', mid)}\t{srg}\n")
                methods += 1
                continue

            skipped += 1

    print(f"classes={classes} methods={methods} fields={fields} skipped={skipped}")
    return 0 if classes > 0 else 1


def main(argv) -> int:
    if len(argv) != 3:
        print(__doc__)
        return 2
    return convert(argv[1], argv[2])


if __name__ == "__main__":
    sys.exit(main(sys.argv))
