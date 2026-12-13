#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""比较代理导出的 Minecraft 流量。

默认诊断比较主连接，--strict 验收三个端点的全部连接。
比对维度：
  1. 包集合      每个 (state,dir) 下有哪些包 / 各多少（多一个少一个都算差异）
  2. 包顺序      SequenceMatcher 序列对齐；多/少/顺序错位
  3. 字段值      逐字段递归（含 NBT 子树、数组长度、数组元素、buffer 长度+sha256）
  4. 字段编码    VarInt/VarLong/字符串字节数不同但值相同（非最短编码）
  5. 时序        对齐包的时间差统计与异常点
  6. 数量        区块/实体/PlayerInfo/注册表等条目数
  7. 压缩帧      SetCompression 阈值、帧格式、压缩后帧占比
  8. 缺失字段    paper 有我们没有 / 我们有 paper 没有
无法解码的包单独成节（decoded=false + reason），绝不静默跳过。

用法：
  python compare_traffic.py --paper <dir> --ours <dir> [--bukkit <dir>] --out <dir>
  python compare_traffic.py --strict --paper <dir> --ours <dir> --bukkit <dir> --out <dir>
"""
from __future__ import annotations

import argparse
import glob
import json
import math
import os
import sys
import time
from collections import Counter, defaultdict
from difflib import SequenceMatcher
from pathlib import Path

MAX_FIELD_DIFFS_STORE = 600
MAX_ENCODING_DIFFS_STORE = 200
MAX_PACKET_SAMPLES = 400
MAX_ORDER_RENDER = 40
MAX_FIELD_RENDER = 60
MAX_TIMING_RENDER = 20


def load_target(path: str) -> dict | None:
    """读一个端点目录，返回其主连接（包最多那条）的全量包列表。"""
    if not path or not os.path.isdir(path):
        return None
    cap_files = []
    direct = os.path.join(path, "capture.jsonl")
    if os.path.exists(direct):
        cap_files = [direct]
    else:
        cap_files = sorted(glob.glob(os.path.join(path, "capture", "conn*", "capture.jsonl")))
        if not cap_files:
            cap_files = sorted(glob.glob(os.path.join(path, "conn*", "capture.jsonl")))
    if not cap_files:
        return None

    def count_pkts(f):
        try:
            with open(f, encoding="utf-8") as fh:
                return sum(1 for _ in fh)
        except Exception:
            return 0

    chosen = max(cap_files, key=count_pkts)
    rows = []
    malformed_rows = 0
    with open(chosen, "rb") as f:
        for line in f:
            if not line.strip():
                continue
            try:
                row = json.loads(line.decode("utf-8"))
                if not isinstance(row, dict):
                    raise ValueError("expected packet object")
                rows.append(row)
            except (ValueError, RecursionError):
                malformed_rows += 1
    conn_dir = os.path.dirname(chosen)
    meta = {}
    mp = os.path.join(conn_dir, "meta.json")
    if os.path.exists(mp):
        try:
            meta = json.load(open(mp, encoding="utf-8"))
        except Exception:
            pass
    # 其它连接（status ping 等）只记数量
    other = [os.path.basename(os.path.dirname(c)) for c in cap_files if c != chosen]
    return {
        "name": os.path.basename(os.path.normpath(path)),
        "dir": path,
        "capture": chosen,
        "all_captures": len(cap_files),
        "other_conns": other,
        "malformed_rows": malformed_rows,
        "packets": rows,
        "meta": meta,
    }


def token(p: dict) -> str:
    return "%s|%s|%s" % (p.get("state"), p.get("dir"), p.get("name") or p.get("id") or "?")


def label(p: dict) -> str:
    return "%s %s %s%s" % (p.get("state"), p.get("dir"),
                           p.get("id") or "?", ("(" + p["name"] + ")") if p.get("name") else "")


def _is_num(v):
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def field_diffs(path: str, a, b):
    """逐个生成字段差异，调用方可限制留存样例而不截断遍历。"""
    if isinstance(a, dict) and isinstance(b, dict):
        ka, kb = a.keys(), b.keys()
        for k in sorted(ka - kb):
            yield {"kind": "missing_in_ours", "path": path + "." + k, "paper": a[k], "ours": None}
        for k in sorted(kb - ka):
            yield {"kind": "missing_in_paper", "path": path + "." + k, "paper": None, "ours": b[k]}
        for k in sorted(ka & kb):
            yield from field_diffs(path + "." + k, a[k], b[k])
        return
    if isinstance(a, list) and isinstance(b, list):
        if len(a) != len(b):
            yield {"kind": "array_len", "path": path, "paper_len": len(a), "ours_len": len(b)}
        for i, (left, right) in enumerate(zip(a, b)):
            yield from field_diffs(path + "[%d]" % i, left, right)
        return
    if type(a) is not type(b) or a != b:
        kind = "value"
        if isinstance(a, float) and isinstance(b, float) and math.isclose(a, b, rel_tol=1e-6, abs_tol=1e-6):
            kind = "value_approx"
        yield {"kind": kind, "path": path, "paper": a, "ours": b}


def collect_diffs(diffs, limit):
    count = 0
    samples = []
    for diff in diffs:
        count += 1
        if len(samples) < limit:
            samples.append({k: _short(v) if k in ("paper", "ours") else v for k, v in diff.items()})
    return count, samples


def _short(v):
    if isinstance(v, dict):
        if "sha256" in v and "len" in v:
            return {"len": v["len"], "sha256": v["sha256"]}
        if len(json.dumps(v, ensure_ascii=False)) > 500:
            return {"_dict_keys": sorted(v.keys())[:20], "_size": len(v)}
    if isinstance(v, list) and len(v) > 12:
        return {"_len": len(v), "_head": [_short(x) for x in v[:6]]}
    return v


def encoding_diffs(pa, pb):
    ea, eb = pa.get("enc") or {}, pb.get("enc") or {}
    for key in sorted(ea.keys() | eb.keys()):
        if ea.get(key) != eb.get(key):
            yield {"path": key, "paper_bytes": ea.get(key), "ours_bytes": eb.get(key)}
    if not pa.get("fields") and not pb.get("fields"):
        a = pa.get("raw_len", pa.get("len"))
        b = pb.get("raw_len", pb.get("len"))
        if a != b:
            yield {"path": "<raw>", "paper_bytes": a, "ours_bytes": b}


def compare_fields(pa: dict, pb: dict, sample=True) -> dict:
    a, b = pa.get("fields") or {}, pb.get("fields") or {}
    count, fields = collect_diffs(field_diffs("", a, b), MAX_FIELD_DIFFS_STORE if sample else 0)
    enc_count, enc = collect_diffs(encoding_diffs(pa, pb), MAX_ENCODING_DIFFS_STORE if sample else 0)
    return {
        "diffs": fields,
        "diff_count": count,
        "truncated": count > len(fields),
        "enc_diffs": enc,
        "enc_diff_count": enc_count,
        "paper_len": pa.get("len"),
        "ours_len": pb.get("len"),
        "paper_decoded": pa.get("decoded"),
        "ours_decoded": pb.get("decoded"),
    }


def packet_set(pa: dict, pb: dict) -> dict:
    def keyset(t):
        return Counter((p.get("state"), p.get("dir"), p.get("name") or p.get("id") or "?") for p in t["packets"])

    ca, cb = keyset(pa), keyset(pb)
    only_a = {("|".join(map(str, k))): v for k, v in ca.items() if k not in cb}
    only_b = {("|".join(map(str, k))): v for k, v in cb.items() if k not in ca}
    count_diff = {}
    for k in sorted(set(ca) & set(cb), key=str):
        if ca[k] != cb[k]:
            count_diff["|".join(map(str, k))] = {"paper": ca[k], "ours": cb[k]}
    return {"only_paper": only_a, "only_ours": only_b, "count_diff": count_diff,
            "paper_total": len(pa["packets"]), "ours_total": len(pb["packets"])}


def order_diff(pa: dict, pb: dict) -> dict:
    ta = [token(p) for p in pa["packets"]]
    tb = [token(p) for p in pb["packets"]]
    sm = SequenceMatcher(None, ta, tb, autojunk=False)
    ops = {"equal": [], "replace": [], "delete": [], "insert": []}
    pairs = []
    for tag, i1, i2, j1, j2 in sm.get_opcodes():
        if tag == "equal":
            for k in range(i1, i2):
                pairs.append((k, j1 + (k - i1)))
        elif tag == "replace":
            ops["replace"].append({"paper": [i1, i2], "ours": [j1, j2]})
            n = min(i2 - i1, j2 - j1)
            for k in range(n):
                pairs.append((i1 + k, j1 + k))
            for k in range(i1 + n, i2):
                ops["delete"].append({"paper_idx": k, "label": label(pa["packets"][k])})
            for k in range(j1 + n, j2):
                ops["insert"].append({"ours_idx": k, "label": label(pb["packets"][k])})
        elif tag == "delete":
            for k in range(i1, i2):
                ops["delete"].append({"paper_idx": k, "label": label(pa["packets"][k])})
        elif tag == "insert":
            for k in range(j1, j2):
                ops["insert"].append({"ours_idx": k, "label": label(pb["packets"][k])})
    return {"pairs": pairs, "ops": ops, "ratio": round(sm.ratio(), 6)}


def timing_diff(pa: dict, pb: dict, pairs: list) -> dict:
    deltas = []
    for i, j in pairs:
        ta = pa["packets"][i].get("t", 0)
        tb = pb["packets"][j].get("t", 0)
        deltas.append(tb - ta)
    if not deltas:
        return {"pairs": 0}
    s = sorted(deltas)
    med = s[len(s) // 2]
    mean = sum(deltas) / len(deltas)
    outliers = []
    for (i, j), d in zip(pairs, deltas):
        if abs(d - med) > max(2.0, 3.0 * (abs(med) + 1e-9)):
            outliers.append({"paper_seq": pa["packets"][i].get("seq"), "ours_seq": pb["packets"][j].get("seq"),
                             "label": label(pa["packets"][i]), "t_paper": round(pa["packets"][i].get("t", 0), 3),
                             "t_ours": round(pb["packets"][j].get("t", 0), 3), "delta": round(d, 3)})
    return {"pairs": len(deltas), "median_delta": round(med, 4), "mean_delta": round(mean, 4),
            "min": round(s[0], 4), "max": round(s[-1], 4),
            "paper_duration": round(pa["packets"][-1].get("t", 0), 3) if pa["packets"] else 0,
            "ours_duration": round(pb["packets"][-1].get("t", 0), 3) if pb["packets"] else 0,
            "outlier_count": len(outliers), "outliers": outliers[:MAX_TIMING_RENDER]}


def counts_diff(pa: dict, pb: dict) -> dict:
    INTEREST = ["map_chunk", "spawn_entity", "add_entity", "player_info", "remove_entities",
                "set_entity_data", "entity_metadata", "chunk_batch_start", "chunk_batch_finished",
                "registry_data", "update_tags", "login", "block_change", "set_slot",
                "system_chat", "keep_alive", "set_entity_motion", "rel_entity_move",
                "entity_look", "entity_move_look", "teleport_entity", "game_state_change"]
    ca = Counter(p.get("name") for p in pa["packets"])
    cb = Counter(p.get("name") for p in pb["packets"])
    out = {}
    for n in INTEREST:
        if ca.get(n) or cb.get(n):
            out[n] = {"paper": ca.get(n, 0), "ours": cb.get(n, 0)}
    # 配置/注册表这类内部条目数
    def sum_len(rows, name, path):
        total = 0
        for p in rows:
            if p.get("name") == name:
                v = (p.get("fields") or {})
                for part in path:
                    v = v.get(part) if isinstance(v, dict) else None
                if isinstance(v, list):
                    total += len(v)
        return total
    extra = {}
    for name, path in (("registry_data", ["entries"]), ("update_tags", ["tags"]),
                       ("map_chunk", ["blockEntities"]), ("player_info", ["data"])):
        a = sum_len(pa["packets"], name, path)
        b = sum_len(pb["packets"], name, path)
        if a or b:
            extra[name + "." + path[0]] = {"paper": a, "ours": b}
    return {"packet_counts": out, "entry_counts": extra}


def compression_diff(pa: dict, pb: dict) -> dict:
    def info(t):
        m = t.get("meta") or {}
        rows = t["packets"]
        comp = sum(1 for p in rows if p.get("compressed"))
        before = [p for p in rows if not p.get("compressed")]
        sw = m.get("compression_switch")
        return {
            "compression_switch": sw,
            "threshold": (sw or {}).get("threshold"),
            "switch_at_t": (sw or {}).get("t"),
            "compressed_packets": comp,
            "uncompressed_packets": len(rows) - comp,
            "final_state_compressed": m.get("compressed"),
            "state_final": m.get("state_final"),
        }
    return {"paper": info(pa), "ours": info(pb)}


def undecoded_diff(pa: dict, pb: dict) -> dict:
    def coll(t):
        bad = [p for p in t["packets"] if not p.get("decoded")]
        reasons = Counter()
        for p in bad:
            r = (p.get("reason") or "").split("@")[0].strip()
            r = r.split("（")[0][:80]
            reasons[r] += 1
        samples = []
        for p in bad[:20]:
            samples.append({"seq": p.get("seq"), "state": p.get("state"), "dir": p.get("dir"),
                            "id": p.get("id"), "reason": p.get("reason"),
                            "hex_head": (p.get("hex") or "")[:96]})
        return {"count": len(bad), "reasons": dict(reasons.most_common(20)), "samples": samples}
    return {"paper": coll(pa), "ours": coll(pb)}


def add_field_diffs(pa, pb, pairs, out):
    """对对齐后的包做字段级 diff，分别统计总数和保存样例。"""
    total = 0
    enc_total = 0
    packets_with_diff = 0
    samples = []
    for i, j in pairs:
        a = pa["packets"][i]
        b = pb["packets"][j]
        if token(a) != token(b):
            continue
        fd = compare_fields(a, b, sample=len(samples) < MAX_PACKET_SAMPLES)
        if fd["diff_count"] == 0 and fd["enc_diff_count"] == 0:
            continue
        packets_with_diff += 1
        total += fd["diff_count"]
        enc_total += fd["enc_diff_count"]
        if len(samples) < MAX_PACKET_SAMPLES:
            samples.append({"paper_seq": a.get("seq"), "ours_seq": b.get("seq"),
                            "state": a.get("state"), "dir": a.get("dir"),
                            "id": a.get("id"), "name": a.get("name"),
                            "diffs": fd["diffs"], "diff_count": fd["diff_count"],
                            "enc_diffs": fd["enc_diffs"], "enc_diff_count": fd["enc_diff_count"],
                            "paper_len": fd["paper_len"], "ours_len": fd["ours_len"]})
    out["pair_count"] = len(pairs)
    out["field_diff_total"] = total
    out["encoding_diff_total"] = enc_total
    out["packets_with_diff"] = packets_with_diff
    out["samples"] = samples
    return total, enc_total


def render_report(round_label, targets, outdir, sections):
    L = []
    L.append("# 真实流量比对报告 %s" % round_label)
    L.append("")
    L.append("生成时间：%s" % time.strftime("%Y-%m-%d %H:%M:%S"))
    L.append("")
    L.append("| 端点 | 主抓包文件 | 包数 | 解码失败 | 最终状态 |")
    L.append("| --- | --- | --- | --- | --- |")
    for name in ("paper", "ours", "bukkit"):
        t = targets.get(name)
        if not t:
            continue
        m = t.get("meta") or {}
        L.append("| %s | `%s` | %d | %d | %s |" % (
            name, os.path.relpath(t["capture"], outdir).replace("\\", "/"),
            len(t["packets"]), sum(not p.get("decoded") for p in t["packets"]), m.get("state_final")))
    L.append("")

    # 1 包集合
    ps = sections["packet_set"]
    L.append("## 包集合差异")
    L.append("")
    if not ps["only_paper"] and not ps["only_ours"] and not ps["count_diff"]:
        L.append("- 无差异（每个 (状态,方向,包) 的集合与数量完全一致）")
    else:
        if ps["only_paper"]:
            L.append("- **Paper 发了、我们没发**：")
            for k, v in list(ps["only_paper"].items())[:MAX_ORDER_RENDER]:
                L.append("  - `%s` × %d" % (k, v))
        if ps["only_ours"]:
            L.append("- **我们发了、Paper 没发**：")
            for k, v in list(ps["only_ours"].items())[:MAX_ORDER_RENDER]:
                L.append("  - `%s` × %d" % (k, v))
        if ps["count_diff"]:
            L.append("- **同包数量不同**：")
            for k, v in list(ps["count_diff"].items())[:MAX_ORDER_RENDER]:
                L.append("  - `%s`: paper=%d ours=%d %s" % (k, v["paper"], v["ours"], "✓" if v["paper"] == v["ours"] else "✗"))
    L.append("")

    # 2 顺序
    od = sections["order"]
    L.append("## 顺序差异")
    L.append("")
    L.append("- 序列相似度：%.4f；对齐包对：%d" % (od["ratio"], len(od["pairs"])))
    deletes = od["ops"]["delete"]
    inserts = od["ops"]["insert"]
    L.append("- Paper 有但我们序列缺失（对齐后 delete）：%d" % od["op_counts"]["delete"])
    for x in deletes[:MAX_ORDER_RENDER]:
        L.append("  - paper[%d] %s" % (x["paper_idx"], x["label"]))
    L.append("- 我们有但 Paper 序列缺失（对齐后 insert）：%d" % od["op_counts"]["insert"])
    for x in inserts[:MAX_ORDER_RENDER]:
        L.append("  - ours[%d] %s" % (x["ours_idx"], x["label"]))
    L.append("- 替换段（replace）：%d" % od["op_counts"]["replace"])
    for x in od["ops"]["replace"][:MAX_ORDER_RENDER]:
        L.append("  - paper[%d:%d] ↔ ours[%d:%d]" % (x["paper"][0], x["paper"][1], x["ours"][0], x["ours"][1]))
    L.append("")

    # 3 字段
    fd = sections["fields"]
    L.append("## 字段差异")
    L.append("")
    L.append("- 对齐包对：%d；有字段差异的包：%d；字段差异总数：%d；编码差异：%d"
             % (fd["pair_count"], fd["packets_with_diff"], fd["field_diff_total"], fd["encoding_diff_total"]))
    L.append("")
    for s in fd["samples"][:MAX_FIELD_RENDER]:
        L.append("### `%s` paper#%s vs ours#%s — %d 处差异" % (
            label(s), s["paper_seq"], s["ours_seq"], s["diff_count"]))
        for d in s["diffs"][:12]:
            if d["kind"] == "value":
                L.append("- `%s`: paper=%r ours=%r %s" % (d["path"], _short(d["paper"]), _short(d["ours"]), "✓" if d["paper"] == d["ours"] else "✗"))
            elif d["kind"] == "value_approx":
                L.append("- `%s`: paper=%r ours=%r （近似相等）" % (d["path"], d["paper"], d["ours"]))
            elif d["kind"] in ("missing_in_ours", "missing_in_paper"):
                side = "我们缺少" if d["kind"] == "missing_in_ours" else "Paper 缺少"
                val = d["paper"] if d["kind"] == "missing_in_ours" else d["ours"]
                L.append("- `%s`: %s（值=%r）" % (d["path"], side, _short(val)))
            elif d["kind"] == "array_len":
                L.append("- `%s`: paper_len=%d ours_len=%d" % (d["path"], d["paper_len"], d["ours_len"]))
            else:
                L.append("- `%s`: %r vs %r" % (d["path"], _short(d["paper"]), _short(d["ours"])))
        if s["diff_count"] > 12:
            L.append("- … 其余 %d 处（JSON 中保留 %d 条样例）" % (s["diff_count"] - 12, len(s["diffs"])))
        for e in s["enc_diffs"][:8]:
            L.append("- 编码 `%s`: paper=%s ours=%s（None 表示缺失）" % (e["path"], e["paper_bytes"], e["ours_bytes"]))
        L.append("")

    # 4 时序
    td = sections["timing"]
    L.append("## 时序差异")
    L.append("")
    L.append("- 对齐包对：%d" % td.get("pairs", 0))
    if td.get("pairs"):
        L.append("- 时间差（ours.t - paper.t）：median=%.3fs mean=%.3fs min=%.3fs max=%.3fs"
                 % (td["median_delta"], td["mean_delta"], td["min"], td["max"]))
        L.append("- 会话时长：paper=%.1fs ours=%.1fs" % (td["paper_duration"], td["ours_duration"]))
        L.append("- 异常时间差（偏离中位数 > max(2s,3×)）：%d" % td["outlier_count"])
        for o in td["outliers"][:MAX_TIMING_RENDER]:
            L.append("  - %s paper#%s@%.3fs ours#%s@%.3fs Δ=%.3fs" % (
                o["label"], o["paper_seq"], o["t_paper"], o["ours_seq"], o["t_ours"], o["delta"]))
    L.append("")

    # 5 数量
    cd = sections["counts"]
    L.append("## 数量差异")
    L.append("")
    L.append("| 包/条目 | paper | ours | 一致 |")
    L.append("| --- | --- | --- | --- |")
    for k, v in cd["packet_counts"].items():
        L.append("| %s | %d | %d | %s |" % (k, v["paper"], v["ours"], "✓" if v["paper"] == v["ours"] else "✗"))
    for k, v in cd["entry_counts"].items():
        L.append("| %s | %d | %d | %s |" % (k, v["paper"], v["ours"], "✓" if v["paper"] == v["ours"] else "✗"))
    L.append("")

    # 6 编码
    L.append("## 编码差异（同值不同字节编码 / VarInt 非最短形式）")
    L.append("")
    if fd["encoding_diff_total"] == 0:
        L.append("- 无（所有对齐包同字段的 VarInt/字符串字节数一致）")
    else:
        L.append("- 共 %d 处（样例见上「字段差异」各包 enc 行）" % fd["encoding_diff_total"])
    L.append("")

    # 7 压缩
    cp = sections["compression"]
    L.append("## 压缩帧")
    L.append("")
    for name in ("paper", "ours"):
        c = cp[name]
        L.append("- %s：SetCompression threshold=%s（t=%s）；压缩帧 %d / 未压缩帧 %d；最终 compressed=%s"
                 % (name, c["threshold"], c["switch_at_t"], c["compressed_packets"],
                    c["uncompressed_packets"], c["final_state_compressed"]))
    L.append("")

    # 8 无法解码
    ud = sections["undecoded"]
    L.append("## 无法解码的包（decoded=false，未静默跳过）")
    L.append("")
    for name in ("paper", "ours"):
        u = ud[name]
        L.append("- %s：%d 个" % (name, u["count"]))
        for r, c in u["reasons"].items():
            L.append("  - `%s` × %d" % (r, c))
        for s in u["samples"][:10]:
            L.append("  - seq=%s %s %s %s `%s`" % (s["seq"], s["state"], s["dir"], s["id"], s["hex_head"][:64]))
    L.append("")

    # Bukkit
    if sections.get("bukkit"):
        b = sections["bukkit"]
        L.append("## Bukkit 参照（Paper 的 Bukkit 实现）")
        L.append("")
        L.append("- `diff-bukkit-ours.json` 已生成；Packet 集合差异 %d 项、字段差异 %d 处。"
                 % (len(b.get("packet_set", {}).get("only_paper", {})) + len(b.get("packet_set", {}).get("only_ours", {})) + len(b.get("packet_set", {}).get("count_diff", {})),
                    b.get("fields", {}).get("field_diff_total", 0)))
        L.append("")

    text = "\n".join(L)
    with open(os.path.join(outdir, "report.md"), "w", encoding="utf-8") as f:
        f.write(text + "\n")
    return text


def write_timeline(outdir, name, t):
    """抓包时间轴（验收判据 2 的证据）。"""
    rows = t["packets"]
    path = os.path.join(outdir, "%s-timeline.txt" % name)
    with open(path, "w", encoding="utf-8") as f:
        f.write("# %s 抓包时间轴（%s）\n" % (name, t["capture"]))
        f.write("# 包总数=%d  S2C=%d C2S=%d  decode_fail=%d  压缩帧=%d\n\n" % (
            len(rows),
            sum(1 for p in rows if p.get("dir") == "S2C"),
            sum(1 for p in rows if p.get("dir") == "C2S"),
            sum(1 for p in rows if not p.get("decoded")),
            sum(1 for p in rows if p.get("compressed"))))
        # 状态切换点 + 首 25 包 + 每个状态前 10 包
        last_state = None
        for p in rows:
            if p.get("state") != last_state:
                f.write("[t=%7.3f] ===== 进入 %s 状态 =====\n" % (p.get("t", 0), p.get("state")))
                last_state = p.get("state")
        f.write("\n--- 首个 PLAY 包起 40 条 ---\n")
        play = [p for p in rows if p.get("state") == "play"]
        for p in play[:40]:
            f.write("[t=%7.3f] %s %-12s %s %-34s len=%-5s dec=%s\n" % (
                p.get("t", 0), p.get("dir"), p.get("state"), p.get("id"),
                (p.get("name") or "")[:34], p.get("len"), p.get("decoded")))
        f.write("\n--- 按状态统计 ---\n")
        last = None
        for p in rows:
            st = (p.get("state"), p.get("dir"))
            if st != last:
                f.write("%s %s\n" % st)
                last = st
    return path


def _strict_object(items):
    obj = dict(items)
    if len(obj) != len(items):
        raise ValueError("duplicate JSON key")
    return obj


def _strict_float(value):
    number = float(value)
    if not math.isfinite(number):
        raise ValueError("non-finite JSON number")
    return number


def _strict_json(text):
    return json.loads(text, object_pairs_hook=_strict_object,
                      parse_float=_strict_float, parse_constant=_strict_float)


def _packet_error(packet):
    if not isinstance(packet, dict):
        return "expected packet object"
    if type(packet.get("seq")) is not int or packet["seq"] < 0:
        return "invalid seq"
    if packet.get("dir") not in ("C2S", "S2C"):
        return "invalid direction"
    state = packet.get("state")
    if state not in ("handshaking", "status", "login", "configuration", "play"):
        return "invalid state"
    t = packet.get("t")
    if not _is_num(t) or t < 0 or t > sys.maxsize:
        return "invalid timestamp"
    if type(packet.get("decoded")) is not bool:
        return "missing or invalid decoded flag"
    if not packet["decoded"]:
        return None  # Count decode failures separately from malformed rows.
    if not isinstance(packet.get("name"), str) or not packet["name"]:
        return "missing packet name"
    packet_id = packet.get("id")
    if not ((isinstance(packet_id, str) and packet_id) or type(packet_id) is int):
        return "missing or invalid packet id"
    if type(packet.get("len")) is not int or packet["len"] <= 0:
        return "invalid payload length"
    frame_len, compressed, data_len = (packet.get(k) for k in ("frame_len", "compressed", "data_len"))
    if type(frame_len) is not int or frame_len <= 0 or type(compressed) is not bool:
        return "missing or invalid frame metadata"
    if compressed and (type(data_len) is not int or data_len not in (0, packet["len"])):
        return "invalid compressed frame data length"
    if not compressed and data_len is not None:
        return "unexpected uncompressed frame data length"
    if packet.get("leftover", 0) != 0:
        return "unconsumed payload bytes"
    if not isinstance(packet.get("fields"), dict):
        return "missing or invalid fields"
    enc = packet.get("enc")
    if enc is not None and (not isinstance(enc, dict) or any(type(n) is not int or n < 0 for n in enc.values())):
        return "invalid encoding lengths"
    return None


def _capture_dirs(path):
    candidates = [path] if (path / "capture.jsonl").exists() or (path / "meta.json").exists() else []
    for parent in (path, path / "capture"):
        candidates.extend(p for p in sorted(parent.glob("conn*")) if p.is_dir())
    return [(p.name if p != path else "<direct>", p) for p in candidates]


def _load_strict_connection(directory, issue):
    capture = directory / "capture.jsonl"
    rows = []
    expected_seq = None
    previous_time = 0
    try:
        with capture.open("rb") as source:
            for lineno, raw in enumerate(source, 1):
                try:
                    record = _strict_json(raw.decode("utf-8"))
                    error = _packet_error(record)
                    if error:
                        raise ValueError(error)
                except (ValueError, RecursionError) as exc:
                    issue("malformed_row", line=lineno, detail=str(exc))
                    continue
                seq = record["seq"]
                if (expected_seq is None and seq not in (0, 1)) or (expected_seq is not None and seq != expected_seq):
                    issue("sequence_gap", line=lineno, expected=expected_seq, actual=seq)
                expected_seq = seq + 1
                if record["t"] < previous_time:
                    issue("timestamp_regression", line=lineno)
                previous_time = record["t"]
                if not record["decoded"]:
                    issue("undecoded_packet", line=lineno, reason=record.get("reason"))
                rows.append(record)
    except OSError as exc:
        issue("unreadable_capture", detail=str(exc))

    directions = Counter(row["dir"] for row in rows)
    if not rows:
        issue("empty_capture")
    elif not directions["C2S"] or not directions["S2C"]:
        issue("missing_direction", actual=dict(directions))

    meta = {}
    meta_path = directory / "meta.json"
    if not meta_path.exists():
        issue("missing_metadata")
    else:
        try:
            meta = _strict_json(meta_path.read_text(encoding="utf-8"))
            if not isinstance(meta, dict):
                raise ValueError("expected metadata object")
            stats = meta.get("packets")
            expected = {"C2S": directions["C2S"], "S2C": directions["S2C"],
                        "decode_fail": sum(not p["decoded"] for p in rows)}
            if not isinstance(stats, dict) or any(type(stats.get(k)) is not int or stats[k] != n for k, n in expected.items()):
                issue("metadata_count_mismatch", expected=expected, actual=stats)
            if meta.get("errors"):
                issue("capture_errors", detail=meta["errors"])
        except (OSError, ValueError, RecursionError) as exc:
            issue("invalid_metadata", detail=str(exc))
            meta = {}
    return {"capture": str(capture), "packets": rows, "meta": meta}


def _strict_pair(reference, ours, max_delta):
    # Exact sequence equality is required. Pair by position to keep repeated
    # packets and missing packets deterministic without a similarity heuristic.
    a, b = reference["packets"], ours["packets"]
    ps = packet_set(reference, ours)
    stats = {"packet_set": ps, "order_mismatches": abs(len(a) - len(b)),
             "matched_packets": 0, "packet_metadata_diffs": 0, "timing_violations": 0,
             "max_abs_timing_delta": 0, "samples": []}
    fields = {}
    matched_pairs = []
    for index, (left, right) in enumerate(zip(a, b)):
        if token(left) != token(right):
            stats["order_mismatches"] += 1
            if len(stats["samples"]) < MAX_ORDER_RENDER:
                stats["samples"].append({"index": index, "reference": token(left), "ours": token(right)})
            continue
        if left["decoded"] and right["decoded"]:
            matched_pairs.append((index, index))
        for key in ("id", "len", "compressed", "data_len", "frame_len", "leftover"):
            if left.get(key) != right.get(key):
                stats["packet_metadata_diffs"] += 1
                if len(stats["samples"]) < MAX_ORDER_RENDER:
                    stats["samples"].append({"index": index, "key": key,
                                             "reference": left.get(key), "ours": right.get(key)})
        delta = abs(right["t"] - left["t"])
        stats["max_abs_timing_delta"] = max(stats["max_abs_timing_delta"], delta)
        if delta > max_delta:
            stats["timing_violations"] += 1
            if len(stats["samples"]) < MAX_ORDER_RENDER:
                stats["samples"].append({"index": index, "abs_timing_delta": delta})
    stats["matched_packets"] = len(matched_pairs)
    add_field_diffs(reference, ours, matched_pairs, fields)
    stats["fields"] = fields
    reference_meta, ours_meta = reference["meta"], ours["meta"]
    stats["connection_metadata_diffs"] = []
    for key in ("state_final", "compressed", "compression_switch"):
        left, right = reference_meta.get(key), ours_meta.get(key)
        if key == "compression_switch":
            left = left.get("threshold") if isinstance(left, dict) else left
            right = right.get("threshold") if isinstance(right, dict) else right
        if left != right:
            stats["connection_metadata_diffs"].append({"key": key, "reference": left, "ours": right})
    return stats


def strict_compare(args, label):
    targets = {}
    issue_counts = Counter()
    issue_samples = []

    def record_issue(kind, **context):
        issue_counts[kind] += 1
        if len(issue_samples) < 100:
            issue_samples.append({"kind": kind, **context})

    endpoint_paths = {}
    for endpoint in ("paper", "ours", "bukkit"):
        raw_path = getattr(args, endpoint)
        path = Path(raw_path).resolve() if raw_path else None
        targets[endpoint] = {}
        if path is None or not path.is_dir():
            record_issue("missing_endpoint", endpoint=endpoint, path=raw_path)
            continue
        if path in endpoint_paths:
            record_issue("duplicate_endpoint_path", endpoint=endpoint, other=endpoint_paths[path], path=str(path))
        endpoint_paths[path] = endpoint
        capture_dirs = _capture_dirs(path)
        if not capture_dirs:
            record_issue("missing_capture", endpoint=endpoint, path=raw_path)
        for connection, directory in capture_dirs:
            if connection in targets[endpoint]:
                record_issue("duplicate_connection", endpoint=endpoint, connection=connection, path=str(directory))
                continue

            def connection_issue(kind, **details):
                record_issue(kind, endpoint=endpoint, connection=connection, **details)

            targets[endpoint][connection] = _load_strict_connection(directory, connection_issue)

    comparisons = {}
    for endpoint in ("paper", "bukkit"):
        reference, ours = targets[endpoint], targets["ours"]
        comparisons[endpoint] = {}
        for connection in sorted(reference.keys() | ours.keys()):
            if connection not in reference or connection not in ours:
                record_issue("unpaired_connection", reference=endpoint, connection=connection,
                             missing_in=endpoint if connection not in reference else "ours")
                continue
            stats = _strict_pair(reference[connection], ours[connection], args.max_timing_delta)
            comparisons[endpoint][connection] = stats
            ps = stats["packet_set"]
            if any((ps["only_paper"], ps["only_ours"], ps["count_diff"], stats["order_mismatches"],
                    stats["packet_metadata_diffs"], stats["connection_metadata_diffs"], stats["timing_violations"],
                    stats["fields"]["packets_with_diff"])):
                record_issue("connection_differences", reference=endpoint, connection=connection)

    status = "FAIL" if issue_counts else "PASS"
    report = {
        "round": label, "status": status, "max_timing_delta_seconds": args.max_timing_delta,
        "issue_counts": dict(issue_counts), "issue_samples": issue_samples,
        "targets": {name: {conn: {"capture": val["capture"], "packets": len(val["packets"]),
                                    "directions": dict(Counter(p["dir"] for p in val["packets"]))}
                           for conn, val in connections.items()} for name, connections in targets.items()},
        "comparisons_against_ours": comparisons,
    }
    with open(os.path.join(args.out, "strict-acceptance.json"), "w", encoding="utf-8") as output:
        json.dump(report, output, ensure_ascii=True, indent=2)
    print("[compare] strict %s: %s" % (status, dict(issue_counts) or "all connections passed"), flush=True)
    return 1 if issue_counts else 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--paper", required=True)
    ap.add_argument("--ours", required=True)
    ap.add_argument("--bukkit", default=None)
    ap.add_argument("--out", required=True)
    ap.add_argument("--round-label", default=None)
    ap.add_argument("--strict", action="store_true", help="require three complete and matching captures")
    ap.add_argument("--max-timing-delta", type=float, default=2.0, metavar="SECONDS",
                    help="maximum absolute timestamp delta in strict mode (default: 2.0)")
    args = ap.parse_args()
    if not math.isfinite(args.max_timing_delta) or args.max_timing_delta < 0:
        ap.error("--max-timing-delta must be finite and non-negative")

    os.makedirs(args.out, exist_ok=True)
    label = args.round_label or os.path.basename(os.path.normpath(args.out))
    if args.strict:
        return strict_compare(args, label)
    pa = load_target(args.paper)
    pb = load_target(args.ours)
    if not pa or not pb:
        print("[compare] 缺少端点数据: paper=%s ours=%s" % (bool(pa), bool(pb)), file=sys.stderr)
        return 2
    print("[compare] paper=%d 包  ours=%d 包" % (len(pa["packets"]), len(pb["packets"])), flush=True)

    ps = packet_set(pa, pb)
    od = order_diff(pa, pb)
    fd = {}
    add_field_diffs(pa, pb, od["pairs"], fd)
    td = timing_diff(pa, pb, od["pairs"])
    cd = counts_diff(pa, pb)
    cp = compression_diff(pa, pb)
    ud = undecoded_diff(pa, pb)

    sections = {"packet_set": ps, "order": {"ratio": od["ratio"], "pairs": od["pairs"],
                                            "op_counts": {k: len(od["ops"][k]) for k in ("delete", "insert", "replace")},
                                            "ops": {"delete": od["ops"]["delete"][:MAX_ORDER_RENDER],
                                                    "insert": od["ops"]["insert"][:MAX_ORDER_RENDER],
                                                    "replace": od["ops"]["replace"][:MAX_ORDER_RENDER]}},
                "fields": fd, "timing": td, "counts": cd, "compression": cp, "undecoded": ud}
    targets = {"paper": pa, "ours": pb}
    if args.bukkit:
        pbk = load_target(args.bukkit)
        if pbk:
            psb = packet_set(pbk, pb)
            fdb = {}
            odb = order_diff(pbk, pb)
            add_field_diffs(pbk, pb, odb["pairs"], fdb)
            sections["bukkit"] = {"packet_set": psb, "fields": fdb}
            targets["bukkit"] = pbk
            with open(os.path.join(args.out, "diff-bukkit-ours.json"), "w", encoding="utf-8") as f:
                json.dump({"bukkit_vs_ours": {"packet_set": psb, "fields": fdb,
                                              "order_ratio": odb["ratio"]}},
                          f, ensure_ascii=False, indent=2)
            print("[compare] bukkit=%d 包" % len(pbk["packets"]), flush=True)

    diff = {
        "round": label,
        "generated_at": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "targets": {k: {"capture": v["capture"], "packets": len(v["packets"]),
                        "captures": v["all_captures"], "other_connections": v["other_conns"],
                        "malformed_rows": v["malformed_rows"], "meta": v.get("meta")} for k, v in targets.items()},
        "packet_set": ps,
        "order": sections["order"],
        "fields": {k: v for k, v in fd.items() if k not in ("samples",)} | {"samples": fd["samples"]},
        "timing": td,
        "counts": cd,
        "compression": cp,
        "undecoded": ud,
    }
    with open(os.path.join(args.out, "diff-paper-ours.json"), "w", encoding="utf-8") as f:
        json.dump(diff, f, ensure_ascii=False, indent=2)

    for name in ("paper", "ours", "bukkit"):
        t = targets.get(name)
        if t:
            write_timeline(args.out, name, t)
    render_report(label, targets, args.out, sections)
    print("[compare] 已写出 report.md / diff-paper-ours.json 到 %s" % args.out, flush=True)
    print("[compare] 包集合多/少=%d/%d 数量不同=%d 字段差异=%d 编码差异=%d 顺序相似度=%.4f 解码失败=%d/%d"
          % (len(ps["only_paper"]), len(ps["only_ours"]), len(ps["count_diff"]),
             fd["field_diff_total"], fd["encoding_diff_total"], od["ratio"],
             ud["paper"]["count"], ud["ours"]["count"]), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
