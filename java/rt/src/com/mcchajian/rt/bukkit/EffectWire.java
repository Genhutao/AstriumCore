package com.mcchajian.rt.bukkit;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import com.mcchajian.rt.chat.MessageWire;
import com.mcchajian.rt.command.builtin.SoundRegistryIds;

/** Protocol 774 effect payloads. The native sender owns framing and protocol conversion. */
final class EffectWire {
    static final int PARTICLES = 0x2e, ENTITY_SOUND = 0x72, SOUND = 0x73, STOP_SOUND = 0x75;

    private EffectWire() {}

    private static void varInt(ByteBuffer output, int value) {
        output.position(MessageWire.writeVarInt(output.array(), output.position(), value));
    }

    /** Explosion frame with the optional per-recipient velocity change (774). */
    static byte[] breeze(org.bukkit.Location center, float radius, int blocks, org.bukkit.util.Vector push) {
        int sound = SoundRegistryIds.id("entity.breeze.wind_burst") + 1;
        int particle = com.mcchajian.rt.command.builtin.ParticleRegistryIds.id(org.bukkit.Particle.GUST_EMITTER_LARGE);
        ByteBuffer out = ByteBuffer.allocate(34 + (push == null ? 0 : 24) +
                MessageWire.varIntSize(particle) + MessageWire.varIntSize(sound));
        out.putDouble(center.getX()).putDouble(center.getY()).putDouble(center.getZ());
        out.putFloat(radius).putInt(blocks).put((byte)(push == null ? 0 : 1));
        if (push != null) out.putDouble(push.getX()).putDouble(push.getY()).putDouble(push.getZ());
        varInt(out, particle);
        varInt(out, sound);
        varInt(out, 0); // no weighted block particles
        return out.array();
    }

    /** A registered sound uses a holder id. A resource-pack sound uses an inline key. */
    record Sound(int holder, byte[] key) {
        static Sound resolve(String name) {
            Integer id = SoundRegistryIds.id(name);
            if (id != null) return new Sound(id + 1, null);
            String key = WorldEffects.identifier(name);
            if (key == null) throw new IllegalArgumentException("Invalid sound identifier: " + name);
            return new Sound(0, key.getBytes(StandardCharsets.UTF_8));
        }

        byte[] payload(int source, int entity, double x, double y, double z, float volume, float pitch, long seed) {
            int size = MessageWire.varIntSize(holder) + MessageWire.varIntSize(source) + (entity > 0 ? MessageWire.varIntSize(entity) : 12) + 16;
            if (key != null) size += MessageWire.varIntSize(key.length) + key.length + 1;
            ByteBuffer out = ByteBuffer.allocate(size);
            varInt(out, holder);
            if (key != null) {
                varInt(out, key.length);
                out.put(key).put((byte) 0); // no fixed range
            }
            varInt(out, source);
            if (entity > 0) varInt(out, entity);
            else out.putInt(fixed(x)).putInt(fixed(y)).putInt(fixed(z));
            return out.putFloat(volume).putFloat(pitch).putLong(seed).array();
        }

        private static int fixed(double coordinate) {
            double scaled = coordinate * 8.0;
            if (!(scaled >= Integer.MIN_VALUE && scaled <= Integer.MAX_VALUE)) {
                throw new IllegalArgumentException("Sound position outside fixed-point range");
            }
            return (int) scaled;
        }
    }

    static byte[] stop(Integer source, String identifier) {
        byte[] key = identifier == null ? null : identifier.getBytes(StandardCharsets.UTF_8);
        int size = 1 + (source == null ? 0 : MessageWire.varIntSize(source)) + (key == null ? 0 : MessageWire.varIntSize(key.length) + key.length);
        ByteBuffer out = ByteBuffer.allocate(size);
        out.put((byte) ((source == null ? 0 : 1) | (key == null ? 0 : 2)));
        if (source != null) varInt(out, source);
        if (key != null) {
            varInt(out, key.length);
            out.put(key);
        }
        return out.array();
    }

    static byte[] particles(int id, boolean force, double x, double y, double z,
                            double dx, double dy, double dz, double speed, int count, byte[] options) {
        // overrideLimiter, alwaysShow, three doubles, four floats, count, registry id
        ByteBuffer out = ByteBuffer.allocate(46 + MessageWire.varIntSize(id) + options.length);
        out.put((byte) (force ? 1 : 0)).put((byte) 0);
        out.putDouble(x).putDouble(y).putDouble(z);
        out.putFloat((float) dx).putFloat((float) dy).putFloat((float) dz);
        out.putFloat((float) speed).putInt(count);
        varInt(out, id);
        return out.put(options).array();
    }
}
