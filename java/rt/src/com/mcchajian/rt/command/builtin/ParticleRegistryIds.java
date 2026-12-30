package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Particle;

/**
 * 1.21.11（774）particle 注册表数值 id 快照（115 类：97 个无参 SimpleParticleType + 18 个带参类型）。
 *
 * <p><b>数据源</b>：Paper 1.21.11 服务端 {@code BuiltInRegistries.PARTICLE_TYPE} 实际注册序，
 * 由 {@code DumpParticles}（本仓库 build/tmp/particle_dump）导出；{@code level_particles(0x2E)}
 * 的 ParticleTypes.STREAM_CODEC 对 SimpleParticleType 只写 {@code VarInt(registryId)}（无 +1；
 * ByteBufCodecs.registry 直接写 idOrThrow），带参类型另跟 options 编码。
 * 类型使用注册表的数值 ID，参数由同一份 Bukkit 和命令编码器写入。
 */
public final class ParticleRegistryIds {

    private static final String[] SIMPLE = {
        "0\tangry_villager",
        "3\tbubble",
        "4\tcloud",
        "5\tcopper_fire_flame",
        "6\tcrit",
        "7\tdamage_indicator",
        "9\tdripping_lava",
        "10\tfalling_lava",
        "11\tlanding_lava",
        "12\tdripping_water",
        "13\tfalling_water",
        "17\telder_guardian",
        "18\tenchanted_hit",
        "19\tenchant",
        "20\tend_rod",
        "22\texplosion_emitter",
        "23\texplosion",
        "24\tgust",
        "25\tsmall_gust",
        "26\tgust_emitter_large",
        "27\tgust_emitter_small",
        "28\tsonic_boom",
        "30\tfirework",
        "31\tfishing",
        "32\tflame",
        "33\tinfested",
        "34\tcherry_leaves",
        "35\tpale_oak_leaves",
        "37\tsculk_soul",
        "39\tsculk_charge_pop",
        "40\tsoul_fire_flame",
        "41\tsoul",
        "43\thappy_villager",
        "44\tcomposter",
        "45\theart",
        "50\titem_slime",
        "51\titem_cobweb",
        "52\titem_snowball",
        "53\tlarge_smoke",
        "54\tlava",
        "55\tmycelium",
        "56\tnote",
        "57\tpoof",
        "58\tportal",
        "59\train",
        "60\tsmoke",
        "61\twhite_smoke",
        "62\tsneeze",
        "63\tspit",
        "64\tsquid_ink",
        "65\tsweep_attack",
        "66\ttotem_of_undying",
        "67\tunderwater",
        "68\tsplash",
        "69\twitch",
        "70\tbubble_pop",
        "71\tcurrent_down",
        "72\tbubble_column_up",
        "73\tnautilus",
        "74\tdolphin",
        "75\tcampfire_cosy_smoke",
        "76\tcampfire_signal_smoke",
        "77\tdripping_honey",
        "78\tfalling_honey",
        "79\tlanding_honey",
        "80\tfalling_nectar",
        "81\tfalling_spore_blossom",
        "82\tash",
        "83\tcrimson_spore",
        "84\twarped_spore",
        "85\tspore_blossom_air",
        "86\tdripping_obsidian_tear",
        "87\tfalling_obsidian_tear",
        "88\tlanding_obsidian_tear",
        "89\treverse_portal",
        "90\twhite_ash",
        "91\tsmall_flame",
        "92\tsnowflake",
        "93\tdripping_dripstone_lava",
        "94\tfalling_dripstone_lava",
        "95\tdripping_dripstone_water",
        "96\tfalling_dripstone_water",
        "97\tglow_squid_ink",
        "98\tglow",
        "99\twax_on",
        "100\twax_off",
        "101\telectric_spark",
        "102\tscrape",
        "104\tegg_crack",
        "105\tdust_plume",
        "106\ttrial_spawner_detection",
        "107\ttrial_spawner_detection_ominous",
        "108\tvault_connection",
        "110\tominous_spawning",
        "111\traid_omen",
        "112\ttrial_omen",
        "114\tfirefly"
    };

    private static final String[] OPTIONS = {
        "1\tblock",
        "2\tblock_marker",
        "8\tdragon_breath",
        "14\tdust",
        "15\tdust_color_transition",
        "16\teffect",
        "21\tentity_effect",
        "29\tfalling_dust",
        "36\ttinted_leaves",
        "38\tsculk_charge",
        "42\tflash",
        "46\tinstant_effect",
        "47\titem",
        "48\tvibration",
        "49\ttrail",
        "103\tshriek",
        "109\tdust_pillar",
        "113\tblock_crumble"
    };

    private static final Map<String, Integer> IDS;
    private static final Map<String, Integer> COMPLEX;

    static {
        Map<String, Integer> ids = new LinkedHashMap<>();
        Map<String, Integer> options = new LinkedHashMap<>();
        addRows(ids, SIMPLE);
        addRows(options, OPTIONS);
        ids.putAll(options);
        IDS = Collections.unmodifiableMap(ids);
        COMPLEX = Collections.unmodifiableMap(options);
    }

    private static void addRows(Map<String, Integer> target, String[] rows) {
        for (String row : rows) {
            int separator = row.indexOf('\t');
            target.put(row.substring(separator + 1), Integer.parseInt(row.substring(0, separator)));
        }
    }

    private static final class Types {
        static final Map<String, Particle> VALUES = new LinkedHashMap<>();
        static {
            for (Particle particle : Particle.values()) {
                String name = particle.getKey().getKey();
                if (!IDS.containsKey(name) || (particle.getDataType() != Void.class) != COMPLEX.containsKey(name)) {
                    throw new IllegalStateException("Particle registry mismatch: " + name);
                }
                VALUES.put(name, particle);
            }
            if (VALUES.size() != IDS.size()) throw new IllegalStateException("Incomplete particle registry");
        }
    }

    public static Particle type(String raw) { return Types.VALUES.get(normalize(raw)); }

    public static int id(Particle type) {
        Integer id = IDS.get(type.getKey().getKey());
        if (id == null) throw new IllegalArgumentException("Unknown particle: " + type);
        return id;
    }

    private ParticleRegistryIds() {
    }

    public static String normalize(final String raw) {
        if (raw == null) {
            return "";
        }
        String name = raw.trim().toLowerCase(Locale.ROOT);
        if (name.startsWith("minecraft:")) {
            name = name.substring("minecraft:".length());
        }
        return name;
    }

    /** 简单粒子名称 → 注册表 id；带参/未知返回 null。 */
    public static Integer simpleId(final String raw) {
        String name = normalize(raw);
        return COMPLEX.containsKey(name) ? null : IDS.get(name);
    }

    /** 是否需要额外 options 的带参粒子。 */
    public static boolean isComplex(final String raw) {
        return COMPLEX.containsKey(normalize(raw));
    }

    public static String key(final String raw) {
        return "minecraft:" + normalize(raw);
    }

    public static int simpleCount() {
        return SIMPLE.length;
    }

    public static List<String> namesStartingWith(final String prefix, final int limit) {
        if (limit <= 0) return List.of();
        final String p = normalize(prefix);
        final boolean qualified = prefix != null && prefix.regionMatches(true, 0, "minecraft:", 0, 10);
        final List<String> out = new ArrayList<>();
        for (final String name : IDS.keySet()) {
            if (p.isEmpty() || name.startsWith(p)) {
                out.add(qualified ? "minecraft:" + name : name);
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return out;
    }
}
