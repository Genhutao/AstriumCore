"""Verified stock codecs and data for dedicated 0..255 worlds on 1.16–1.16.5."""
from pathlib import Path
import re

import protocol735
from release_chunks import require

RELEASES = {**protocol735.RELEASES, 751: ('1.16.2',), 753: ('1.16.3',), 754: ('1.16.4', '1.16.5')}


def adapt_source(src, protocol):
    """Compile against each release's own serializers and verify its exact protocol."""
    require(protocol in RELEASES and src.count('w.b() == 754') == 1, 'wrong 1.16 stock source')
    if protocol in protocol735.RELEASES:
        return protocol735.adapt_source(src, protocol)
    if protocol == 754:
        return src
    classes = {'abk': 'abi', 'abw': 'abu', 'abz': 'abx', 'aem': 'aek', 'aqe': 'aqb', 'aqm': 'aqj',
               'bmb': 'bly', 'boq': 'bon', 'brk': 'brh', 'cgi': 'cgf', 'chd': 'cha'}
    src = re.sub(r'(?<!\.)\b(?:' + '|'.join(classes) + r')\b', lambda m: classes[m.group()], src)
    return src.replace('w.b() == 754', f'w.a().getProtocolVersion() == {protocol}')


# Bind the class names from all four JARs. packet_report verifies that each
# symbol has exactly one numeric binding in the indicated wire direction.
WIRE_KEYS = dict(entry.split(':') for entry in """
    sb:accept_teleportation sc:block_entity_tag_query sd:change_difficulty se:chat sf:client_command
    sg:client_information sh:command_suggestion si:container_ack sj:container_button_click
    sk:container_click sl:container_close sm:custom_payload sn:edit_book so:entity_tag_query
    sp:interact sq:jigsaw_generate sr:keep_alive ss:lock_difficulty st$a:move_player_pos
    st$b:move_player_pos_rot st$c:move_player_rot st:move_player_status_only su:move_vehicle
    sv:paddle_boat sw:pick_item sx:place_recipe sy:player_abilities sz:player_action ta:player_command
    tb:player_input tc:recipe_book_change_settings td:recipe_book_seen_recipe te:rename_item
    tf:resource_pack tg:seen_advancements th:select_trade ti:set_beacon tj:set_carried_item
    tk:set_command_block tl:set_command_minecart tm:set_creative_mode_slot tn:set_jigsaw_block
    to:set_structure_block tp:sign_update tq:swing tr:teleport_to_entity ts:use_item_on tt:use_item
    on:add_entity oo:add_experience_orb op:add_mob oq:add_painting or:add_player os:animate
    ot:award_stats ou:block_break_ack ov:block_destruction ow:block_entity_data ox:block_event
    oy:block_update oz:boss_event pa:change_difficulty pb:chat pc:command_suggestions pd:commands
    pe:container_ack pf:container_close pg:container_set_content ph:container_set_data
    pi:container_set_slot pj:cooldown pk:custom_payload pl:custom_sound pm:disconnect pn:entity_event
    po:explode pp:forget_level_chunk pq:game_event pr:horse_screen_open ps:keep_alive pt:level_chunk
    pu:level_event pv:level_particles pw:light_update px:login py:map_item_data pz:merchant_offers
    qa$a:move_entity_pos qa$b:move_entity_pos_rot qa$c:move_entity_rot qa:move_entity qb:move_vehicle
    qc:open_book qd:open_screen qe:open_sign_editor qf:place_ghost_recipe qg:player_abilities
    qh:player_combat qi:player_info qj:player_look_at qk:player_position ql:recipe qm:remove_entities
    qn:remove_mob_effect qo:resource_pack qp:respawn qq:rotate_head qr:section_blocks_update
    qs:select_advancements_tab qt:world_border qu:set_camera qv:set_carried_item
    qw:set_chunk_cache_center qx:set_chunk_cache_radius qy:set_default_spawn_position
    qz:set_display_objective ra:set_entity_data rb:set_entity_link rc:set_entity_motion
    rd:set_equipment re:set_experience rf:set_health rg:set_objective rh:set_passengers
    ri:set_player_team rj:set_score rk:set_time rl:set_titles rm:sound_entity rn:sound ro:stop_sound
    rp:tab_list rq:tag_query rr:take_item_entity rs:teleport_entity rt:update_advancements
    ru:update_attributes rv:update_mob_effect rw:update_recipes rx:update_tags
""".split())

# 1.16 uses a no-argument packet constructor followed by a separate read.
# It sends the vanilla 256-high dimension types, never the tall 1.17 pack.
CLASSES = {
    'wy': 'vm', 'gw': 'gm', 'gx': 'gn', 'xk': 'vz', 'acw': 'abk', 'adi': 'abw', 'adl': 'abz',
    'bqp': 'bmb', 'bwc': 'brk', 'cmx': 'cgi', 'na': 'md', 'ng': 'mj', 'ns': 'mt', 'of': 'ne',
    'og': 'nf', 'pk': 'oj', 'pl': 'ok', 'qw': 'pt', 'rr': 'ql', 'qd': 'pb', 'tg': 'rt', 'tj': 'rw',
    'tk': 'rx', 'ww': 'vk', 'att': 'aqm', 'qg': 'pd', 'rv': 'qp', 'atj': 'aqe', 'cnu': 'chd',
    'ft': 'fk', 'agb': 'aem', 'wt': 'vh', 'dm': 'dc', 'ae': 'y', 'ab': 'w',
}


def registry_source(src):
    src = src[:src.index('    private static void bounds')] + src[src.index('    private static void dispatch'):]
    src = src[:src.index('            int changed = 0;')] + src[src.index('            check(!buffer.isReadable(), "registry suffix")'):]
    src = src[:src.index('            var tags = ')] + '''
            capture(output, "tags", "PLAY", new rx(game.d()), 0x5B);
            var entries = game.e().b().stream().sorted(Comparator.comparing(r -> r.f().toString())).toList();
            var keys = entries.stream().map(r -> r.f().toString()).toList();
            var recipes = (rw) capture(output, "recipes", "PLAY", new rw(entries), 0x5A);
            var recipeList = rw.class.getDeclaredField("a");
            recipeList.setAccessible(true);
            var reread = (List<?>) recipeList.get(recipes);
            check(keys.size() == 859 && reread.stream().map(r -> ((boq<?>) r).f().toString()).toList().equals(keys),
                  "inconsistent named recipes");
            Files.writeString(output.resolve("recipes.txt"), String.join("\\n", keys) + "\\n");
            System.out.printf("Mojang network load accepted %d registries, %d entries, %d recipes%n",
                              2, dynamic.size(), keys.size());
        }
    }
}
'''
    changes = {
        'Registry755Mojang': 'Registry754Mojang', 'getDeclaredField("j")': 'getDeclaredField("h")',
        'gw.Z': 'gw.T', 'new bqp(item, 1).s()': 'new bqp(item, 1).o()',
        'values.contains(716)': 'values.contains(570)',
        'packet.a(buffer);': 'packet.b(buffer);',
        'phase.a(side, id, buffer);': 'phase.a(side, id);\n            decoded.a(buffer);',
        '        ab.a();': '', 'ab.c() == 755 && ab.b()': 'ab.b() == 754 && ab.a()',
        'new adi(acw.b, new adl())': 'new adi(new adl())', 'gx.a()': 'gx.b()',
        'xk.a(pack.f(), access, dm.a': 'xk.a(pack.f(), dm.a', 'game.i()': 'game.h()', 'game.j();': 'game.i();',
        'access.d(gw.P)': 'access.b(gw.K)', 'cnu.i': 'cnu.d',
        '                    if (name.equals("overworld")) bounds(encoded);': '',
        'new byte[113]': 'new byte[108]', 'gw.Y': 'gw.S',
        'decoded.d(gw.aO)': 'decoded.b(gw.ay)', 'decoded.d(gw.P)': 'decoded.b(gw.K)',
        'dynamic.size() == 85': 'dynamic.size() == 83',
        '1.17.x': '1.16.x', '1.17 protocol': '1.16 protocol',
    }
    for old, new in changes.items():
        require(old in src, f'missing 1.16 stock registry operation {old}')
        src = src.replace(old, new)
    return re.sub(r'(?<!\.)\b(?:' + '|'.join(CLASSES) + r')\b', lambda m: CLASSES[m.group()], src)


def replay_source(src):
    template = Path(__file__).resolve().parents[2] / 'native/tests/protocol754_mojang.java'
    graph = src[src.index('final class StockCommands {'):]
    require('qg.class.getDeclaredMethod("b", og.class)' in graph, 'missing command graph reader')
    graph = graph.replace('qg.class.getDeclaredMethod("b", og.class)', 'pd.class.getDeclaredMethod("c", nf.class)')
    graph = graph.replace('og ', 'nf ').replace('input.j()', 'input.i()').replace('1.17', '1.16')
    # The 1.16 command decoder resolves nodes in hash order. Its /time
    # children, for example, arrive back as add,query,set. Literal
    # siblings are a keyed lookup. Keep all edges, argument order, flags,
    # redirects and data, and reject duplicate names.
    graph = graph[:graph.index('        // The stock serializer interns')] + '''
        return result;
    }
    private record Pair(int left, int right) {}
    private static java.util.List<Integer> children(Node node, java.util.List<Node> graph) {
        var names = new java.util.TreeMap<String, Integer>();
        var args = new java.util.ArrayList<Integer>();
        for (int index : node.children()) {
            var child = graph.get(index);
            if ((child.flags() & 3) != 1) args.add(index);
            else check(names.put(child.data(), index) == null);
        }
        args.addAll(names.values());
        return args;
    }
    static void compare(nf input, nf encoded) throws Exception {
        var left = graph(input);
        var right = graph(encoded);
        var visited = new java.util.HashSet<Pair>();
        var pending = new java.util.ArrayDeque<Pair>();
        pending.add(new Pair(0, 0));
        int edges = 0;
        while (!pending.isEmpty()) {
            var pair = pending.remove();
            if (!visited.add(pair)) continue;
            var a = left.get(pair.left());
            var b = right.get(pair.right());
            if (a.flags() != b.flags() || !a.data().equals(b.data()) ||
                a.children().size() != b.children().size() || (a.redirect() < 0) != (b.redirect() < 0))
                throw new AssertionError("changed command edge " + pair + ": " + a + " -> " + b);
            if (a.redirect() >= 0) pending.add(new Pair(a.redirect(), b.redirect()));
            check((edges += 1 + a.children().size()) <= 2097152);
            var x = children(a, left);
            var y = children(b, right);
            for (int i = 0; i < x.size(); i++) pending.add(new Pair(x.get(i), y.get(i)));
        }
    }
}
'''
    return template.read_text('utf-8') + '\n' + graph


def state(key, props):
    # 1.17 split the old cauldron by fluid, and introduced waterlogged rails.
    if key == 'minecraft:cauldron':
        require(len(props) == 1 and props[0][0] == 'level' and props[0][1] in ('0', '1', '2', '3'),
                'unexpected 1.16 cauldron')
        return (key, ()) if props[0][1] == '0' else ('minecraft:water_cauldron', props)
    if key in ('minecraft:rail', 'minecraft:activator_rail', 'minecraft:detector_rail', 'minecraft:powered_rail'):
        require('waterlogged' not in dict(props), 'unexpected 1.16 rail')
        return key, tuple(sorted((*props, ('waterlogged', 'false'))))
    return ('minecraft:dirt_path' if key == 'minecraft:grass_path' else key), props
