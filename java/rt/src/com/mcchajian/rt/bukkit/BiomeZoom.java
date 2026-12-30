package com.mcchajian.rt.bukkit;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Seeded 3D interpolation of the 4x4x4 biome grid used by getComputedBiome. */
final class BiomeZoom {
    private final long salt;

    BiomeZoom(long seed) {
        try {
            byte[] input = ByteBuffer.allocate(Long.BYTES).order(ByteOrder.LITTLE_ENDIAN).putLong(seed).array();
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input);
            salt = ByteBuffer.wrap(hash).order(ByteOrder.LITTLE_ENDIAN).getLong();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static long mix(long value, long add) {
        return value * (value * 6364136223846793005L + 1442695040888963407L) + add;
    }

    private static double offset(long bits) {
        return (((bits >>> 24) & 1023L) - 512L) * (0.9 / 1024.0);
    }

    /** Select the nearest perturbed quart center. Bits 2,1,0 are the X,Y,Z increments. */
    int corner(int x, int y, int z) {
        final int qx = (x - 2) >> 2, qy = (y - 2) >> 2, qz = (z - 2) >> 2;
        final double fx = ((x - 2) & 3) * 0.25;
        final double fy = ((y - 2) & 3) * 0.25;
        final double fz = ((z - 2) & 3) * 0.25;
        double best = Double.POSITIVE_INFINITY;
        int result = 0;
        for (int i = 0; i < 8; ++i) {
            final int a = i >> 2, b = (i >> 1) & 1, c = i & 1;
            final int u = qx + a, v = qy + b, w = qz + c;
            long bits = mix(mix(mix(salt, u), v), w);
            bits = mix(mix(mix(bits, u), v), w);
            final double dx = fx - a + offset(bits);
            final double dy = fy - b + offset(bits = mix(bits, salt));
            final double dz = fz - c + offset(mix(bits, salt));
            final double distance = dz * dz + dy * dy + dx * dx;
            if (distance < best) {
                result = i;
                best = distance;
            }
        }
        return result;
    }

    org.bukkit.block.Biome at(McWorld world, int x, int y, int z) {
        final int i = corner(x, y, z);
        return world.getBiome(((x - 2) & ~3) + (i & 4),
                ((y - 2) & ~3) + ((i & 2) << 1), ((z - 2) & ~3) + ((i & 1) << 2));
    }
}
