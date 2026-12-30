package com.mcchajian.rt.inventory;

import io.papermc.paper.datacomponent.item.SuspiciousStewEffects;
import io.papermc.paper.potion.SuspiciousEffectEntry;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.bukkit.potion.PotionEffectType;
import static com.mcchajian.rt.inventory.ItemComponentCodec.readVarInt;
import static com.mcchajian.rt.inventory.ItemComponentCodec.writeVarInt;

/** Ordered entries. A data component may contain multiple durations for the same effect. */
public record StewEffects(List<SuspiciousEffectEntry> effects) implements SuspiciousStewEffects {
    private static final PotionEffectType[] TYPES = PotionEffectType.values(); // protocol 774 registry order
    private static final IdentityHashMap<PotionEffectType, Integer> IDS = new IdentityHashMap<>();
    static {
        for (int i = 0; i < TYPES.length; ++i) IDS.put(TYPES[i], i);
    }
    static final StewEffects EMPTY = new StewEffects(List.of());
    static final int DEFAULT_DURATION = 160;

    public StewEffects {
        effects = effects.stream().map(entry -> {
            var type = entry.effect();
            if (!IDS.containsKey(type)) throw new IllegalArgumentException("unregistered stew effect");
            return SuspiciousEffectEntry.create(type, entry.duration());
        }).toList();
    }

    static StewEffects read(DataInputStream in) throws IOException {
        int count = readVarInt(in);
        if (count < 0 || count > in.available() / 2) throw new IOException("invalid stew entry count");
        var entries = new ArrayList<SuspiciousEffectEntry>(count);
        for (int i = 0; i < count; ++i) {
            int id = readVarInt(in);
            if (id < 0 || id >= TYPES.length) throw new IOException("unknown stew effect " + id);
            entries.add(SuspiciousEffectEntry.create(TYPES[id], readVarInt(in)));
        }
        return new StewEffects(entries);
    }

    byte[] wire() {
        var bytes = new ByteArrayOutputStream();
        writeVarInt(bytes, effects.size());
        for (var entry : effects) {
            writeVarInt(bytes, IDS.get(entry.effect()));
            writeVarInt(bytes, entry.duration());
        }
        return bytes.toByteArray();
    }

    Nbt.ListTag disk() {
        var tags = new ArrayList<Nbt.Tag>(effects.size());
        for (var entry : effects) {
            var tag = new Nbt.CompoundTag().putString("id", entry.effect().getKey().toString());
            if (entry.duration() != DEFAULT_DURATION) tag.putInt("duration", entry.duration());
            tags.add(tag);
        }
        return new Nbt.ListTag(Nbt.TAG_COMPOUND, tags);
    }
}
