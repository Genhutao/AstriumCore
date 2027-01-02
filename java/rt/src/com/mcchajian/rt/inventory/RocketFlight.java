package com.mcchajian.rt.inventory;

import io.papermc.paper.datacomponent.item.Fireworks;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.List;
import org.bukkit.FireworkEffect;

/** Plain flight rockets. A star-bearing entry must remain opaque, never be
 * reduced to a harmless booster when its explosion payload cannot be used. */
public record RocketFlight(int flightDuration) implements Fireworks {
    static final RocketFlight DEFAULT = new RocketFlight(1);

    public RocketFlight {
        if (flightDuration < 0 || flightDuration > 255) throw new IllegalArgumentException("Firework power outside 0..255");
    }

    public static RocketFlight of(List<FireworkEffect> effects, int duration) {
        if (!effects.isEmpty()) throw new UnsupportedOperationException("Firework stars are not supported");
        return new RocketFlight(duration);
    }

    @Override public List<FireworkEffect> effects() { return List.of(); }

    static RocketFlight read(DataInputStream input) throws IOException {
        int power = ItemComponentCodec.readVarInt(input);
        if (power < 0 || power > 255 || ItemComponentCodec.readVarInt(input) != 0) {
            throw new IOException("Unsupported firework power or explosion effects");
        }
        return new RocketFlight(power);
    }

    byte[] wire() {
        var buffer = new ByteArrayOutputStream(3);
        ItemComponentCodec.writeVarInt(buffer, flightDuration);
        ItemComponentCodec.writeVarInt(buffer, 0);
        return buffer.toByteArray();
    }

    Nbt.CompoundTag disk() {
        return new Nbt.CompoundTag().putByte("flight_duration", (byte) flightDuration);
    }
}
