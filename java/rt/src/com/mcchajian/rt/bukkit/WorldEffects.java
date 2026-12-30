package com.mcchajian.rt.bukkit;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

import org.bukkit.Axis;
import org.bukkit.Color;
import org.bukkit.Effect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import com.mcchajian.rt.command.builtin.CommandSupport;
import com.mcchajian.rt.command.builtin.ParticleRegistryIds;

/** Shared spatial delivery for commands, Bukkit and Adventure audiences. */
public final class WorldEffects {
    private WorldEffects() {}

    public static Integer sourceId(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "master" -> 0;
            case "music" -> 1;
            case "record", "records" -> 2;
            case "weather" -> 3;
            case "block", "blocks" -> 4;
            case "hostile" -> 5;
            case "neutral" -> 6;
            case "player", "players" -> 7;
            case "ambient" -> 8;
            case "voice" -> 9;
            case "ui" -> 10;
            default -> null;
        };
    }

    private static int category(String name) {
        Integer source = sourceId(name);
        if (source == null) throw new IllegalArgumentException("Unknown sound source: " + name);
        return source;
    }

    public static String identifier(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 32767) return null;
        int colon = raw.indexOf(':');
        String path = raw.substring(colon + 1);
        String namespace = colon <= 0 ? "minecraft" : raw.substring(0, colon);
        if (path.isEmpty() || namespace.length() + 1 + path.length() > 32767) return null;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (i == colon || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-' || ch == '.' || (ch == '/' && i > colon)) continue;
            return null;
        }
        return namespace + ":" + path;
    }

    private static McPlayer recipient(Player selected) {
        Player player = selected instanceof McPlayer ? selected : CommandSupport.targetPlayer(selected);
        if (!(player instanceof McPlayer live) || !live.isOnline() || live.getNetworkEntityId() <= 0) return null;
        return live;
    }

    private static int dimension(World world) {
        if (world instanceof McWorld live) return live.dimensionId();
        throw new IllegalArgumentException("Effects require a runtime world");
    }

    private static boolean owns(World world, Location position) {
        if (position == null) throw new IllegalArgumentException("A position is required");
        return position.getWorld() == null || position.getWorld() == world;
    }

    private static List<? extends Player> viewers(World world, McPlayer target) {
        return target == null ? world.getPlayers() : List.of(target);
    }

    private static int send(McPlayer target, int dimension, int type, byte[] payload) {
        int result = NativeBridge.sendPlayPacketInDimension(target.getNetworkEntityId(), dimension, type, payload);
        if (result < 0) throw new IllegalStateException("Rejected effect packet 0x" + Integer.toHexString(type));
        return result;
    }

    /** An invocation owns its buffer so nested audience calls cannot overwrite pending targets. */
    private static final class SharedFrame {
        private final int dimension, type, capacity;
        private final byte[] payload;
        private int single, count, delivered;
        private int[] ids;

        SharedFrame(int dimension, int type, byte[] payload, Iterable<? extends Player> viewers) {
            this.dimension = dimension;
            this.type = type;
            this.payload = payload;
            int size = viewers instanceof Collection<?> selected ? selected.size() : 16;
            capacity = Math.clamp(size, 2, NativeBridge.PLAY_DIMENSION_BATCH_LIMIT);
        }

        void add(McPlayer target) {
            int id = target.getNetworkEntityId();
            if (id <= 0) return;
            if (count == 0) {
                single = id;
                count = 1;
                return;
            }
            if (ids == null) ids = new int[capacity];
            if (count == 1) ids[0] = single;
            ids[count++] = id;
            if (count == capacity) flush();
        }

        int flush() {
            if (count == 0) return delivered;
            int result = count == 1
                    ? NativeBridge.sendPlayPacketInDimension(single, dimension, type, payload)
                    : NativeBridge.sendPlayPacketInDimensionBatch(ids, count, dimension, type, payload);
            if (result < 0 || result > count) {
                throw new IllegalStateException("Rejected effect packet 0x" + Integer.toHexString(type));
            }
            delivered += result;
            count = 0;
            return delivered;
        }
    }

    public static int stop(int dimension, Iterable<? extends Player> viewers, Integer source, String identifier) {
        SharedFrame frame = new SharedFrame(dimension, EffectWire.STOP_SOUND, EffectWire.stop(source, identifier), viewers);
        for (Player selected : viewers) {
            McPlayer target = recipient(selected);
            if (target != null) frame.add(target);
        }
        return frame.flush();
    }

    static void stop(McPlayer target, String sound, SoundCategory category) {
        String identifier = sound == null ? null : identifier(sound);
        if (sound != null && identifier == null) throw new IllegalArgumentException("Invalid sound: " + sound);
        stop(dimension(target.getWorld()), List.of(target),
                category == null ? null : category(category.name()), identifier);
    }

    public static int sound(int dimension, Iterable<? extends Player> viewers, Location origin,
                            String sound, int source, float volume, float pitch, float minimum) {
        return sound(dimension, viewers, origin, sound, source, volume, pitch, minimum,
                ThreadLocalRandom.current().nextLong(), null, true);
    }

    private static int sound(int dimension, Iterable<? extends Player> viewers, Location origin,
                             String sound, int source, float volume, float pitch, float minimum,
                             long seed, Entity emitter, boolean limitDistance) {
        if (!(volume >= 0 && Float.isFinite(volume) && pitch >= 0 && Float.isFinite(pitch)
                && minimum >= 0 && minimum <= 1)) throw new IllegalArgumentException("Invalid sound parameters");
        int entity = 0;
        if (emitter != null) {
            if (!(emitter instanceof McPlayer player) || player.getNetworkEntityId() <= 0) {
                throw new UnsupportedOperationException("Entity sound requires a tracked player emitter");
            }
            if (!player.isOnline()) return 0;
            entity = player.getNetworkEntityId();
        }
        final int type = entity > 0 ? EffectWire.ENTITY_SOUND : EffectWire.SOUND;
        final double x = origin.getX(), y = origin.getY(), z = origin.getZ();
        final double radius = Math.max(1.0, volume) * 16.0;
        final EffectWire.Sound effect = EffectWire.Sound.resolve(sound);
        final byte[] shared = effect.payload(source, entity, x, y, z, volume, pitch, seed);
        final SharedFrame frame = new SharedFrame(dimension, type, shared, viewers);
        int fallback = 0;
        for (Player selected : viewers) {
            McPlayer target = recipient(selected);
            if (target == null || (emitter != null && !target.canSee(emitter))) continue;
            byte[] payload = shared;
            if (limitDistance) {
                Location pos = target.getLocation();
                if (!(pos.getWorld() instanceof McWorld level) || level.dimensionId() != dimension) continue;
                double dx = x - pos.getX(), dy = y - pos.getY(), dz = z - pos.getZ();
                double squared = dx * dx + dy * dy + dz * dz;
                if (squared > radius * radius) {
                    if (minimum == 0) continue;
                    // The protocol carries no minVolume field. Move the fallback
                    // sound two blocks toward its origin, relative to this listener.
                    double scale = 2.0 / Math.sqrt(squared);
                    payload = effect.payload(source, 0, pos.getX() + dx * scale, pos.getY() + dy * scale,
                            pos.getZ() + dz * scale, minimum, pitch, seed);
                }
            }
            if (payload == shared) frame.add(target);
            else fallback += send(target, dimension, type, payload);
        }
        return frame.flush() + fallback;
    }

    static void play(World world, McPlayer target, Location center, Entity emitter, String sound,
                     SoundCategory category, float volume, float pitch, long seed) {
        if (sound == null || category == null || !owns(world, center)) return;
        sound(dimension(world), viewers(world, target), center, sound, category(category.name()),
                volume, pitch, 0, seed, emitter, target == null);
    }

    static void note(World world, McPlayer target, Location center, org.bukkit.Instrument instrument,
                     org.bukkit.Note note) {
        if (center == null || instrument == null || note == null) {
            throw new IllegalArgumentException("Location, instrument and note are required");
        }
        org.bukkit.Sound sound = instrument.getSound();
        if (sound == null || !owns(world, center)) return;
        float pitch = note.getPitch();
        if (target != null) {
            // The player API sends directly at a block position. Mob heads have fixed pitch.
            center = new Location(world, center.getBlockX(), center.getBlockY(), center.getBlockZ());
            switch (instrument) {
                case ZOMBIE, SKELETON, CREEPER, DRAGON, WITHER_SKELETON, PIGLIN -> pitch = 1.0f;
                default -> { }
            }
        }
        play(world, target, center, null, sound.getKey().toString(), SoundCategory.RECORDS, 3f, pitch, seed());
    }

    static int levelData(Effect effect, Object value) {
        if (effect == null) throw new IllegalArgumentException("Missing effect");
        if (effect.getData() == null && value == null) return 0;
        if (value == null || !effect.isApplicable(value)) {
            throw new IllegalArgumentException("Invalid effect data for " + effect);
        }
        if (value instanceof Integer number) return number;
        if (value instanceof Boolean flag) return flag ? 1 : 0;
        if (value instanceof Color color) return color.asRGB();
        if (value instanceof Axis axis) return switch (axis) { case X -> 0; case Y -> 1; case Z -> 2; };
        if (value instanceof BlockData data) return BlockPreview.state(data);
        if (value instanceof Material material) {
            if (effect != Effect.RECORD_PLAY) return BlockPreview.state(material);
            if (!material.isRecord()) throw new IllegalArgumentException("Expected a music disc");
            return ItemRegistryIds.idOf(material);
        }
        if (value instanceof BlockFace face) {
            return switch (face) {
                case DOWN -> 0;
                case UP -> 1;
                case NORTH -> 2;
                case SOUTH -> 3;
                case WEST -> 4;
                case EAST -> 5;
                default -> {
                    if (effect == Effect.SMOKE) yield 0;
                    throw new IllegalArgumentException("Expected a Cartesian direction");
                }
            };
        }
        throw new IllegalArgumentException("Unsupported effect data for " + effect);
    }

    static void level(World world, McPlayer target, Location center, Effect effect, int data, int radius) {
        if (effect == null || Effect.getById(effect.getId()) != effect) {
            throw new IllegalArgumentException("Unknown or retired level event " + effect);
        }
        if (radius < 0) throw new IllegalArgumentException("Negative effect radius");
        if (!owns(world, center)) return;
        long position = BlockPreview.position(center);
        byte[] packet = ByteBuffer.allocate(17).putInt(effect.getId()).putLong(position)
                .putInt(data).put((byte) 0).array();
        var recipients = viewers(world, target);
        SharedFrame frame = new SharedFrame(dimension(world), 0x2d, packet, recipients);
        double range = (double) radius * radius;
        for (Player selected : recipients) {
            McPlayer listener = recipient(selected);
            if (listener == null) continue;
            if (target == null) {
                Location at = listener.getLocation();
                if (at.getWorld() != world) continue;
                double x = at.getX() - center.getX(), y = at.getY() - center.getY(), z = at.getZ() - center.getZ();
                if (x * x + y * y + z * z > range) continue;
            }
            frame.add(listener);
        }
        frame.flush();
    }

    static long seed() { return ThreadLocalRandom.current().nextLong(); }

    public static int particles(int dimension, Iterable<? extends Player> viewers, Particle type, Object data,
                                Location center, double dx, double dy, double dz,
                                double speed, int count, boolean force) {
        return particles(dimension, viewers, null, type, data, center, dx, dy, dz, speed, count, force, true, true);
    }

    private static int particles(int dimension, Iterable<? extends Player> viewers, Player sender,
                                 Particle type, Object data, Location center, double dx, double dy, double dz,
                                 double speed, int count, boolean force, boolean limitDistance, boolean fromCommand) {
        double x = center.getX(), y = center.getY(), z = center.getZ();
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite((float) dx) || !Float.isFinite((float) dy)
                || !Float.isFinite((float) dz) || !Float.isFinite((float) speed) || count < 0) {
            throw new IllegalArgumentException("Invalid particle position, offset, speed or count");
        }
        final double radius = force ? 512.0 : 32.0;
        byte[] options = ParticleOptions.encode(type, data, dimension, fromCommand);
        final byte[] payload = EffectWire.particles(ParticleRegistryIds.id(type), force,
                x, y, z, dx, dy, dz, speed, count, options);
        SharedFrame frame = new SharedFrame(dimension, EffectWire.PARTICLES, payload, viewers);
        for (Player selected : viewers) {
            McPlayer target = recipient(selected);
            if (target == null || (sender != null && !target.canSee(sender))) continue;
            if (limitDistance) {
                Location pos = target.getLocation();
                if (!(pos.getWorld() instanceof McWorld level) || level.dimensionId() != dimension) continue;
                double vx = Math.floor(pos.getX()) + 0.5 - x;
                double vy = Math.floor(pos.getY()) + 0.5 - y;
                double vz = Math.floor(pos.getZ()) + 0.5 - z;
                if (vx * vx + vy * vy + vz * vz >= radius * radius) continue;
            }
            frame.add(target);
        }
        return frame.flush();
    }

    static void spawn(World world, McPlayer target, List<Player> receivers, Player sender, Particle particle,
                      Location center, int count, double dx, double dy, double dz,
                      double extra, Object data, boolean force) {
        if (!owns(world, center)) return;
        // The native batch coalesces duplicate entity IDs. Keep that guarantee
        // across batch boundaries for large explicit plugin receiver lists.
        Iterable<? extends Player> selected = receivers == null ? viewers(world, target)
                : receivers.size() > NativeBridge.PLAY_DIMENSION_BATCH_LIMIT
                        ? new LinkedHashSet<>(receivers) : receivers;
        particles(dimension(world), selected, sender, particle, data, center,
                dx, dy, dz, extra, count, force, target == null, false);
    }

    static void adventure(World world, McPlayer target, net.kyori.adventure.sound.Sound sound,
                          Location at, net.kyori.adventure.sound.Sound.Emitter emitter) {
        int dimension = dimension(world);
        int category = category(sound.source().name());
        long seed = sound.seed().orElseGet(WorldEffects::seed);
        String name = sound.name().asString();
        if (emitter != null && emitter != net.kyori.adventure.sound.Sound.Emitter.self()) {
            if (!(emitter instanceof Entity entity)) {
                throw new IllegalArgumentException("Unsupported Adventure sound emitter");
            }
            Location pos = entity.getLocation();
            if (!owns(world, pos)) return;
            sound(dimension, viewers(world, target), pos, name, category, sound.volume(),
                    sound.pitch(), 0, seed, entity, target == null);
        } else if (at != null) {
            if (!owns(world, at)) return;
            sound(dimension, viewers(world, target), at, name, category, sound.volume(),
                    sound.pitch(), 0, seed, null, target == null);
        } else {
            // An audience without a location plays the sound at each listener.
            for (Player viewer : viewers(world, target)) {
                McPlayer listener = recipient(viewer);
                if (listener == null) continue;
                sound(dimension, List.of(listener), listener.getLocation(), name, category,
                        sound.volume(), sound.pitch(), 0, seed, emitter == null ? null : listener, false);
            }
        }
    }

    static void stop(World world, McPlayer target, net.kyori.adventure.sound.SoundStop request) {
        stop(dimension(world), viewers(world, target),
                request.source() == null ? null : category(request.source().name()),
                request.sound() == null ? null : request.sound().asString());
    }
}
