"""Stock Java Edition 1.16 and 1.16.1 codecs for isolated 0..255 worlds."""
import re

from release_chunks import require

RELEASES = {735: ('1.16',), 736: ('1.16.1',)}

# ob carries chunk-wide updates before the switch to sections. sb combines
# "seen" and settings for the whole recipe book. It is not either modern
# packet and cannot be forwarded as one by numeric ID.
WIRE_KEYS = dict(entry.split(':') for entry in """
    ra:accept_teleportation rb:block_entity_tag_query rc:change_difficulty rd:chat re:client_command
    rf:client_information rg:command_suggestion rh:container_ack ri:container_button_click
    rj:container_click rk:container_close rl:custom_payload rm:edit_book rn:entity_tag_query
    ro:interact rp:jigsaw_generate rq:keep_alive rr:lock_difficulty rs$a:move_player_pos
    rs$b:move_player_pos_rot rs$c:move_player_rot rs:move_player_status_only rt:move_vehicle
    ru:paddle_boat rv:pick_item rw:place_recipe rx:player_abilities ry:player_action rz:player_command
    sa:player_input sb:recipe_book sc:rename_item sd:resource_pack se:seen_advancements
    sf:select_trade sg:set_beacon sh:set_carried_item si:set_command_block sj:set_command_minecart
    sk:set_creative_mode_slot sl:set_jigsaw_block sm:set_structure_block sn:sign_update
    so:swing sp:teleport_to_entity sq:use_item_on sr:use_item
    nm:add_entity nn:add_experience_orb no:add_mob np:add_painting nq:add_player nr:animate
    ns:award_stats nt:block_break_ack nu:block_destruction nv:block_entity_data nw:block_event
    nx:block_update ny:boss_event nz:change_difficulty oa:chat ob:section_blocks_update
    oc:command_suggestions od:commands oe:container_ack of:container_close og:container_set_content
    oh:container_set_data oi:container_set_slot oj:cooldown ok:custom_payload ol:custom_sound
    om:disconnect on:entity_event oo:explode op:forget_level_chunk oq:game_event or:horse_screen_open
    os:keep_alive ot:level_chunk ou:level_event ov:level_particles ow:light_update ox:login
    oy:map_item_data oz:merchant_offers pa$a:move_entity_pos pa$b:move_entity_pos_rot
    pa$c:move_entity_rot pa:move_entity pb:move_vehicle pc:open_book pd:open_screen
    pe:open_sign_editor pf:place_ghost_recipe pg:player_abilities ph:player_combat pi:player_info
    pj:player_look_at pk:player_position pl:recipe pm:remove_entities pn:remove_mob_effect
    po:resource_pack pp:respawn pq:rotate_head pr:select_advancements_tab ps:world_border
    pt:set_camera pu:set_carried_item pv:set_chunk_cache_center pw:set_chunk_cache_radius
    px:set_default_spawn_position py:set_display_objective pz:set_entity_data qa:set_entity_link
    qb:set_entity_motion qc:set_equipment qd:set_experience qe:set_health qf:set_objective
    qg:set_passengers qh:set_player_team qi:set_score qj:set_time qk:set_titles ql:sound_entity
    qm:sound qn:stop_sound qo:tab_list qp:tag_query qq:take_item_entity qr:teleport_entity
    qs:update_advancements qt:update_attributes qu:update_mob_effect qv:update_recipes qw:update_tags
""".split())

CLASSES = {
    'gn': 'gm', 'vm': 'uj', 'bmb': 'bki', 'mt': 'lu', 'md': 'le', 'mj': 'lk', 'ne': 'mf',
    'nf': 'mg', 'oj': 'ni', 'ok': 'nj', 'brk': 'bpn', 'vz': 'uw', 'dc': 'da', 'aqe': 'aoq',
    'aqm': 'aoy', 'fk': 'fh', 'rx': 'qw', 'rw': 'qv', 'boq': 'bmu',
    'buo': 'bvr', 'vk': 'uh', 'ah': 'af', 'ow': 'nv', 'pd': 'od', 'pg': 'og',
    'pt': 'ot', 'pw': 'ow', 'px': 'ox', 'rt': 'qs',
}


def _registry(src):
    # The registry payload contains the four dimension definitions. Unlike
    # 1.16.2, biome IDs come from the static registry and the active dimension
    # is a key, so there are no additional NBT holders to export.
    src = src[:src.index('            // 1.16.x transmits')] + src[src.index('            // Before 1.19,'):]
    changes = {
        'var pack = new abw(new abz());': 'var pack = new aar<aap>(aap::new, new aau());',
        '            vh.a(JsonOps.INSTANCE, game.h(), access);': '',
        'gm.T': 'gl.am', 'gm.S': 'gl.al', 'new byte[108]': 'new byte[107]',
        'var biomeRegistry = decoded.b(gm.ay);': 'var biomeRegistry = gl.as;',
        'List<String> rows, gm<T> registry': 'List<String> rows, gl<T> registry, String type',
        'registry.f().a()': 'type',
        'describe(dynamic, decoded.b(gm.K));': 'describe(dynamic, decoded.a(), "minecraft:dimension_type");',
        'describe(dynamic, biomeRegistry);': 'describe(dynamic, biomeRegistry, "minecraft:worldgen/biome");',
        'buffer.m()': 'buffer.l()',
        'values.contains(570)': 'values.contains(gl.am.a(gl.am.a(new uh("minecraft:iron_shovel"))))',
        'parsers.size() == 44': 'parsers.size() == 43 && !parsers.contains("minecraft:angle")',
    }
    for key, replacement in changes.items():
        require(key in src, f'missing 1.16 registry operation {key}')
        src = src.replace(key, replacement)
    return src


def _replay(src):
    changes = {
        'private gn access;': 'private gm.a access;',
        'parse.setAccessible(true);': 'parse.setAccessible(true); var reader = new od();',
        'parse.invoke(null, input);': 'parse.invoke(reader, input);',
        'int[] ids = (int[]) field(chunk, "e");': 'int[] ids = ((cgz) field(chunk, "e")).a();',
        '(boolean) field(chunk, "h") &&': '(boolean) field(chunk, "h") && (boolean) field(chunk, "i") &&',
        'var biomes = access.b(gm.ay);': 'var biomes = gl.as;',
        'size <= 147': 'size <= 144', 'count <= 1411': 'count <= 1400',
        'keys == 147 && values == 1411': 'keys == 144 && values == 1400',
        'readSlice(7)': 'readSlice(6)', '.p()': '.o()',
        'Objects.equals(a.l(), b.l()) && Objects.equals(a.l(), b.l()) &&':
            'Objects.equals(a.l(), b.l()) && a.o().equals(b.o()) &&',
        '"c", "d", "e", "f", "g", "h"': '"c", "d", "f", "g", "h", "i"',
        'check(Objects.deepEquals(field(packet, k), field(again, k)), "terrain changed " + k);': """
                check(Objects.deepEquals(field(packet, k), field(again, k)), "terrain changed " + k);
            check(java.util.Arrays.equals(((cgz) field(packet, "e")).a(), ((cgz) field(again, "e")).a()),
                  "terrain biome values changed");""".lstrip(),
        'access = (gn) field(packet, "g");': 'access = (gm.a) field(packet, "g");',
        'access.b(gm.K).d().size() == 4 && access.b(gm.ay).d().size() == 79 &&': """
                access.a().b().size() == 4 && gl.as.b().size() == 79 &&
                      ((ug<?>) field(packet, "h")).a().equals(new uh("minecraft:overworld")) &&
                      ((ug<?>) field(packet, "i")).a().equals(new uh("minecraft:overworld")) &&""".lstrip(),
    }
    for key, replacement in changes.items():
        require(key in src, f'missing 1.16 replay operation {key}')
        src = src.replace(key, replacement)
    return src


def adapt_source(src, protocol):
    require(protocol in RELEASES and src.count('w.b() == 754') == 1, 'wrong 1.16 stock source')
    src = src.replace('w.b() == 754', f'o.a().getProtocolVersion() == {protocol}').replace('w.a().getName()', 'o.a().getName()')
    src = _registry(src) if 'Registry754Mojang' in src else _replay(src)
    return re.sub(r'(?<!\.)\b(?:' + '|'.join(CLASSES) + r')\b', lambda m: CLASSES[m.group()], src)


def state(key, props):
    # These releases only carry standing chains and dry lanterns. Never map
    # horizontal chains or waterlogged lanterns back onto those same states.
    if key == 'minecraft:iron_chain':
        require('axis' not in dict(props), 'unexpected 1.16 chain')
        return key, tuple(sorted((*props, ('axis', 'y'))))
    if key in ('minecraft:lantern', 'minecraft:soul_lantern'):
        require('waterlogged' not in dict(props), 'unexpected 1.16 lantern')
        return key, tuple(sorted((*props, ('waterlogged', 'false'))))
    return key, props
