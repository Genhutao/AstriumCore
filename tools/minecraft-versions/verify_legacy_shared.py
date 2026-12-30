#!/usr/bin/env python3
"""Replay the mixed flat build, checkpoint files and peer deliveries, with optional stock-JAR validation."""
import argparse
from collections import Counter
import json
from pathlib import Path
import shutil

import compat_chest
import legacy_chest
from legacy_presence import CHAT_DISABLED, CHAT_LIMIT
from preview_transport import archive_evidence
from release_chunks import require
from run_legacy_shared import ANCHOR, CAPACITY, HOST, NAMES, RELEASES, SCHEMA, SharedRun, file_hash, plan
from run_play393_dual import write_json
from verify_legacy_build import ADAPTER, stock_check
from viaproxy import LOOPBACK, check_java


def expected_updates(rounds):
    # Every builder places and removes two blocks. P survives into
    # the next wave, then the final wave returns the store to empty.
    return sum(len(wave) * (4 * len(wave) - int(i == 0) + int(i == len(rounds)-1))
               for i, wave in enumerate(rounds))


def summarize(report, rows):
    groups = plan(report['versions'], chest_guards=report.get('chest_guards') or report.get('chest_pairs'))
    handoff = report.get('chest_handoff', False)
    wide = report.get('build_radius', 1) > 1
    inventory = report.get('inventory', False)
    require(set(rows) == set(report['versions']) == set(report['captures']), 'missing release or capture')
    totals, presence = Counter(), Counter()
    seen, sessions = set(), set()
    last = {}
    for label in [ANCHOR] + [name for group in groups for name in group]:
        case = 'anchor' if not seen else 'shared'
        row = rows[label]
        item = next(event for event in row['events'] if event['case'] == case)
        protocol = RELEASES[label]
        require(item['protocol'] == protocol and item['join']['game_mode'] == 1 and
                item['join']['max_players'] == CAPACITY and
                (len(item['chunks']) > 9 if wide else len(item['chunks']) == 9),
                f'{label}: invalid PLAY admission')
        require(item['transcript_sha256'] not in seen, 'duplicate connection evidence')
        seen.add(item['transcript_sha256'])
        if protocol >= 776:
            require(item['session_id'] and item['session_id'] not in sessions, 'reused session ID')
            sessions.add(item['session_id'])
        previous = last.get(item['name'])
        if previous:
            require(previous[0] == item['uuid'], 'player identity changed after reconnect')
            totals['reconnects'] += 1
            totals['protocol_switches'] += int(previous[1] != protocol)
        last[item['name']] = item['uuid'], protocol
        require(not report['heartbeat'] or item['keepalives'], 'missing real heartbeat')
        totals['heartbeats'] += len(item['keepalives'])
        totals['logins'] += 1
        loaded = sum(len(event.get('added', ())) for event in item['events'])
        totals['chunks'] += loaded
        if wide:
            unloaded = sum(len(event.get('removed', ())) for event in item['events'])
            require(loaded > 9 and loaded - unloaded == 9, f'{label}: did not return to the spawn window')
            totals['unloaded'] += unloaded
            for action in item['travel']:
                if action[0] == 'survey':
                    require(case == 'anchor' and action[1] >= action[3] >= action[2] > 9 and
                            (report['build_radius'] != 6 or action[1] == action[2] == action[3] == 79),
                            'incomplete terrain survey')
                    totals['allocated'], totals['visited'], totals['survey_received'] = action[1:4]
                elif action[0] == 'reload':
                    totals['reloaded_edits'] += 1
                elif action[0] == 'peer_break':
                    totals['remote_breaks'] += 1
                else:
                    raise ValueError('unknown frozen terrain activity')
        totals['lights'] += item['light_updates'] if protocol < 757 else 0
        totals['forced_resets'] += int(item['reset'])
        totals['restored_blocks'] += item['restored']
        totals['peer_updates'] += len(item['observed'])
        if report.get('show_players'):
            events = Counter(e[0] for e in item['presence'])
            require(events['spawn'] and events['add'] and events['relative'] and events['head'] and
                    (case == 'anchor' or (events['absolute'] == 1 and events['remove'] >= 1)) and
                    (protocol < 761 or events['listed'] >= 3),
                    f'{label}: incomplete roster or movement coverage')
            presence.update(events)
            if report.get('hands'):
                hand = int(case == 'anchor')
                require(events['equipment'] and any(e[0] == 'swing' and e[3] == hand for e in item['presence']),
                        f'{label}: missing hand equipment or movement')
        if report.get('room_chat'):
            lines = [entry.get('message', '') for entry in item['events']]
            echoed = sum(line.startswith('[' + item['name'] + '] ') for line in lines)
            require(echoed == int(case != 'anchor'), f'{label}: wrong room echo count')
            totals['chats'] += echoed
            totals['chat_recipients'] += sum(line.startswith('[') for line in lines) - echoed
            totals['chat_denied'] += lines.count(CHAT_DISABLED)
            totals['chat_over_limit'] += lines.count(CHAT_LIMIT)
        totals['menus_changed'] += item['menus'] - 1
        if report.get('chest'):
            actions = Counter(event[0] for event in item['chest'])
            if case == 'anchor':
                require(not actions, 'unexpected anchor chest')
            elif protocol not in legacy_chest.LAYOUT:
                if handoff:
                    require(protocol in compat_chest.OLD and not actions, 'bad old window role')
                else:
                    require(actions == {'unsupported': 1}, 'missing legacy chest refusal')
                    totals['chest_unsupported'] += 1
            else:
                require(all(actions[k] == 1 for k in
                            ('open', 'deposit', 'stale', 'withdraw', 'cursor', 'return', 'restore')),
                        f'{label}: incomplete shared menu')
                totals['chest_opens'] += 1
                totals['chest_clicks'] += 6
                totals['chest_observed'] += actions['observe']
                totals['chest_menus'] += len(item['chest'])
            if handoff:
                extra = item['compat']
                steps = Counter(step[0] for step in extra)
                modes = Counter(step[1] for step in extra if step[0] == 'click')
                old = int(case != 'anchor' and protocol in compat_chest.OLD)
                receive = int(modes[2] == 2)
                refused = sum(step[0] == 'click' and step[-1] for step in extra)
                numbered = protocol < 755
                require(steps['open'] == steps['close'] == 2 * old + receive and
                        steps['menu'] == steps['open'] + steps['click'] and
                        steps['busy'] == old + receive and refused == old and
                        modes[0] == 5 * old and modes[1] == old and modes[2] == 2 * receive and
                        steps['click'] == 6 * old + 2 * receive and
                        steps['ack'] == steps['click'] * numbered and steps['reply'] == old * numbered,
                        f'{label}: incomplete older window handoff')
                totals['handoffs'] += old
                totals['exclusive_refusals'] += steps['busy']
                totals['transaction_acks'] += steps['ack']
                totals['transaction_replies'] += steps['reply']
                totals['handoff_rejections'] += refused
                totals['chest_opens'] += steps['open']
                totals['chest_clicks'] += steps['click']
                totals['chest_menus'] += steps['menu']
        if inventory:
            actions = Counter(change[0] for change in item['inventory'])
            require(actions['menu'] == item['menus'] and
                    actions['swap'] == actions['drop_rejected'] == actions['rejected'] == int(case != 'anchor'),
                    f'{label}: incomplete inventory actions')
            totals['swaps'] += actions['swap']
            totals['slot_rejections'] += actions['rejected']
            totals['drop_rejections'] += actions['drop_rejected']
            totals['slot_writes'] += actions['write']
            totals['offhand_placements'] += sum(bool(d.get('offhand')) and d['accepted'] for d in item['decisions'])
        for d in item['decisions']:
            if d['accepted']:
                totals['placements' if d['place'] else 'breaks'] += 1
            else:
                totals['occupied' if d['place'] else 'protected'] += 1
        for side in ('clientbound', 'serverbound'):
            totals['frames'] += item['transport'][side]['frames']
            totals['compressed_frames'] += item['transport'][side]['compressed_frames']
    n = len(report['versions'])
    first = len(groups[0])
    menus = 7 * n + 4 * first if inventory else n + first
    if report.get('chest'):
        visitors = [sum(RELEASES[v] in legacy_chest.LAYOUT for v in group) for group in groups]
        transfers = totals['handoffs'] if handoff else 0
        require(totals['chest_opens'] == sum(visitors) + 3 * transfers and
                totals['chest_clicks'] == 6 * sum(visitors) + 8 * transfers and
                totals['chest_observed'] == sum(4 * n_visitors * (n_visitors - 1) for n_visitors in visitors),
                'missing shared chest updates')
        menus += totals['chest_opens']
    require(totals['logins'] == n + 1 and totals['chunks'] - totals.get('unloaded', 0) == 9 * (n + 1) and
            totals['placements'] == totals['breaks'] == (3 if wide else 2) * n and
            totals['protected'] == totals['occupied'] == n and
            totals['peer_updates'] == expected_updates(groups) and totals['reconnects'] == n - len(groups[0]) and
            totals['menus_changed'] == menus and totals['restored_blocks'] == n - first and
            totals['forced_resets'] == (len(groups) + 1) // 2 and
            set(last) == {HOST, *NAMES[:len(groups[0])]} and len(set(uid for uid, _ in last.values())) == len(last),
            'incomplete mixed gameplay, identity or visibility checks')
    if presence:
        totals['presence'] = dict(presence)
    if inventory:
        require(totals['offhand_placements'] == totals['swaps'] == n and
                totals['slot_writes'] == 4 * (n + first), 'incomplete offhand placement or inventory writes')
    if wide:
        require(totals['visited'] > 9 and totals['remote_breaks'] == n and
                totals['reloaded_edits'] == 2 * n - len(groups[-1]) + len(groups) - 1,
                'incomplete remote editing or missed overlay on re-entry')
    if report.get('room_chat'):
        opted_out = sum(any(RELEASES[v] >= 757 for v in group[1:]) for group in groups)
        preferences = sum(RELEASES[v] >= 757 for v in report['versions'])
        require(totals['chats'] == totals['chat_over_limit'] == n and
                totals['chat_denied'] == 2 * (preferences + opted_out) and
                totals['chat_recipients'] == sum(len(group)**2 for group in groups) - opted_out,
                'incomplete chat delivery, opt-out or limit checks')
    return dict(totals)


def verify(args):
    source = args.run.resolve(strict=True)
    summary = source / 'summary.json'
    report = json.loads(summary.read_text('utf8'))
    require(report['schema'] == SCHEMA and report['passed'] and report['mixed'] and report['capacity'] == CAPACITY and
            report['process']['stopped'] and report['process']['exit_code'] == 0 and
            report['source_unchanged'] and report['copy_unchanged'], 'failed shared listener or changed world')
    host = report['host_args']
    options = (['--legacy-preview-room', report['build_dir']] if report.get('show_players') else
               ['--legacy-preview-build', report['build_dir'], '--legacy-preview-sessions',
                str(CAPACITY), '--legacy-preview-mixed'])
    radius = report.get('build_radius', 1)
    require(1 <= radius <= 6 and (args.radius is None or args.radius == radius), 'unexpected frozen radius')
    if radius > 1:
        options += ['--legacy-preview-radius', str(radius)]
    require(host[:7] == ['--net-port', str(report['port']), '--bind-ip', LOOPBACK, '--hold-seconds',
                         str(report['hold']), '--legacy-world'] and host[8] == '--server-properties' and
            host[10:] == options, 'unexpected host arguments')
    full = report['heartbeat'] and set(report['versions']) == set(RELEASES)
    require(not args.full or full, 'the full run requires all releases and heartbeats')
    require(not args.room or report.get('show_players'), 'the run does not exercise player visibility')
    require(not args.chat or report.get('room_chat'), 'the run does not exercise room chat')
    require(not args.inventory or report.get('inventory'), 'the run does not exercise extended inventory')
    require(not args.hands or report.get('hands'), 'the run does not exercise visible hands')
    available = {label for label, protocol in RELEASES.items() if protocol in legacy_chest.LAYOUT}
    if report.get('chest_handoff'):
        available.update(label for label, protocol in RELEASES.items() if protocol in compat_chest.OLD)
    complete_chests = report.get('chest', False) and report['heartbeat'] and available.issubset(report['versions'])
    require(not getattr(args, 'chest', False) or report.get('chest'), 'missing shared chest exercise')
    require(not getattr(args, 'all_chests', False) or complete_chests, 'missing chest-capable labels or heartbeats')
    require(not getattr(args, 'old_chests', False) or report.get('chest_handoff'),
            'missing exclusive 1.12.2..1.17 handoffs')
    target = args.out.resolve()
    target.mkdir(parents=True)
    replay = SharedRun(source, report, replay=True)
    require(replay.play() == {k: report[k] for k in ('timestamps', 'gates', 'fingerprint')},
            'different gameplay or capacity cases')
    rows = dict(replay.reports())
    totals = summarize(report, rows)
    verdict = {'passed': True, 'all_labels': full, 'summary_sha256': file_hash(summary),
               'protocols': len({RELEASES[label] for label in rows}), 'releases': len(rows),
               'rounds': len(plan(report['versions'])), 'counts': totals,
               'live_gates': dict(Counter(row[0] for row in report['gates']))}
    if report.get('chest'):
        verdict['all_chest_labels'] = complete_chests
        verdict['chest_protocols'] = len({RELEASES[v] for v in rows if v in available})
        if report.get('chest_handoff'):
            verdict['chest_handoff'] = True
            require(totals['handoffs'] == sum(RELEASES[label] in compat_chest.OLD for label in rows),
                    'missing older chest transactions')
        if report.get('chest_guards'):
            require(totals['chest_unsupported'] == len(RELEASES) - len(available), 'missing old chest refusals')
            verdict['chest_guards'] = True
    if args.java:
        require(report['heartbeat'], 'stock checks require the actual heartbeat path')
        java, version = check_java(args.java)
        java25 = version25 = None
        adapter = target / ADAPTER.name
        shutil.copyfile(ADAPTER, adapter)
        digest = file_hash(adapter)
        cache = args.stock_cache.resolve() if args.stock_cache else target / 'codecs'
        stock = {}
        for label in report['versions']:
            modern = RELEASES[label] >= 775
            if modern and java25 is None:
                java25, version25 = check_java(args.java25) if args.java25 else (java, version)
            require(file_hash(adapter) == digest, 'stock adapter changed')
            record, log = stock_check(cache, adapter, label, source / label, rows[label],
                                      java25 if modern else java, args.references, args.jvm_timeout, shared=True)
            if report.get('show_players') and RELEASES[label] >= 764:
                entities = sum(action[0] == 'spawn' for session in rows[label]['events']
                               for action in session['presence'])
                require(f'verified player entities={entities}' in log.read_text('utf8', errors='replace').splitlines(),
                        f'{label}: missing official PLAYER registry check')
            stock[label] = record
            if args.stock_cache:
                shutil.copyfile(log, target / (label + '.stock.log'))
        for key in ('logins', 'frames', 'chunks', 'lights', 'heartbeats'):
            require(sum(item['counts'][key] for item in stock.values()) == totals[key],
                    f'stock totals differ at {key}')
        if report.get('chest'):
            require(sum(item['counts'].get('chest_clicks', 0) for item in stock.values()) ==
                    totals['chest_clicks'], 'stock shared chest clicks differ')
            totals['reordered_click_maps'] = sum(item['counts'].get('reordered_click_maps', 0)
                                                 for item in stock.values())
        verdict.update(stock=stock, adapter_sha256=digest, java=version, java25=version25)
    if args.archive:
        files = [summary, source / 'host.log', source / 'server.properties', *replay.files]
        verdict['archive_sha256'] = archive_evidence(source, files, target / 'evidence.zip')
    write_json(target / 'replay.json', verdict)
    print(json.dumps({k: v for k, v in verdict.items() if k != 'stock'}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--full', action='store_true')
    parser.add_argument('--radius', type=int, choices=range(1, 7), help='require this frozen build radius')
    parser.add_argument('--room', action='store_true', help='require lists, entities, privacy and distance transitions')
    parser.add_argument('--chat', action='store_true', help='require room messages, size limit and opt-outs')
    parser.add_argument('--inventory', action='store_true', help='require main inventory, hand swap, and offhand use')
    parser.add_argument('--hands', action='store_true', help='require equipment, empty-hand and gesture observations')
    parser.add_argument('--chest', action='store_true', help='require chest transfer and stale-operation cases')
    parser.add_argument('--all-chests', action='store_true', help='require all chest-capable labels and heartbeats')
    parser.add_argument('--old-chests', action='store_true', help='require the pre-state-ID chest scenario')
    parser.add_argument('--archive', action='store_true')
    parser.add_argument('--java', type=Path)
    parser.add_argument('--java25', type=Path)
    parser.add_argument('--references', type=Path)
    parser.add_argument('--stock-cache', type=Path)
    parser.add_argument('--jvm-timeout', type=int, default=300)
    args = parser.parse_args()
    if bool(args.java) != bool(args.references) or ((args.stock_cache or args.java25) and not args.java):
        parser.error('stock verification requires both --java and --references')
    if args.jvm_timeout < 1:
        parser.error('--jvm-timeout must be positive')
    verify(args)


if __name__ == '__main__':
    main()
