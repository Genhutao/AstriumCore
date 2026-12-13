#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""P3-06 缺口审计工具（gap-audit）。

职责：静态扫描 java/rt/src/** 与 native/src/**，产出结构化缺口报告与可提交基线。
门禁（scripts/verify-gap.ps1）只做「当前报告 vs 基线」的比较，不做扫描。

用法：
  python tools/gap-audit/gap_audit.py scan       # 扫描并写 build/gap-audit/gap-report.{json,md}
  python tools/gap-audit/gap_audit.py baseline   # 扫描并写 tools/gap-audit/baseline.json（需 -Reason）

口径（重要，改口径必须先改 README 与基线）：
  * UOE 原始出现次数（uoe_occurrences_raw）：文本里 "UnsupportedOperationException" 的出现次数，
    含注释/文档。与历史 grep 口径一致（935 / 1178 / 1228 均为该口径）。
  * UOE 代码出现次数（uoe_occurrences_code）：排除注释后的出现次数（字符串内出现仍计入）。
  * UOE 抛出点（uoe_sites）：`throw new UnsupportedOperationException(...)` / `return new ...(...)`。
    区分：
      - 诚实 UOE（honest）：构造参数带说明文案（含「缺什么」为 strong，其余有说明为 context）；
      - 裸 UOE（bare）：无参数 / 空字符串 / null —— 调用方拿不到任何原因，门禁给 WARN。
  * 静默假值（silent fake returns）：方法体只有一条 `return null/false/0/...` 且方法体无注释，
    方法声明前也没有紧邻的文档注释。为了「宁可漏报不要误报」，多语句方法体一律不判；
    构造器/初始化块不参与。例外必须在 allowlist.json 里逐条登记（含理由）。
  * 空实现（empty impls）：方法（非构造器/初始化块）方法体为空（或只有注释）。
    方法体有注释、或声明前有紧邻文档注释 → 记为「有注释」，不算违规；
    其余必须在 allowlist.json 登记（含理由）。
  * 债务标记：只在注释/javadoc 文本里找 TODO / FIXME / XXX / HACK / 未实现 / 后续优化 / 待完善 /
    待实现 / 待补。UOE 文案里的「未实现」属于 UOE 面，不重复计入债务标记。
  * native/src：纳入 UOE 数量与债务标记；静默假值不适用（C++ `return false` 是错误路径惯例，
    误报不可控，按「宁可漏报不要误报」不纳入）；空实现只认 .cpp/.cc/.cxx/.c 里
    「函数签名 + 空函数体」（排除构造器初始化列表），由 allowlist 登记例外。

退出码：0 = 成功；1 = 扫描/写盘失败或 baseline 被拒（存在未登记缺口）；2 = 参数错误。
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
import re
import sys
from datetime import datetime, timezone

# ----------------------------------------------------------------------------
# 常量与正则
# ----------------------------------------------------------------------------

TOOL_VERSION = "1.0.0"
SCHEMA_VERSION = 1

UOE_TOKEN = "UnsupportedOperationException"

# 诚实 UOE 的 strong 标记：文案里明确写了「缺什么 / missing」
STRONG_MARKERS = ("缺", "missing", "Missing", "MISSING", "未实现")

# 静默假值：只认「方法体 = 单条 return <fake>;」这一种最保守形态。
# 不含 return true（可能是真实语义）；不含 new ArrayList<>()（空的不可变默认也常是真实值）。
FAKE_RETURN_RE = re.compile(
    r"^return\s+(?:"
    r"null|false|0|0L|0l|0\.0|0\.0f|0\.0d|0\.0F|0\.0D|"
    r'""|'
    r"''|"
    r"(?:java\.util\.)?Collections\.empty(?:List|Set|Map|SortedSet|SortedMap)\(\)|"
    r"(?:java\.util\.)?List\.of\(\)|(?:java\.util\.)?Set\.of\(\)|(?:java\.util\.)?Map\.of\(\)|"
    r"(?:java\.util\.)?Optional\.empty\(\)|"
    r"new\s+[A-Za-z_$][\w$.<>\[\]]*\s*\[\s*0\s*]"
    r")\s*;$"
)

JAVA_EXTS = (".java",)
NATIVE_EXTS = (".c", ".cc", ".cpp", ".cxx", ".h", ".hh", ".hpp", ".hxx", ".inl")
NATIVE_IMPL_EXTS = (".c", ".cc", ".cpp", ".cxx")

# Java 控制关键字：出现在 `(` 前时不是方法/构造器。
JAVA_CTRL = {
    "if", "for", "while", "switch", "catch", "synchronized", "try", "do", "else",
    "new", "return", "throw", "assert", "yield",
}

# 修饰符集合（判断构造器/返回类型用）。
JAVA_MODIFIERS = {
    "public", "private", "protected", "static", "final", "abstract", "synchronized",
    "native", "strictfp", "default", "transient", "volatile", "sealed", "non-sealed",
}

# 债务标记（值 = 展示名；顺序固定，报告里按此排序）
DEBT_MARKERS = (
    ("TODO", re.compile(r"\bTODO\b")),
    ("FIXME", re.compile(r"\bFIXME\b")),
    ("XXX", re.compile(r"\bXXX\b")),
    ("HACK", re.compile(r"\bHACK\b")),
    ("未实现", re.compile(r"未实现")),
    ("后续优化", re.compile(r"后续优化")),
    ("待完善", re.compile(r"待完善")),
    ("待实现", re.compile(r"待实现")),
    ("待补", re.compile(r"待补")),
)

# 允许清单里「静默假值」的匹配键：(file, method, value)
# 允许清单里「空实现」的匹配键：(file, signature)


# ----------------------------------------------------------------------------
# 基础文本工具
# ----------------------------------------------------------------------------

def read_text(path: str) -> str:
    """按 UTF-8(-BOM) 读取，保留原换行符（只分析，不写回源文件）。"""
    with io.open(path, "r", encoding="utf-8-sig", newline="") as f:
        return f.read()


def line_no(text: str, idx: int) -> int:
    return text.count("\n", 0, idx) + 1


def line_start(text: str, idx: int) -> int:
    return text.rfind("\n", 0, idx) + 1


def line_text(text: str, ln: int) -> str:
    lines = text.splitlines()
    if 1 <= ln <= len(lines):
        return lines[ln - 1].strip()
    return ""


def mask_source(text: str):
    """把 Java/C++ 源码里的注释与字符串内容空白化（保留换行与长度）。

    返回 (mask, noc, comments, strings)：
      mask      —— 注释 + 字符串内容都替换为空格（用于结构解析 / 代码出现次数）
      noc       —— 只把注释替换为空格（字符串原样，用于取 UOE 文案）
      comments  —— [(start, end, raw)]
      strings   —— [(start, end, raw)]
    支持 //、/* */、字符串 "..."、文本块 \"\"\"...\"\"\"、字符 '...'；反斜杠转义按 Java/C 规则近似处理。
    """
    n = len(text)
    mask = list(text)
    noc = list(text)
    comments = []
    strings = []
    i = 0

    def blank(buf, a, b):
        for k in range(a, b):
            if buf[k] != "\n":
                buf[k] = " "

    while i < n:
        c = text[i]
        # 行注释
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            j = i
            while j < n and text[j] != "\n":
                j += 1
            blank(mask, i, j)
            blank(noc, i, j)
            comments.append((i, j, text[i:j]))
            i = j
            continue
        # 块注释
        if c == "/" and i + 1 < n and text[i + 1] == "*":
            j = i
            while j < n:
                if text[j] == "*" and j + 1 < n and text[j + 1] == "/":
                    j += 2
                    break
                j += 1
            blank(mask, i, j)
            blank(noc, i, j)
            comments.append((i, j, text[i:j]))
            i = j
            continue
        # 字符串 / 文本块
        if c == '"':
            if text.startswith('"""', i):
                j = i + 3
                while j < n:
                    if text.startswith('"""', j):
                        j += 3
                        break
                    j += 1
                blank(mask, i, j)
                strings.append((i, j, text[i:j]))
                i = j
                continue
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == '"':
                    j += 1
                    break
                j += 1
            blank(mask, i + 1, max(i + 1, j - 1))
            strings.append((i, j, text[i:j]))
            i = j
            continue
        # 字符字面量
        if c == "'":
            j = i + 1
            while j < n:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == "'":
                    j += 1
                    break
                j += 1
            blank(mask, i + 1, max(i + 1, j - 1))
            strings.append((i, j, text[i:j]))
            i = j
            continue
        i += 1
    return "".join(mask), "".join(noc), comments, strings


def span_contains(spans, idx: int) -> bool:
    """二分查找 idx 是否落在某个 span 内（spans 按 start 升序）。"""
    lo, hi = 0, len(spans) - 1
    while lo <= hi:
        mid = (lo + hi) // 2
        a, b = spans[mid][0], spans[mid][1]
        if idx < a:
            hi = mid - 1
        elif idx >= b:
            lo = mid + 1
        else:
            return True
    return False


# ----------------------------------------------------------------------------
# 括号匹配 / 方法体识别
# ----------------------------------------------------------------------------

def forward_match(mask: str, open_idx: int, open_c: str, close_c: str) -> int:
    depth = 0
    for j in range(open_idx, len(mask)):
        ch = mask[j]
        if ch == open_c:
            depth += 1
        elif ch == close_c:
            depth -= 1
            if depth == 0:
                return j
    return -1


def enclosing_open(mask: str, pos: int, open_c: str, close_c: str) -> int:
    """返回 pos 之前（不含 pos）包住 pos 的最近一个未闭合 open_c 的下标。"""
    depth = 0
    j = pos - 1
    while j >= 0:
        ch = mask[j]
        if ch == close_c:
            depth += 1
        elif ch == open_c:
            if depth == 0:
                return j
            depth -= 1
        j -= 1
    return -1


def token_before(s: str, idx: int):
    """idx 之前跳空白后的最后一个 word / 单个字符。返回 (token, token_end_index)。"""
    i = idx - 1
    while i >= 0 and s[i].isspace():
        i -= 1
    if i < 0:
        return "", -1
    if s[i].isalnum() or s[i] in "_$":
        j = i
        while j >= 0 and (s[j].isalnum() or s[j] in "_$"):
            j -= 1
        return s[j + 1 : i + 1], i
    return s[i], i


def parse_method(mask: str, brace: int):
    """若 brace 处的 `{` 是「方法体/构造器体」的开括号，返回签名信息，否则 None。

    规则（保守）：
      * `{` 前一个 token 必须是 `)`；
      * 括号内配对前一个 token 必须是方法名（标识符、非控制关键字）；
      * 方法名前一个 token 不能是 `new`（匿名类）；
      * 排除带构造器初始化列表（Java 无；C++ 见 parse_native_function）。
    """
    w, idx = token_before(mask, brace)
    if w != ")":
        return None
    p = enclosing_open(mask, idx, "(", ")")
    if p < 0:
        return None
    name, nidx = token_before(mask, p)
    if not name or not (name[0].isalpha() or name[0] in "_$"):
        return None
    if name in JAVA_CTRL:
        return None
    prev, _ = token_before(mask, nidx)
    if prev == "new":
        return None
    # 返回类型（`void foo(...)` 的 void；构造器则前后是修饰符/`{`/`;`/`}`/`)`）
    prev2, _ = token_before(mask, nidx)
    ret = None
    if prev2 and prev2 not in JAVA_MODIFIERS and prev2 not in (")", ">", "]", ";"):
        ret = prev2
    return {"name": name, "return_type": ret, "param_open": p, "param_close": idx}


def enclosing_type_name(mask: str, pos: int) -> str:
    """向上找最近的 class/interface/enum/record 声明的简单名（用于识别构造器）。"""
    cur = pos
    while cur > 0:
        up = enclosing_open(mask, cur, "{", "}")
        if up < 0:
            return ""
        seg = mask[max(0, up - 800) : up]
        found = None
        for m in re.finditer(r"\b(class|interface|enum|record|@\s*interface)\s+([A-Za-z_$][\w$]*)", seg):
            found = m
        if found:
            return found.group(2)
        cur = up
    return ""


def has_doc_comment(text: str, sig_line_start: int) -> bool:
    """方法声明行之前是否有紧邻的文档注释（javadoc 或行注释，允许中间夹注解行）。

    只在「注释 → 注解* → 方法声明」紧邻（无空行）时算有注释；用于「空实现/假值必须有说明」的判定。
    """
    pos = sig_line_start
    while pos > 0:
        prev_end = pos - 1
        if prev_end < 0 or text[prev_end] != "\n":
            # 声明不在行首（极少见）：保守认为无文档
            return False
        prev_start = line_start(text, prev_end)
        line = text[prev_start:prev_end].strip()
        if line == "":
            return False
        if line.startswith("@"):
            pos = prev_start
            continue
        if line.startswith("//"):
            return True
        if line.endswith("*/"):
            return True
        if line.startswith("*"):
            pos = prev_start
            continue
        return False
    return False


def java_signature_params(mask: str, param_open: int, param_close: int) -> str:
    """把参数列表归一化为「仅类型」的签名参数串：`a, final b` → `TypeA,TypeB`。"""
    raw = mask[param_open + 1 : param_close]
    # 去掉参数注解（近似：@Foo / @Foo(...) / @Foo({...})）
    raw = re.sub(r"@[\w.$]+(?:\([^()]*\))?" , " ", raw)
    parts = []
    depth = 0
    cur = []
    for ch in raw:
        if ch in "<([":
            depth += 1
        elif ch in ">)]":
            depth -= 1
        if ch == "," and depth == 0:
            parts.append("".join(cur))
            cur = []
        else:
            cur.append(ch)
    if "".join(cur).strip():
        parts.append("".join(cur))
    types = []
    for p in parts:
        p = re.sub(r"\bfinal\b", " ", p)
        p = re.sub(r"\s+", " ", p).strip()
        if not p:
            continue
        m = re.match(r"^(.*?)(\.\.\.)?\s+[A-Za-z_$][\w$]*$", p)
        if m:
            t = (m.group(1) + (m.group(2) or "")).strip()
        else:
            t = p
        types.append(re.sub(r"\s+", "", t))
    return ",".join(types)


# ----------------------------------------------------------------------------
# UOE 分类
# ----------------------------------------------------------------------------

SITE_RE = re.compile(
    r"\b(throw|return)\s+new\s+(?:java\.lang\.)?UnsupportedOperationException\s*\("
)
NATIVE_SITE_RE = re.compile(
    r"throw_java\s*\(\s*[^,;]+,\s*\"java/lang/UnsupportedOperationException\"\s*(?:,\s*([^;]*?))?\)\s*;"
)


def extract_constructor_args(noc: str, mask: str, open_paren: int) -> str:
    """取 `(` 之后到配对 `)` 之前的原文（用 mask 配括号，避免字符串里的括号干扰）。"""
    close = forward_match(mask, open_paren, "(", ")")
    if close < 0:
        return ""
    return noc[open_paren + 1 : close]


def classify_uoe_message(args: str):
    """返回 (kind, message_text)：kind ∈ {"bare", "strong", "context"}。"""
    a = args.strip()
    if a == "" or a == "null":
        return "bare", ""
    literals = re.findall(r"\"((?:[^\"\\]|\\.)*)\"", a)
    literal_text = "".join(literals)
    # 去掉字符串字面量与 `+` 后剩下的表达式 -> 说明文案是动态拼的
    rest = re.sub(r"\"(?:[^\"\\]|\\.)*\"", "", a)
    rest = rest.replace("+", "").strip()
    if literal_text.strip() == "":
        if rest:
            # new UnsupportedOperationException(msg)、new UnsupportedOperationException(cause)
            return "context", ""
        return "bare", ""
    text = literal_text.strip()
    for marker in STRONG_MARKERS:
        if marker in literal_text:
            return "strong", text
    return "context", text


# ----------------------------------------------------------------------------
# 允许清单
# ----------------------------------------------------------------------------

def load_allowlist(path: str):
    """返回 (fake_map, empty_map, sha256, raw_entries_count)。

    fake_map:  {(file, method, value): justification}
    empty_map: {(file, signature): justification}
    """
    if not os.path.isfile(path):
        return {}, {}, "", 0
    with io.open(path, "rb") as f:
        raw = f.read()
    sha = hashlib.sha256(raw).hexdigest()
    data = json.loads(raw.decode("utf-8-sig"))
    fake_map = {}
    empty_map = {}
    n = 0
    for e in data.get("silent_fake_returns", []) or []:
        just = (e.get("justification") or "").strip()
        fake_map[(e["file"], e["method"], e["value"])] = just
        n += 1
    for e in data.get("empty_impls", []) or []:
        just = (e.get("justification") or "").strip()
        files = e.get("files") or ([e["file"]] if e.get("file") else [])
        for f in files:
            for sig in e.get("signatures", []) or []:
                empty_map[(f, sig)] = just
                n += 1
            if e.get("signature"):
                empty_map[(f, e["signature"])] = just
                n += 1
    return fake_map, empty_map, sha, n


# ----------------------------------------------------------------------------
# Java 扫描
# ----------------------------------------------------------------------------

def scan_java_file(abs_path: str, rel: str, fake_allow, empty_allow):
    """扫描单个 Java 文件；返回 (metrics, uoe_by_file, pkg_counter, sites_by_pkg, details)。"""
    text = read_text(abs_path)
    mask, noc, comments, strings = mask_source(text)
    line_cache = {}

    def ln(idx):
        key = idx
        if key not in line_cache:
            line_cache[key] = line_no(text, idx)
        return line_cache[key]

    raw = text.count(UOE_TOKEN)
    noc_cnt = noc.count(UOE_TOKEN)
    ident_cnt = mask.count(UOE_TOKEN)
    comment_only = raw - noc_cnt
    string_only = noc_cnt - ident_cnt

    sites = []
    for m in SITE_RE.finditer(noc):
        start = m.start()
        if span_contains(strings, start):
            continue  # 字符串里出现「throw new ...」这种罕见情况不计
        args = extract_constructor_args(noc, mask, m.end() - 1)
        kind, msg = classify_uoe_message(args)
        sites.append(
            {
                "file": rel,
                "line": ln(start),
                "column": start - line_start(text, start) + 1,
                "kind": m.group(1),  # throw / return
                "class": os.path.splitext(os.path.basename(rel))[0],
                "uoe_kind": kind,  # bare / strong / context
                "message": msg[:200],
            }
        )
    type_refs = noc_cnt - len(sites)

    # ---- 静默假值 / 空实现 ----
    fake_details = []
    fake_documented = 0
    for m in re.finditer(r"\breturn\s+[^;{}]*?;", noc):
        stmt = re.sub(r"\s+", " ", m.group(0)).strip()
        if not FAKE_RETURN_RE.match(stmt):
            continue
        b = enclosing_open(mask, m.start(), "{", "}")
        if b < 0:
            continue
        info = parse_method(mask, b)
        if not info:
            continue
        e = forward_match(mask, b, "{", "}")
        if e < 0:
            continue
        body_code = re.sub(r"\s+", "", mask[b + 1 : e])
        if body_code != re.sub(r"\s+", "", stmt):
            continue  # 只认「方法体就是这一条 return」的桩，避免误报
        body_comment = any(b < cs < e for cs, _, _ in comments)
        name_pos = mask.rfind(info["name"], 0, info["param_open"])
        doc = has_doc_comment(text, line_start(text, max(0, name_pos)))
        tname = enclosing_type_name(mask, b)
        stmt_key = re.sub(r"\s+", " ", stmt).strip()
        rec = {
            "file": rel,
            "line": ln(m.start()),
            "class": tname or os.path.splitext(os.path.basename(rel))[0],
            "method": info["name"],
            "value": stmt_key,
        }
        if body_comment or doc:
            fake_documented += 1
        elif (rel, info["name"], stmt_key) in fake_allow:
            rec["justification"] = fake_allow[(rel, info["name"], stmt_key)]
            fake_details.append(("allowed", rec, (rel, info["name"], stmt_key)))
        else:
            fake_details.append(("violation", rec, (rel, info["name"], stmt_key)))

    empty_details = []
    empty_documented = 0
    ctor_excluded = 0
    for m in re.finditer(r"\{", mask):
        b = m.start()
        info = parse_method(mask, b)
        if not info:
            continue
        e = forward_match(mask, b, "{", "}")
        if e < 0:
            continue
        body = mask[b + 1 : e]
        if body.strip().strip(";").strip() != "":
            continue
        tname = enclosing_type_name(mask, b)
        if tname and info["name"] == tname:
            ctor_excluded += 1
            continue
        body_comment = any(b < cs < e for cs, _, _ in comments)
        name_pos = mask.rfind(info["name"], 0, info["param_open"])
        doc = has_doc_comment(text, line_start(text, max(0, name_pos)))
        sig = "%s(%s)" % (info["name"], java_signature_params(mask, info["param_open"], info["param_close"]))
        rec = {
            "file": rel,
            "line": ln(b),
            "class": tname or os.path.splitext(os.path.basename(rel))[0],
            "method": info["name"],
            "signature": sig,
            "language": "java",
        }
        if body_comment or doc:
            empty_documented += 1
        elif (rel, sig) in empty_allow:
            rec["justification"] = empty_allow[(rel, sig)]
            empty_details.append(("allowed", rec, (rel, sig)))
        else:
            empty_details.append(("violation", rec, (rel, sig)))

    # ---- 债务标记（仅注释文本）----
    debt = []
    for cs, ce, ct in comments:
        for kind, pattern in DEBT_MARKERS:
            for mm in pattern.finditer(ct):
                debt.append(
                    {
                        "file": rel,
                        "line": ln(cs + mm.start()),
                        "kind": kind,
                        "text": ct[mm.start() : min(len(ct), mm.start() + 120)].replace("\r", " ").replace("\n", " ").strip(),
                    }
                )

    pkg = package_of(rel)
    bucket = bucket_of(rel)
    metrics = {
        "raw": raw,
        "noc": noc_cnt,
        "ident": ident_cnt,
        "comment_only": comment_only,
        "string_only": string_only,
        "sites": len(sites),
        "strong": sum(1 for s in sites if s["uoe_kind"] == "strong"),
        "context": sum(1 for s in sites if s["uoe_kind"] == "context"),
        "bare": sum(1 for s in sites if s["uoe_kind"] == "bare"),
        "type_refs": type_refs,
        "fake_documented": fake_documented,
        "empty_documented": empty_documented,
        "ctor_excluded": ctor_excluded,
    }
    return {
        "rel": rel,
        "pkg": pkg,
        "bucket": bucket,
        "metrics": metrics,
        "sites": sites,
        "fake_details": fake_details,
        "empty_details": empty_details,
        "debt": debt,
    }


def package_of(rel: str) -> str:
    if rel.startswith("java/rt/src/"):
        sub = rel[len("java/rt/src/") :]
        parts = sub.split("/")[:-1]
        return ".".join(parts) if parts else ""
    if rel.startswith("native/src/"):
        sub = rel[len("native/src/") :]
        parts = sub.split("/")[:-1]
        return ("native." + ".".join(parts)) if parts else "native"
    return ""


def bucket_of(rel: str) -> str:
    pkg = package_of(rel)
    if pkg.startswith("org.bukkit"):
        return "org.bukkit.*"
    if pkg.startswith("com.mcchajian.rt"):
        return "com.mcchajian.rt.*"
    if pkg.startswith("net.minecraftforge"):
        return "net.minecraftforge.*"
    if pkg.startswith("net.neoforged"):
        return "net.neoforged.*"
    if pkg.startswith("native"):
        # native/src/bridge/... → native/src/bridge
        sub = rel[len("native/src/") :] if rel.startswith("native/src/") else rel
        top = sub.split("/")[0] if "/" in sub else "root"
        return "native/src/" + top
    return pkg or "(default)"


# ----------------------------------------------------------------------------
# native 扫描
# ----------------------------------------------------------------------------

NATIVE_FUNC_RE = re.compile(
    r"^[ \t]*(?P<ret>(?:static\s+|inline\s+|virtual\s+|explicit\s+|constexpr\s+|extern\s+|"
    r"[A-Za-z_][\w:<>,\*&\s]*?)\b)"
    r"(?P<name>[A-Za-z_]\w*)\s*\((?P<params>[^;{}]*)\)\s*"
    r"(?:const\s*)?(?:noexcept\s*)?(?P<body>\{\s*(?://[^\n]*)?\s*\})\s*$"
)


def scan_native_file(abs_path: str, rel: str, empty_allow):
    text = read_text(abs_path)
    mask, noc, comments, strings = mask_source(text)
    line_cache = {}

    def ln(idx):
        if idx not in line_cache:
            line_cache[idx] = line_no(text, idx)
        return line_cache[idx]

    raw = text.count(UOE_TOKEN)
    noc_cnt = noc.count(UOE_TOKEN)
    ident_cnt = mask.count(UOE_TOKEN)
    comment_only = raw - noc_cnt
    string_only = noc_cnt - ident_cnt

    sites = []
    for m in NATIVE_SITE_RE.finditer(noc):
        if span_contains(strings, m.start()):
            continue
        args = (m.group(1) or "").strip()
        if not args or args == "nullptr" or args == "NULL":
            kind = "bare"
            msg = ""
        else:
            kind = "context"
            msg = args[:200]
        sites.append(
            {
                "file": rel,
                "line": ln(m.start()),
                "column": m.start() - line_start(text, m.start()) + 1,
                "kind": "throw_java",
                "class": os.path.basename(rel),
                "uoe_kind": kind,
                "message": msg,
            }
        )
    type_refs = noc_cnt - len(sites)

    # 空实现：只认 .cpp/.cc/.cxx/.c 中「函数签名 + 空函数体」，排除构造器初始化列表与类内构造器。
    empty_details = []
    empty_documented = 0
    ctor_excluded = 0
    if rel.endswith(NATIVE_IMPL_EXTS):
        # 本文件声明的 class/struct 名（构造器识别）
        type_names = set(re.findall(r"\b(?:class|struct)\s+([A-Za-z_]\w*)\b", mask))
        raw_lines = text.split("\n")
        for i, raw_line in enumerate(raw_lines):
            if "{" not in raw_line or "}" not in raw_line:
                continue
            m = NATIVE_FUNC_RE.match(raw_line)
            if not m:
                continue
            name = m.group("name")
            if name in JAVA_CTRL or name in ("else", "do", "try", "catch", "switch"):
                continue
            # 构造器（类内同名 / 带初始化列表的行不会匹配到这里，因为 `:` 在 `{` 前且签名不匹配）
            if name in type_names:
                ctor_excluded += 1
                continue
            params = re.sub(r"\s+", " ", m.group("params")).strip()
            # 参数归一化：去掉形参名（保守：已足够区分重载）
            sig = "%s(%s)" % (name, normalize_cpp_params(params))
            rec = {
                "file": rel,
                "line": i + 1,
                "class": next(iter(type_names)) if len(type_names) == 1 else "",
                "method": name,
                "signature": sig,
                "language": "native",
            }
            if (rel, sig) in empty_allow:
                rec["justification"] = empty_allow[(rel, sig)]
                empty_details.append(("allowed", rec, (rel, sig)))
            else:
                empty_details.append(("violation", rec, (rel, sig)))

    debt = []
    for cs, ce, ct in comments:
        for kind, pattern in DEBT_MARKERS:
            for mm in pattern.finditer(ct):
                debt.append(
                    {
                        "file": rel,
                        "line": ln(cs + mm.start()),
                        "kind": kind,
                        "text": ct[mm.start() : min(len(ct), mm.start() + 120)].replace("\r", " ").replace("\n", " ").strip(),
                    }
                )

    pkg = package_of(rel)
    bucket = bucket_of(rel)
    metrics = {
        "raw": raw,
        "noc": noc_cnt,
        "ident": ident_cnt,
        "comment_only": comment_only,
        "string_only": string_only,
        "sites": len(sites),
        "strong": sum(1 for s in sites if s["uoe_kind"] == "strong"),
        "context": sum(1 for s in sites if s["uoe_kind"] == "context"),
        "bare": sum(1 for s in sites if s["uoe_kind"] == "bare"),
        "type_refs": type_refs,
        "fake_documented": 0,
        "empty_documented": empty_documented,
        "ctor_excluded": ctor_excluded,
    }
    return {
        "rel": rel,
        "pkg": pkg,
        "bucket": bucket,
        "metrics": metrics,
        "sites": sites,
        "fake_details": [],
        "empty_details": empty_details,
        "debt": debt,
    }


def normalize_cpp_params(params: str) -> str:
    if not params.strip():
        return ""
    parts = []
    depth = 0
    cur = []
    for ch in params:
        if ch in "<([":
            depth += 1
        elif ch in ">)]":
            depth -= 1
        if ch == "," and depth == 0:
            parts.append("".join(cur))
            cur = []
        else:
            cur.append(ch)
    if "".join(cur).strip():
        parts.append("".join(cur))
    out = []
    for p in parts:
        p = re.sub(r"\s+", " ", p).strip()
        p = re.sub(r"\b(?:const|volatile|mutable)\b", " ", p)
        p = re.sub(r"\s+", " ", p).strip()
        # 去掉形参名：`std::string name` / `const Foo& f`
        m = re.match(r"^(.*?)(\*+|&+|&&)?\s+[A-Za-z_]\w*$", p)
        if m and m.group(1):
            p = (m.group(1) + (m.group(2) or "")).strip()
        p = re.sub(r"\s+", "", p)
        out.append(p)
    return ",".join(out)


# ----------------------------------------------------------------------------
# 汇总 / 报告
# ----------------------------------------------------------------------------

def iter_files(root: str, base: str, exts):
    base_abs = os.path.join(root, base.replace("/", os.sep))
    out = []
    for dirpath, dirnames, filenames in os.walk(base_abs):
        dirnames.sort()
        for f in sorted(filenames):
            if not f.endswith(exts):
                continue
            abs_path = os.path.join(dirpath, f)
            rel = os.path.relpath(abs_path, root).replace(os.sep, "/")
            out.append((abs_path, rel))
    return out


def build_report(root: str, allowlist_path: str) -> dict:
    fake_allow, empty_allow, allow_sha, allow_entries = load_allowlist(allowlist_path)

    java_files = iter_files(root, "java/rt/src", JAVA_EXTS)
    native_files = iter_files(root, "native/src", NATIVE_EXTS)

    totals = {
        "raw": 0, "noc": 0, "ident": 0, "comment_only": 0, "string_only": 0,
        "sites": 0, "strong": 0, "context": 0, "bare": 0, "type_refs": 0,
        "fake_documented": 0, "empty_documented": 0, "ctor_excluded": 0,
    }
    uoe_by_file = {}
    sites_by_pkg = {}
    uoe_by_pkg = {}
    all_sites = []
    fake_allowed, fake_violations = [], []
    empty_allowed, empty_violations = [], []
    debt_markers = []

    def merge(one):
        for k in totals:
            totals[k] += one["metrics"][k]
        uoe_by_file[one["rel"]] = {
            "raw": one["metrics"]["raw"],
            "code": one["metrics"]["noc"],
            "sites": one["metrics"]["sites"],
        }
        if one["metrics"]["raw"]:
            b = one["bucket"]
            uoe_by_pkg[b] = uoe_by_pkg.get(b, 0) + one["metrics"]["raw"]
            sites_by_pkg[b] = sites_by_pkg.get(b, 0) + one["metrics"]["sites"]
        all_sites.extend(one["sites"])
        for kind, rec, key in one["fake_details"]:
            (fake_allowed if kind == "allowed" else fake_violations).append(rec)
        for kind, rec, key in one["empty_details"]:
            (empty_allowed if kind == "allowed" else empty_violations).append(rec)
        debt_markers.extend(one["debt"])

    for abs_path, rel in java_files:
        merge(scan_java_file(abs_path, rel, fake_allow, empty_allow))
    for abs_path, rel in native_files:
        merge(scan_native_file(abs_path, rel, empty_allow))

    # 允许清单里未被命中的条目（源码已修好 / 登记过期）→ 提示清理
    matched_fake = {(r["file"], r["method"], r["value"]) for r in fake_allowed}
    matched_empty = {(r["file"], r["signature"]) for r in empty_allowed}
    stale = []
    for key, just in sorted(fake_allow.items()):
        if key not in matched_fake:
            stale.append(
                {
                    "kind": "silent_fake_returns",
                    "entry": "%s :: %s -> %s" % key,
                    "justification": just,
                }
            )
    for key, just in sorted(empty_allow.items()):
        if key not in matched_empty:
            stale.append(
                {
                    "kind": "empty_impls",
                    "entry": "%s :: %s" % key,
                    "justification": just,
                }
            )

    # 债务标记按 (file, kind) 计数
    debt_by_kind = {}
    for mk in DEBT_MARKERS:
        debt_by_kind[mk[0]] = 0
    for d in debt_markers:
        debt_by_kind[d["kind"]] = debt_by_kind.get(d["kind"], 0) + 1

    bare_sites = [s for s in all_sites if s["uoe_kind"] == "bare"]
    bare_sites.sort(key=lambda s: (s["file"], s["line"]))

    metrics = {
        "uoe_occurrences_raw": totals["raw"],
        "uoe_occurrences_code": totals["noc"],
        "uoe_comment_only": totals["comment_only"],
        "uoe_string_only": totals["string_only"],
        "uoe_sites": totals["sites"],
        "uoe_sites_honest": totals["strong"] + totals["context"],
        "uoe_sites_honest_strong": totals["strong"],
        "uoe_sites_honest_context": totals["context"],
        "uoe_sites_bare": totals["bare"],
        "uoe_non_site_refs": totals["type_refs"],
        "silent_fake_returns_detected": len(fake_allowed) + len(fake_violations),
        "silent_fake_returns_allowed": len(fake_allowed),
        "silent_fake_returns_unallowed": len(fake_violations),
        "silent_fake_returns_documented": totals["fake_documented"],
        "empty_impls_detected": len(empty_allowed) + len(empty_violations),
        "empty_impls_allowed": len(empty_allowed),
        "empty_impls_unallowed": len(empty_violations),
        "empty_impls_documented": totals["empty_documented"],
        "constructors_excluded": totals["ctor_excluded"],
        "debt_markers_total": len(debt_markers),
        "debt_markers_by_kind": debt_by_kind,
    }

    report = {
        "schema": SCHEMA_VERSION,
        "tool": "tools/gap-audit/gap_audit.py",
        "tool_version": TOOL_VERSION,
        "generated_at": now_iso(),
        "root": root.replace(os.sep, "/"),
        "scan_roots": {
            "java": "java/rt/src",
            "native": "native/src",
            "java_files": len(java_files),
            "native_files": len(native_files),
        },
        "allowlist": {
            "path": relpath(root, allowlist_path),
            "sha256": allow_sha,
            "entries": allow_entries,
            "matched_entries": len(matched_fake) + len(matched_empty),
            "stale_entries": stale,
        },
        "metrics": metrics,
        "uoe_by_package": dict(sorted(uoe_by_pkg.items())),
        "uoe_sites_by_package": dict(sorted(sites_by_pkg.items())),
        "uoe_by_file": dict(sorted(uoe_by_file.items())),
        "bare_uoe_sites": bare_sites,
        "silent_fake_returns": {"allowed": fake_allowed, "violations": fake_violations},
        "empty_impls": {"allowed": empty_allowed, "violations": empty_violations},
        "debt_markers": sorted(debt_markers, key=lambda d: (d["file"], d["line"], d["kind"])),
    }
    return report


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def relpath(root: str, path: str) -> str:
    try:
        return os.path.relpath(path, root).replace(os.sep, "/")
    except ValueError:
        return path.replace(os.sep, "/")


def write_json(path: str, data: dict):
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    text = json.dumps(data, ensure_ascii=False, indent=2, sort_keys=False) + "\n"
    with io.open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def md_table(headers, rows):
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join([" --- "] * len(headers)) + "|"]
    for r in rows:
        out.append("| " + " | ".join(str(x) for x in r) + " |")
    return out


def build_markdown(report: dict) -> str:
    m = report["metrics"]
    lines = []
    lines.append("# 缺口审计报告（P3-06）")
    lines.append("")
    lines.append("- 生成时间：%s" % report["generated_at"])
    lines.append("- 工具：`%s` v%s" % (report["tool"], report["tool_version"]))
    lines.append(
        "- 扫描根：`java/rt/src`（%d 文件）+ `native/src`（%d 文件）"
        % (report["scan_roots"]["java_files"], report["scan_roots"]["native_files"])
    )
    lines.append("- 允许清单：`%s`（sha256 `%s`，%d 条）" % (
        report["allowlist"]["path"],
        report["allowlist"]["sha256"][:16],
        report["allowlist"]["entries"],
    ))
    lines.append("")
    lines.append("## 一、总览")
    lines.append("")
    lines.extend(
        md_table(
            ["指标", "数值", "口径 / 门禁含义"],
            [
                ["UOE 出现次数（原始，含注释）", m["uoe_occurrences_raw"], "与历史 grep 口径一致（935/1178/1228）"],
                ["UOE 出现次数（代码，不含注释）", m["uoe_occurrences_code"], "缺口实际代码面"],
                ["UOE 抛出点（throw/return new）", m["uoe_sites"], "默认 INFO（涨了点名文件）；-StrictUoe 下 FAIL"],
                ["　├ 诚实 UOE（有说明）", m["uoe_sites_honest"], "strong %d + context %d" % (m["uoe_sites_honest_strong"], m["uoe_sites_honest_context"])],
                ["　└ 裸 UOE（无说明）", m["uoe_sites_bare"], "门禁 WARN：应补「缺什么」"],
                ["非抛出引用（catch/throws/类型声明）", m["uoe_non_site_refs"], "不是缺口，仅计数"],
                ["静默假值（未登记）", m["silent_fake_returns_unallowed"], "**门禁 FAIL：硬红线必须为 0**"],
                ["静默假值（已登记契约默认值）", m["silent_fake_returns_allowed"], "allowlist 逐条登记"],
                ["静默假值（有注释/文档）", m["silent_fake_returns_documented"], "按 ADR-6 允许"],
                ["空实现（未登记）", m["empty_impls_unallowed"], "门禁 WARN：必须有注释或登记"],
                ["空实现（已登记 no-op）", m["empty_impls_allowed"], "allowlist 逐条登记"],
                ["空实现（有注释/文档）", m["empty_impls_documented"], "允许"],
                ["构造器（不计空实现）", m["constructors_excluded"], "Java 私有构造器 / native 类构造器"],
                ["债务标记总数", m["debt_markers_total"], "TODO/FIXME/未实现/后续优化/待完善…"],
            ],
        )
    )
    lines.append("")
    lines.append("## 二、UOE 按包统计")
    lines.append("")
    rows = []
    for bucket, cnt in sorted(report["uoe_by_package"].items(), key=lambda kv: (-kv[1], kv[0])):
        rows.append([bucket, cnt, report["uoe_sites_by_package"].get(bucket, 0)])
    lines.extend(md_table(["包 / 子系统", "UOE 出现（原始）", "UOE 抛出点"], rows))
    lines.append("")
    lines.append("## 三、UOE Top 文件")
    lines.append("")
    top = sorted(report["uoe_by_file"].items(), key=lambda kv: (-kv[1]["raw"], kv[0]))[:20]
    lines.extend(md_table(["文件", "原始", "代码", "抛出点"], [[f, v["raw"], v["code"], v["sites"]] for f, v in top]))
    lines.append("")
    lines.append("## 四、裸 UOE 清单（无说明，应补「缺什么」）")
    lines.append("")
    if report["bare_uoe_sites"]:
        lines.extend(
            md_table(
                ["文件", "行", "类", "形态"],
                [[s["file"], s["line"], s["class"], s["kind"]] for s in report["bare_uoe_sites"]],
            )
        )
    else:
        lines.append("无（全部 UOE 都带说明）。")
    lines.append("")
    lines.append("## 五、静默假值（未登记的必须为 0）")
    lines.append("")
    viol = report["silent_fake_returns"]["violations"]
    if viol:
        lines.extend(md_table(["文件", "行", "类", "方法", "返回值"], [[v["file"], v["line"], v["class"], v["method"], v["value"]] for v in viol]))
    else:
        lines.append("未登记违规：0。")
    lines.append("")
    allowed = report["silent_fake_returns"]["allowed"]
    if allowed:
        lines.append("已登记（allowlist 逐条理由）共 %d 处：" % len(allowed))
        lines.append("")
        lines.extend(md_table(["文件", "行", "方法", "返回值", "理由"], [[a["file"], a["line"], a["method"], a["value"], a.get("justification", "")] for a in allowed]))
    lines.append("")
    lines.append("## 六、空实现（未登记的必须为 0）")
    lines.append("")
    ev = report["empty_impls"]["violations"]
    if ev:
        lines.extend(md_table(["文件", "行", "方法", "签名"], [[v["file"], v["line"], v["method"], v["signature"]] for v in ev]))
    else:
        lines.append("未登记违规：0。")
    lines.append("")
    ea = report["empty_impls"]["allowed"]
    if ea:
        by_file = {}
        for a in ea:
            by_file.setdefault(a["file"], []).append(a)
        lines.append("已登记（allowlist）共 %d 处，按文件：" % len(ea))
        lines.append("")
        for f, items in sorted(by_file.items()):
            lines.append("- `%s`：%d 处（%s）" % (f, len(items), items[0].get("justification", "")))
    lines.append("")
    lines.append("## 七、债务标记")
    lines.append("")
    lines.extend(md_table(["标记", "数量"], [[k, v] for k, v in m["debt_markers_by_kind"].items()]))
    lines.append("")
    if report["debt_markers"]:
        lines.extend(
            md_table(
                ["文件", "行", "标记", "原文"],
                [[d["file"], d["line"], d["kind"], d["text"][:100]] for d in report["debt_markers"]],
            )
        )
    lines.append("")
    lines.append("## 八、允许清单状态")
    lines.append("")
    stale = report["allowlist"]["stale_entries"]
    if stale:
        lines.append("过期条目（源码已不再命中，建议清理）：%d 条" % len(stale))
        lines.append("")
        lines.extend(md_table(["类别", "条目", "原理由"], [[s["kind"], s["entry"], s["justification"]] for s in stale]))
    else:
        lines.append("全部命中，无过期条目。")
    lines.append("")
    return "\n".join(lines) + "\n"


# ----------------------------------------------------------------------------
# 基线
# ----------------------------------------------------------------------------

def build_baseline(report: dict, previous: dict, reason: str) -> dict:
    m = report["metrics"]
    history = []
    if isinstance(previous, dict):
        history = list(previous.get("history") or [])
    entry = {
        "generated_at": report["generated_at"],
        "uoe_occurrences_raw": m["uoe_occurrences_raw"],
        "uoe_occurrences_code": m["uoe_occurrences_code"],
        "uoe_sites": m["uoe_sites"],
        "uoe_sites_bare": m["uoe_sites_bare"],
        "reason": reason,
    }
    history.append(entry)
    debt_compact = [
        {"file": d["file"], "kind": d["kind"], "text": d["text"]}
        for d in report["debt_markers"]
    ]
    return {
        "schema": SCHEMA_VERSION,
        "tool": "tools/gap-audit/gap_audit.py",
        "tool_version": TOOL_VERSION,
        "generated_at": report["generated_at"],
        "generated_by": "python tools/gap-audit/gap_audit.py baseline --reason \"...\"",
        "note": (
            "P3-06 缺口门禁基线（可提交）。门禁规则见 tools/gap-audit/README.md 与 scripts/verify-gap.ps1："
            "UOE 抛出点 / 静默假值 / 空实现只许减不许增；新增 TODO/FIXME 仅 WARN。"
            "任何 UOE 增加都必须同时更新本文件并在这里的 history 写清理由。"
            "扫描根严格为 java/rt/src + native/src。"
        ),
        "scan_roots": report["scan_roots"],
        "metrics": {
            "uoe_occurrences_raw": m["uoe_occurrences_raw"],
            "uoe_occurrences_code": m["uoe_occurrences_code"],
            "uoe_comment_only": m["uoe_comment_only"],
            "uoe_sites": m["uoe_sites"],
            "uoe_sites_honest": m["uoe_sites_honest"],
            "uoe_sites_honest_strong": m["uoe_sites_honest_strong"],
            "uoe_sites_honest_context": m["uoe_sites_honest_context"],
            "uoe_sites_bare": m["uoe_sites_bare"],
            "uoe_non_site_refs": m["uoe_non_site_refs"],
            "silent_fake_returns_allowed": m["silent_fake_returns_allowed"],
            "silent_fake_returns_unallowed": m["silent_fake_returns_unallowed"],
            "silent_fake_returns_documented": m["silent_fake_returns_documented"],
            "empty_impls_allowed": m["empty_impls_allowed"],
            "empty_impls_unallowed": m["empty_impls_unallowed"],
            "empty_impls_documented": m["empty_impls_documented"],
            "constructors_excluded": m["constructors_excluded"],
            "debt_markers_total": m["debt_markers_total"],
            "debt_markers_by_kind": dict(m["debt_markers_by_kind"]),
        },
        "uoe_by_package": report["uoe_by_package"],
        "uoe_sites_by_package": report["uoe_sites_by_package"],
        "uoe_by_file": report["uoe_by_file"],
        "debt_markers": debt_compact,
        "allowlist_sha256": report["allowlist"]["sha256"],
        "history": history,
        "history_note": (
            "历史数字：文档 836 → legacy-sweep 实测 935（纯 grep 口径）→ mcworld-truth 把 126 处静默假值"
            "转成诚实 UOE 后 1178 → 其它并行整改后任务书口径 1228。"
            "本工具在声明扫描根内实测 1225（java/rt/src）+ 2（native/src）= 1227；"
            "任务书的 1228 多出的 1 处是 java/demo/src 的 catch 引用（不在声明扫描根内），故不计入；"
            "为保证门禁零松弛，基线取实测值，绝不预留 +1。"
        ),
    }


# ----------------------------------------------------------------------------
# CLI
# ----------------------------------------------------------------------------

def find_root() -> str:
    here = os.path.dirname(os.path.abspath(__file__))
    return os.path.abspath(os.path.join(here, "..", ".."))


def cmd_scan(args, root):
    allow = args.allowlist or os.path.join(root, "tools", "gap-audit", "allowlist.json")
    out_dir = args.out_dir or os.path.join(root, "build", "gap-audit")
    report = build_report(root, allow)
    write_json(os.path.join(out_dir, "gap-report.json"), report)
    md_path = os.path.join(out_dir, "gap-report.md")
    os.makedirs(out_dir, exist_ok=True)
    with io.open(md_path, "w", encoding="utf-8", newline="\n") as f:
        f.write(build_markdown(report))
    if not args.quiet:
        print_summary(report, md_path)
    return 0


def print_summary(report: dict, md_path: str):
    m = report["metrics"]
    print("[gap-audit] root       = %s" % report["root"])
    print(
        "[gap-audit] 扫描根     = java/rt/src (%d 文件) + native/src (%d 文件)"
        % (report["scan_roots"]["java_files"], report["scan_roots"]["native_files"])
    )
    print(
        "[gap-audit] UOE        = 原始 %d / 代码 %d / 抛出点 %d（诚实 %d：strong %d + context %d；裸 %d）"
        % (
            m["uoe_occurrences_raw"],
            m["uoe_occurrences_code"],
            m["uoe_sites"],
            m["uoe_sites_honest"],
            m["uoe_sites_honest_strong"],
            m["uoe_sites_honest_context"],
            m["uoe_sites_bare"],
        )
    )
    print(
        "[gap-audit] 静默假值   = 检测 %d（允许 %d + 文档 %d）→ 未登记 %d"
        % (
            m["silent_fake_returns_detected"],
            m["silent_fake_returns_allowed"],
            m["silent_fake_returns_documented"],
            m["silent_fake_returns_unallowed"],
        )
    )
    print(
        "[gap-audit] 空实现     = 检测 %d（允许 %d + 文档 %d + 构造器 %d）→ 未登记 %d"
        % (
            m["empty_impls_detected"],
            m["empty_impls_allowed"],
            m["empty_impls_documented"],
            m["constructors_excluded"],
            m["empty_impls_unallowed"],
        )
    )
    print("[gap-audit] 债务标记   = %d %s" % (m["debt_markers_total"], json.dumps(m["debt_markers_by_kind"], ensure_ascii=False)))
    print("[gap-audit] 报告       = %s" % os.path.relpath(md_path, report["root"]).replace(os.sep, "/"))


def cmd_baseline(args, root):
    allow = args.allowlist or os.path.join(root, "tools", "gap-audit", "allowlist.json")
    baseline_path = args.baseline or os.path.join(root, "tools", "gap-audit", "baseline.json")
    if not args.reason or not args.reason.strip():
        print("[gap-audit] ERROR: baseline 必须带 --reason（记录为什么允许这批数字）", file=sys.stderr)
        return 2
    report = build_report(root, allow)
    m = report["metrics"]
    # 硬红线：未登记的静默假值绝不允许进入基线。空实现按门禁策略是 WARN 级，
    # 允许带数字进入基线（门禁会盯住「未登记空实现增加」）。
    if m["silent_fake_returns_unallowed"]:
        print(
            "[gap-audit] ERROR: 存在 %d 处未登记静默假值，拒绝生成基线。"
            " 请先修代码，或在 tools/gap-audit/allowlist.json 里逐条登记理由。"
            % m["silent_fake_returns_unallowed"],
            file=sys.stderr,
        )
        for v in report["silent_fake_returns"]["violations"]:
            print("  - %s:%d %s -> %s" % (v["file"], v["line"], v["method"], v["value"]), file=sys.stderr)
        return 1
    if m["empty_impls_unallowed"]:
        print(
            "[gap-audit] WARN: 有 %d 处未登记空实现（门禁为 WARN 级，带数字入基线）。"
            % m["empty_impls_unallowed"],
            file=sys.stderr,
        )
    previous = {}
    if os.path.isfile(baseline_path):
        try:
            with io.open(baseline_path, "r", encoding="utf-8-sig") as f:
                previous = json.load(f)
        except Exception as e:  # 旧基线坏了就重建，但提示
            print("[gap-audit] WARN: 旧基线无法解析（%s），将重建" % e, file=sys.stderr)
    baseline = build_baseline(report, previous, args.reason.strip())
    write_json(baseline_path, baseline)
    print("[gap-audit] 基线已写：%s" % relpath(root, baseline_path))
    print(
        "[gap-audit]   UOE 原始 %d / 代码 %d / 抛出点 %d（诚实 %d + 裸 %d）"
        % (m["uoe_occurrences_raw"], m["uoe_occurrences_code"], m["uoe_sites"], m["uoe_sites_honest"], m["uoe_sites_bare"])
    )
    print(
        "[gap-audit]   静默假值允许 %d / 空实现允许 %d / 债务标记 %d / allowlist sha %s"
        % (m["silent_fake_returns_allowed"], m["empty_impls_allowed"], m["debt_markers_total"], report["allowlist"]["sha256"][:16])
    )
    print("[gap-audit]   history 共 %d 条，最新理由：%s" % (len(baseline["history"]), baseline["history"][-1]["reason"]))
    return 0


def main(argv=None):
    # Windows 控制台/管道默认走 ANSI 代码页（中文系统是 GBK），会把中文输出打成乱码。
    # 统一强制 UTF-8，调用方（verify-gap.ps1）已把 [Console]::OutputEncoding 设为 UTF-8 对接。
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except Exception:
            pass
    parser = argparse.ArgumentParser(description="P3-06 缺口审计（UOE / 静默假值 / 空实现 / 债务标记）")
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--root", default="", help="仓库根（默认由脚本位置推断）")
    common.add_argument("--allowlist", default="", help="allowlist.json 路径")
    common.add_argument("--quiet", action="store_true", help="只写报告不打印摘要")
    sub = parser.add_subparsers(dest="cmd")

    p_scan = sub.add_parser("scan", parents=[common], help="扫描并写 build/gap-audit/gap-report.{json,md}")
    p_scan.add_argument("--out-dir", default="", help="报告输出目录（默认 build/gap-audit）")

    p_base = sub.add_parser("baseline", parents=[common], help="扫描并写基线（必须 --reason）")
    p_base.add_argument("--baseline", default="", help="baseline.json 输出路径")
    p_base.add_argument("--reason", default="", help="为什么更新基线（必填，写入 history）")

    args = parser.parse_args(argv)
    if not args.cmd:
        parser.print_help()
        return 2
    root = os.path.abspath(args.root) if args.root else find_root()
    if not os.path.isdir(os.path.join(root, "java", "rt", "src")):
        print("[gap-audit] ERROR: 根目录不正确（缺 java/rt/src）：%s" % root, file=sys.stderr)
        return 2
    try:
        if args.cmd == "scan":
            return cmd_scan(args, root)
        if args.cmd == "baseline":
            return cmd_baseline(args, root)
        return 2
    except Exception as e:
        import traceback

        traceback.print_exc()
        print("[gap-audit] ERROR: %s" % e, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
