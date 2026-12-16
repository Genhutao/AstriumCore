"""Generate the 1.21.11 entity attribute factories from the original server jar.

Only accept straight-line factory code: obtain the parent builder, then append
holder/default or holder/double pairs. Refuse new instructions or missing members
rather than silently losing an attribute. No server classes are executed here.
"""
from pathlib import Path
import re
import sys
from zipfile import ZipFile

from ctor_plan import cp_member, insn_len, parse_class, parse_code, parse_tiny


def instructions(cp, blob):
    code = parse_code(blob)
    pc = 0
    while pc < len(code):
        op = code[pc]
        end = pc + insn_len(code, pc)
        arg = int.from_bytes(code[pc+1:end], 'big')
        pc = end
        if op in (0xb2, 0xb3, 0xb6, 0xb8):
            yield (op, *cp_member(cp, arg))
        elif op == 0x14 and cp[arg][0] == 'double':
            yield cp[arg][1]
        elif op in (0x0e, 0x0f):
            yield float(op - 0x0e)
        else:
            yield op


def generate(tiny, jar, curated, output, java):
    classes, fields = parse_tiny(tiny)
    official = {v: k for k, v in classes.items()}
    entity, holder, attr, supplier, defaults = [official['net/minecraft/class_' + k]
                                               for k in ('1299', '6880', '5134', '5132', '5135')]
    builder = official['net/minecraft/class_5132$class_5133']
    desc = f'()L{builder};'
    names, methods, parents, plans = {}, {}, {}, {}
    with tiny.open(encoding='utf-8') as f:
        for line in f:
            r = line.rstrip('\n').split('\t')
            if r[0] == 'c':
                owner = r[1]
                names[owner] = r[3]
            elif r[:2] == ['', 'm'] and r[2] == desc:
                methods[owner + '.' + r[3]] = (r[4], r[5])
    with ZipFile(jar) as server:
        candidates = {k.split('.')[0] for k in methods} | {defaults}
        for owner in sorted(candidates):
            if owner + '.class' not in server.NameToInfo:
                continue
            cls = parse_class(server.read(owner + '.class'))
            parents[owner] = cls['super']
            for method, signature, flags, blob in cls['methods']:
                if owner == defaults and method == '<clinit>':
                    table = list(instructions(cls['cp'], blob))
                if signature == desc and flags & 8 and blob:
                    plans[owner + '.' + method] = list(instructions(cls['cp'], blob))

        def resolve(ref):
            owner, method = ref.split('.')
            while owner + '.' + method not in plans:
                if owner not in parents:
                    parents[owner] = parse_class(server.read(owner + '.class'))['super']
                owner = parents[owner]
                if not owner:
                    raise ValueError('missing inherited attribute builder: ' + ref)
            return owner + '.' + method

        def field(owner, name, signature):
            return next(inter for d, n, inter, _ in fields[owner] if d == signature and owner + '.' + n == name)

        def name(ref):
            return 'factory_' + ref.replace('.', '_')

        rules, src, calls = [], [], 0
        for ref, code in sorted(plans.items()):
            owner = ref.split('.')[0]
            if owner == supplier:
                continue  # AttributeSupplier.builder() itself is provided by the base rules.
            start, *body, ret = code
            if start[0] != 0xb8 or start[2] != desc or ret != 0xb0:
                raise ValueError(f'unexpected attribute factory: {ref} {code}')
            parent = resolve(start[1])
            expr = 'new class_5132.class_5133()' if parent.startswith(supplier + '.') else name(parent) + '()'
            while body:
                op, key, d = body.pop(0)
                if op != 0xb2 or d != f'L{holder};':
                    raise ValueError(f'unexpected attribute lookup: {ref} {key}')
                f = field(attr, key, d)
                has_value = isinstance(body[0], float)
                amount = ', ' + body.pop(0).hex() if has_value else ''
                op, call, signature = body.pop(0)
                args = f'L{holder};' + ('D' if has_value else '')
                if op != 0xb6 or not call.startswith(builder + '.') or signature != f'({args})L{builder};':
                    raise ValueError(f'unexpected builder call: {ref} {call} {signature}')
                expr += f'\n                .method_{26868 if has_value else 26867}(class_5134.{f}{amount})'
                calls += 1
            key = f'{names[owner]}#{methods[ref][1]}:()L{names[builder]};'
            rules.append(f'{key}\tjava_native\texpr:net.minecraft.ShadowAttributePlan.{name(ref)}()')
            src.append(f'    static class_5132.class_5133 {name(ref)}() {{\n        return {expr};\n    }}')

        # DefaultAttributes.<clinit>: logger, ImmutableMap.builder, then (type, factory, build, put)*.
        rows = table[3:-3]
        seen, puts = set(), []
        for i in range(0, len(rows), 4):
            key, factory, build, put = rows[i:i+4]
            if (key[0] != 0xb2 or key[2] != f'L{entity};' or factory[0] != 0xb8 or factory[2] != desc
                    or build[0] != 0xb6 or build[2] != f'()L{supplier};' or put[:2] != (0xb6, 'com/google/common/collect/ImmutableMap$Builder.put')):
                raise ValueError(f'unexpected supplier registration: {rows[i:i+4]}')
            f = field(entity, key[1], key[2])
            if f in seen:
                raise ValueError('duplicate entity: ' + f)
            seen.add(f)
            puts.append(f'        out.put(class_1299.{f}, {name(resolve(factory[1]))}().method_26866());')
    if (len(rules), calls, len(puts)) != (80, 254, 92):
        raise ValueError(f'incomplete attribute factory plan: {len(rules)}, {calls}, {len(puts)}')
    java.parent.mkdir(parents=True, exist_ok=True)
    java.write_text('\n'.join(['package net.minecraft;', '', 'final class ShadowAttributePlan {', *src,
        '    static java.util.Map<class_1299, class_5132> defaults() {',
        '        var out = new java.util.IdentityHashMap<class_1299, class_5132>(92);', *puts,
        '        if (out.size() != 92 || out.containsKey(null)) throw new IllegalStateException("Missing entity type");',
        '        return out;', '    }', '}', '']), encoding='utf-8')
    output.write_text(curated.read_text(encoding='utf-8').rstrip() + '\n\n' + '\n'.join(rules) + '\n', encoding='utf-8')
    print(f'attribute-plan: {len(rules)} factories, {calls} adds, {len(puts)} entity types')


if __name__ == '__main__':
    generate(*map(Path, sys.argv[1:]))
