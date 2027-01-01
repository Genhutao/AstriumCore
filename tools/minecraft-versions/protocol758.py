"""Original 1.18.x holders, command arguments and wire codec bindings."""
import re
import struct
from pathlib import Path

from release_chunks import require


# The helper inherits its checks from the 1.19 stock source. These are
# obfuscated names from the pinned 1.18.2 server, not protocol identifiers.
CLASS_758 = {
    'aag': 'yq', 'aal': 'yv', 'aas': 'zc', 'agu': 'afb', 'ahg': 'afn', 'ahj': 'afq', 'akk': 'aii',
    'amb': 'aii', 'caa': 'buw', 'cfo': 'caj', 'cwx': 'crb', 'ds': 'dn', 'hm': 'hb', 'hn': 'hc',
    'pj': 'ok', 'pp': 'oq', 'qc': 'pd', 'qw': 'px', 'qx': 'py', 'so': 'rc', 'sp': 'rd', 'tj': 'sa',
    'ty': 'sp', 'ud': 'su', 'uv': 'tl', 'wj': 'rv', 'wo': 'vb', 'wr': 've', 'ws': 'vf', 'xq': 'wb',
}

EXTRACT = """
            // 1.18.2 transmits full dimension holders, including on respawn.
            var dimensions = access.d(hb.N);
            for (String name : List.of("overworld", "the_nether", "the_end")) {
                var tag = dimensions.a(new yt("minecraft", name));
                check(tag != null, "missing dimension type");
                var data = new py(Unpooled.buffer());
                try {
                    data.a(cry.u, dimensions.c(dimensions.a(tag)).orElseThrow());
                    var encoded = (ok) ordered(data.m());
                    check(!data.isReadable(), "dimension type suffix");
                    data.clear();
                    data.a(encoded);
                    var bytes = new byte[data.readableBytes()];
                    data.getBytes(0, bytes);
                    var restored = data.a(cry.u);
                    check(!data.isReadable() && restored.b(), "invalid dimension value");
                    data.clear();
                    data.a(cry.u, restored);
                    check(encoded.equals(ordered(data.m())) && !data.isReadable(), "changed dimension value");
                    Files.write(output.resolve(name + ".bin"), bytes);
                } finally {
                    data.release();
                }
            }
            // Before 1.19, LivingEntity and ordinary projectiles use
            // separate spawn packets. Bind the split to this same JAR.
            byte[] kinds = new byte[113];
            java.util.Arrays.fill(kinds, (byte) -1);
            for (var field : axo.class.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(field.getModifiers()) ||
                    !(field.getGenericType() instanceof java.lang.reflect.ParameterizedType type) ||
                    type.getRawType() != axo.class) continue;
                field.setAccessible(true);
                int index = hb.W.a((axo<?>) field.get(null));
                check(index >= 0 && index < kinds.length && kinds[index] < 0, "duplicate entity type");
                var entity = (Class<?>) type.getActualTypeArguments()[0];
                kinds[index] = (byte) (axy.class.isAssignableFrom(entity) ? 1 : 0);
            }
            for (byte kind : kinds) check(kind >= 0, "unbound entity type");
            Files.write(output.resolve("living.bin"), kinds);
            // The 1.18 protocol uses resource names for command arguments.
            var keysField = fw.class.getDeclaredField("c");
            keysField.setAccessible(true);
            var parsers = ((Map<?, ?>) keysField.get(null)).keySet().stream().map(Object::toString).sorted().toList();
            check(parsers.size() == 46, "missing command argument parsers");
            Files.write(output.resolve("arguments.txt"), parsers);"""


def stock_source(parent, registry):
    source = parent.read_text('utf8')
    edits = {'759': '758', '1089': '1058', 'size() == 11': 'size() == 6'}
    if registry:
        edits.update({
            'registry.n()': 'registry.m()', 'hm.Y': 'hm.X', 'new caa(item, 1).u()': 'new caa(item, 1).t()',
            'contains(752)': 'contains(716)',
            'new abb.b(new ahg(agu.b, new ahj()), cfo.a, false)':
                'new ahg(agu.b, new ahj());\n        net.minecraft.server.MinecraftServer.a(pack, cfo.a, false)',
            'pack.a().getSecond()': 'new afu(agu.b, pack.f())',
            'buffer.n()': 'buffer.m()',
            'registries.size() == 3 && dynamic.size() == 75': 'registries.size() == 2 && dynamic.size() == 65',
            'new wr(entries), 0x67': 'new wr(entries), 0x66',
            'new ws(akk.a(access)), 0x68': 'new ws(akk.a(access)), 0x67',
        })
    else:
        edits.update({
            'hm.aR': 'hm.aP', '.h()) occupied++': '.g()) occupied++',
            '.k()': '.j()', '.q()': '.p()',
            'id == 0x13': 'id == 0x16', 'id == 0x07': 'id == 0x0a',
            'else if (packet instanceof ud) {':
                'else if (packet instanceof tp) {\n'
                '                    // Respawn carries an inline DimensionType in a named compound.\n'
                '                    check(Objects.equals(wire.m(), encoded.m()) && ByteBufUtil.equals(wire, encoded),\n'
                '                          "changed respawn dimension or payload");\n'
                '                    reordered++;\n'
                '                } else if (packet instanceof ry) {\n                    StockCommands.compare(wire, encoded);\n'
                '                } else if (packet instanceof ud) {',
            ' || packet instanceof uo': '', 'count() == 3': 'count() == 2', '.sum() == 75': '.sum() == 65',
            'registries.d(hm.O).a(login.h()) != null':
                'login.h().b() && registries.d(hm.N).a(login.i().a()) != null',
            'Objects.equals(wire.n(), encoded.n()) && ByteBufUtil.equals(wire, encoded)':
                'Objects.equals(wire.n(), encoded.n()) && Objects.equals(wire.n(), encoded.n()) && '
                'ByteBufUtil.equals(wire, encoded)',
            '.n()': '.m()',
        })
    for old, new in edits.items():
        require(old in source, f'missing 1.18.2 stock operation {old}')
        source = source.replace(old, new)
    source = re.sub(r'\b(' + '|'.join(CLASS_758) + r')\b', lambda m: CLASS_758[m[0]], source)
    if registry:
        marker = '            var buffer = new py(Unpooled.buffer());\n            buffer.a(hc.c, access);'
        require(source.count(marker) == 1, 'missing 1.18.2 registry extraction point')
        source = source.replace(marker, EXTRACT + '\n' + marker)
    else:
        helper = Path(__file__).resolve().parents[2] / 'native/tests/protocol758_commands.java'
        source += '\n' + helper.read_text('utf8')
    parent.write_text(source, encoding='utf8')
    return parent


def extra_tables(directories):
    """Each holder is a complete, named NBT compound from the Mojang codec."""
    def identical(name):
        rows = [(d / 'registry' / name).read_bytes() for d in directories]
        require(all(row == rows[0] for row in rows), f'patch release {name} mismatch')
        return rows[0]

    parsers = identical('arguments.txt').decode('ascii').splitlines()
    require(len(parsers) == 46 and parsers == sorted(set(parsers)), 'wrong command argument names')
    living = identical('living.bin')
    require(len(living) == 113 and set(living) == {0, 1}, 'wrong entity spawn kinds')
    tags = bytearray(living)
    for name in ('overworld', 'the_nether', 'the_end'):
        tag = identical(name + '.bin')
        require(3 < len(tag) < 4096 and tag.startswith(b'\x0a\x00\x00') and tag.endswith(b'\x00'),
                'invalid dimension holder')
        tags.extend(struct.pack('>H', len(tag)))
        tags.extend(tag)
    return parsers, tags
