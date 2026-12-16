"""Read literal BlockStateProperties factories and resolve field aliases from the server JAR."""
from collections import Counter
from pathlib import Path
import re
import sys
import zipfile

from ctor_plan import cp_utf, insn_len, parse_class, parse_code, parse_tiny
from trade_plan import instructions


def static_code(c):
    for name, _, _, body in c['methods']:
        if name != '<clinit>':
            continue
        code = parse_code(body)
        pc = 0
        for token in instructions(c['cp'], body):
            end = pc + insn_len(code, pc)
            if code[pc] in (0x12, 0x13):
                item = c['cp'][int.from_bytes(code[pc + 1:end], 'big')]
                if isinstance(item, tuple) and item[0] == 'str':
                    token = cp_utf(c['cp'], item[1])
                elif isinstance(item, tuple) and item[0] == 'class':
                    token = ('class', cp_utf(c['cp'], item[1]))
            yield token
            pc = end


def enum_values(archive, cls, inter, fields):
    """Declaration order is not necessarily the allowed order of an EnumProperty."""
    descriptor = 'L' + cls + ';'
    members = {off: (field, named) for desc, off, field, named in fields[cls] if desc == descriptor}
    values = {}
    code = list(static_code(parse_class(archive.read(cls + '.class'))))
    start = 0
    for i, put in enumerate(code):
        if not isinstance(put, tuple) or put[0] != 0xb3:
            continue
        args = code[start:i]
        start = i + 1
        if put[2] != descriptor or not args or not isinstance(args[0], tuple) or args[0][0] != 'new':
            continue
        field, named = members[put[1].split('.')[1]]
        if args[1:4] != ['dup', named, len(values)]:
            raise ValueError(f'Unexpected enum constant: {named} {args}')
        # DoubleBlockHalf and DoorHingeSide provide a literal in getSerializedName
        # instead of passing it through the constructor.
        if inter in ('net/minecraft/class_2756', 'net/minecraft/class_2750'):
            text = named.lower()
        else:
            text = next(a for a in args[4:] if isinstance(a, str) and re.fullmatch('[a-z][a-z0-9_]*', a))
        values[put[1]] = (field, named, text)
    if not values or len({v[2] for v in values.values()}) != len(values):
        raise ValueError(f'Missing or duplicate serialized names: {inter} {values}')
    return values


def domain(named, args, values):
    if not args:
        return []  # all constants
    if len(args) == 1:
        # The JAR uses predicates for these three domains. Preserve values() order.
        exclude = {'FACING_HOPPER': {'UP'}, 'HORIZONTAL_FACING': {'UP', 'DOWN'},
                   'RAIL_SHAPE_STRAIGHT': {'NORTH_EAST', 'NORTH_WEST', 'SOUTH_EAST', 'SOUTH_WEST'}}[named]
        if not exclude <= {v[1] for v in values.values()}:
            raise ValueError(f'Unknown predicate domain: {named}')
        return [field for field, name, _ in values.values() if name not in exclude]
    if len(args) != 2 + 4 * args[0] or args[1][0] != 'array':
        raise ValueError(f'Invalid enum factory: {named}')
    result = []
    for i in range(args[0]):
        dup, index, read, store = args[2 + i * 4:6 + i * 4]
        if (dup, index, read[0], store) != ('dup', i, 0xb2, 'store'):
            raise ValueError(f'Invalid enum constant array: {named}')
        result.append(values[read[1]][0])
    return result


def generate(tiny, jar, dest):
    classes, fields = parse_tiny(tiny)
    by_id = {inter: off for off, inter in classes.items()}
    owner, boolean, integer, enum, rotation = [by_id['net/minecraft/class_' + n]
                                             for n in ('2741', '2746', '2758', '2754', '7718')]
    kinds = {f'L{boolean};': 'bool', f'L{integer};': 'int', f'L{enum};': 'enum'}
    names = {(o + '.' + off, desc): (inter, named) for o, ff in fields.items()
             for desc, off, inter, named in ff if desc in kinds}
    properties = {}
    rows = []
    enums = {}
    aliases = {}
    with zipfile.ZipFile(jar) as archive:
        code = list(static_code(parse_class(archive.read(owner + '.class'))))
        start = 0
        for i, put in enumerate(code):
            if not isinstance(put, tuple) or put[0] != 0xb3:
                continue
            args = code[start:i - 1]
            start = i + 1
            field, named = names[put[1:]]
            kind = kinds[put[2]]
            factory = code[i - 1]
            if kind == 'enum':
                if (factory[0] != 0xb8 or not factory[1].startswith(enum + '.') or args[1][0] != 'class'
                        or not re.fullmatch('[a-z0-9_]+', args[0])):
                    raise ValueError(f'Unexpected enum factory: {named} {args}')
                cls = args[1][1]
                if cls not in enums:
                    enums[cls] = enum_values(archive, cls, classes[cls], fields)
                allowed = domain(named, args[2:], enums[cls])
                rows.append([classes[owner], field, kind, args[0], classes[cls], *allowed])
                properties[put[1:]] = field
                continue
            expected = '(Ljava/lang/String;' + ('II' if kind == 'int' else '') + ')' + put[2]
            if (factory[0] != 0xb8 or factory[1].split('.')[0] != put[2][1:-1] or factory[2] != expected
                    or not re.fullmatch('[a-z0-9_]+', args[0])):
                raise ValueError(f'Unexpected property factory: {named} {args} {factory}')
            if named == 'ROTATION_16':
                # RotationSegment.getMaxSegmentIndex() is the mask of a four-bit angle.
                if args[2][0] != 0xb8 or not args[2][1].startswith(rotation + '.') or args[2][2] != '()I':
                    raise ValueError('Changed rotation segment factory')
                args[2] = 15
            if len(args) != (3 if kind == 'int' else 1) or not all(type(n) is int for n in args[1:]):
                raise ValueError(f'Non-literal {named} {args}')
            properties[put[1:]] = field
            rows.append([classes[owner], field, kind, *map(str, args)])
        files = set(archive.namelist())
        for cls, ff in fields.items():
            if cls == owner or cls + '.class' not in files or not any(d in kinds for d, *_ in ff):
                continue
            code = list(static_code(parse_class(archive.read(cls + '.class'))))
            for load, put in zip(code, code[1:]):
                if (isinstance(load, tuple) and load[0] == 0xb2 and load[1:] in names
                        and isinstance(put, tuple) and put[0] == 0xb3 and put[2] == load[2]
                        and put[1].startswith(cls + '.')):
                    aliases[put[1:]] = load[1:]
    # Resolve through intermediate owners (e.g. CrossCollisionBlock -> PipeBlock).
    for target, source in aliases.items():
        seen = {target}
        while source in aliases:
            if source in seen:
                raise ValueError(f'Cyclic property alias: {target}')
            seen.add(source)
            source = aliases[source]
        if source in properties:
            cls = target[0].split('.')[0]
            rows.append([classes[cls], names[target][0], 'alias', properties[source]])
    counts = Counter(row[2] for row in rows)
    if counts['bool'] != 51 or counts['int'] != 32 or counts['enum'] != 40 or len(enums) != 29 or counts['alias'] != 284:
        raise ValueError(f'Unexpected 1.21.11 property counts: {counts}')
    if len(set((r[0], r[1]) for r in rows)) != len(rows):
        raise ValueError('Duplicate property assignment')
    with Path(dest).open('a', encoding='utf8', newline='\n') as out:
        for cls, entries in enums.items():
            for field, _, text in entries.values():
                out.write(f'#property-value\t{classes[cls]}\t{field}\t{text}\n')
        for row in rows:
            out.write('#block-property\t' + '\t'.join(row) + '\n')
    print('block properties:', dict(counts))


if __name__ == '__main__':
    generate(*sys.argv[1:])
