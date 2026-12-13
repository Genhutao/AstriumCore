#!/usr/bin/env python3
"""Audit lifecycle methods and protocols in exact Mojang client JARs using javap."""

import argparse
import csv
import json
import re
import subprocess
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path
from time import sleep
from urllib.request import urlopen
from zipfile import ZipFile

from catalog import checked_url, file_matches
from verify_references import embedded_version

GAME = 'net.minecraft.client.Minecraft'
CONFIG = 'net.minecraft.client.main.GameConfig'
MAIN = 'net.minecraft.client.main.Main'
MAIN_DESC = '([Ljava/lang/String;)V'
# Connector thread names from the four pinned client JARs without version.json.
LEGACY_CONNECTORS = {
    '1.12.2': 'bkr$1',
    '1.13': 'ciz$1',
    '1.13.1': 'cjj$1',
    '1.13.2': 'cjk$1',
}
CALL = re.compile(r'^(invoke\w+)\s+#\d+.*?// (?:InterfaceMethod|Method) ([^:]+):(\S+)$')
INSTRUCTION = re.compile(r'^\s+(\d+):\s+(.*)$')
MEMBER = re.compile(r'^  (\S.*\(.*\).*);\s*$')
MAP_METHOD = re.compile(r'^\s+(?:\d+:\d+:)?void ([^\s(]+)\(([^)]*)\) -> (\S+)$')


@dataclass
class Method:
    owner: str
    name: str
    descriptor: str
    line: int
    code: list

    @property
    def reference(self):
        return f'{self.owner}.{self.name}{self.descriptor}'

    def call_sites(self):
        for offset, instruction, line in self.code:
            match = CALL.match(instruction)
            if match is None:
                continue
            opcode, target, desc = match.groups()
            owner, _, name = target.rpartition('.')
            yield offset, line, opcode, (owner or self.owner, name.strip('"'), desc)

    def strings(self, text):
        return [(offset, line) for offset, instruction, line in self.code
                if instruction.partition('// String ')[2] == text]

    def branches(self):
        for offset, instruction, line in self.code:
            opcode, _, operand = instruction.partition(' ')
            if opcode.startswith(('goto', 'if')) and operand.strip().isdigit():
                yield offset, line, opcode, int(operand)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def only(items, context):
    items = list(items)
    require(len(items) == 1, f'{context}: expected one match, found {items!r}')
    return items[0]


def verify_pin(path, pin):
    require(file_matches(path, pin), f'pin mismatch for {path}')


def cached_mapping(pin, directory, offline):
    digest = pin['sha1']
    require(re.fullmatch(r'[0-9a-f]{40}', digest), f'invalid mapping SHA-1 pin: {digest}')
    path = directory / f'{digest}.txt'
    if file_matches(path, pin):
        return path
    require(not offline, f'no verified mapping in offline cache: {path}')
    url = checked_url(pin['url'])
    temporary = path.with_suffix('.part')
    for attempt in range(4):
        try:
            with urlopen(url, timeout=30) as response:
                checked_url(response.url)
                temporary.write_bytes(response.read(pin['size'] + 1))
            verify_pin(temporary, pin)
            temporary.replace(path)
            return path
        except (OSError, ValueError) as error:
            if attempt == 3:
                raise ValueError(f'could not cache {url}: {error}') from error
            sleep(attempt + 1)
        finally:
            temporary.unlink(missing_ok=True)


def disassemble(javap, jar, owner, destination):
    command = [javap, '-c', '-p', '-s', '-classpath', jar, owner.replace('/', '.')]
    result = subprocess.run(command, capture_output=True, encoding='utf-8', errors='replace')
    require(result.returncode == 0, f'javap failed for {owner} in {jar}: {result.stderr.strip()}')
    destination.write_text(result.stdout, encoding='utf-8', newline='\n')
    return result.stdout


def methods(owner, text):
    found = {}
    lines = text.splitlines()
    current = None
    for line, text_line in enumerate(lines, 1):
        member = MEMBER.match(text_line)
        if member is not None:
            name = member[1].split('(', 1)[0].split()[-1]
            if name == owner or name == owner.replace('/', '.'):
                name = '<init>'
            descriptor = lines[line].strip().removeprefix('descriptor: ')
            require(descriptor.startswith('('), f'{owner} declaration lacks descriptor at line {line}')
            current = Method(owner, name, descriptor, line, [])
            require((name, descriptor) not in found, f'duplicate method {current.reference}')
            found[name, descriptor] = current
        elif not text_line.strip():
            current = None
        elif current and (instruction := INSTRUCTION.match(text_line)):
            current.code.append((int(instruction[1]), instruction[2], line))
    return found


def mappings(path):
    classes = {}
    members = defaultdict(list)
    owner = ''
    with path.open(encoding='utf-8') as file:
        for line, text in enumerate(file, 1):
            text = text.rstrip('\r\n')
            if text.startswith('#'):
                continue
            if text and not text[0].isspace():
                owner, separator, obfuscated = text.removesuffix(':').partition(' -> ')
                if separator and owner in (GAME, CONFIG, MAIN):
                    classes[owner] = (obfuscated.replace('.', '/'), line)
            elif owner == GAME and (match := MAP_METHOD.fullmatch(text)):
                name, args, obfuscated = match.groups()
                members[name, args].append((obfuscated, line))
    return classes, members


def matching_calls(method, target):
    key = (target.owner, target.name, target.descriptor)
    return [(offset, line) for offset, line, _, reference in method.call_sites() if reference == key]


def anchored_tick(loop, game_methods):
    anchor_name = 'clientTick' if loop.strings('clientTick') else 'tick'
    anchor_offset, anchor_line = only(loop.strings(anchor_name), loop.reference + ' profiler anchor')
    calls = []
    for back_offset, back_line, opcode, target in loop.branches():
        if opcode not in ('goto', 'goto_w') or target >= back_offset or back_offset <= anchor_offset:
            continue
        bounds = [(offset, line) for offset, line, _, ref in loop.call_sites()
                  if ref == ('java/lang/Math', 'min', '(II)I') and target <= offset < back_offset]
        if len(bounds) != 1:
            continue
        bound_offset, bound_line = bounds[0]
        cap = [(offset, line) for offset, text, line in loop.code
               if target <= offset < bound_offset and re.fullmatch(r'bipush\s+10', text.strip())]
        if len(cap) != 1:
            continue
        for offset, line, _, (owner, name, desc) in loop.call_sites():
            if (max(bound_offset, anchor_offset) < offset < back_offset and owner == loop.owner
                    and desc == '()V' and (name, desc) in game_methods):
                calls.append((game_methods[name, desc], anchor_name, anchor_offset, anchor_line,
                              offset, line, cap[0][0], cap[0][1], bound_offset, bound_line,
                              target, back_offset, back_line))
    return only(calls, loop.reference + ' elapsed-tick invocation')


def protocol_version(javap, jar, version, output):
    metadata = embedded_version(jar, version)
    if metadata is not None:
        return metadata['protocol_version'], {'source': 'client.jar!/version.json#protocol_version'}

    connector = LEGACY_CONNECTORS.get(version)
    require(connector, f'{version} has no embedded version or known legacy connector')
    connection_file = output / 'bytecode' / f'{version}-connection.txt'
    handshake_file = output / 'bytecode' / f'{version}-handshake.txt'
    run = methods(connector, disassemble(javap, jar, connector, connection_file))['run', '()V']
    require(run.strings(r"Couldn\'t connect to server"),
            f'{version} connector lacks its connection failure text')
    call_offset, call_line, _, (packet, _, descriptor) = only(
        (call for call in run.call_sites() if call[2] == 'invokespecial'
         and call[3][1] == '<init>' and re.fullmatch(r'\(Ljava/lang/String;IL[a-z]+;\)V', call[3][2])),
        version + ' handshake allocation')
    packet_methods = methods(packet, disassemble(javap, jar, packet, handshake_file))
    constructor = packet_methods['<init>', descriptor]
    constant_offset, constant_line, protocol, field_name = only(
        ((offset, line, int(literal[1]), field[1])
         for (_, load, _), (offset, code, line), (_, store, _) in zip(
             constructor.code, constructor.code[1:], constructor.code[2:])
         if load == 'aload_0' and (literal := re.fullmatch(r'sipush\s+(\d+)', code))
         and (field := re.fullmatch(r'putfield\s+#\d+\s+// Field (\w+):I', store))),
        version + ' constructor protocol field')
    writer, write_offset, write_line = only(
        ((method, method.code[3][0], method.code[3][2]) for method in packet_methods.values()
         if any(ref[1:] == ('writeShort', '(I)Lio/netty/buffer/ByteBuf;')
                for _, _, _, ref in method.call_sites()) and len(method.code) >= 4
         and method.code[0][1] == 'aload_1' and method.code[1][1] == 'aload_0'
         and method.code[2][1].endswith(f'// Field {field_name}:I')
         and (first_call := CALL.match(method.code[3][1])) and first_call[3].startswith('(I)L')),
        version + ' first encoded handshake field')
    return protocol, {
        'source': 'legacy outbound handshake bytecode',
        'connection_javap': connection_file.relative_to(output).as_posix(),
        'connector': run.reference, 'constructor_call_offset': call_offset,
        'constructor_call_line': call_line,
        'handshake_javap': handshake_file.relative_to(output).as_posix(),
        'constructor': constructor.reference, 'protocol_constant_offset': constant_offset,
        'protocol_constant_line': constant_line,
        'writer': writer.reference, 'protocol_write_offset': write_offset, 'protocol_write_line': write_line,
    }


def audit(entry, jar, mapping_file, output, javap):
    version = entry['id']
    client = entry['downloads']['client']
    pin = entry['downloads'].get('client_mappings')
    verify_pin(jar, client)

    main_owner = entry['main_class'].replace('.', '/')
    main_file = output / 'bytecode' / f'{version}-main.txt'
    game_file = output / 'bytecode' / f'{version}-game.txt'
    main_methods = methods(main_owner, disassemble(javap, jar, main_owner, main_file))
    mapping_lines = {}

    if pin:
        mapped_classes, mapped_members = mappings(mapping_file)
        game, mapping_lines['game'] = mapped_classes[GAME]
        config, mapping_lines['config'] = mapped_classes[CONFIG]
        require(mapped_classes[MAIN][0] == main_owner, 'Main mapping and metadata disagree')
        ctor_desc = f'(L{config};)V'
        _, mapping_lines['constructor'] = only(mapped_members['<init>', CONFIG], version + ' mapped constructor')
        run_name, mapping_lines['run'] = only(mapped_members['run', ''], version + ' mapped run')
        loop_candidates = [(name, mapping) for name in ('runTick', 'runGameLoop')
                           for mapping in mapped_members.get((name, 'boolean'), [])]
        _, (loop_name, mapping_lines['run_loop']) = only(loop_candidates, version + ' mapped loop')
        tick_name, mapping_lines['tick'] = only(mapped_members['tick', ''], version + ' mapped tick')
        source = 'Mojang client_mappings and verified JAR bytecode'
    elif version.startswith('26.'):
        game = GAME.replace('.', '/')
        ctor_desc = f'(L{CONFIG.replace(".", "/")};)V'
        run_name, loop_name, tick_name = 'run', 'runTick', 'tick'
        source = 'named symbols and verified JAR bytecode'
    else:
        launch = main_methods['main', MAIN_DESC]
        ctor_offset, game, ctor_desc = only(
            [(offset, owner, desc) for offset, _, opcode, (owner, name, desc) in launch.call_sites()
             if opcode == 'invokespecial' and name == '<init>' and '/' not in owner
             and re.fullmatch(r'\(L[a-z]{2,4};\)V', desc)],
            version + ' legacy launcher game allocation')
        run_name = only([name for offset, _, opcode, (owner, name, desc) in launch.call_sites()
                         if owner == game and offset > ctor_offset and opcode == 'invokevirtual'
                         and desc == '()V'], version + ' legacy launcher game entry')
        loop_name, tick_name = None, None
        source = 'verified JAR bytecode, no Mojang client_mappings in pinned metadata'

    with ZipFile(jar) as archive:
        for owner in (main_owner, game):
            archive.getinfo(owner + '.class')
    game_methods = methods(game, disassemble(javap, jar, game, game_file))
    ctor = game_methods['<init>', ctor_desc]
    run = game_methods[run_name, '()V']
    launch_run = only([(method, *site) for method in main_methods.values()
                       for site in matching_calls(method, run)], version + ' launcher-to-run call')
    launch_ctor = only([(method, *site) for method in main_methods.values()
                        for site in matching_calls(method, ctor)], version + ' launcher constructor call')
    require(launch_ctor[0] == launch_run[0] and launch_ctor[1] < launch_run[1],
            version + ' constructor and run must occur in order in the same launcher method')
    main_entry = main_methods['main', MAIN_DESC]
    main_delegate_calls = []
    if main_entry != launch_run[0]:
        main_delegate_calls = matching_calls(main_entry, launch_run[0])
        require(main_delegate_calls, version + ' launcher method must be called by Main.main')

    if loop_name is None:
        loop = only([method for method in game_methods.values() if method.strings('tick')
                     and method.strings('scheduledExecutables') and matching_calls(run, method)],
                    version + ' legacy per-frame loop')
    else:
        loop = game_methods[loop_name, '(Z)V']
    loop_calls = matching_calls(run, loop)
    require(loop_calls, version + ' run-to-frame loop call missing')
    tick, anchor, anchor_offset, anchor_line, tick_offset, tick_call_line, cap_offset, cap_line, \
        bound_offset, bound_line, back_target, back_offset, back_line = anchored_tick(loop, game_methods)
    if tick_name:
        require(tick == game_methods[tick_name, '()V'], version + ' profiler loop and tick symbol disagree')

    init_candidates = [method for method in game_methods.values() if method.strings('Post startup')
                       and method.descriptor == '()V' and matching_calls(run, method)]
    if init_candidates:
        startup = only(init_candidates, version + ' initialization')
        startup_at = 'NORMAL_RETURN'
        init_calls = matching_calls(run, startup)
        require(max(offset for offset, _ in init_calls) < min(offset for offset, _ in loop_calls),
                version + ' initialization call must precede the frame loop')
        require(any(instruction == 'return' for _, instruction, _ in startup.code),
                version + ' initialization has no successful return')
        if pin:
            init_names = [(name, line) for name, args in mapped_members if not args
                          for obfuscated, line in mapped_members[name, args]
                          if obfuscated == startup.name and name in ('init', 'initializeGame')]
            if init_names:
                _, mapping_lines['startup'] = only(init_names, version + ' mapped initialization')
        startup_explanation = 'run invokes separate initialization before the frame loop'
    else:
        startup = run
        init_calls = []
        startup_at = 'ENTRY'
        startup_explanation = 'launcher calls run after successful construction; resource loading can continue'

    protocol, protocol_evidence = protocol_version(javap, jar, version, output)
    return {
        'version': version, 'client_sha1': client['sha1'], 'client_size': client['size'],
        'client_url': client['url'], 'launcher_metadata_sha1': entry['launcher_metadata']['sha1'],
        'mapping_methodology': source, 'mapping_sha1': pin['sha1'] if pin else None,
        'mapping_size': pin['size'] if pin else None, 'mapping_url': pin['url'] if pin else None,
        'mapping_file': mapping_file.relative_to(output).as_posix() if mapping_file else None,
        'mapping_lines': mapping_lines,
        'main_class': main_owner, 'game_class': game, 'constructor_descriptor': ctor.descriptor,
        'startup_method': startup.name, 'startup_descriptor': startup.descriptor,
        'startup_injection_point': startup_at, 'startup_explanation': startup_explanation,
        'run_method': run.name, 'run_descriptor': run.descriptor,
        'frame_method': loop.name, 'frame_descriptor': loop.descriptor,
        'tick_method': tick.name, 'tick_descriptor': tick.descriptor,
        'tick_injection_point': 'ENTRY', 'profiler_anchor': anchor,
        'main_javap': main_file.relative_to(output).as_posix(),
        'game_javap': game_file.relative_to(output).as_posix(),
        'constructor_declaration_line': ctor.line,
        'main_constructor_caller': launch_ctor[0].reference,
        'main_constructor_call_offset': launch_ctor[1], 'main_constructor_call_line': launch_ctor[2],
        'main_run_caller': launch_run[0].reference,
        'main_run_call_offset': launch_run[1], 'main_run_call_line': launch_run[2],
        'main_flow': 'constructor before run in same Main method',
        'startup_declaration_line': startup.line,
        'startup_call_sites_in_run': init_calls,
        'startup_post_startup_marker_sites': startup.strings('Post startup'),
        'run_declaration_line': run.line, 'run_frame_call_sites': loop_calls,
        'frame_declaration_line': loop.line, 'tick_declaration_line': tick.line,
        'profiler_anchor_offset': anchor_offset, 'profiler_anchor_line': anchor_line,
        'tick_call_offset': tick_offset, 'tick_call_line': tick_call_line,
        'tick_cap_offset': cap_offset, 'tick_cap_line': cap_line,
        'tick_math_min_offset': bound_offset, 'tick_math_min_line': bound_line,
        'tick_back_edge_offset': back_offset, 'tick_back_edge_target': back_target,
        'tick_back_edge_line': back_line,
        'main_delegate_call_sites': main_delegate_calls,
        'protocol_version': protocol, 'protocol_evidence': protocol_evidence,
    }


def audit_report(entries, catalog_name, references, exact_jar, output, javap, offline):
    (output / 'bytecode').mkdir(parents=True, exist_ok=True)
    mapping_dir = output / 'mappings'
    mapping_dir.mkdir(exist_ok=True)
    pins = {pin['sha1']: pin for entry in entries if (pin := entry['downloads'].get('client_mappings'))}
    audited = []
    failures = {}
    with ThreadPoolExecutor(max_workers=4) as executor:
        downloads = {digest: executor.submit(cached_mapping, pin, mapping_dir, offline)
                     for digest, pin in pins.items()}
        results = []
        for entry in entries:
            version = entry['id']
            jar = exact_jar or references / version / 'client.jar'
            pin = entry['downloads'].get('client_mappings')
            try:
                mapping_file = downloads[pin['sha1']].result() if pin else None
            except (OSError, ValueError) as error:
                failures[version] = str(error)
                continue
            results.append((version, executor.submit(audit, entry, jar, mapping_file, output, javap)))
        for version, result in results:
            try:
                row = result.result()
            except Exception as error:
                failures[version] = str(error)
                continue
            audited.append(row)
            game = row['game_class']
            print(f'{version} {game}.{row["startup_method"]}{row["startup_descriptor"]} '
                  f'[{row["startup_injection_point"]}] -> {row["frame_method"]}{row["frame_descriptor"]}'
                  f' -> {row["tick_method"]}{row["tick_descriptor"]} [{row["profiler_anchor"]}], '
                  f'protocol {row["protocol_version"]}', flush=True)
    comparison = next((row for row in audited if row['version'] == '1.21.11'), None)
    if comparison and (comparison['game_class'], comparison['tick_method'], comparison['tick_descriptor']) != (
            'gfj', 'x', '()V'):
        failures['1.21.11'] = 'known tick target comparison failed'
    for version, failure in failures.items():
        print(f'{version} FAILED: {failure}', flush=True)
    require(not failures, f'{len(failures)} release audits failed')

    report = {'staged_catalog': catalog_name, 'expected_releases': len(entries),
              'verified_releases': len(audited), 'failures': failures, 'entries': audited}
    (output / 'lifecycle-hooks.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    with (output / 'lifecycle-hooks.csv').open('w', newline='', encoding='utf-8') as file:
        writer = csv.DictWriter(file, list(audited[0]))
        writer.writeheader()
        writer.writerows({key: json.dumps(value, separators=(',', ':'))
                         if isinstance(value, (list, dict)) else value for key, value in row.items()}
                         for row in audited)
    print(f'Verified {len(audited)}/{len(entries)} lifecycle and protocol records in {output}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--catalog', type=Path, required=True, help='pinned JSON release catalog')
    inputs = parser.add_mutually_exclusive_group(required=True)
    inputs.add_argument('--references', type=Path, help='directory containing <version>/client.jar')
    inputs.add_argument('--client-jar', type=Path, help='exact client JAR for one --version')
    parser.add_argument('--version', action='append', help='select versions, default all catalog entries')
    parser.add_argument('--output', type=Path, required=True, help='scratch directory for reports and evidence')
    parser.add_argument('--javap', default='javap', help='path to javap, default from PATH')
    parser.add_argument('--offline', action='store_true', help='require verified mappings already in output cache')
    args = parser.parse_args()
    if args.client_jar and len(args.version or ()) != 1:
        parser.error('--client-jar requires exactly one --version')

    catalog = json.loads(args.catalog.read_text(encoding='utf-8'))
    entries = catalog['entries']
    ids = [entry['id'] for entry in entries]
    if (not ids or len(set(ids)) != catalog['release_count'] or len(ids) != catalog['release_count']
            or any(not re.fullmatch(r'\d+(?:\.\d+){1,2}', version) for version in ids)):
        parser.error('catalog must contain one pinned entry per declared release')
    selection = set(args.version or ids)
    if missing := selection.difference(ids):
        parser.error('versions absent from catalog: ' + ', '.join(sorted(missing)))
    chosen = [entry for entry in entries if entry['id'] in selection]
    try:
        audit_report(chosen, args.catalog.name, args.references, args.client_jar, args.output,
                     args.javap, args.offline)
    except (OSError, ValueError) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    main()
