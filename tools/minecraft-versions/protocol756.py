"""Stock 1.17.x class names, tall overworld registry and separated chunk/light packets."""
import re

from play393 import MAX_NBT_TAGS, _skip_nbt_payload
from release_chunks import bitset, bounded, compound, require
from viaproxy import MAX_FRAME, Payload


# 1.17 and 1.17.1 both have holes in the raw biome registry (unlike 1.18).
BIOME_IDS = {*range(51), 127, *range(129, 135), 140, 149, 151, *range(155, 159), *range(160, 176)}


def chunk_entities(body, sections):
    """Return named public NBT by position, checking the legacy identity fields separately."""
    data, rows = Payload(body), {}
    x, z = data.unpack('>ii')
    mask = bitset(data, sections)
    compound(data, named=True)
    require(data.varint() == sections * 64, 'incomplete 1.17 biome area')
    for _ in range(sections * 64):
        require(data.varint() in BIOME_IDS, 'unregistered 1.17 biome')
    data.read(bounded(data, MAX_FRAME, 'section bytes'))
    budget = [MAX_NBT_TAGS]
    for _ in range(bounded(data, 65536, 'block entities')):
        require(data.unpack('>BH') == (10, 0), 'expected block entity compound')
        values, names, public = {}, set(), bytearray(b'\x0a\0\0')
        while tag := data.unpack('>B')[0]:
            start = data.offset - 1
            name = bytes(data.read(data.unpack('>H')[0]))
            require(name not in names, 'duplicate block entity field')
            names.add(name)
            if name in (b'x', b'y', b'z'):
                require(tag == 3, 'expected integer coordinate')
                values[name] = data.unpack('>i')[0]
            elif name == b'id':
                require(tag == 8, 'expected block entity type string')
                values[name] = bytes(data.read(data.unpack('>H')[0])).decode('ascii')
            else:
                _skip_nbt_payload(data, tag, 1, budget)
                public.extend(data.data[start:data.offset])
        require(len(values) == 4, 'incomplete block entity identity')
        point = (values[b'x'], values[b'y'], values[b'z'])
        index = (point[1] >> 4) + (4 if sections == 24 else 0)
        require(point not in rows and (point[0] >> 4, point[2] >> 4) == (x, z) and
                0 <= index < sections and mask & (1 << index), 'duplicate or misplaced block entity')
        public.append(0)
        rows[point] = values[b'id'], bytes(public)
    data.finish()
    return rows


# Names of the original version-pinned Mojang classes, relative to 1.18.
CLASSES = {
    'yj': 'wy', 'gx': 'gw', 'gy': 'gx', 'yv': 'xk', 'aen': 'acw', 'aez': 'adi', 'afc': 'adl',
    'bue': 'bqq', 'bzr': 'bwd', 'cqj': 'cmy', 'oc': 'na', 'oi': 'ng', 'ov': 'ns', 'pm': 'of',
    'pn': 'og', 'qr': 'pk', 'qs': 'pl', 'rp': 'qi', 'se': 'qw', 'sj': 'ra', 'ta': 'rr', 'rk': 'qd',
    'uq': 'tg', 'ut': 'tj', 'uu': 'tk', 'vp': 'uf', 'yh': 'ww', 'axh': 'atu', 'rn': 'qg', 'te': 'rv',
    'awx': 'atk', 'crg': 'cnv', 'fu': 'ft', 'ahs': 'agb', 'yd': 'wt', 'dn': 'dm', 'af': 'ae',
}
CLASSES_755 = {**CLASSES, 'bue': 'bqp', 'bzr': 'bwc', 'cqj': 'cmx', 'axh': 'att', 'awx': 'atj', 'crg': 'cnu'}

# Original 1.18.1 biome data fix (aku). Where the upgrade combined several
# old variants, retain only the canonical predecessor of the modern key.
# Do not pick "similar" replacements for new peaks or the deep dark.
BIOMES = {
    'giant_spruce_taiga': 'old_growth_spruce_taiga', 'giant_tree_taiga': 'old_growth_pine_taiga',
    'gravelly_mountains': 'windswept_gravelly_hills', 'jungle_edge': 'sparse_jungle',
    'mountains': 'windswept_hills', 'shattered_savanna': 'windswept_savanna',
    'snowy_tundra': 'snowy_plains', 'stone_shore': 'stony_shore',
    'tall_birch_forest': 'old_growth_birch_forest', 'wooded_badlands_plateau': 'wooded_badlands',
    'wooded_mountains': 'windswept_forest',
}


def biome_slots(directory, names, backend, protocol=756):
    rows = (directory / 'registry/biome-slots.txt').read_text('ascii').splitlines()
    ids = [int(row.split()[0]) for row in rows]
    expected = BIOME_IDS - {174, 175} if protocol == 754 else BIOME_IDS
    require(ids == sorted(expected) and
            [row.split()[1] for row in rows] == names, 'wrong 1.17 biome slots')
    # Integers mark unused IDs in the sparse 1.17 registry. These cannot
    # equal a resource name, so no 774 biome can ever map to an empty slot.
    slots = list(range(max(expected) + 1))
    for index, name in zip(ids, names, strict=True):
        bare = name.removeprefix('minecraft:')
        slots[index] = 'minecraft:' + BIOMES.get(bare, bare)
    absent = ('cherry_grove', 'deep_dark', 'frozen_peaks', 'grove', 'jagged_peaks', 'mangrove_swamp',
              'meadow', 'pale_garden', 'snowy_slopes', 'stony_peaks')
    if protocol == 754:
        absent += ('dripstone_caves', 'lush_caves')
    require(set(backend) - set(slots) == {'minecraft:' + key for key in absent} and
            len(set(slots)) == len(slots), 'unexpected 1.17 biome transformation')
    return slots

# Biomes have sparse IDs. Export the occupied numeric slots separately
# rather than treating the dense ordinal in dynamic.txt as the wire ID.
NETWORK = """
            check(!buffer.isReadable(), "registry read suffix");
            buffer.clear();
            buffer.a(access.a, decoded);
            check(sorted.equals(ordered(buffer.m())) && !buffer.isReadable(), "changed registry");
            buffer.release();
            var biomeRows = new ArrayList<String>();
            var biomeRegistry = decoded.d(gx.aO);
            for (var biome : biomeRegistry)
                biomeRows.add(biomeRegistry.a(biome) + " " + biomeRegistry.b(biome));
            Files.write(output.resolve("biome-slots.txt"), biomeRows);
            var dynamic = new ArrayList<String>();
            describe(dynamic, decoded.d(gx.P));
            describe(dynamic, biomeRegistry);
            check(dynamic.size() == 85, "wrong registry size");
"""

# A 1.17 client accepts an explicit min_y and height in a data pack.
# Apply the backend bounds to both the login registry and inline values,
# then make the original RegistryAccess and DimensionType codecs read and
# re-encode them. 1.17's default [0,256) would otherwise truncate terrain.
BOUNDS = """
    private static void bounds(oc tag) {
        check(tag.h("min_y") == 0 && tag.h("height") == 256 && tag.h("logical_height") == 256,
              "unexpected overworld bounds");
        tag.a("min_y", -64);
        tag.a("height", 384);
        tag.a("logical_height", 384);
    }

"""


def registry_source(source):
    start = source.index('            var registries = java.util.stream.')
    end = source.index('            Files.write(output.resolve("dynamic.txt"),', start)
    source = source[:start] + NETWORK + source[end:]
    edits = {
        'registries.size(), dynamic.size(), keys.size()': '2, dynamic.size(), keys.size()',
        '    private static void dispatch': BOUNDS + '    private static void dispatch',
        'var map = phase.a(side);': """var connections = pm.class.getDeclaredField("j");
                connections.setAccessible(true);
                var codecs = ((Map<?, ?>) connections.get(phase)).get(side);
                var ids = codecs.getClass().getDeclaredField("a");
                ids.setAccessible(true);
                var map = new TreeMap<Integer, Class<?>>();
                ((Map<?, ?>) ids.get(codecs)).forEach((type, id) ->
                    check(map.put((Integer) id, (Class<?>) type) == null, "duplicate packet id"));""",
        'for (int i = 0; i < ordered.size(); i++) {': 'int i = 0;\n        for (String key : ordered.values()) {',
        'check(ordered.containsKey(i), "sparse registry");': 'check(key != null, "empty registry key");',
        '" " + i + " " + ordered.get(i)': '" " + (i++) + " " + key',
        'registry.g().a()': 'registry.f().a()',
        'gx.Z.a((awx': 'gx.Y.a((awx',
        'gx.aa': 'gx.Z',
        'gx.Q': 'gx.P',
        'gy.b()': 'gy.a()',
        'crg.k': 'crg.i',
        'var encoded = (oc) ordered(data.m());': """var encoded = (oc) ordered(data.m());
                    if (name.equals("overworld")) bounds(encoded);""",
        'var sorted = (oc) ordered(buffer.m());': """var sorted = (oc) ordered(buffer.m());
            int changed = 0;
            for (var value : sorted.p("minecraft:dimension_type").c("value", 10)) {
                var row = (oc) value;
                if (row.l("name").startsWith("minecraft:overworld")) {
                    bounds(row.p("element"));
                    ++changed;
                }
            }
            check(changed == 2, "missing overworld types");""",
        '0x66': '0x65',
        '0x67': '0x66',
        '1.18': '1.17',
    }
    for old, new in edits.items():
        require(old in source, f'missing 1.17.x stock registry operation {old}')
        source = source.replace(old, new)
    return source


TERRAIN = """
    private se pendingLight;

    private void terrain(se packet) {
        int height = StockTerrain.height(chunks);
        var biomes = registries.d(gx.aO);
        var bounds = new bws() {
            public int t_() { return height * 16; }
            public int s_() { return height == 24 ? -64 : 0; }
        };
        int[] ids = packet.h();
        check(ids.length == height * 64 && packet.e().length() <= height, "wrong terrain bounds");
        for (int id : ids)
            check(id >= 0 && biomes.a(id) != null && biomes.a(biomes.a(id)) == id, "unbound sparse biome");
        var samples = new cmn(biomes, bounds, ids);
        check(java.util.Arrays.equals(ids, samples.a()), "changed 1.17 biome array");
        var data = packet.b();
        try {
            for (int index = 0; index < height; index++) {
                var section = new cqj(index + (height == 24 ? -4 : 0));
                if (packet.e().get(index)) {
                    int count = data.getUnsignedShort(data.readerIndex());
                    section.a(data);
                    int occupied = 0;
                    for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                        if (!section.a(x, y, z).g()) ++occupied;
                    check(occupied == count && section.c() == (count == 0), "invalid section occupancy");
                } else check(section.c(), "missing non-air section");
                ++sections;
            }
            check(!data.isReadable(), "trailing section bytes");
            for (var tag : packet.g())
                check(tag.d().containsAll(java.util.List.of("id", "x", "y", "z")) &&
                      tag.l("id").length() > 0 && (tag.h("x") >> 4) == packet.c() &&
                      (tag.h("z") >> 4) == packet.d() &&
                      tag.h("y") >= bounds.s_() && tag.h("y") < bounds.s_() + bounds.t_(),
                      "invalid legacy block entity");
        } finally {
            data.release();
        }
        pendingLight = packet;
        chunks++;
    }

    private void lighting(qz light) {
        check(light.b() == pendingLight.c() && light.c() == pendingLight.d(), "wrong chunk light coordinates");
        int bits = StockTerrain.height(chunks - 1) + 2;
        for (var mask : java.util.List.of(light.d(), light.e(), light.g(), light.h()))
            check(mask.length() <= bits, "light mask overflow");
        check(!light.d().intersects(light.e()) && !light.g().intersects(light.h()) &&
              light.d().cardinality() == light.f().size() && light.g().cardinality() == light.i().size(),
              "inconsistent light arrays");
        for (byte[] row : light.f()) check(row.length == 2048, "short sky light data");
        for (byte[] row : light.i()) check(row.length == 2048, "short block light data");
        pendingLight = null;
    }

    private static void compareChunks(se a, se b) {
        var left = a.b();
        var right = b.b();
        try {
            check(a.c() == b.c() && a.d() == b.d() && a.e().equals(b.e()) && a.f().equals(b.f()) &&
                  a.g().equals(b.g()) && java.util.Arrays.equals(a.h(), b.h()) && ByteBufUtil.equals(left, right),
                  "changed 1.17 chunk");
        } finally {
            left.release();
            right.release();
        }
    }
"""


def replay_source(source, protocol):
    start = source.index('    private void terrain(')
    end = source.index('    private static void compareTags(', start)
    source = source[:start] + TERRAIN + source[end:]
    edits = {
        'if (packet instanceof se) {\n                    compareChunks(wire, encoded);':
            'if (packet instanceof se) {\n                    compareChunks((se) packet, (se) again);',
        'if (packet instanceof sj login) {': """if (client && pendingLight != null) {
                check(packet instanceof qz, "missing separate 1.17 light");
                lighting((qz) packet);
            }
            if (packet instanceof sj login) {""",
        'check(phase == 3 && tags && joins': 'check(pendingLight == null && phase == 3 && tags && joins',
        'login.g()': 'login.h()',
        'gx.aR).d().size() == 61': 'gx.aO).d().size() == 81',
        'gx.Q': 'gx.P',
        'login.h().a(registries.d(gx.P).a(login.i().a()))':
            # A reconnect may join the Nether or End directly. Preserve
            # the exact inline/registry type match and check both height
            # bounds against the dimension of its first recorded chunk.
            'login.i().a(registries.d(gx.P).a(login.j().a())) && '
            'login.i().k() == (StockTerrain.height(chunks) == 24 ? -64 : 0) && '
            'login.i().l() == 16 * StockTerrain.height(chunks)',
        '1.18 command': '1.17 command',
    }
    if protocol == 755:
        edits.update({
            'encoded.readUnsignedByte() && wire.j() == encoded.j(),': 'encoded.readUnsignedByte(),',
            'int size = wire.j();': 'int size = wire.readShort();',
            'size == encoded.j(), "changed inventory size"': 'size == encoded.readShort(), "changed inventory size"',
            'i <= size; i++) compareStack(wire, encoded); // Includes the cursor.': 'i < size; i++) compareStack(wire, encoded);',
            'encoded.readByte() && wire.j() == encoded.j() &&': 'encoded.readByte() &&',
        })
    for old, new in edits.items():
        require(old in source, f'missing 1.17 stock replay operation {old}')
        source = source.replace(old, new)
    return source


def stock_source(parent, registry, protocol):
    require(protocol in (755, 756), 'unexpected pre-1.18 protocol')
    source = parent.read_text('utf8')
    source = registry_source(source) if registry else replay_source(source, protocol)
    classes = CLASSES_755 if protocol == 755 else CLASSES
    if protocol == 755 and not registry:
        classes = {**classes, 'bws': 'bwr', 'cmn': 'cmm'}
    source = re.sub(r'\b(' + '|'.join(classes) + r')\b', lambda m: classes[m[0]], source)
    parent.write_text(source.replace('757', str(protocol)), encoding='utf8')
    return parent
