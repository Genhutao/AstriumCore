"""Only for the pinned 26.4 official GUI roaming acceptance fixture."""

import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

SOURCE = Path(__file__).with_name('NativeRoamMouseAgent.java')
AGENT_CLASS = 'fixture.NativeRoamMouseAgent'
PREFIX = '[native-778-input] '
APPLIED = PREFIX + 'mouse isolation applied (26.4 MouseHandler.turnPlayer)'
REFUSED = PREFIX + 'mouse isolation refused: '
VERIFIED = (PREFIX + 'verified original=a00adf9fd54dc9f1427596cb53b42f23e7228f062c5427df5cbb22ff740d257f '
            'patched=159b1c49067f38e95c7b87a4b075907a1b9c80f04f131db97ce0ee2d89eaf9d4 bytes=19236')
STAGES = ('OUTBOUND_START', 'OUTBOUND_STOP', 'RETURN_START', 'RETURN_STOP', 'QUIT')


def digest(path):
    with path.open('rb') as file:
        return hashlib.file_digest(file, 'sha256').hexdigest()


def markers(text):
    result = []
    for line in text.splitlines():
        line = line.strip()
        if line.startswith('<log4j:Message><![CDATA[[STDOUT]: ') and line.endswith(']]></log4j:Message>'):
            line = line.removeprefix('<log4j:Message><![CDATA[[STDOUT]: ').removesuffix(']]></log4j:Message>')
        if line.startswith(PREFIX):
            result.append(line)
    return result


def require_mouse_applied(text):
    lines = markers(text)
    if lines.count(APPLIED) != 1 or any(line.startswith(REFUSED) for line in lines):
        raise ValueError('expected exactly one 26.4 mouse isolation application and no refusal before scripted input')
    if PREFIX + 'scripted drive failed' in text:
        raise ValueError('the 26.4 in-client input probe reported a failure')


def build_mouse_agent(output, java, client, release_agent, game_classpath, env):
    classes = output / 'mouse-classes'
    classes.mkdir()
    source_hash = digest(SOURCE)
    javac = java.with_name('javac.exe')
    build = [str(javac), '--release', '25', '-proc:none', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
             '-d', str(classes), str(SOURCE)]
    subprocess.run(build, cwd=output, env=env, check=True, timeout=60)
    if digest(SOURCE) != source_hash:
        raise RuntimeError('26.4 mouse fixture source changed during compilation')
    agent = output / 'mouse-isolate.jar'
    if '=' in str(agent):
        raise ValueError('mouse isolation agent path must not contain an equals sign')
    with ZipFile(agent, 'x') as jar:
        def add(name, content):
            jar.writestr(ZipInfo(name, (2000, 1, 1, 0, 0, 0)), content, compress_type=ZIP_DEFLATED)

        add('META-INF/MANIFEST.MF', f'Manifest-Version: 1.0\r\nPremain-Class: {AGENT_CLASS}\r\n\r\n')
        for item in sorted(classes.rglob('*.class')):
            add(item.relative_to(classes).as_posix(), item.read_bytes())

    base = [str(java), '-Xverify:all', '-Dfile.encoding=UTF-8']
    verifier = ['-cp', os.pathsep.join((str(agent), game_classpath)), AGENT_CLASS, str(client)]
    proof = {}
    for label, extra in (
        ('unchanged', []),
        ('wrong-archive', [f'-javaagent:{agent}={release_agent}']),
        ('paired', [f'-javaagent:{agent}={client}', f'-javaagent:{release_agent}', '-Dastrium.example=off']),
    ):
        cmd = [*base, *extra, *verifier]
        log = output / f'mouse-verify-{label}.log'
        with log.open('xb') as stdout:
            subprocess.run(cmd, cwd=output, env=env, stdout=stdout, stderr=subprocess.STDOUT, check=True, timeout=60)
        lines = markers(log.read_text(encoding='utf-8', errors='replace'))
        if (lines.count(VERIFIED) != 1 or lines.count(APPLIED) != (label == 'paired')
                or sum(line.startswith(REFUSED) for line in lines) != (label == 'wrong-archive')):
            raise ValueError(f'26.4 mouse isolation verification failed: {log}')
        proof[label] = {'argv': cmd, 'log': log.name, 'markers': lines}
    manifest = {'agent_sha256': digest(agent), 'source_sha256': source_hash, 'client_sha256': digest(client),
                'release_agent_sha256': digest(release_agent), 'checks': proof}
    (output / 'mouse-proof.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    return agent, manifest['agent_sha256']


def input_events(control):
    text = (control / 'input.txt').read_text(encoding='ascii')
    events = []
    lines = text.split('\n')
    if lines and lines[-1]:
        lines.pop()  # Ignore only an incomplete final line from a client-thread append.
    if lines and lines[-1] == '':
        lines.pop()
    for i, line in enumerate(lines):
        fields = line.split()
        if (i >= len(STAGES) or len(fields) != 4 or fields[0] != STAGES[i]
                or not all(re.fullmatch(r'[0-9]+', value) for value in fields[2:])):
            raise ValueError(f'invalid or out-of-order 26.4 control event: {line}')
        z = float(fields[1])
        if not math.isfinite(z):
            raise ValueError(f'nonfinite Z in 26.4 control event: {line}')
        events.append({'event': fields[0], 'z': z, 'focused_ticks': int(fields[2]), 'unfocused_ticks': int(fields[3])})
    return events


def issue(control, verb):
    # Create-once, zero-byte markers owned by the Python harness. Java never
    # opens an arbitrary command path or consumes network instructions.
    (control / verb).touch(exist_ok=False)


def audit_input(control, track, accepted, *, spawn, outbound_z, return_z, tolerance):
    events = input_events(control)
    if len(events) != len(STAGES) or len(track) < 3:
        raise ValueError('incomplete scripted 26.4 round trip or clean quit')
    start, outbound, reverse, returned, quit_event = events
    if (abs(start['z'] - spawn[2]) > tolerance or not outbound_z <= outbound['z'] < 64
            or not outbound['z'] - tolerance <= reverse['z'] < 64
            or not 0 <= returned['z'] <= return_z or not 0 <= quit_event['z'] <= returned['z'] + tolerance
            or any(e['focused_ticks'] + e['unfocused_ticks'] != 0 for e in (start, reverse, quit_event))
            or any(e['focused_ticks'] + e['unfocused_ticks'] == 0 for e in (outbound, returned))):
        raise ValueError(f'unexpected 26.4 input thresholds or tick counts: {events}')
    if any(math.dist((p[0], p[1], p[3], p[4]), (spawn[0], spawn[1], spawn[3], spawn[4])) > tolerance for p in track):
        raise ValueError('scripted 26.4 route left the stock spawn lane, height, or viewing angles')
    # The route correlator independently requires one real accepted host move
    # matched to stock position inside each of the seven acknowledged epochs.
    if len(track) < 3 or not accepted:
        raise ValueError('the 26.4 official pose and host accepted-movement traces are incomplete')
    # The Astrium hook observes the official pose at Minecraft.tick entry;
    # the stock client advances physics and emits its regular packet later that
    # tick. Compare within one movement tick, while retaining the exact
    # stock-pose/accepted-packet correlation in correlate_roam for each window.
    max_tick_step = 0.75
    for native_pose in accepted:
        if not any(math.dist(native_pose, stock_pose[:3]) <= max_tick_step for stock_pose in track):
            raise ValueError(f'host accepted a position outside one stock-client movement tick: {native_pose}')
    outbound_stop, return_stop = outbound['z'], returned['z']
    if not any(abs(p[2] - outbound_stop) <= 0.02 and abs(p[0] - spawn[0]) <= tolerance
               and abs(p[1] - spawn[1]) <= tolerance for p in track):
        raise ValueError(f'the stock client did not record its in-tick outbound stop threshold Z={outbound_stop}')
    if not any(abs(p[2] - return_stop) <= 0.02 and abs(p[0] - spawn[0]) <= tolerance
               and abs(p[1] - spawn[1]) <= tolerance for p in track):
        raise ValueError(f'the stock client did not record its in-tick return stop threshold Z={return_stop}')
    # Require the accepted native route in time order, including the Z direction change.
    def near_move(target, start_index=0):
        return next((i for i in range(start_index, len(accepted))
                     if abs(accepted[i][2] - target) <= 1.0), None)

    spawn_index = next((i for i, p in enumerate(accepted) if abs(p[2] - spawn[2]) <= 1.0), None)
    outbound_index = near_move(outbound_stop, 0 if spawn_index is None else spawn_index + 1)
    return_index = near_move(return_stop, 0 if outbound_index is None else outbound_index + 1)
    if (spawn_index is None or outbound_index is None or return_index is None
            or outbound_index <= spawn_index or return_index <= outbound_index
            or not any(p[2] <= return_z + 1.0 for p in accepted[return_index:])):
        raise ValueError('the native host lacks ordered accepted movement frames for outbound and return thresholds')
    return events
