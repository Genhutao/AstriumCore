"""Extract ordered, fixed-price 1.21.11 trade factories from the original server.

Read the classfile, not a decompiler's text. Preserve pool positions and sampling
weights. A dynamic factory (e.g. enchanted book or biome-specific sale) must
report its missing semantics if requested, not quote a different vanilla item.
"""
from collections import Counter
from pathlib import Path
import sys
import zipfile

from ctor_plan import cp_class, cp_const, cp_member, insn_len, parse_class, parse_code, parse_tiny


def instructions(cp, body):
    code = parse_code(body)
    pc = 0
    while pc < len(code):
        op = code[pc]
        end = pc + insn_len(code, pc)
        operand = code[pc + 1:end]
        pc = end
        if 2 <= op <= 8:
            yield op - 3
        elif op in (0x10, 0x11):
            yield int.from_bytes(operand, 'big', signed=True)
        elif op in (0x12, 0x13):
            yield cp_const(cp, int.from_bytes(operand, 'big'))
        elif op in (0xbb, 0xbd):
            yield ('new' if op == 0xbb else 'array', cp_class(cp, int.from_bytes(operand, 'big')))
        elif op in (0xb2, 0xb3, 0xb7, 0xb8):
            yield (op, *cp_member(cp, int.from_bytes(operand, 'big')))
        else:
            yield {0x59: 'dup', 0x53: 'store'}.get(op, hex(op))


def arrays(ops, listing, profession):
    # A level is boxed immediately before allocating the ItemListing[]. Nested
    # ResourceKey[] stores inside type-specific entries do not end the outer slot.
    current = None
    for i, token in enumerate(ops):
        if isinstance(token, tuple) and token[0] == 0xb2 and token[1].startswith(profession + '.'):
            current = token[1]
        if token != ('array', listing):
            continue
        length = ops[i - 1]
        if current is not None and ops[i - 2] != (0xb8, 'java/lang/Integer.valueOf', '(I)Ljava/lang/Integer;'):
            raise ValueError('missing trade level')
        rows = []
        cursor = i + 1
        for index in range(length):
            if ops[cursor:cursor + 2] != ['dup', index]:
                raise ValueError(f'expected listing {index} at {cursor}')
            cursor += 2
            start = cursor
            nested = 0
            while nested or ops[cursor] != 'store':
                if isinstance(ops[cursor], tuple) and ops[cursor][0] == 'array':
                    nested += ops[cursor - 1]
                if ops[cursor] == 'store':
                    nested -= 1
                cursor += 1
            rows.append(ops[start:cursor])
            cursor += 1
        level = ops[i - 3] if current else ops[cursor]
        if not isinstance(level, int) or not 1 <= level <= 5:
            raise ValueError(f'bad trade roll count/level: {level}')
        if not current and (ops[cursor + 1][1] != 'java/lang/Integer.valueOf'
                            or ops[cursor + 2][1] != 'org/apache/commons/lang3/tuple/Pair.of'):
            raise ValueError('unrecognized wandering trader pool')
        yield current, level, rows


def generate(tiny, jar, dest):
    classes, fields = parse_tiny(tiny)
    by_name = {inter.split('/')[-1]: off for off, inter in classes.items()}
    owner, prof, items, blocks, stack = [by_name['class_' + str(i)] for i in (3853, 3852, 1802, 2246, 1799)]
    listing, buy, barter, sell, stew = [by_name['class_3853$class_' + str(i)] for i in (1652, 4161, 4164, 4165, 4166)]
    labels = {k + '.' + off: (inter, name) for k, fs in fields.items() for _, off, inter, name in fs}
    item_by_name = {name: inter for _, _, inter, name in fields[items]}
    counts = Counter()

    def render(row, location):
        # Only direct constructor arguments are valid here. In particular, never
        # flatten an enchantment provider, a water potion or a biome predicate.
        if len(row) < 4 or row[1] != 'dup' or row[0][0] != 'new':
            return None
        factory = row[0][1]
        if factory not in (buy, barter, sell, stew) or row[-1][:2] != (0xb7, factory + '.<init>'):
            return None
        args = []
        stack_wrapped = False
        for v in row[2:-1]:
            if isinstance(v, int):
                args.append(str(v))
            elif v == ('new', stack) and not stack_wrapped:
                stack_wrapped = True
            elif v == 'dup' and stack_wrapped:
                continue
            elif isinstance(v, tuple) and v[:2] == (0xb7, stack + '.<init>') and stack_wrapped:
                if len(args) != 1 or v[2] != '(L' + by_name['class_1935'] + ';)V':
                    return None
                args[-1] = 'new class_1799(' + args[-1] + ')'
                stack_wrapped = False
            elif isinstance(v, tuple) and v[0] == 0xb2:
                k = v[1].split('.')[0]
                field, name = labels[v[1]]
                if k in (items, blocks) and name in item_by_name:
                    # Blocks.asItem() is the corresponding Items singleton, not an
                    # unbound synthetic BlockItem. Resolve the constant by its name.
                    args.append('class_1802.' + item_by_name[name])
                elif factory == stew and k == by_name['class_1294']:
                    args.append('class_1294.' + field)
                else:
                    return None
            elif isinstance(v, tuple) and v[0] == 'float':
                args.append(format(v[1], '.9g') + 'F')
            else:
                return None
        if stack_wrapped:
            raise ValueError(location)
        counts['fixed'] += 1
        return 'new ' + classes[factory].split('/')[-1].replace('$', '.') + '(' + ', '.join(args) + ')'

    with zipfile.ZipFile(jar) as archive:
        cls = parse_class(archive.read(owner + '.class'))
    sources = {'standard': [], 'experimental': [], 'wandering': []}
    distinct = set()
    for name, desc, _, body in cls['methods']:
        if desc != '(Ljava/util/HashMap;)V' and name != '<clinit>':
            continue
        ops = list(instructions(cls['cp'], body))
        for key, level, rows in arrays(ops, listing, prof):
            which = 'standard' if name != '<clinit>' else ('experimental' if key else 'wandering')
            field, label = labels[key] if key else ('', 'WANDERING')
            if key and (which, field, level) in distinct:
                raise ValueError('duplicate trade level')
            distinct.add((which, field, level))
            entries = []
            for i, row in enumerate(rows):
                location = f'{which}:{label}:{level}:{i}'
                expr = render(row, location)
                if expr is None:
                    if label == 'FARMER':
                        raise ValueError(f'unresolved farmer trade {location}: {row}')
                    expr = f'ShadowTrades.dynamic("{location}")'
                entries.append('            ' + expr)
            counts[which] += len(entries)
            src = 'new class_3853.class_1652[]{\n' + ',\n'.join(entries) + '\n        }'
            if key:
                src = f'        map.computeIfAbsent(class_3852.{field}, k -> new Int2ObjectOpenHashMap<>()).put({level}, {src});'
            else:
                src = f'        list.add(Pair.of({src}, {level}));'
            sources[which].append(src)
    sizes = tuple(len(sources[name]) for name in sources)
    totals = tuple(counts[name] for name in sources)
    if sizes != (65, 10, 3) or totals != (297, 69, 94) or counts['fixed'] != 349:
        raise ValueError(f'1.21.11 trade plan changed: {sizes}, {counts}')
    lines = ['// Generated by trade_plan.py from the supplied server jar.', 'package net.minecraft;',
             'import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;', 'import java.util.*;',
             'import org.apache.commons.lang3.tuple.Pair;', 'final class ShadowTradeTables {']
    for name in ('standard', 'experimental'):
        lines += [f'    static Map {name}() {{',
                  '        var map = new HashMap<class_5321, Int2ObjectOpenHashMap<class_3853.class_1652[]>>();',
                  *sources[name], '        return ' + ('map;' if name == 'standard' else 'Map.copyOf(map);'), '    }']
    lines += ['    static List wandering() {', '        var list = new ArrayList<>();', *sources['wandering'],
              '        return List.copyOf(list);', '    }', '}']
    Path(dest).write_text('\n'.join(lines) + '\n', encoding='utf8')
    print('trade-plan:', dict(counts), 'pools=', sizes)


if __name__ == '__main__':
    generate(*sys.argv[1:])
