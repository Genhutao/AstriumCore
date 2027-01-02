#!/usr/bin/env python3
"""Generate optional 1.16.4–1.21.10 direct PLAY tables from pinned local stock JARs."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import tempfile

import protocol735
import protocol754
import protocol756
import protocol758
import protocol765
from release_chunks import bounded, require
from run_play393_dual import sha256_file, write_json
from verify_legacy_preview import BUILD_STOCK, stock_classpath
from viaproxy import Payload, check_java, encode_string, encode_varint, loopback_java_hosts

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'native/tests/registry_773_mojang.java'
SOURCE_765 = ROOT / 'native/tests/registry_765_mojang.java'
SOURCE_767 = ROOT / 'native/tests/registry_767_mojang.java'
CATALOG_766 = ROOT / 'native/tests/registry_766_catalog.java'
DISPLAY_CAPTURE = ROOT / 'tools/codegen/data/recipe_displays_capture.bin'
VERSIONS = ('1.21.9', '1.21.10', '1.21.11')
OLD = VERSIONS[:2]
TABLES = ('item', 'entity_type', 'sound_event', 'data_component_type', 'custom_stat', 'mob_effect',
          'damage_type', 'enchantment')
FILENAME = 'protocol-773.bin'
DIGEST = 'accb5feb99b4b87977848dbc4046bc86e127c18c1dd9560c883736b4336840a5'
PACKET_DIGESTS = {
    **dict.fromkeys(protocol754.RELEASES, '70160d96e10036168949662f3cb0881b438a16f9638ff29318657eea9444fd2a'),
    **dict.fromkeys(protocol735.RELEASES, '2439b9957fb16ace8ec1de696152464628250860f236e64ccc1cd853da12f45d'),
    755: '417c059631967e3fc40dfa733da5f4e0aa88803aa5b0ffff158e973f0d5e76cf',
    756: '7b8213c0a47aac7fbf8e7a34be0a8d1d696fd30a69035e6a11d188a217047e7c',
    757: '6666dc84412974e273bbf6dbdd35cd73dfe492395069b38183b8e5f65dffeddf',
    758: '6666dc84412974e273bbf6dbdd35cd73dfe492395069b38183b8e5f65dffeddf',
    759: '43be6635a7413126bb564b411041e5f6040ab25db85306df1b8ec4e1efb0f813',
    760: 'a29663c6f9be62ea4b335150f080d174016f14a504f918b0d4ac41a689251264',
    761: '0237cf7f000a7b768cdc068d5ee67b474fd98cc248470de13a63c6d86f89f80d',
    762: 'cf6e0c5c42215e9679e9d89efbc258e458c8d734b38bb2d2b4767913f994f3b2',
    763: 'cf6e0c5c42215e9679e9d89efbc258e458c8d734b38bb2d2b4767913f994f3b2',
    764: '014620ed98d00b00d9b46f8fac877a679707a73269b6ff948cabc325503b920d',
    765: '48426b1890128ca2d6ea5095ee0a2df9507cb50cc2add5812b1e948a00ca9e54',
    766: '5313d815d377a63fa047243896973ba99d7c6ce9ca7d82b74ea9728b44f79270',
    767: '6f613707a721fa9dec64f79f35527ec6884ee762fd5620930f9d72543178c3ca',
    768: '979a307fee562c04fe3e32385e063a747ed29f3014bce5c603a63ca37a572a40',
    769: '16f8d99369f2dda6770d0cdd40b0613beaee3195abf8f0e32b8954f5b28c15f3',
    770: 'a46ac447c660cbe21d1b81ed8d846fe8093e8a0f4560b7853d2e87015122cf6c',
    771: '01223d1b4f304458e9f8570e0701e8de630a20fd8b64a81b246cedffaf9e2427',
    772: '01223d1b4f304458e9f8570e0701e8de630a20fd8b64a81b246cedffaf9e2427',
    773: '27c63f68e35f7a2662fd633b7f50ae7d321824f64d07f4fb2b2b7e1d3c63cbf8',
    774: '53db6f160d5546bf7dd7a2a121ed21cbf56164665d01353789c670b9e974baf3',
}
PATCHES = {**protocol754.RELEASES, 755: ('1.17',), 756: ('1.17.1',), 757: ('1.18', '1.18.1'), 758: ('1.18.2',), 759: ('1.19',), 760: ('1.19.1', '1.19.2'), 761: ('1.19.3',), 762: ('1.19.4',), 763: ('1.20', '1.20.1'), 764: ('1.20.2',),
           765: ('1.20.3', '1.20.4'), 766: ('1.20.5', '1.20.6'),
           767: ('1.21', '1.21.1'), 768: ('1.21.2', '1.21.3'),
           769: ('1.21.4',), 770: ('1.21.5',),
           771: ('1.21.6',), 772: ('1.21.7', '1.21.8'), 773: OLD}
PER_VERSION = {release: p for p, group in PATCHES.items() for release in group} | {'1.21.11': 774}
RECIPE_PACKET = {**dict.fromkeys(protocol754.RELEASES, 0x5a), 755: 0x65, 756: 0x65, 757: 0x66, 758: 0x66,
                 759: 0x67, 760: 0x6a, 761: 0x69, 762: 0x6d, 763: 0x6d, 764: 0x6f, 765: 0x73,
                 766: 0x77, 767: 0x77}
NAMED_RECIPES = {**dict.fromkeys(protocol754.RELEASES, (859, 785)), 755: (1058, 1000), 756: (1058, 1000), 757: (1058, 1000), 758: (1058, 1000), 759: (1089, 1031), 760: (1089, 1031), 761: (1089, 1031), 762: (1089, 1031), 763: (1174, 1160), 764: (1174, 1160),
                 765: (1174, 1160), 766: (1175, 1161), 767: (1290, 1276)}
DIGESTS = {
    735: '9fe38a77d9f8a6428e8d6476d13c57c417ecb4d706c651dd3d7e5a73bfd9e81d',
    736: '0151c023e762ad842614fd413622cd441e77b5b25d1f3444cf556aa7e492a821',
    751: '77f5a0e0b8acec748e22670b2c6db510211f7bdaf90fc2e287621098030fbd2c',
    753: '6ac4f85834d97da972d956b29c176fa46714b10a9a8834faf05ade27ff7c930b',
    754: 'ad5c4818b8d52fa6ed854c39306e881deea6a558e61ed9e37c3dda93f363e6f3',
    755: 'e42852d45037f4bab06d2f94929623bde7da8dc794e71532e8d2cd3a7961d165',
    756: '531d2b616fc00b7ec6c4c0d6e20838fd59f9764a340c596540a5ae375794fbee',
    757: 'c7570b358e8fa569b8e2ed755b50c6ceb1e5333650feafa3b76c3cdfa76fa8f0',
    758: '942b4f2c9973a2cdcd9ca4335fdedc58819c547775ec744276d54b3a4f8bb4ed',
    759: 'a5d14e4b04cf77580d67ed468d68a16e8a91f03518f3c923ccfa626ef84557d8',
    760: '3f934a847008bfbf1aa0e84064bb2e9ec2c69fb064bbf7407be8c05f5ad4bc58',
    761: 'ae94a191ebed801f737b7a01f5e16b48c1c300041a5a4cd61900b640d8f348e2',
    762: '9f54ee30d3e8a892dfdb9de40fb6e4c1911746e437eabd9bbbfaf098cda66574',
    763: '965eb1fcb0d8284833559dc566c6f95ec8fac052a0f7ba637c4923dd09c70990',
    764: '4ee65735a609949cc848d7d399250e271d03648cfdbc9dd8477fc60f77e2931a',
    765: '7f9eec0857e5ca4cc54a55959f302e454642316f0bc117ac44e6f1e7d7fdc3d0',
    766: '1967b22800031a42c0c322eca990c5e52f0c4b081d1db6821695db5a4e9a2efa',
    767: '053e3bb0344d3e093fca98a4d19a9b465777f929a83c836422db312a0ef68d5b',
    768: '74beb4c1883ad0dd5c26145d0478abb83378180a6b172c78dc4c681a34e6b368',
    769: '99601a0ebdcb7998ef711909e689a46a2de00bd00e58cbb634b431f0383c90e8',
    770: '768a2f7888481a792a2214566d3f449593817791d3705124be0681de87219211',
    771: 'c64670b472960ca13ad7ca57434570c00aef3797801a7772d5589789456cabb6',
    772: 'bd910058a0ecea4814e7c183e9c58656a9c27e43f880572e0d49fb37855db6c4',
    773: DIGEST,
}
KEYS = (*TABLES, 'block', 'block_state', 'block_entity_type', 'menu', 'attribute', 'particle_type',
        'slot_display', 'command_argument_type', 'worldgen/biome', 'clientbound', 'serverbound')
UNAVAILABLE = 0xffff
# The 1.21.11 control uses the same replay algorithm against its own
# bundled classes. This alias map is never used to generate adapter data.
CLASS_774 = {
    'ac': 'w', 'aj': 'ac', 'aei': 'aer', 'elw': 'eqr', 'eme': 'eqz',
    'up': 'uz', 'uv': 'vf', 'vd': 'vn', 'vp': 'vz', 'wn': 'wx', 'xa': 'xk', 'xd': 'xn', 'xg': 'xq', 'xo': 'xy',
    'aao': 'aay', 'abj': 'abt', 'abx': 'ach', 'aca': 'ack', 'acf': 'acp', 'acr': 'adb', 'ahq': 'aia',
    'ahr': 'aib', 'akb': 'akl', 'akl': 'akv', 'ame': 'amp', 'ami': 'amt', 'aml': 'amv', 'ams': 'anc',
    'anh': 'anr', 'azw': 'bag', 'bad': 'ban', 'bas': 'bbc', 'bdk': 'beg', 'bdl': 'beh',
    'dso': 'dxm', 'jr': 'jk', 'jx': 'jq', 'jy': 'jr', 'kb': 'ju',
}
# Official 1.21.1 -> 1.20.6 symbols used by the named recipe driver.
CLASS_766 = {
    'ab': 'aa', 'ag': 'af', 'ail': 'aiz', 'aiv': 'ajj', 'awx': 'axi', 'awv': 'axg', 'akt': 'alh',
    'alo': 'amb', 'ala': 'alo', 'auh': 'aus', 'ats': 'aud', 'atl': 'atw', 'akq': 'ale', 'akm': 'ala',
    'dvj': 'dul', 'ddr': 'dcu', 'jz': 'jv', 'ka': 'jw', 'kd': 'jz', 'jt': 'jp', 'wk': 'xa', 'vw': 'wm',
    'abc': 'abq', 'abe': 'abs', 'abj': 'abx', 'abu': 'aci', 'agh': 'agv', 'agi': 'agw', 'adg': 'adu',
    'zx': 'aal', 'zg': 'zw', 'wq': 'xg', 'wf': 'wv', 'wh': 'wx', 'uy': 'vp', 'up': 'vg', 'ub': 'us',
    'uh': 'uy', 'eu': 'eq', 'alc': 'alq', 'agc': 'agq', 'lu': 'lq',
}
# Official 1.21.9/10 -> earlier 1.21.x symbols. Only our verifier sources
# are changed, never the official classes.
CLASS_767 = {
    'ac': 'ab', 'aj': 'ag', 'aei': 'adg', 'elw': 'dvj',
    'wn': 'vw', 'xa': 'wf', 'xd': 'wh', 'xg': 'wk', 'xo': 'wq',
    'aao': 'zg', 'abj': 'zx', 'aca': 'abe', 'acf': 'abj', 'acr': 'abu', 'ahq': 'agh',
    'ahr': 'agi', 'akb': 'ail', 'akl': 'aiv',
    'ame': 'akm', 'ami': 'akq', 'aml': 'akt', 'ams': 'ala', 'anh': 'alo', 'bad': 'ats', 'bas': 'auh',
    'bdk': 'awv', 'bdl': 'awx', 'dso': 'ddr', 'jx': 'jz', 'jy': 'ka', 'kb': 'kd',
}
CLASS_768 = {
    'ac': 'ab', 'aj': 'ah', 'aei': 'aee', 'elw': 'eab',
    'up': 'ux', 'uv': 'vd', 'vd': 'vl', 'vp': 'vu', 'wn': 'ws', 'xo': 'xm', 'xa': 'xb',
    'aao': 'aac', 'abj': 'aat', 'abx': 'abz', 'aca': 'acb', 'acf': 'acg', 'ahq': 'ahl',
    'ahr': 'ahm', 'akb': 'ajr', 'akl': 'akb',
    'ame': 'alu', 'ami': 'aly', 'aml': 'amb', 'ams': 'ami', 'anh': 'amx', 'azw': 'avc', 'bad': 'avj', 'bas': 'avy',
    'bdk': 'ayl', 'bdl': 'aym', 'dso': 'dif', 'jr': 'jx', 'jx': 'kd', 'jy': 'ke', 'kb': 'kh',
}
CLASS_769 = {
    'ac': 'ab', 'aj': 'ai', 'aei': 'acy', 'elw': 'dze',
    'up': 'tq', 'uv': 'tw', 'vd': 'ue', 'vp': 'un', 'wn': 'vl', 'xa': 'vv', 'xd': 'vx', 'xg': 'wa', 'xo': 'wg',
    'aao': 'yw', 'abj': 'zn', 'abx': 'aat', 'aca': 'aav', 'acf': 'aba', 'acr': 'abl', 'ahq': 'agf',
    'ahr': 'agg', 'akb': 'ain', 'akl': 'aix',
    'ame': 'akq', 'ami': 'aku', 'aml': 'akx', 'ams': 'ale', 'anh': 'alt', 'azw': 'atw', 'bad': 'aud', 'bas': 'aus',
    'bdk': 'axg', 'bdl': 'axh', 'dso': 'dhg', 'jr': 'jy', 'jx': 'ke', 'jy': 'kf', 'kb': 'ki',
}
CLASS_770 = {
    'aei': 'adr', 'elw': 'edy',
    'up': 'ua', 'uv': 'ug', 'vd': 'uo', 'vp': 'va', 'wn': 'vy', 'xa': 'wk', 'xd': 'wm', 'xg': 'wp', 'xo': 'wx',
    'aao': 'zo', 'abj': 'aah', 'abx': 'abn', 'aca': 'abp', 'acf': 'abu', 'acr': 'acf', 'ahq': 'agz',
    'ahr': 'aha', 'akb': 'ajj', 'akl': 'ajt',
    'ame': 'alm', 'ami': 'alq', 'aml': 'alt', 'ams': 'ama', 'anh': 'amp', 'azw': 'auu', 'bad': 'avc', 'bas': 'avr',
    'bdk': 'ayd', 'bdl': 'aye', 'dso': 'dlh', 'jr': 'jn', 'jx': 'jt', 'jy': 'ju', 'kb': 'jx',
}
CLASS_772 = {
    'aei': 'aec', 'elw': 'egj',
    'up': 'ui', 'uv': 'uo', 'vd': 'uw', 'vp': 'vi', 'wn': 'wg', 'xa': 'ws', 'xd': 'wu', 'xg': 'wx', 'xo': 'xf',
    'aao': 'zw', 'abj': 'aar', 'abx': 'aby', 'acr': 'acq', 'ahq': 'ahl', 'ahr': 'ahm', 'akb': 'ajw', 'akl': 'akg',
    'ame': 'alz', 'ami': 'amd', 'aml': 'amg', 'ams': 'amn', 'anh': 'anc', 'azw': 'awv', 'bad': 'axc', 'bas': 'axr',
    'bdk': 'baf', 'bdl': 'bag', 'dso': 'dns', 'jr': 'js', 'jx': 'jy', 'jy': 'jz', 'kb': 'kc',
}


def stock_source_766(path, work, release):
    require(release in PATCHES[766], 'expected the exact 766 patch version')
    registry = path == SOURCE
    parent = SOURCE_767 if registry else stock_source(path, 767, work, '1.21.1')
    source = parent.read_text('utf8')
    # Early ProtocolInfo uses just the two bound directions. In the newer
    # class there are also two unbound templates before those fields.
    if registry:
        source = source.replace('abj.d.c()', 'abj.b.c()')
        source = source.replace('agh.b.a(wk.a(layers.a()))', 'agh.b.bind(wk.a(layers.a()))')
        anchor = '            byte[] full = pack(layers, Set.of());'
        require(source.count(anchor) == 1, 'missing stock registry capture')
        source = source.replace(anchor, '            Registry766Catalog.write(output, layers);\n' + anchor)
    else:
        for before, after in [('ail.b', 'ail.a'), ('aiv.b', 'aiv.a'), ('aiv.d', 'aiv.b'),
                              ('abj.b', 'abj.a'), ('abj.d', 'abj.b'), ('lu.aF', 'lu.az'),
                              ('agh.b.a(buffers)', 'agh.b.bind(buffers)'),
                              ('agh.a.a(buffers)', 'agh.a.bind(buffers)')]:
            require(before in source, 'missing 766 verifier operation ' + before)
            source = source.replace(before, after)
    source = re.sub(r'\b(?:' + '|'.join(CLASS_766) + r')\b', lambda match: CLASS_766[match[0]], source)
    if registry:
        source += '\n' + CATALOG_766.read_text('utf8')
    if release == '1.20.5':
        aliases = {'dcu': 'dct', 'dul': 'duk', 'cpk': 'cpj'}
        source = re.sub(r'\b(?:dcu|dul|cpk)\b', lambda match: aliases[match[0]], source)
    target = work / parent.name
    target.write_text(source, encoding='utf8')
    return target


CLASS_764 = {
    'uh': 'sn', 'xg': 've', 'xf': 'vd', 'kd': 'jb', 'it': 'hq', 'chp': 'cdz', 'cuj': 'cqo', 'cmy': 'cjf',
    'ahb': 'aer', 'ahp': 'aff', 'ahq': 'afg', 'ahi': 'aey', 'apw': 'anh', 'aib': 'afq', 'yv': 'wr',
    'asz': 'aqk', 'xp': 'vm', 'adf': 'aay', 'tk': 'rq', 'sn': 'qw', 'st': 'rc', 'dt': 'du', 'iu': 'hr',
    'ke': 'jc', 'ui': 'so', 'aak': 'yg', 'aap': 'yl', 'adc': 'aav', 'abh': 'zd', 'zu': 'xq',
    'aeg': 'aby', 'aaz': 'yv', 'acv': 'aaq', 'dlp': 'dhr',
}


def stock_source_764(path, work):
    registry = path == SOURCE
    parent = SOURCE_765 if registry else ROOT / 'native/tests/protocol765_mojang.java'
    source = parent.read_text('utf8')
    source = re.sub(r'\b(' + '|'.join(CLASS_764) + r')\b', lambda m: CLASS_764[m[0]], source)
    # Compile against 1.20.2 directly. Several accessors and registry
    # fields changed before 1.20.3, including the two CONFIG packet IDs.
    substitutions = [
        ('jb.h', 'jb.i'), ('jb.g', 'jb.h'), ('jb.f', 'jb.g'), ('jb.e', 'jb.f'),
        ('buffer.q()', 'buffer.p()'), ('decoded.a().c()', 'decoded.a().b()'),
        ('contains(831)', 'contains(794)'), ('aqk.a(layers)), 9', 'aqk.a(layers)), 8'),
        ('0x73', '0x6f')
    ] if registry else [
        ('jc.at', 'jc.ap'), ('jc.ay', 'jc.au'), ('table.a().a().count()', 'table.a().b().count()'),
        ('table.a().c().mapToInt', 'table.a().b().mapToInt'), ('.q()', '.p()'), ('.n()', '.m()'),
        ('buf.s()', 'buf.r()')
    ]
    for before, after in substitutions:
        require(before in source, f'missing 1.20.2 stock operation {before}')
        source = source.replace(before, after)
    result = work / parent.name
    result.write_text(source.replace('765', '764'), encoding='utf8')
    return result


CLASS_763 = {
    'sn': 'se', 've': 'up', 'vd': 'uo', 'hq': 'hr', 'cdz': 'cat', 'cqo': 'cnf', 'cjf': 'cfz',
    'aer': 'acl', 'aff': 'acz', 'afg': 'ada', 'aey': 'acs', 'anh': 'akl', 'afq': 'adj',
    'aqk': 'ano', 'vm': 'yy', 'aay': 'yx', 'rq': 'rk', 'qw': 'qr', 'rc': 'qx', 'du': 'dt',
    'hr': 'hs', 'so': 'sf', 'yg': 'wd', 'yl': 'wi', 'aav': 'yt', 'zd': 'xb', 'xq': 'vk',
    'aby': 'zx', 'yv': 'wt', 'aaq': 'yo', 'dhr': 'dej',
}


def stock_source_763(path, work):
    """Use the 1.20/1.20.1 factories and the named Join Game registry codec."""
    parent = stock_source_764(path, work)
    source = re.sub(r'\b(' + '|'.join(CLASS_763) + r')\b', lambda m: CLASS_763[m[0]], parent.read_text('utf8'))

    def replace(old, new):
        nonlocal source
        require(old in source, f'missing 1.20 stock operation {old}')
        source = source.replace(old, new)

    def region(start, end, new):
        nonlocal source
        a = source.index(start)
        source = source[:a] + new + source[source.index(end, a):]

    replace('764', '763')
    if path == SOURCE:
        replace('phase.a(side);', 'phase.b(side);')
        replace('akl.c()', 'new aki(new akl())')
        replace('var bound = phase.b(up.valueOf("CLIENTBOUND"));', 'var side = up.valueOf("CLIENTBOUND");')
        replace('bound.a(packet)', 'phase.a(side, packet)')
        replace('bound.a(id, buffer)', 'phase.a(side, id, buffer)')
        region('            if (packet instanceof wr)', '            byte[] wire = ', '')
        # ClientboundLoginPacket writes the network registry using RegistryOps
        # with BuiltInRegistries.REGISTRY. Decode and freeze before enumerating.
        region('            var decoded = (wr)', '            var dynamic = ', '''            var ops = aco.a(rc.a, hs.a(jb.ap));
            var buffer = new sf(Unpooled.buffer());
            buffer.a(ops, hv.a, layers.c(acz.b));
            var sorted = (qr) ordered(buffer.p());
            check(!buffer.isReadable(), "registry suffix");
            buffer.clear();
            buffer.a(sorted);
            byte[] raw = new byte[buffer.readableBytes()];
            buffer.getBytes(0, raw);
            Files.write(output.resolve("full.bin"), raw);
            var registries = buffer.a(ops, hv.a).c().b().toList();
            check(!buffer.isReadable(), "registry read suffix");
            buffer.release();
''')
        replace('    public static void main', '    @SuppressWarnings("deprecation")\n    public static void main')
        replace('"tags", "CONFIGURATION", new yy(ano.a(layers)), 8', '"tags", "PLAY", new yy(ano.a(layers)), 0x6e')
        replace('r -> r.a().toString()', 'r -> r.e().toString()')
        replace('0x6f', '0x6d')
    else:
        replace('var bound = protocol.b(up.valueOf(client ? "CLIENTBOUND" : "SERVERBOUND"));',
                'var side = up.valueOf(client ? "CLIENTBOUND" : "SERVERBOUND");')
        replace('bound.a(id, ', 'protocol.a(side, id, ')
        replace('bound.a(packet)', 'protocol.a(side, packet)')
        replace('packet.e().a()', 'packet.d().a()')
        replace('buf.r()', 'buf.s()')
        replace('af.b(buf);', '{ buf.s(); ae.a.b(buf); }')
        replace('id == 0x07', 'id == 0x08')
        replace('    private void frame(', '''    private static void compareStack(sf wire, sf encoded) {
        boolean present = wire.readBoolean();
        check(present == encoded.readBoolean(), "changed slot presence");
        if (present) check(wire.m() == encoded.m() && wire.readByte() == encoded.readByte() &&
                           Objects.equals(wire.p(), encoded.p()), "changed stack");
    }

    private void frame(''')
        # Level key order is Set iteration order. Registry NBT key order is
        # immaterial. All keys, values, flags and trailing bytes must match.
        region('                } else if (packet instanceof wr)', '                } else if (packet instanceof yy',
               '''                } else if (packet instanceof wi) {
                    check(ByteBufUtil.equals(wire.readSlice(7), encoded.readSlice(7)), "changed login header");
                    int levels = wire.m();
                    check(levels > 0 && levels == encoded.m(), "changed dimension count");
                    Set<String> keys = new HashSet<>();
                    for (int i = 0; i < levels; i++) check(keys.add(wire.s()), "duplicate level");
                    for (int i = 0; i < levels; i++) check(keys.remove(encoded.s()), "changed level");
                    check(Objects.equals(wire.p(), encoded.p()) && ByteBufUtil.equals(wire, encoded),
                          "changed login registry or world");
                } else if (packet instanceof vk) {
                    // Suspicious stew's EffectDuration and EffectId keys
                    // may be written in either order by CompoundTag.
                    check(wire.readUnsignedByte() == encoded.readUnsignedByte() && wire.m() == encoded.m(),
                          "changed window or revision");
                    int size = wire.m();
                    check(size >= 0 && size <= 1024 && size == encoded.m(), "changed inventory size");
                    for (int i = 0; i <= size; i++) compareStack(wire, encoded); // Includes the cursor.
                    check(!wire.isReadable() && !encoded.isReadable(), "trailing inventory bytes");
                    reordered++;
                } else if (phase == 3 && client && id == 0x55) {
                    check(wire.m() == encoded.m(), "changed equipped entity");
                    int slot;
                    do {
                        slot = wire.readUnsignedByte();
                        check(slot == encoded.readUnsignedByte(), "changed equipment slot");
                        compareStack(wire, encoded);
                    } while ((slot & 128) != 0);
                    check(!wire.isReadable() && !encoded.isReadable(), "trailing equipment bytes");
                    reordered++;
                } else if (phase == 3 && client && id == 0x14) {
                    check(wire.readByte() == encoded.readByte() && wire.m() == encoded.m() &&
                          wire.readShort() == encoded.readShort(), "changed window, revision or slot");
                    compareStack(wire, encoded);
                    check(!wire.isReadable() && !encoded.isReadable(), "trailing slot bytes");
                    reordered++;
''')
        region('            if (packet instanceof wr table)', '            } else if (packet instanceof wd chunk)',
               '''            if (packet instanceof wi login) {
                check(registries == null && login.g().b().count() == 6 &&
                      login.g().b().mapToInt(entry -> entry.b().e().size()).sum() == 145,
                      "incomplete or duplicate Join Game registry");
                registries = login.g();
                check(registries.d(jc.au).a(login.h()) != null, "missing dimension type");
                full++;
                joins++;
            } else if (packet instanceof yy networkTags) {
                check(registries != null && !tags && networkTags.a().size() == 12, "wrong PLAY tags");
                tags = true;
''')
        region('                    if (!client && ((phase == 0', '                } catch (Throwable cause)',
               '''                    if (phase == 0 && !client && id == 0) phase = 1;
                    else if (phase == 1 && client && id == 2) phase = 3;
''')
        replace('check(phase == 3 && joins == previousJoins', 'check(phase == 3 && tags && joins == previousJoins')
    parent.write_text(source, encoding='utf8')
    return parent


CLASS_762 = {
    'acl': 'acy', 'aco': 'adb', 'acs': 'adf', 'acz': 'adm', 'ada': 'adn', 'adj': 'adw',
    'aki': 'aks', 'akl': 'akv', 'ano': 'any', 'cat': 'car', 'cfz': 'cfv', 'cnf': 'cna',
    'dej': 'ddz', 'dt': 'ds', 'hr': 'hq', 'hs': 'hr', 'hv': 'hu', 'jb': 'ja', 'jc': 'jb',
    'qr': 're', 'qx': 'rk', 'rc': 'rp', 'rk': 'rx', 'se': 'sr', 'sf': 'ss', 'uo': 'vb',
    'up': 'vc', 'vk': 'vx', 'wd': 'wq', 'wi': 'wv', 'wt': 'xg', 'xb': 'xo', 'yo': 'zb',
    'yt': 'zg', 'yx': 'zk', 'yy': 'zl', 'zx': 'aak',
}


def stock_source_762(path, work):
    """Compile the pre-CONFIG driver against 1.19.4's own registries and section reader."""
    parent = stock_source_763(path, work)
    source = re.sub(r'\b(' + '|'.join(CLASS_762) + r')\b', lambda m: CLASS_762[m[0]], parent.read_text('utf8'))
    changes = {'763': '762', '145': '116', '1174': '1089'}
    if path == SOURCE:
        changes.update({'ja.ap': 'ja.an', 'game.c().b()': 'game.e().b()', '794': '790',
                        'new cfv(item, 1).v()': 'new cfv(item, 1).u()'})
    else:
        changes.update({'jb.au': 'jb.as', 'jb.ap': 'jb.an', 'new ddz(biomes)': 'new ddz(index, biomes)',
                        'section.a(x, y, z).i()': 'section.a(x, y, z).h()'})
    for old, new in changes.items():
        require(old in source, f'missing 1.19.4 stock operation {old}')
        source = source.replace(old, new)
    parent.write_text(source, encoding='utf8')
    return parent


CLASS_761 = {
    'aa': 'y', 'aak': 'zm', 'acy': 'aca', 'adf': 'ach', 'adm': 'aco', 'adn': 'acp',
    'adw': 'acy', 'ae': 'ac', 'aks': 'ajp', 'akv': 'ajs', 'any': 'amu', 'car': 'byu',
    'cfv': 'cdt', 'cna': 'cko', 'ddz': 'dbb', 'ds': 'dp', 'hq': 'hm', 'hr': 'hn', 'hu': 'hq',
    'ja': 'iw', 'jb': 'ix', 're': 'qp', 'rk': 'qv', 'rx': 'ri', 'sr': 'sc', 'ss': 'sd',
    'vb': 'uh', 'vc': 'ui', 'vx': 'vb', 'wq': 'vs', 'wv': 'vx', 'xg': 'wi', 'xo': 'wq',
    'zb': 'yd', 'zg': 'yi', 'zk': 'ym', 'zl': 'yn',
}


def stock_source_761(path, work):
    """1.19.3 uses GameVersion names, a direct NBT codec and an earlier PLAY dispatch."""
    parent = stock_source_762(path, work)
    source = re.sub(r'\b(' + '|'.join(CLASS_761) + r')\b', lambda m: CLASS_761[m[0]], parent.read_text('utf8'))
    changes = {'762': '761', 'y.b().c()': 'y.b().getName()', '.p()': '.n()',
               '== 6 &&': '== 3 &&', '== 116': '== 74', '== 12, "wrong': '== 11, "wrong'}
    if path == SOURCE:
        changes.update({'phase.b(side)': 'phase.a(side)',
                        '            var ops = adb.a(rp.a, hn.a(iw.an));\n': '',
                        'buffer.a(ops, hq.a': 'buffer.a(hq.a',
                        'tags.a()': 'tags.b()', 'recipes.a()': 'recipes.b()', 'r.e().toString()': 'r.f().toString()',
                        '== 66 && values.contains(790)': '== 65 && values.contains(769)',
                        '0x6e': '0x6a', '0x6d': '0x69'})
    else:
        changes.update({'ix.an': 'ix.al', 'ix.as': 'ix.aq', 'a.a()': 'a.b()', 'b.a()': 'b.b()',
                        'networkTags.a()': 'networkTags.b()', 'catalog.a()': 'catalog.b()',
                        '.m()': '.k()', '.s()': '.q()',
                        'id == 0x55': 'id == 0x51', 'id == 0x14': 'id == 0x12', 'id == 0x08': 'id == 0x07'})
    for old, new in changes.items():
        require(old in source, f'missing 1.19.3 stock operation {old}')
        source = source.replace(old, new)
    parent.write_text(source, encoding='utf8')
    return parent


CLASS_760 = {
    'ac': 'af', 'ach': 'abd', 'cdt': 'cax', 'dbb': 'cxu', 'qp': 'pj', 'qv': 'pp', 'ri': 'qc',
    'sc': 'qw', 'sd': 'qx', 'uh': 'tc', 'ui': 'td', 'vb': 'tx', 'vs': 'uo', 'vx': 'ut', 'wi': 'vf',
    'wq': 'vm', 'y': 'ab', 'yd': 'xa', 'yi': 'xf', 'ym': 'xi', 'yn': 'xj', 'zm': 'yi',
}


def stock_source_760(path, work):
    """Use 1.19.1/2's writable RegistryAccess and single player list protocol."""
    parent = stock_source_761(path, work)
    source = parent.read_text('utf8')
    changes = {'761': '760'}
    if path == SOURCE:
        # FeatureElement and the layered registry loader arrived in 1.19.3.
        # Load vanilla resources through the release's own pack repository.
        a = source.index('    private static <T> void disabled(')
        source = source[:a] + source[source.index('    private static <T> void describe(', a):]
        a = source.index('        disabled(output,')
        source = source[:a] + '''        for (String key : List.of("item", "block", "entity_type", "enchantment"))
            Files.writeString(output.resolve("disabled-" + key + ".txt"), "");
        var pack = new abt.b(new ahy(ahm.b, new aib()), cgl.a, false);
        try (var resources = pack.a().getSecond()) {
            var writable = hn.e();
            aay.a(JsonOps.INSTANCE, writable, resources);
            var access = writable.f();
            var game = abk.a(resources, access, ds.a.class.getEnumConstants()[2], 2,
                             Runnable::run, Runnable::run).join();
            game.a(access);
''' + source[source.index('            var buffer = ', a):]
        changes.update({'import java.nio.file.Files;': 'import java.nio.file.Files;\nimport com.mojang.serialization.JsonOps;',
                        'compound.e()': 'compound.d()', 'registry.c().a()': 'registry.n().a()', 'iw.i': 'hm.Y',
                        'hq.a, layers.c(aco.b)': 'hn.c, access', 'buffer.a(hq.a).c()': 'buffer.a(hn.c).f()',
                        'amu.a(layers)': 'alc.a(access)', 'contains(769)': 'contains(752)',
                        '0x6a': '0x6b', '0x69': '0x6a'})
    else:
        changes.update({'ix.al': 'hm.aR', 'ix.aq': 'hm.O', 'id == 0x51': 'id == 0x53',
                        'id == 0x12': 'id == 0x13'})
    for old, new in changes.items():
        require(old in source, f'missing 1.19.1/2 stock operation {old}')
        source = source.replace(old, new)
    source = re.sub(r'\b(' + '|'.join(CLASS_760) + r')\b', lambda m: CLASS_760[m[0]], source)
    parent.write_text(source, encoding='utf8')
    return parent


CLASS_759 = {
    'aay': 'aag', 'abd': 'aal', 'abk': 'aas', 'abt': 'abb', 'ahm': 'agu', 'ahy': 'ahg', 'aib': 'ahj',
    'alc': 'akk', 'amu': 'amb', 'cax': 'caa', 'cgl': 'cfo', 'cxu': 'cwx', 'tc': 'so', 'td': 'sp',
    'tx': 'tj', 'uo': 'ty', 'ut': 'ud', 'vf': 'uo', 'vm': 'uv', 'xa': 'wj', 'xf': 'wo', 'xi': 'wr',
    'xj': 'ws', 'yi': 'xq',
}


def stock_source_759(path, work):
    """1.19's own login registry includes system and game-info chat types."""
    parent = stock_source_760(path, work)
    source = parent.read_text('utf8')
    changes = {'760': '759'}
    if path == SOURCE:
        changes.update({'0x6b': '0x68', '0x6a': '0x67', 'dynamic.size() == 74': 'dynamic.size() == 75'})
    else:
        changes.update({'id == 0x53': 'id == 0x50', '.sum() == 74': '.sum() == 75'})
    for old, new in changes.items():
        require(old in source, f'missing 1.19 stock operation {old}')
        source = source.replace(old, new)
    source = re.sub(r'\b(' + '|'.join(CLASS_759) + r')\b', lambda m: CLASS_759[m[0]], source)
    parent.write_text(source, encoding='utf8')
    return parent


def stock_source(path, protocol, work, release=None):
    if protocol in protocol754.RELEASES:
        require(release in PATCHES[protocol], 'wrong 1.16.x release')
        parent = stock_source(path, 755, work, '1.17')
        source = protocol754.registry_source if path == SOURCE else protocol754.replay_source
        parent.write_text(protocol754.adapt_source(source(parent.read_text('utf8')), protocol), encoding='utf8')
        return parent
    if protocol in (755, 756):
        require(release in PATCHES[protocol], 'wrong 1.17.x release')
        parent = stock_source(path, 757, work, '1.18.1')
        return protocol756.stock_source(parent, path == SOURCE, protocol)
    if protocol in (757, 758):
        require(release in PATCHES[protocol], 'wrong 1.18.x release')
        return protocol758.stock_source(stock_source_759(path, work), path == SOURCE, protocol)
    if protocol == 759:
        require(release == '1.19', 'wrong 1.19 release')
        return stock_source_759(path, work)
    if protocol == 760:
        require(release in PATCHES[protocol], 'expected exact 1.19.1/2 release')
        return stock_source_760(path, work)
    if protocol == 761:
        require(release in PATCHES[protocol], 'expected exact 1.19.3 release')
        return stock_source_761(path, work)
    if protocol == 762:
        require(release in PATCHES[protocol], 'expected exact 1.19.4 release')
        return stock_source_762(path, work)
    if protocol == 763:
        require(release in PATCHES[protocol], 'expected exact 1.20.x release')
        return stock_source_763(path, work)
    if protocol == 774 and path.name == 'protocol773_mojang.java':
        require(release == '1.21.11', 'expected exact native control release')
        source = re.sub(r'\b(?:' + '|'.join(CLASS_774) + r')\b', lambda m: CLASS_774[m[0]], path.read_text('utf8'))
        target = work / path.name
        target.write_text(source, encoding='utf8')
        return target
    if protocol == 764:
        require(release in PATCHES[protocol], "expected 1.20.2")
        return stock_source_764(path, work)
    if protocol == 765:
        require(release in PATCHES[protocol], 'expected the exact 765 patch version')
        return SOURCE_765 if path == SOURCE else ROOT / 'native/tests/protocol765_mojang.java'
    if protocol == 766:
        return stock_source_766(path, work, release)
    if protocol == 767:
        require(release in PATCHES[protocol], 'expected the exact 767 patch version')
        if path == SOURCE:
            return SOURCE_767
    classes = {767: CLASS_767, 768: CLASS_768, 769: CLASS_769, 770: CLASS_770,
               771: CLASS_772, 772: CLASS_772}.get(protocol)
    if classes is None:
        return path
    if protocol == 768:
        require(release in PATCHES[protocol], 'expected the exact 768 patch version')
        if release == '1.21.2':
            classes = classes | {'dso': 'die', 'elw': 'eaa'}
    require(path.name in ('registry_773_mojang.java', 'protocol773_mojang.java'), 'unexpected old stock source')
    names = re.compile(r'\b(?:' + '|'.join(classes) + r')\b')
    destination = work / path.name
    source = path.read_text('utf8')
    if protocol <= 769:
        # Earlier NBT accessors and both pre-HashedStack PLAY templates.
        source = source.replace('dso.d, false', 'dso.c, false')
        source = source.replace('compound.a((name, value) -> fields.put(name, ordered(value)));',
                                'for (String key : compound.e()) fields.put(key, ordered(compound.c(key)));')
        source = source.replace('wn.i(', 'wn.f(' if protocol == 767 else 'wn.h(')
        source = source.replace('ahq.c.a(buffers)', 'ahq.b.a(buffers)')
        source = source.replace('ahq.b.a(buffers, () -> true)', 'ahq.a.a(buffers)')
    if protocol == 767:
        source = source.replace('section.a(x, y, z).l()', 'section.a(x, y, z).i()')
        source = source.replace('Stream.concat(builtins.a(), loaded.a())', 'Stream.concat(builtins.c(), loaded.c())')
        source = source.replace('ame.c> input', 'List<kb.a>> input')
        source = source.replace('new ame.c(packet.e(), tags.b().getOrDefault(packet.b(), bdl.a.a))', 'packet.e()')
        source = source.replace('builtins.c().toList()', 'builtins')
        source = source.replace('bdl.a.class.getDeclaredField("b")', 'bdl.a.class.getDeclaredField("a")')
        # Stock 767 reads the network tags separately from the dynamic loader.
        source = source.replace('var pending = bdk.a(resources, builtIns);', '')
        source = source.replace('pending.forEach(binding -> binding.d());', '')
    rendered = names.sub(lambda m: classes[m[0]], source)
    if path.name == 'protocol773_mojang.java':
        # Before 1.21.9 LevelChunkSection takes the biome registry
        # directly, instead of the newer PalettedContainerFactory.
        require(rendered.count('eme.a(registries)') == 1, 'unexpected section factory call')
        biome = {767: 'd(lu.aF)', 768: 'e(mb.aI)', 769: 'e(mc.aI)', 770: 'f(mi.aG)'}.get(protocol, 'f(mn.aK)')
        rendered = rendered.replace('eme.a(registries)', f'registries.{biome}')
    destination.write_text(rendered, encoding='utf8')
    return destination


def packet_report_766(registry, reports):
    """Read packet IDs from the live official 766 ProtocolInfo codecs."""
    data = {}
    for phase in ('configuration', 'play'):
        data[phase] = {}
        for side in ('clientbound', 'serverbound'):
            keys = (registry / f'{phase}-{side}.txt').read_text('ascii').splitlines()
            require(keys and len(set(keys)) == len(keys) and all(name.startswith('minecraft:') for name in keys),
                    'missing or duplicate stock packet keys')
            data[phase][side] = {name: {'protocol_id': i} for i, name in enumerate(keys)}
    write_packet_report(data, reports, 766)


def write_packet_report(data, reports, protocol):
    raw = json.dumps(data, sort_keys=True, separators=(',', ':')).encode('ascii') + b'\n'
    require(hashlib.sha256(raw).hexdigest() == PACKET_DIGESTS[protocol], 'unexpected stock codec dispatch table')
    (reports / 'packets.json').write_bytes(raw)


def export(java, version, directory, references):
    bundle = references / version / 'server.jar'
    with bundle.open('rb') as src:
        require((bundle.stat().st_size, hashlib.file_digest(src, 'sha1').hexdigest()) == BUILD_STOCK[version],
                f'wrong pinned {version} server JAR')
    directory.mkdir()
    prefix = [str(java), '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xmx240m', '-Djava.awt.headless=true',
              loopback_java_hosts(directory)]
    with tempfile.TemporaryDirectory(dir=directory) as work, (directory / 'export.log').open('xb') as log:
        protocol = PER_VERSION[version]
        cmd = prefix + ['--class-path', stock_classpath(bundle, version, protocol, Path(work))]
        subprocess.run(cmd + ['net.minecraft.data.Main', '--reports', '--output', 'dump'], cwd=directory,
                       stdout=log, stderr=subprocess.STDOUT, timeout=240, check=True)
        if protocol in PATCHES:
            registry = directory / 'registry'
            registry.mkdir()
            helper = stock_source(SOURCE, protocol, Path(work), version)
            subprocess.run(cmd + [str(helper), str(registry), version], cwd=directory,
                           stdout=log, stderr=subprocess.STDOUT, timeout=240, check=True)
            if protocol <= 765:
                write_packet_report(protocol765.packet_report(registry / 'classes.txt', protocol),
                                    directory / 'dump/reports', protocol)
            elif protocol == 766:
                packet_report_766(registry, directory / 'dump/reports')
    return {'server_sha1': BUILD_STOCK[version][1], 'log': sha256_file(directory / 'export.log')}


def dynamic_ids(encoded):
    frames, result = Payload(encoded), {}
    while frames.offset != len(frames.data):
        packet = Payload(frames.read(bounded(frames, 1 << 20, 'registry packet length')))
        require(packet.varint() == 7, 'wrong registry packet id')
        name = packet.string()
        entries = []
        for _ in range(bounded(packet, 4096, 'dynamic registry size')):
            entries.append(packet.string())
            require(packet.read(1) == b'\0', 'unexpected NBT in known pack path')
        require(name not in result and len(entries) == len(set(entries)), 'duplicate registry or key')
        packet.finish()
        result[name] = entries
    return result


def canonical_tags(encoded, packet_id=13):
    """Vanilla's registry and tag maps have no iteration order. Keep member lists exactly as encoded."""
    frames = Payload(encoded)
    packet = Payload(frames.read(bounded(frames, 1 << 20, 'tags packet length')))
    frames.finish()
    require(packet.varint() == packet_id, 'expected Update Tags')
    tables = {}
    total = members = 0
    # 1.16 has exactly four positional groups, in block/item/fluid/entity order.
    fixed = packet_id == 0x5b
    for index in range(4 if fixed else bounded(packet, 128, 'tag registries')):
        key = index if fixed else packet.string()
        require(key not in tables, 'duplicate tag registry')
        tags = tables[key] = {}
        for _ in range(bounded(packet, 4096, 'tags')):
            name = packet.string()
            require(name not in tags, 'duplicate tag')
            array = [bounded(packet, 65535, 'tag entry') for _ in range(bounded(packet, 65535, 'tag entries'))]
            members += len(array)
            tags[name] = encode_varint(len(array)) + b''.join(encode_varint(n) for n in array)
        total += len(tags)
    packet.finish()
    payload = bytearray(encode_varint(packet_id) + (b'' if fixed else encode_varint(len(tables))))
    for key, tags in sorted(tables.items()):
        payload += (b'' if fixed else encode_string(key)) + encode_varint(len(tags))
        for name, array in sorted(tags.items()):
            payload += encode_string(name) + array
    return encode_varint(len(payload)) + payload, [len(tables), total, members]


def states(blocks, count=29671):
    result = {}
    for name, block in blocks.items():
        for state in block['states']:
            key = name, tuple(sorted(state.get('properties', {}).items()))
            require(key not in result, 'duplicate block state')
            result[key] = state['id']
    require(sorted(result.values()) == list(range(count)), 'incomplete block state coverage')
    return result


def static_ids(registry, *, start=0):
    ids = sorted((value['protocol_id'], name) for name, value in registry['entries'].items())
    require([i for i, _ in ids] == list(range(start, start + len(ids))), 'sparse registry')
    return [name for _, name in ids]


def table(old, new):
    lookup = {name: i for i, name in enumerate(new)}
    require(len(lookup) == len(new) and len(old) == len(set(old)) and set(old) <= lookup.keys(),
            'duplicate entry or no backend equivalent')
    mapped = [lookup[key] for key in old]
    raw = struct.pack('>HH', len(old), len(new)) + struct.pack('>' + 'H' * len(mapped), *mapped)
    return raw, {'source': len(old), 'backend': len(new), 'changed': sum(n != i for i, n in enumerate(mapped)),
                 'missing': sorted(set(new) - set(old))}


def assemble(directories):
    old, next_patch, current = [d / 'dump/reports' for d in directories]
    old_configs = [d / 'registry' for d in directories[:2]]
    payloads = []
    for name in ('full', 'known', 'tags'):
        values = [(d / (name + '.bin')).read_bytes() for d in old_configs]
        if name == 'tags':
            normalized = list(map(canonical_tags, values))
            require(normalized[0] == normalized[1], 'old release tags differ')
            values = [n[0] for n in normalized]
            tag_counts = normalized[0][1]
        require(values[0] == values[1], 'registry frames differ between old patch releases')
        payloads.append(values[0])
    earlier = dynamic_ids(payloads[1])
    source = ROOT / 'tools/codegen/gen-tags/data/registries_774.json'
    existing = {t['key']: t['entries'] for t in json.loads(source.read_text('utf8'))['core_registries']}
    require(len(earlier) == 21 and sum(map(len, earlier.values())) == 363 and
            set(existing) - set(earlier) == {'minecraft:timeline', 'minecraft:zombie_nautilus_variant'},
            'wrong synchronized registry names or size')
    for key, names in earlier.items():
        if key not in ('minecraft:enchantment', 'minecraft:damage_type'):
            require(existing[key] == names, f'changed dynamic ID in {key}')

    def compare(name):
        filename = name + '.json'
        require(sha256_file(old / filename) == sha256_file(next_patch / filename),
                f'{name} differ between 1.21.9 and 1.21.10')
        return (json.loads((d / filename).read_text('utf8')) for d in (old, current))

    before, after = compare('blocks')
    block_states = states(before)
    require(block_states == states(after), 'different block state IDs or properties')
    a, b = compare('packets')
    menus = a['play']['clientbound']
    menus['minecraft:mount_screen_open'] = menus.pop('minecraft:horse_screen_open')
    require(a == b, 'unexpected protocol ID changes')
    x, y = compare('registries')
    for key in ('block', 'block_entity_type', 'particle_type', 'attribute', 'menu', 'command_argument_type',
                'slot_display', 'recipe_display', 'recipe_book_category', 'potion'):
        name = 'minecraft:' + key
        require(x[name]['entries'] == y[name]['entries'], f'unexpected static ID change in {key}')
    binary = bytearray(b'ASTR773\x01')
    details = {}
    for name in TABLES:
        key = 'minecraft:' + name
        left, right = (earlier[key], existing[key]) if key in earlier else (static_ids(x[key]), static_ids(y[key]))
        raw, details[name] = table(left, right)
        binary.extend(raw)
    for raw in payloads:
        binary.extend(struct.pack('>I', len(raw)))
        binary.extend(raw)
    return bytes(binary), {'registries': details, 'tag_counts': tag_counts, 'block_states': len(block_states),
                           'dynamic_registries': len(earlier), 'dynamic_entries': sum(map(len, earlier.values()))}


def pairing(left, right, disabled=frozenset()):
    dest = {key: i for i, key in enumerate(right)}
    require(len(dest) == len(right) < UNAVAILABLE and len(set(left)) == len(left) < UNAVAILABLE,
            'ambiguous or oversized registry')
    mapped = [dest.get(key, UNAVAILABLE) if key not in disabled else UNAVAILABLE for key in left]
    missing = [key for i, key in enumerate(left) if mapped[i] == UNAVAILABLE]
    return struct.pack('>HH' + 'H' * len(mapped), len(left), len(right), *mapped), {
        'backend': len(left), 'client': len(right), 'unsupported': missing,
        'shifted': sum(i != value and value != UNAVAILABLE for i, value in enumerate(mapped))}


def named_recipes(directories, protocol=767):
    """Pair 774 display IDs with real, non-special recipe resource keys."""
    def identical(name):
        blobs = [(directory / 'registry' / name).read_bytes() for directory in directories]
        require(all(blob == blobs[0] for blob in blobs), f'patch release {name} mismatch')
        return blobs[0]

    packet = identical('recipes.bin')
    names = identical('recipes.txt').decode('ascii').splitlines()
    stream = Payload(packet)
    count, mapped = NAMED_RECIPES[protocol]
    require(stream.varint() == RECIPE_PACKET[protocol] and
            stream.varint() == len(names) == count and names == sorted(set(names)),
            f'invalid {protocol} recipe catalog')
    require(sha256_file(DISPLAY_CAPTURE) == '2ebf414f6b9c36414a84450bc7df6eeaab76f41099e27789b463abd027722099',
            'unexpected 774 display capture')
    raw = Payload(DISPLAY_CAPTURE.read_bytes())
    require(raw.read(5) == b'MCRD1' and struct.unpack('<I', raw.read(4))[0] == 1470, 'wrong display header')
    catalog = set(names)
    by_id, displays = {}, set()
    for _ in range(1470):
        name = bytes(raw.read(struct.unpack('<H', raw.read(2))[0])).decode('ascii')
        display, length = struct.unpack('<II', raw.read(8))
        entry = Payload(raw.read(length))
        if display == 0xffffffff:
            require(not length, 'unexpected display for special recipe')
            continue
        require(display not in displays and entry.varint() == display, 'duplicate or inconsistent display')
        displays.add(display)
        if name == 'minecraft:iron_chain':
            name = 'minecraft:chain'
        if name in catalog:
            by_id[display] = name
    raw.finish()
    require(displays == set(range(1459)) - {770} and len(set(by_id.values())) == len(by_id) == mapped,
            'wrong named recipe coverage')
    # Store the payload with the validated packet ID stripped, followed by
    # the exact intersection. Serverbound names must also belong to this set.
    keys = b''.join(struct.pack('>H', key) + encode_string(name) for key, name in sorted(by_id.items()))
    return (struct.pack('>I', len(packet) - 1) + packet[1:] + struct.pack('>H', len(by_id)) + keys,
            {'recipes': len(names), 'displays': len(by_id), 'unmapped_recipes': sorted(catalog - set(by_id.values()))})


def assemble_earlier(directories, protocol):
    """Complete backend-to-wire tables. Missing IDs stay unrepresentable."""
    require(protocol in PATCHES and protocol < 773 and len(directories) == len(PATCHES[protocol]) + 1,
            'wrong source group')
    # These releases share the same registry/recipe layout. Each export still uses
    # its own pinned JAR, packet catalog, binary header and full-table digest.
    wire_protocol = protocol
    if protocol in protocol754.RELEASES:
        protocol = 754
    old, new = directories[0] / 'dump/reports', directories[-1] / 'dump/reports'
    payloads = []
    for name in (('full', 'tags') if protocol <= 765 else ('full', 'known', 'tags')):
        blobs = [(d / 'registry' / (name + '.bin')).read_bytes() for d in directories[:-1]]
        if protocol < 764 and name == 'full':
            # The named compound is embedded in PLAY Login without a frame header.
            require(all(b.startswith(b'\x0a\x00\x00') for b in blobs), 'wrong named registry root')
        elif protocol <= 765:
            blobs = [encode_varint(len(blob)) + blob for blob in blobs]
        if name == 'tags':
            packet = {754: 0x5b, 755: 0x66, 756: 0x66, 757: 0x67, 758: 0x67, 759: 0x68, 760: 0x6b, 761: 0x6a, 762: 0x6e, 763: 0x6e, 764: 8, 765: 9}.get(protocol, 13)
            normalized = [canonical_tags(blob, packet) for blob in blobs]
            blobs = [value[0] for value in normalized]
            tag_counts = normalized[0][1]
        require(all(b == blobs[0] for b in blobs), f'patch release {name} registry mismatch')
        payloads.append(blobs[0])
    for report in ('packets.json', 'blocks.json', 'registries.json'):
        require(all(sha256_file(d / 'dump/reports' / report) == sha256_file(old / report)
                    for d in directories[1:-1]), f'patch release {report} mismatch')
    if protocol <= 765:
        registries = [protocol765.dynamic_ids(d / 'registry/dynamic.txt') for d in directories[:-1]]
        require(all(r == registries[0] for r in registries), 'different patch registry IDs')
        earlier = registries[0]
        if protocol == 762:
            # Empty registries have no rows in dynamic.txt. They remain
            # present in the exact named NBT the client will decode.
            for name in ('minecraft:trim_material', 'minecraft:trim_pattern'):
                key = struct.pack('>H', len(name)) + name.encode('ascii')
                empty = b'\x0a' + key + b'\x08\0\x04type' + key + b'\x09\0\x05value' + bytes(6)
                require(name not in earlier and payloads[0].count(empty) == 1, 'unexpected experimental trims')
                earlier[name] = []
    else:
        earlier = dynamic_ids(payloads[1])
    source = ROOT / 'tools/codegen/gen-tags/data/registries_774.json'
    backend = {t['key']: t['entries'] for t in json.loads(source.read_text('utf8'))['core_registries']}
    entries = sum(map(len, earlier.values()))
    expected = {754: (2, 83), 755: (2, 85), 756: (2, 85), 757: (2, 65), 758: (2, 65), 759: (3, 75), 760: (3, 74), 761: (3, 74), 762: (6, 116), 763: (6, 145), 764: (6, 145), 765: (6, 145), 766: (8, 196),
                767: (11, 313), 768: (12, 323), 769: (12, 325),
                770: (20, 357), 771: (21, 361), 772: (21, 363)}
    require((len(earlier), entries) == expected[protocol], 'wrong registry count')
    for name, names in earlier.items():
        if protocol <= 760:
            # Pre-1.19.3 RegistryAccess enumerates in bootstrap order.
            # 1.19 sends a key, 1.18 sends the named dimension holder.
            # Biomes get their own numeric remap in the table below.
            if name == 'minecraft:dimension_type':
                order = [0, 1, 3, 2] if protocol <= 758 else [0, 3, 2, 1]
                require([names.index(k) for k in backend[name]] == order, 'unexpected dimension order')
                continue
            if name == 'minecraft:chat_type':
                if protocol == 759:
                    keys = ('chat', 'system', 'game_info', 'say_command', 'msg_command',
                            'team_msg_command', 'emote_command', 'tellraw_command')
                    require(names == ['minecraft:' + k for k in keys], 'unexpected 1.19 chat order')
                else:
                    require([names.index(k) for k in backend[name]] == [0, 6, 2, 3, 1, 4, 5], 'unexpected chat order')
                continue
            if name == 'minecraft:worldgen/biome':
                if protocol <= 756:
                    early_biomes = protocol756.biome_slots(directories[0], names, backend[name], protocol)
                    continue
                missing = {'minecraft:pale_garden', 'minecraft:cherry_grove'}
                if protocol <= 758:
                    missing.update(('minecraft:deep_dark', 'minecraft:mangrove_swamp'))
                require(set(names) == set(backend[name]) - missing, 'unexpected early biome keys')
                continue
        if protocol == 762 and name in ('minecraft:trim_material', 'minecraft:trim_pattern'):
            continue
        if name in ('minecraft:damage_type', 'minecraft:enchantment'):
            continue  # dedicated numeric ID tables below
        if protocol <= 768 and name in ('minecraft:worldgen/biome', 'minecraft:trim_material'):
            if name == 'minecraft:trim_material':
                require(names + ['minecraft:resin'] == backend[name], 'unexpected trim material IDs')
            else:
                absent = {'minecraft:pale_garden'}
                if protocol <= 762:
                    absent.add('minecraft:cherry_grove')
                require(names == [k for k in backend[name] if k not in absent],
                        'unexpected pre-769 biomes')
        elif protocol <= 766 and name in ('minecraft:trim_pattern', 'minecraft:banner_pattern'):
            absent = {'minecraft:flow', 'minecraft:bolt' if name.endswith('trim_pattern') else 'minecraft:guster'}
            require(names == [k for k in backend[name] if k not in absent], 'unexpected 766 pattern table')
            if name == 'minecraft:trim_pattern':
                require([backend[name].index(k) for k in sorted(absent)] == [0, 4], 'unexpected trim offsets')
        elif protocol <= 771 and name in ('minecraft:painting_variant', 'minecraft:jukebox_song'):
            missing = {'minecraft:dennis'} if name.endswith('variant') else {'minecraft:lava_chicken'}
            if protocol <= 770 and name.endswith('song'):
                missing.add('minecraft:tears')
            require(names == [key for key in backend[name] if key not in missing], 'unexpected variant changes')
        else:
            require(names == backend[name], f'changed registry {name}')

    def docs(filename):
        return [json.loads((d / filename).read_text('utf8')) for d in (new, old)]

    a, b = docs('registries.json')
    packets = docs('packets.json')
    disabled = {}
    if protocol <= 766:
        # The raw reports include 1.21 experimental content. This listener
        # enables only vanilla, as confirmed with FeatureElement.isEnabled.
        counts = {754: (0, 0, 0, 0), 755: (0, 0, 0, 0), 756: (0, 0, 0, 0), 757: (0, 0, 0, 0), 758: (0, 0, 0, 0), 759: (0, 0, 0, 0), 760: (0, 0, 0, 0), 761: (30, 39, 1, 0), 762: (72, 65, 2, 0), 763: (0, 0, 0, 0), 764: (0, 0, 0, 0),
                  765: (57, 55, 2, 0), 766: (72, 57, 5, 3)}[protocol]
        for name, count in zip(('item', 'block', 'entity_type', 'enchantment'), counts):
            keys = [(d / 'registry' / f'disabled-{name}.txt').read_text('ascii').splitlines()
                    for d in directories[:-1]]
            require(all(x == sorted(set(keys[0])) for x in keys) and len(keys[0]) == count and
                    set(keys[0]) <= b['minecraft:' + name]['entries'].keys(), 'invalid feature flags')
            disabled[name] = set(keys[0])
        disabled['block_entity_type'] = disabled['block'] & b['minecraft:block_entity_type']['entries'].keys()
        excluded = set() if protocol <= 764 else {'minecraft:crafter', 'minecraft:trial_spawner'}
        if protocol == 766:
            excluded.add('minecraft:vault')
        if 761 <= protocol <= 762:
            excluded = {'minecraft:chiseled_bookshelf', 'minecraft:hanging_sign'}
            if protocol == 762:
                excluded.update(('minecraft:decorated_pot', 'minecraft:suspicious_sand'))
            disabled['block_entity_type'].add('minecraft:hanging_sign')
        if protocol <= 762:
            disabled['menu'] = {'minecraft:smithing'}
        require(disabled['block_entity_type'] == excluded, 'unexpected disabled block entities')
    if 768 <= protocol < 770:
        items = a['minecraft:item']['entries']
        if protocol == 768:
            resin = ('resin_bricks', 'resin_brick_stairs', 'resin_brick_slab',
                     'resin_brick_wall', 'chiseled_resin_bricks')
            require([items['minecraft:' + key]['protocol_id'] for key in resin] == list(range(414, 419)) and
                    all('minecraft:' + key not in b['minecraft:item']['entries'] for key in resin),
                    'unexpected stonecutter resin group')
        templates = [items[key + '_armor_trim_smithing_template']['protocol_id']
                     for key in backend['minecraft:trim_pattern']]
        require(templates == [1444, 1429, 1428, 1432, 1443, 1442, 1441, 1436, 1427,
                              1439, 1440, 1435, 1437, 1434, 1433, 1431, 1438, 1430] and
                items['minecraft:egg']['protocol_id'] == 1031, 'unexpected legacy recipe lookup')
    for key in (('potion',) if protocol <= 767 else ('recipe_book_category', 'recipe_display', 'potion')):
        if protocol <= 765:
            require(static_ids(b['minecraft:potion']) == ['minecraft:empty'] + static_ids(a['minecraft:potion'])[:42],
                    'unexpected potion keys')
            continue
        require(a['minecraft:' + key]['entries'] == b['minecraft:' + key]['entries'],
                f'unexpected {key} changes')
    result = bytearray(f'ASTR{wire_protocol}\x01', 'ascii')
    state_count = {754: 17112, 755: 20342, 756: 20342, 757: 20342, 758: 20342, 759: 21448, 760: 21448, 761: 23232, 762: 23725, 763: 24135, 764: 24276, 765: 26644, 766: 26684, 767: 26684, 768: 27318,
                   769: 27866, 770: 27914}.get(protocol, 27946)
    details = {}
    if wire_protocol in protocol735.RELEASES:
        state_count = 17104
        require(tag_counts == [4, 144, 1400], 'unexpected 1.16 tag coverage')
    if protocol <= 758:
        arguments, dimensions = protocol758.extra_tables(directories[:-1], wire_protocol)
    for table_name in KEYS:
        key = 'minecraft:' + table_name
        if table_name == 'block_state':
            baseline, client = docs('blocks.json')
            left, right = [sorted(values, key=values.get) for values in
                           (states(baseline), states(client, state_count))]
            # The iron chain was renamed when the copper chain was added.
            # Retain its exact axis and waterlogged properties, never a copper chain.
            right = [('minecraft:iron_chain' if k == 'minecraft:chain' else k, props) for k, props in right]
            if protocol == 754:
                right = [protocol754.state(k, props) for k, props in right]
                if wire_protocol in protocol735.RELEASES:
                    right = [protocol735.state(k, props) for k, props in right]
            if protocol <= 764:
                right = [('minecraft:short_grass' if key == 'minecraft:grass' else key, props)
                         for key, props in right]
            if protocol < 764:
                # Earlier heads and barriers have no powered or waterlogged
                # property. Only the unpowered/dry backend state is reversible.
                def absent(key, props):
                    if protocol <= 758 and key.endswith('_leaves'):
                        # Leaf waterlogging first appears in 1.19. Only
                        # dry states have a reversible representation.
                        require('waterlogged' not in dict(props), 'unexpected 1.18 leaf state')
                        return tuple(sorted((*props, ('waterlogged', 'false'))))
                    if key == 'minecraft:barrier':
                        require(not props, 'unexpected barrier state')
                        return (('waterlogged', 'false'),)
                    if key.endswith(('_head', '_skull')) and key != 'minecraft:piston_head':
                        require('powered' not in dict(props), 'unexpected head state')
                        return tuple(sorted((*props, ('powered', 'false'))))
                    return props
                right = [(key, absent(key, props)) for key, props in right]
            if protocol <= 766:
                disabled[table_name] = {state for state in right if state[0] in disabled['block']}
                require(len(disabled[table_name]) == {754: 0, 755: 0, 756: 0, 757: 0, 758: 0, 759: 0, 760: 0, 761: 1434, 762: 1927, 763: 0, 764: 0, 765: 2368, 766: 2408}[protocol],
                        'wrong disabled state count')
        elif table_name in ('clientbound', 'serverbound'):
            left, right = [static_ids({'entries': p['play'][table_name]}) for p in packets]
            if table_name == 'clientbound':
                right[right.index('minecraft:horse_screen_open')] = 'minecraft:mount_screen_open'
                if protocol <= 756:
                    right[right.index('minecraft:level_chunk')] = 'minecraft:level_chunk_with_light'
                    if protocol == 755:
                        right[right.index('minecraft:remove_entity')] = 'minecraft:remove_entities'
                if protocol <= 760:
                    right[right.index('minecraft:player_info')] = 'minecraft:player_info_update'
                if protocol <= 767:
                    right[right.index('minecraft:set_carried_item')] = 'minecraft:set_held_slot'
                    right[right.index('minecraft:recipe')] = 'minecraft:recipe_book_add'
            elif 759 <= protocol <= 765:
                right[right.index('minecraft:chat_command')] = 'minecraft:chat_command_signed'
        elif protocol <= 758 and table_name == 'command_argument_type':
            require(key not in b, 'expected named 1.18.x command arguments')
            left, right = static_ids(a[key]), arguments
        elif ((protocol <= 767 and table_name == 'slot_display') or
              (protocol <= 765 and table_name == 'data_component_type')):
            require(key not in b, 'unexpected registry on an older wire')
            left, right = static_ids(a[key]), []
        elif protocol <= 766 and table_name == 'enchantment':
            # Static before 1.21. Its integer order differs from the newer
            # synchronized registry even for common enchantments.
            left, right = backend[key], static_ids(b[key])
            if protocol <= 765:
                right[right.index('minecraft:sweeping')] = 'minecraft:sweeping_edge'
        elif protocol <= 761 and table_name == 'damage_type':
            require(key not in earlier and key not in b, 'unexpected early 1.19 damage registry')
            left, right = backend[key], []
        elif protocol <= 756 and key == 'minecraft:worldgen/biome':
            left, right = backend[key], early_biomes
        elif key in earlier:
            left, right = backend[key], earlier[key]
        else:
            # Mob effects used positive (one-based) IDs before 1.20.2.
            origin = 1 if protocol < 764 and table_name == 'mob_effect' else 0
            left, right = static_ids(a[key]), static_ids(b[key], start=origin)
            if table_name in ('item', 'block'):
                right[right.index('minecraft:chain')] = 'minecraft:iron_chain'
                if protocol <= 764:
                    right[right.index('minecraft:grass')] = 'minecraft:short_grass'
            if protocol <= 765 and table_name == 'item':
                right[right.index('minecraft:scute')] = 'minecraft:turtle_scute'
            if protocol <= 767 and table_name == 'attribute':
                right = [re.sub(r'^minecraft:(generic|player|zombie)\.', 'minecraft:', k) for k in right]
        if protocol == 754:
            renames = {'minecraft:grass_path': 'minecraft:dirt_path', 'minecraft:play_one_minute': 'minecraft:play_time'}
            right = [renames.get(k, k) for k in right]
        missing = {'minecraft:debug_sample_subscription'} if table_name == 'serverbound' else set()
        if protocol == 770 and table_name == 'sound_event':
            # Earlier sounds with no matching 774 key stay unrepresentable.
            missing = {'minecraft:block.sand.wind', 'minecraft:entity.leash_knot.break',
                       'minecraft:entity.leash_knot.place', 'minecraft:entity.puffer_fish.ambient'}
        if protocol <= 769:
            # Do not equate two different potion entities, or collapse the
            # three newer creaking-heart states into a boolean "active".
            missing = {
                'entity_type': {'minecraft:potion'},
                'sound_event': {'minecraft:entity.wolf.howl', 'minecraft:entity.leash_knot.break',
                                'minecraft:entity.leash_knot.place', 'minecraft:entity.puffer_fish.ambient'},
                'data_component_type': {'minecraft:hide_tooltip', 'minecraft:hide_additional_tooltip'},
                'clientbound': {'minecraft:add_experience_orb'},
            }.get(table_name, missing)
            if protocol == 768 and table_name == 'entity_type':
                missing.add('minecraft:creaking_transient')
            if protocol <= 768 and table_name == 'serverbound':
                missing.add('minecraft:pick_item')
            if protocol <= 767:
                missing.update({
                    'entity_type': ('minecraft:boat', 'minecraft:chest_boat'),
                    'sound_event': ('minecraft:item.goat_horn.play', 'minecraft:entity.goat.screaming.horn_break'),
                    'data_component_type': ('minecraft:fire_resistant',),
                }.get(table_name, ()))
            if protocol == 766 and table_name == 'sound_event':
                missing.update(('minecraft:block.trial_spawner.ambient_charged',
                                'minecraft:block.trial_spawner.charge_activate'))
            if protocol <= 765:
                if table_name == 'serverbound':
                    missing.remove('minecraft:debug_sample_subscription')
                elif protocol == 765 and table_name == 'sound_event':
                    missing.add('minecraft:entity.generic.wind_burst')
                elif protocol <= 764 and table_name == 'clientbound':
                    missing.add('minecraft:resource_pack')
                    if protocol < 764:
                        missing.update(('minecraft:add_player', 'minecraft:update_enabled_features'))
                elif table_name == 'attribute':
                    missing = {'minecraft:horse.jump_strength'}
                elif table_name == 'data_component_type':
                    missing = set()
                elif table_name == 'particle_type':
                    missing = {'minecraft:ambient_entity_effect'}
                    if protocol == 765:
                        missing.update(('minecraft:gust_dust', 'minecraft:gust_emitter'))
            if table_name == 'block_state':
                expected_block = 'minecraft:trial_spawner' if protocol <= 765 else 'minecraft:creaking_heart'
                missing = {state for state in right if state[0] == expected_block}
                require(len(missing) == {754: 0, 755: 0, 756: 0, 757: 0, 758: 0, 759: 0, 760: 0, 761: 0, 762: 0, 763: 0, 764: 0, 765: 6, 766: 0, 767: 0, 768: 9, 769: 12}[protocol],
                        'unexpected block-state differences')
        if protocol == 762:
            if table_name == 'block_state':
                missing = {state for state in right if state[0] == 'minecraft:decorated_pot' or
                           state == ('minecraft:torchflower_crop', (('age', '2'),))}
                require(len(missing) == 9 and missing <= disabled[table_name], 'unexpected experimental states')
            missing.update('minecraft:' + name for name in {
                'item': ('pottery_shard_archer', 'pottery_shard_arms_up', 'pottery_shard_prize', 'pottery_shard_skull'),
                'sound_event': ('item.brush.brush_sand_completed', 'item.brush.brushing', 'music.overworld.jungle_and_forest'),
                'block_entity_type': ('suspicious_sand',),
                'menu': ('legacy_smithing',),
                'particle_type': ('dripping_cherry_leaves', 'falling_cherry_leaves', 'landing_cherry_leaves'),
            }.get(table_name, ()))
        if protocol <= 761 and table_name == 'sound_event':
            missing.add('minecraft:music.overworld.jungle_and_forest')
        if protocol <= 760:
            if table_name == 'clientbound':
                missing.remove('minecraft:update_enabled_features')
                missing.add('minecraft:custom_sound')
                if protocol <= 758:
                    missing.update(('minecraft:add_mob', 'minecraft:add_painting', 'minecraft:add_vibration_signal',
                                    'minecraft:chat', 'minecraft:block_break_ack'))
                else:
                    missing.update(('minecraft:chat_preview', 'minecraft:set_display_chat_preview'))
                if protocol == 760:
                    missing.add('minecraft:player_chat_header')
            if table_name == 'serverbound' and protocol >= 759:
                missing.add('minecraft:chat_preview')
            if table_name == 'command_argument_type':
                missing.update(('minecraft:entity_summon', 'minecraft:item_enchantment', 'minecraft:mob_effect'))
        if protocol <= 758:
            if table_name == 'entity_type':
                missing.remove('minecraft:chest_boat')
            if table_name == 'sound_event':
                missing.difference_update(('minecraft:music.overworld.jungle_and_forest',
                                           'minecraft:entity.goat.screaming.horn_break', 'minecraft:item.goat_horn.play'))
        if protocol <= 756 and table_name == 'particle_type':
            missing.update(('minecraft:barrier', 'minecraft:light'))
        if protocol <= 756 and table_name == 'worldgen/biome':
            # Older names and sparse slots are checked by biome_slots().
            missing = set(early_biomes) - set(backend[key])
        if protocol == 754:
            if table_name == 'clientbound':
                missing.discard('minecraft:add_vibration_signal')
                missing.update('minecraft:' + key for key in
                               ('container_ack', 'player_combat', 'move_entity', 'world_border', 'set_titles'))
            elif table_name == 'serverbound':
                missing.add('minecraft:container_ack')
                if wire_protocol in protocol735.RELEASES:
                    missing.add('minecraft:recipe_book')
            elif table_name == 'particle_type':
                missing.discard('minecraft:light')
            elif table_name == 'sound_event':
                missing.add('minecraft:item.sweet_berries.pick_from_bush')
        require(set(right) - set(left) == missing, f'unrepresentable {table_name} in an older client')
        raw, info = pairing(left, right, disabled.get(table_name, frozenset()))
        if table_name in disabled:
            info['disabled'] = len(disabled[table_name])
        if table_name == 'block_state':
            info['unsupported_states'] = len(info['unsupported'])
            info['unsupported'] = sorted({key for key, _ in info['unsupported']})
        details[table_name] = info
        result.extend(raw)
    if protocol <= 765:
        # This wire stores effect, enchantment and nested item keys in NBT.
        # Keep the actual unrenamed client keys, including the 765 scute.
        flags = [[int(x) for x in (d / 'registry/damage.txt').read_text('ascii').splitlines()]
                 for d in directories[:-1]]
        items = static_ids(b['minecraft:item'])
        require(all(group == sorted(set(flags[0])) for group in flags) and len(flags[0]) == (65 if protocol <= 761 else 66) and
                all(0 < i < len(items) for i in flags[0]), 'wrong item default tags')
        result.extend(bytes(int(i in flags[0]) for i in range(len(items))))
        names_on_wire = ('item', 'mob_effect', 'enchantment', 'attribute')
        if protocol <= 756:
            names_on_wire += ('block_entity_type',)
        for name in names_on_wire:
            names = static_ids(b['minecraft:' + name], start=int(protocol < 764 and name == 'mob_effect'))
            result.extend(struct.pack('>H', len(names)))
            for entry in names:
                result.extend(encode_string(entry))
    if protocol <= 758:
        result.extend(struct.pack('>H', len(arguments)))
        for name in arguments:
            result.extend(encode_string(name))
        result.extend(dimensions)
    for payload in payloads:
        result.extend(struct.pack('>I', len(payload)))
        result.extend(payload)
    if protocol <= 767:
        recipes, details['named_recipes'] = named_recipes(directories[:-1], wire_protocol)
        result.extend(recipes)
    return bytes(result), {'registries': details, 'tag_counts': tag_counts, 'block_states': state_count,
                           'dynamic_registries': len(earlier), 'dynamic_entries': entries}


def generate(args):
    target = args.protocol
    versions = PATCHES[target] + ('1.21.11',)
    java, version = check_java(args.java)
    references = args.references.resolve(strict=True)
    out = args.out.resolve()
    require(not out.is_relative_to(references), 'output inside reference folder')
    out.mkdir(parents=True)
    with tempfile.TemporaryDirectory(dir=out) as scratch:
        sources = {}
        for release in versions:
            sources[release] = export(java, release, Path(scratch) / release, references)
            print('PASS', release, 'official reports', flush=True)
        dirs = [Path(scratch) / v for v in versions]
        data, report = assemble(dirs) if target == 773 else assemble_earlier(dirs, target)
        digest = hashlib.sha256(data).hexdigest()
        require(digest == DIGESTS[target], f'wrong {target} table digest {digest}')
        for release, protocol in [(PATCHES[target][-1], target), ('1.21.11', 774)]:
            packets = Path(scratch) / release / 'dump/reports/packets.json'
            require(sha256_file(packets) == PACKET_DIGESTS[protocol], 'wrong packet table digest')
            (out / f'packets-{protocol}.json').write_bytes(packets.read_bytes())
        for release in versions:
            (out / (release + '.log')).write_bytes((Path(scratch) / release / 'export.log').read_bytes())
    filename = f'protocol-{target}.bin'
    (out / filename).write_bytes(data)
    source = SOURCE_765 if target <= 765 else SOURCE_767 if target <= 767 else SOURCE
    if target <= 765:
        report['packet_catalog'] = sha256_file(Path(protocol765.__file__))
        if target in protocol735.RELEASES:
            report['classic_catalog'] = sha256_file(Path(protocol735.__file__))
            # The table includes 79 static biome IDs. Only the dimension
            # list is serialized in this generation of the registry codec.
            report.update(dynamic_registries=1, dynamic_entries=4, static_biome_entries=79)
    if target == 766:
        report['packet_catalog'] = sha256_file(CATALOG_766)
    report.update(sha256=digest, inputs=sources, java=version, generator=sha256_file(source))
    write_json(out / 'manifest.json', report)
    print('PASS', filename, len(data), digest)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--protocol', type=int, choices=tuple(PATCHES), default=773)
    parser.add_argument('--java', type=Path, required=True, help='JDK 21 java executable')
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    generate(parser.parse_args())
