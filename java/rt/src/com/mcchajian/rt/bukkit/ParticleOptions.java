package com.mcchajian.rt.bukkit;

import java.nio.ByteBuffer;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Vibration;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.chat.MessageWire;
import com.mcchajian.rt.inventory.ContainerStackCodec;

/** Option bytes after the particle type id. Verified with ParticleCodecFixture. */
final class ParticleOptions {
    private static final byte[] EMPTY = new byte[0];

    private ParticleOptions() {}

    static byte[] encode(Particle type, Object value, int dimension, boolean fromCommand) {
        if (type == null) throw new IllegalArgumentException("Missing particle type");
        if (type.getDataType() == Void.class && value == null) return EMPTY;
        if (!type.getDataType().isInstance(value)) {
            throw new IllegalArgumentException("Expected " + type.getDataType().getName() + " for " + type);
        }
        return switch (type) {
            case BLOCK, BLOCK_MARKER, FALLING_DUST, DUST_PILLAR, BLOCK_CRUMBLE -> {
                int state = BukkitBridge.stateOfData((BlockData) value);
                if (state < 0) throw new IllegalArgumentException("Unknown block state");
                yield variable(state);
            }
            case DUST -> {
                var dust = (Particle.DustOptions) value;
                yield ByteBuffer.allocate(8).putInt(rgb(dust.getColor(), fromCommand))
                        .putFloat(scale(dust.getSize())).array();
            }
            case DUST_COLOR_TRANSITION -> {
                var transition = (Particle.DustTransition) value;
                yield ByteBuffer.allocate(12).putInt(rgb(transition.getColor(), fromCommand)).putInt(rgb(transition.getToColor(), fromCommand))
                        .putFloat(scale(transition.getSize())).array();
            }
            case ENTITY_EFFECT, FLASH, TINTED_LEAVES ->
                    ByteBuffer.allocate(4).putInt(((Color) value).asARGB()).array();
            case EFFECT, INSTANT_EFFECT -> {
                var spell = (Particle.Spell) value;
                if (spell.getColor() == null) throw new IllegalArgumentException("Missing spell color");
                yield ByteBuffer.allocate(8).putInt(spell.getColor().asARGB())
                        .putFloat(finite(spell.getPower())).array();
            }
            case DRAGON_BREATH, SCULK_CHARGE -> ByteBuffer.allocate(4).putFloat(finite((Float) value)).array();
            case SHRIEK -> variable((Integer) value);
            case TRAIL -> {
                var trail = (Particle.Trail) value;
                Location at = destination(trail.getTarget(), dimension);
                if (trail.getDuration() <= 0) throw new IllegalArgumentException("Non-positive trail duration");
                byte[] duration = variable(trail.getDuration());
                yield ByteBuffer.allocate(28 + duration.length).putDouble(at.getX()).putDouble(at.getY())
                        .putDouble(at.getZ()).putInt(rgb(trail.getColor(), fromCommand)).put(duration).array();
            }
            case VIBRATION -> vibration((Vibration) value, dimension);
            case ITEM -> item((ItemStack) value);
            default -> throw new IllegalArgumentException("This particle accepts no options: " + type);
        };
    }

    // The command codec accepts a packed integer and preserves every bit.
    // Bukkit dust and trail carry a Color interpreted as RGB.
    private static int rgb(Color color, boolean fromCommand) {
        if (color == null) throw new IllegalArgumentException("Missing particle color");
        return fromCommand ? color.asARGB() : color.asRGB();
    }

    private static float finite(float value) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException("Non-finite particle option");
        return value;
    }

    private static float scale(float value) {
        return Math.clamp(finite(value), 0.01f, 4.0f);
    }

    private static byte[] variable(int value) {
        byte[] encoded = new byte[MessageWire.varIntSize(value)];
        MessageWire.writeVarInt(encoded, 0, value);
        return encoded;
    }

    private static byte[] item(ItemStack item) {
        if (item.isEmpty() || item.isModItem()) {
            throw new IllegalArgumentException("Expected a registered non-empty vanilla particle item");
        }
        var stack = ContainerStackCodec.encode(item.getType().getKey().toString(), item.getAmount(),
                ContainerStackCodec.encodeDiskStack(item));
        byte[] count = variable(item.getAmount());
        byte[] id = variable(stack.itemId());
        byte[] patch = stack.wirePatch();
        return ByteBuffer.allocate(count.length + id.length + patch.length).put(count).put(id).put(patch).array();
    }

    private static Location destination(Location at, int dimension) {
        if (at == null || !Double.isFinite(at.getX()) || !Double.isFinite(at.getY()) || !Double.isFinite(at.getZ())) {
            throw new IllegalArgumentException("Invalid particle destination");
        }
        if (at.getWorld() != null && (!(at.getWorld() instanceof McWorld level) || level.dimensionId() != dimension)) {
            throw new IllegalArgumentException("Particle destination is in another world");
        }
        return at;
    }

    private static byte[] vibration(Vibration vibration, int dimension) {
        byte[] time = variable(vibration.getArrivalTime());
        if (vibration.getDestination() instanceof Vibration.Destination.BlockDestination block) {
            Location at = destination(block.getLocation(), dimension);
            if (at.getX() < -33554432 || at.getX() >= 33554432 || at.getZ() < -33554432
                    || at.getZ() >= 33554432 || at.getY() < -2048 || at.getY() >= 2048) {
                throw new IllegalArgumentException("Vibration destination outside BlockPos range");
            }
            long pos = ((long) at.getBlockX() & 0x3ffffffL) << 38
                    | ((long) at.getBlockZ() & 0x3ffffffL) << 12 | (at.getBlockY() & 0xfffL);
            return ByteBuffer.allocate(9 + time.length).put((byte) 0).putLong(pos).put(time).array();
        }
        if (vibration.getDestination() instanceof Vibration.Destination.EntityDestination entity
                && entity.getEntity() instanceof McPlayer player && player.getNetworkEntityId() > 0 && player.isOnline()) {
            destination(player.getLocation(), dimension);
            byte[] id = variable(player.getNetworkEntityId());
            return ByteBuffer.allocate(5 + id.length + time.length).put((byte) 1).put(id)
                    .putFloat(finite((float) player.getEyeHeight())).put(time).array();
        }
        throw new IllegalArgumentException("Vibration requires a block or live player destination");
    }
}
