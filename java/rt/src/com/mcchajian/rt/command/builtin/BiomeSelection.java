package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McBiomeRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.block.Biome;

/** A biome name or a vanilla biome tag. Preserve registry order for reproducible tag fills. */
record BiomeSelection(String name, List<String> members) {

    // Biome initializes and registers all vanilla names on first access.
    static { java.util.Objects.requireNonNull(Biome.PLAINS); }

    static BiomeSelection parse(String token) {
        String key = token == null ? "" : token.trim().toLowerCase(Locale.ROOT);
        boolean tag = key.startsWith("#");
        if (tag) key = key.substring(1);
        if (key.indexOf(':') < 0) key = "minecraft:" + key;
        if (!key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return null;
        if (!tag) return McBiomeRegistry.lookup(key) == null ? null : new BiomeSelection(key, List.of(key));
        List<String> members = BiomeTags.members(key);
        return members.isEmpty() ? null : new BiomeSelection("#" + key, members);
    }

    int[] wireIds() {
        return members.stream().mapToInt(NativeBridge::worldBiomeWireId).filter(id -> id >= 0)
                .distinct().toArray();
    }

    static List<String> complete(String raw) {
        String prefix = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        boolean tag = prefix.startsWith("#");
        String part = tag ? prefix.substring(1) : prefix;
        String normalized = part.contains(":") ? part : "minecraft:" + part;
        var out = new ArrayList<String>();
        if (tag) {
            for (String key : BiomeTags.tagKeys()) {
                if (key.startsWith(part) || key.startsWith(normalized)) out.add("#" + key);
            }
        } else {
            for (Biome biome : McBiomeRegistry.values()) {
                String key = biome.getKey().asString();
                if (key.startsWith(part) || key.startsWith(normalized)) out.add(key);
            }
        }
        return out;
    }
}
