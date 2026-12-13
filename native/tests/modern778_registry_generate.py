"""Generate and verify offline Mojang 26.4 configuration reference data for protocol 778."""

import argparse
import hashlib
import os
from pathlib import Path, PurePosixPath
import shutil
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[2]
VERSIONS = ROOT / 'build/tmp/minecraft-versions'
SOURCES = Path(__file__).resolve().parent
OUTPUT = VERSIONS / 'registry-778'
SERVER_SHA1 = '61082a6d523bb729ae1e775a0c3c74bdee576c27'
INNER_SHA256 = '1f599a361965ad5026d7398d4109713217d0507e1b7b13acb8192a0a860279c7'
CLIENT_SHA1 = '4c2bf9e253762186ec9d85a4583ace96caa2a82e'
BUNDLE_SHA256 = {
    'full-nbt': 'af9f0394d592c68631cc20e35b3e78d1e17f40722e19762b9c13d1f2693062f2',
    'matching-core': '4614eaa46e5d89d4f1b0e8542f94f12ca65ac7cf4d362d0d383725c19652c7b6',
}
REFERENCE_SHA256 = {
    'manifest.json': '206b3f724dbf0111f37cecee67090f5911fd70443997c2528a55e9e712e73197',
    'tags.json': 'ac7b588c0611da06a66f4c6a04c6507ad489929ddb9416f33ea17aac32761736',
    'full-nbt-sorted.hex': '1aa2d2d14a5f166ff502b30ebf13fec0ea8e31c6c0aece2d30f226639dc5d982',
    'matching-core-sorted.hex': '249ce3f3b56893ef9cbc65e68fbeda5af13cae9fbb36c367d0e38280c22c7ab4',
}


def verify_digest(actual, expected, label):
    if actual != expected:
        raise RuntimeError(f'{label} digest is {actual}, expected {expected}')


def file_digest(path, algorithm):
    with path.open('rb') as source:
        return hashlib.file_digest(source, algorithm).hexdigest()


def extract_classpath(server, work):
    verify_digest(file_digest(server, 'sha1'), SERVER_SHA1, server)
    with zipfile.ZipFile(server) as bundle:
        def extract(category):
            entries = bundle.read(f'META-INF/{category}.list').decode('utf-8').splitlines()
            for line in entries:
                sha256, identifier, relative = line.split('\t')
                path = PurePosixPath(relative)
                target = work / category / path
                target.parent.mkdir(parents=True, exist_ok=True)
                with bundle.open(f'META-INF/{category}/{relative}') as source, target.open('wb') as output:
                    shutil.copyfileobj(source, output)
                verify_digest(file_digest(target, 'sha256'), sha256, identifier)
                yield (identifier, target)

        [(version, inner)] = list(extract('versions'))
        if version != '26.4':
            raise RuntimeError(f'Unexpected Mojang bundle version {version}')
        verify_digest(file_digest(inner, 'sha256'), INNER_SHA256, inner)
        libraries = [path for _, path in extract('libraries')]
    return inner, libraries


def run(tool, *args, work):
    result = subprocess.run([str(tool), *map(str, args)], cwd=work)
    if result.returncode:
        raise SystemExit(f'{tool.name} exited with status {result.returncode}')


def classpath(*paths):
    return os.pathsep.join(map(str, paths))


def export_frame_bundles(work):
    for mode, expected in BUNDLE_SHA256.items():
        transcript = work / f'{mode}-sorted.hex'
        bundle = work / f'registry-778-{mode}.bin'
        with bundle.open('wb') as output:
            for line in transcript.read_text(encoding='ascii').splitlines():
                direction, label, frame = line.split(' ')
                if direction == 'S>C' and (label.startswith('registry_data/') or label == 'update_tags'):
                    output.write(bytes.fromhex(frame))
        actual = file_digest(bundle, 'sha256')
        verify_digest(actual, expected, bundle.name)
        print(f'{actual}  {bundle.name} ({bundle.stat().st_size} bytes)', flush=True)
        yield bundle.name


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--server-jar', type=Path, default=VERSIONS / 'references/26.4/server.jar')
    parser.add_argument('--client-jar', type=Path, default=VERSIONS / 'references/26.4/client.jar')
    parser.add_argument('--jdk', type=Path, default=VERSIONS / 'runtime-25', help='JDK 25 directory')
    args = parser.parse_args()
    server = args.server_jar.resolve()
    client = args.client_jar.resolve()
    tools = args.jdk.resolve() / 'bin'
    extension = '.exe' if os.name == 'nt' else ''
    java = tools / ('java' + extension)
    javac = tools / ('javac' + extension)

    OUTPUT.mkdir(parents=True, exist_ok=True)
    verify_digest(file_digest(client, 'sha1'), CLIENT_SHA1, client)
    with tempfile.TemporaryDirectory(prefix='work-', dir=OUTPUT) as work_path:
        work = Path(work_path)
        inner, libraries = extract_classpath(server, work)
        server_classes = work / 'server-classes'
        server_cp = classpath(server_classes, inner, *libraries)
        run(javac, '-cp', server_cp, '-d', server_classes, SOURCES / 'modern778_registry_mojang.java', work=work)
        run(java, '-cp', server_cp, 'Modern778RegistryMojang', work, work=work)
        client_classes = work / 'client-classes'
        client_cp = classpath(client_classes, client, server_classes, *libraries)
        run(javac, '-cp', client_cp, '-d', client_classes, SOURCES / 'modern778_registry_client.java', work=work)
        run(java, '-cp', client_cp, 'Modern778RegistryClient', work, work=work)
        bundles = list(export_frame_bundles(work))
        for name, expected in REFERENCE_SHA256.items():
            verify_digest(file_digest(work / name, 'sha256'), expected, name)
        for name in (*bundles, *REFERENCE_SHA256, 'full-nbt.hex', 'matching-core.hex'):
            (work / name).replace(OUTPUT / name)
    print(f'Generated stock 26.4 protocol 778 registry reference at {OUTPUT}', flush=True)


if __name__ == '__main__':
    main()
