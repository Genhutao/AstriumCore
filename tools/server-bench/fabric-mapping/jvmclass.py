#!/usr/bin/env python3
"""Minimal dependency-free JVM class-file reader for the Fabric mapping / coverage tools.

Used by:
* ``build_merged_mapping.py``  -- hierarchy (super/interfaces) and declared member set of the
  obfuscated server jar, to resolve Fabric's omitted override entries and to verify that the
  merged mapping covers every real member of every server class.
* ``coverage.py`` -- constant-pool references of heavy-pack mod jars (class / method / field /
  descriptor references in the intermediary namespace).

Only ``struct`` and ``zipfile`` are used; no ASM / javap subprocesses.
"""

from __future__ import annotations

import re
import struct
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

# JVM access flags
ACC_PUBLIC = 0x0001
ACC_PRIVATE = 0x0002
ACC_PROTECTED = 0x0004
ACC_STATIC = 0x0008
ACC_FINAL = 0x0010
ACC_SUPER = 0x0020
ACC_BRIDGE = 0x0040
ACC_INTERFACE = 0x0200
ACC_ABSTRACT = 0x0400
ACC_SYNTHETIC = 0x1000
ACC_ENUM = 0x4000

CONSTANT_Utf8 = 1
CONSTANT_Integer = 3
CONSTANT_Float = 4
CONSTANT_Long = 5
CONSTANT_Double = 6
CONSTANT_Class = 7
CONSTANT_String = 8
CONSTANT_Fieldref = 9
CONSTANT_Methodref = 10
CONSTANT_InterfaceMethodref = 11
CONSTANT_NameAndType = 12
CONSTANT_MethodHandle = 15
CONSTANT_MethodType = 16
CONSTANT_Dynamic = 17
CONSTANT_InvokeDynamic = 18
CONSTANT_Module = 19
CONSTANT_Package = 20


@dataclass
class Member:
    name: str
    desc: str
    access: int

    @property
    def is_static(self) -> bool:
        return bool(self.access & ACC_STATIC)

    @property
    def is_synthetic(self) -> bool:
        return bool(self.access & (ACC_SYNTHETIC | ACC_BRIDGE))


@dataclass
class ClassInfo:
    name: str
    super_name: str | None
    interfaces: list[str]
    access: int
    fields: list[Member] = field(default_factory=list)
    methods: list[Member] = field(default_factory=list)

    @property
    def is_interface(self) -> bool:
        return bool(self.access & ACC_INTERFACE)

    @property
    def is_abstract(self) -> bool:
        return bool(self.access & ACC_ABSTRACT)


@dataclass
class ClassRefs:
    """Constant-pool references of one mod class file (intermediary namespace)."""

    name: str
    super_name: str | None
    interfaces: list[str]
    # CONSTANT_Class entries (plain internal names and array descriptors decoded to element names)
    class_consts: set[str] = field(default_factory=set)
    # (owner, name, desc) of fieldref / methodref / interfacemethodref
    field_refs: list[tuple[str, str, str]] = field(default_factory=list)
    method_refs: list[tuple[str, str, str]] = field(default_factory=list)
    # every net/minecraft/class_* token seen in any Utf8 (descriptors, signatures, generics)
    class_tokens: set[str] = field(default_factory=set)
    # raw method/field descriptor strings (for descriptor class extraction)
    descriptors: set[str] = field(default_factory=set)

    @property
    def is_minecraft_free(self) -> bool:
        return not self.class_tokens and not self.class_consts


def _read_constant_pool(data: bytes, pos: int):
    cp_count = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    cp: list = [None] * cp_count
    i = 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        if tag == CONSTANT_Utf8:
            length = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            cp[i] = data[pos:pos + length].decode("utf-8", "replace")
            pos += length
        elif tag in (CONSTANT_Integer, CONSTANT_Float):
            pos += 4
        elif tag in (CONSTANT_Long, CONSTANT_Double):
            pos += 8
            i += 1
        elif tag in (CONSTANT_Class, CONSTANT_String, CONSTANT_MethodType,
                     CONSTANT_Module, CONSTANT_Package):
            cp[i] = struct.unpack_from(">H", data, pos)[0]
            pos += 2
        elif tag in (CONSTANT_Fieldref, CONSTANT_Methodref, CONSTANT_InterfaceMethodref,
                     CONSTANT_NameAndType, CONSTANT_Dynamic, CONSTANT_InvokeDynamic):
            cp[i] = (struct.unpack_from(">H", data, pos)[0],
                     struct.unpack_from(">H", data, pos + 2)[0])
            pos += 4
        elif tag == CONSTANT_MethodHandle:
            pos += 3
        else:
            raise ValueError(f"unsupported constant-pool tag {tag} at offset {pos - 1}")
        i += 1
    return cp, pos


def _utf8(cp, idx) -> str | None:
    if idx <= 0 or idx >= len(cp):
        return None
    return cp[idx] if isinstance(cp[idx], str) else None


def _class_name(cp, idx) -> str | None:
    if idx <= 0 or idx >= len(cp):
        return None
    raw = cp[idx]
    if isinstance(raw, int):
        return _utf8(cp, raw)
    return None


def _name_and_type(cp, idx) -> tuple[str | None, str | None]:
    raw = cp[idx]
    if isinstance(raw, tuple):
        return _utf8(cp, raw[0]), _utf8(cp, raw[1])
    return None, None


def _member_ref(cp, idx):
    raw = cp[idx]
    if isinstance(raw, tuple):
        owner = _class_name(cp, raw[0])
        name, desc = _name_and_type(cp, raw[1])
        return owner, name, desc
    return None, None, None


def _skip_attributes(data: bytes, pos: int, count: int) -> int:
    """Skip ``count`` attribute_info entries starting at ``pos``."""
    for _ in range(count):
        length = struct.unpack_from(">I", data, pos + 2)[0]
        pos += 6 + length
    return pos


def _parse_members(data: bytes, pos: int, cp):
    count = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    out = []
    for _ in range(count):
        access, name_idx, desc_idx, attr_count = struct.unpack_from(">HHHH", data, pos)
        pos += 8
        out.append(Member(_utf8(cp, name_idx), _utf8(cp, desc_idx), access))
        pos = _skip_attributes(data, pos, attr_count)
    return out, pos


def parse_class(data: bytes) -> ClassInfo:
    if data[:4] != b"\xca\xfe\xba\xbe":
        raise ValueError("not a class file")
    cp, pos = _read_constant_pool(data, 8)
    access, this_idx, super_idx, iface_count = struct.unpack_from(">HHHH", data, pos)
    pos += 8
    name = _class_name(cp, this_idx)
    super_name = _class_name(cp, super_idx) if super_idx else None
    interfaces = []
    for _ in range(iface_count):
        interfaces.append(_class_name(cp, struct.unpack_from(">H", data, pos)[0]))
        pos += 2
    fields, pos = _parse_members(data, pos, cp)
    methods, pos = _parse_members(data, pos, cp)
    return ClassInfo(name=name, super_name=super_name, interfaces=interfaces,
                     access=access, fields=fields, methods=methods)


def parse_refs(data: bytes) -> ClassRefs:
    """Parse one class file and collect its constant-pool references."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        raise ValueError("not a class file")
    cp, pos = _read_constant_pool(data, 8)
    access, this_idx, super_idx, iface_count = struct.unpack_from(">HHHH", data, pos)
    pos += 8
    name = _class_name(cp, this_idx)
    super_name = _class_name(cp, super_idx) if super_idx else None
    interfaces = []
    for _ in range(iface_count):
        interfaces.append(_class_name(cp, struct.unpack_from(">H", data, pos)[0]))
        pos += 2
    refs = ClassRefs(name=name, super_name=super_name, interfaces=interfaces)

    # Second pass over the constant pool: the compact cp[] above loses tags (a Class entry
    # is just an int, a NameAndType a tuple), so classify refs by re-reading the tag stream.
    pos = 8
    cp_count = struct.unpack_from(">H", data, pos)[0]
    pos += 2
    i = 1
    while i < cp_count:
        tag = data[pos]
        pos += 1
        if tag == CONSTANT_Utf8:
            length = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            s = data[pos:pos + length].decode("utf-8", "replace")
            pos += length
            if "net/minecraft/class_" in s:
                # descriptors / signatures / generic strings: extract every class token
                for tok in re.findall(r"net/minecraft/class_\d+", s):
                    refs.class_tokens.add(tok)
                if s.startswith("(") or "Lnet/minecraft/" in s:
                    refs.descriptors.add(s)
        elif tag in (CONSTANT_Integer, CONSTANT_Float):
            pos += 4
        elif tag in (CONSTANT_Long, CONSTANT_Double):
            pos += 8
            i += 1
        elif tag in (CONSTANT_Class, CONSTANT_String, CONSTANT_MethodType,
                     CONSTANT_Module, CONSTANT_Package):
            idx = struct.unpack_from(">H", data, pos)[0]
            pos += 2
            if tag == CONSTANT_Class:
                cn = _class_name(cp, idx)
                if cn:
                    if cn.startswith("["):
                        # array class constant: extract element internal names
                        for tok in re.findall(r"L([^;]+);", cn):
                            if tok.startswith("net/minecraft/class_"):
                                refs.class_consts.add(tok)
                                refs.class_tokens.add(tok)
                    else:
                        refs.class_consts.add(cn)
                        if cn.startswith("net/minecraft/class_"):
                            refs.class_tokens.add(cn)
        elif tag in (CONSTANT_Fieldref, CONSTANT_Methodref, CONSTANT_InterfaceMethodref,
                     CONSTANT_NameAndType, CONSTANT_Dynamic, CONSTANT_InvokeDynamic):
            a, b = struct.unpack_from(">HH", data, pos)
            pos += 4
            if tag in (CONSTANT_Fieldref, CONSTANT_Methodref, CONSTANT_InterfaceMethodref):
                owner, mname, mdesc = _member_ref(cp, i)
                if owner is not None:
                    if tag == CONSTANT_Fieldref:
                        refs.field_refs.append((owner, mname, mdesc))
                    else:
                        refs.method_refs.append((owner, mname, mdesc))
            elif tag == CONSTANT_NameAndType:
                pass
        elif tag == CONSTANT_MethodHandle:
            pos += 3
        else:
            raise ValueError(f"unsupported constant-pool tag {tag}")
        i += 1
    return refs


def read_jar_classes(jar_path: Path) -> dict[str, ClassInfo]:
    out: dict[str, ClassInfo] = {}
    with zipfile.ZipFile(jar_path) as zf:
        for name in zf.namelist():
            if not name.endswith(".class"):
                continue
            try:
                info = parse_class(zf.read(name))
            except Exception as exc:  # pragma: no cover - corrupt jars are reported
                raise RuntimeError(f"failed to parse {name} in {jar_path}: {exc}") from exc
            out[info.name] = info
    return out
