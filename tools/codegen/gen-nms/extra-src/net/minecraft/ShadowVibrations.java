package net.minecraft;

import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;

/** The 1.21.11 server's per-key table is mutable: Fabric extends this exact instance. */
final class ShadowVibrations {
    static final List<class_5321> RESONANCE;
    static final Reference2IntOpenHashMap<class_5321> FREQUENCIES = new Reference2IntOpenHashMap<>();

    static {
        String[] bands = {
                "step swim flap", "projectile_land hit_ground splash",
                "item_interact_finish projectile_shoot instrument_play", "entity_action elytra_glide unequip",
                "entity_dismount equip", "entity_interact shear entity_mount", "entity_damage", "drink eat",
                "container_close block_close block_deactivate block_detach",
                "container_open block_open block_activate block_attach prime_fuse note_block_play",
                "block_change", "block_destroy fluid_pickup", "block_place fluid_place",
                "entity_place lightning_strike teleport", "entity_die explode"
        };
        var resonance = new ArrayList<class_5321>(bands.length);
        FREQUENCIES.defaultReturnValue(0);
        for (int i = 1; i <= bands.length; i++) {
            for (String id : bands[i - 1].split(" ")) FREQUENCIES.put(key(id), i);
            var event = key("resonate_" + i);
            resonance.add(event);
            FREQUENCIES.put(event, i);
        }
        RESONANCE = List.copyOf(resonance);
    }

    private static class_5321 key(String path) {
        var ref = (class_6880.class_6883) class_7923.getField_41171().method_10223(
                class_2960.method_60654("minecraft:" + path)).orElseThrow();
        return ref.method_40237();
    }

    static int frequency(class_6880 event) {
        return FREQUENCIES.getInt(event.method_40230().orElse(null));
    }

    private ShadowVibrations() {}
}
