package com.mcchajian.rt.bukkit;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Minecraft 1.21.11 world border SavedData. */
final class WorldBorderSavedData {
    private static final int DATA_VERSION = 4671;
    private static final int MAX_NBT_BYTES = 64 * 1024;
    private static final int TAG_END = 0;
    private static final int TAG_INT = 3;
    private static final int TAG_LONG = 4;
    private static final int TAG_DOUBLE = 6;
    private static final int TAG_COMPOUND = 10;

    record Settings(double centerX, double centerZ, double size, double target, long remainingTicks,
                    int warningDistance, int warningTimeTicks, double damageAmount, double damageBuffer) {
    }

    private WorldBorderSavedData() {
    }

    /** Mirrors McWorld.LevelDat.configuredPath(), including its property/environment precedence. */
    static Path configuredFile() {
        final String level = firstNonEmpty(System.getProperty("mcchajian.levelDat"),
                System.getenv("MCCHAJIAN_LEVEL_DAT"));
        if (level != null) {
            return Path.of(level).toAbsolutePath().getParent().resolve("data/world_border.dat");
        }
        final String world = firstNonEmpty(System.getProperty("mcchajian.worldDir"),
                System.getenv("MCCHAJIAN_WORLD_DIR"));
        return world == null ? null : Path.of(world).toAbsolutePath().resolve("data/world_border.dat");
    }

    private static String firstNonEmpty(final String property, final String environment) {
        return property == null || property.isEmpty()
                ? (environment == null || environment.isEmpty() ? null : environment) : property;
    }

    /** Reads the current schema with its native numeric widths. Older data uses McWorld's reader. */
    static Settings read(final Path file) {
        if (file == null) {
            return null;
        }
        final byte[] raw;
        try (GZIPInputStream gzip = new GZIPInputStream(Files.newInputStream(file))) {
            raw = gzip.readNBytes(MAX_NBT_BYTES + 1);
        } catch (IOException ex) {
            return null;
        }
        if (raw.length > MAX_NBT_BYTES) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            if (in.readUnsignedByte() != TAG_COMPOUND) {
                return null;
            }
            in.readUTF(); // SavedData uses the named root NBT format (an empty name in 1.21.11).
            Integer version = null;
            Settings settings = null;
            for (int type; (type = in.readUnsignedByte()) != TAG_END;) {
                final String key = in.readUTF();
                if (type == TAG_INT && key.equals("DataVersion")) {
                    version = in.readInt();
                } else if (type == TAG_COMPOUND && key.equals("data")) {
                    settings = readSettings(in);
                } else {
                    return null;
                }
            }
            return version != null && version == DATA_VERSION && in.read() == -1 ? settings : null;
        } catch (IOException | ClassCastException ex) {
            return null;
        }
    }

    private static Settings readSettings(final DataInputStream in) throws IOException {
        final Map<String, Number> values = new HashMap<>();
        for (int type; (type = in.readUnsignedByte()) != TAG_END;) {
            final String key = in.readUTF();
            final Number value = switch (type) {
                case TAG_DOUBLE -> Double.valueOf(in.readDouble());
                case TAG_LONG -> Long.valueOf(in.readLong());
                case TAG_INT -> Integer.valueOf(in.readInt());
                default -> throw new IOException("Unexpected world border NBT tag type " + type);
            };
            values.put(key, value);
        }
        return new Settings((Double) values.getOrDefault("center_x", 0.0d),
                (Double) values.getOrDefault("center_z", 0.0d),
                (Double) values.getOrDefault("size", McWorldBorder.DEFAULT_SIZE),
                (Double) values.getOrDefault("lerp_target", 0.0d),
                (Long) values.getOrDefault("lerp_time", 0L),
                (Integer) values.getOrDefault("warning_blocks", McWorldBorder.DEFAULT_WARNING_BLOCKS),
                (Integer) values.getOrDefault("warning_time", McWorldBorder.DEFAULT_WARNING_TIME_TICKS),
                (Double) values.getOrDefault("damage_per_block", McWorldBorder.DEFAULT_DAMAGE_PER_BLOCK),
                (Double) values.getOrDefault("safe_zone", McWorldBorder.DEFAULT_SAFE_ZONE));
    }

    /** Writes the complete snapshot to a sibling and publishes it by atomic replacement. */
    static void write(final Path file, final Settings settings) throws IOException {
        final Path directory = file.getParent();
        Files.createDirectories(directory);
        final Path temporary = Files.createTempFile(directory, "world_border-", ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(temporary)))) {
                header(out, TAG_COMPOUND, "");
                header(out, TAG_INT, "DataVersion");
                out.writeInt(DATA_VERSION);
                header(out, TAG_COMPOUND, "data");
                writeDouble(out, "center_x", settings.centerX());
                writeDouble(out, "center_z", settings.centerZ());
                writeDouble(out, "size", settings.size());
                writeDouble(out, "lerp_target", settings.target());
                header(out, TAG_LONG, "lerp_time");
                out.writeLong(settings.remainingTicks());
                header(out, TAG_INT, "warning_blocks");
                out.writeInt(settings.warningDistance());
                header(out, TAG_INT, "warning_time");
                out.writeInt(settings.warningTimeTicks());
                writeDouble(out, "damage_per_block", settings.damageAmount());
                writeDouble(out, "safe_zone", settings.damageBuffer());
                out.writeByte(TAG_END);
                out.writeByte(TAG_END);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void header(final DataOutputStream out, final int type, final String name) throws IOException {
        out.writeByte(type);
        out.writeUTF(name);
    }

    private static void writeDouble(final DataOutputStream out, final String name, final double value)
            throws IOException {
        header(out, TAG_DOUBLE, name);
        out.writeDouble(value);
    }
}
