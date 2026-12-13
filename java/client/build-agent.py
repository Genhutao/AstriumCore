#!/usr/bin/env python3
"""Build the standalone Astrium agent for Java 8 or newer with ASM bundled."""

import argparse
from pathlib import Path
import subprocess
import tempfile
import zipfile


SOURCE = Path(__file__).resolve().parent / "astrium"
MANIFEST = ("Manifest-Version: 1.0\r\n"
            "Premain-Class: astrium.AstriumAgent\r\n"
            "Can-Retransform-Classes: true\r\n\r\n")
ASM_PREFIX = b"org/objectweb/asm/"
PRIVATE_ASM_PREFIX = b"astrium/internal/asm/"
CONSTANT_SIZE = {
    3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4, 11: 4, 12: 4,
    15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2,
}


def relocate_asm(data, member):
    """Rename ASM references in classfile UTF-8 constants and preserve all indexes."""
    if len(data) < 10 or data[:4] != b"\xca\xfe\xba\xbe" or int.from_bytes(data[6:8], "big") > 52:
        raise ValueError(f"class is incompatible with Java 8: {member}")
    out = bytearray(data[:10])
    count = int.from_bytes(data[8:10], "big")
    offset = 10
    index = 1
    while index < count:
        if offset >= len(data):
            raise ValueError(f"truncated classfile constant pool: {member}")
        tag = data[offset]
        out.append(tag)
        offset += 1
        if tag == 1:  # CONSTANT_Utf8, including class names and JVM descriptors.
            length = int.from_bytes(data[offset:offset + 2], "big")
            offset += 2
            value = data[offset:offset + length]
            value = value.replace(ASM_PREFIX, PRIVATE_ASM_PREFIX)
            value = value.replace(b"org.objectweb.asm.", b"astrium.internal.asm.")
            out.extend(len(value).to_bytes(2, "big"))
            out.extend(value)
            offset += length
        else:
            length = CONSTANT_SIZE.get(tag)
            if length is None:
                raise ValueError(f"unknown classfile constant tag {tag}: {member}")
            out.extend(data[offset:offset + length])
            offset += length
        index += 2 if tag in (5, 6) else 1
    if offset >= len(data):
        raise ValueError(f"truncated classfile: {member}")
    out.extend(data[offset:])
    return out


def build(asm, output, javac):
    asm = asm.resolve(strict=True)
    output = output.resolve()
    if output == asm:
        raise ValueError("ASM input and agent output must be different files")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="astrium-build-", dir=output.parent) as temp:
        work = Path(temp)
        classes = work / "classes"
        classes.mkdir()
        subprocess.run([javac, "--release", "8", "-Xlint:-options", "-encoding", "UTF-8", "-cp", str(asm),
                        "-d", str(classes), *map(str, sorted(SOURCE.rglob("*.java")))], check=True)
        staged = work / "agent.jar"
        with zipfile.ZipFile(staged, "w", zipfile.ZIP_DEFLATED) as agent:
            agent.writestr("META-INF/MANIFEST.MF", MANIFEST)
            for path in sorted(classes.rglob("*.class")):
                name = path.relative_to(classes).as_posix()
                agent.writestr(name, relocate_asm(path.read_bytes(), name))
            with zipfile.ZipFile(asm) as library:
                members = [name for name in sorted(library.namelist())
                           if name.startswith("org/objectweb/asm/") and name.endswith(".class")]
                if (len(set(members)) != len(members) or
                        "org/objectweb/asm/ClassReader.class" not in members or
                        "org/objectweb/asm/ClassWriter.class" not in members):
                    raise ValueError("expected a complete ASM core archive")
                for name in members:
                    relocated = PRIVATE_ASM_PREFIX.decode("ascii") + name[len(ASM_PREFIX):]
                    agent.writestr(relocated, relocate_asm(library.read(name), name))
                license_file = asm.with_name("asm.license")
                if "META-INF/LICENSE" in library.namelist():
                    agent.writestr("META-INF/astrium-asm-LICENSE", library.read("META-INF/LICENSE"))
                elif license_file.is_file():
                    agent.write(license_file, "META-INF/astrium-asm-LICENSE")
        staged.replace(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--asm", required=True, type=Path, help="path to the ASM core JAR")
    parser.add_argument("--output", required=True, type=Path, help="path for agent.jar")
    parser.add_argument("--javac", default="javac", help="JDK 21+ compiler executable")
    args = parser.parse_args()
    build(args.asm, args.output, args.javac)
    print(args.output.resolve())


if __name__ == "__main__":
    main()
