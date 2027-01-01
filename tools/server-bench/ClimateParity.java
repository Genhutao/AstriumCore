package com.mcchajian.rt.bukkit;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Compare the native precipitation table and quart interpolation against the JVM.
 * Optional original client libraries verify the seeded noise fields independently.
 */
public final class ClimateParity {
    private static MethodHandle noise(long seed, Integer... octaves) throws Exception {
        var source = Class.forName("eur").getConstructor(long.class).newInstance(seed);
        var field = Class.forName("fkg");
        var instance = field.getConstructor(Class.forName("bgr"), List.class).newInstance(source, List.of(octaves));
        return MethodHandles.publicLookup().unreflect(
                field.getMethod("a", double.class, double.class, boolean.class)).bindTo(instance);
    }

    private static float direct(MethodHandle[] fields, float base, boolean frozen, int x, int y, int z)
            throws Throwable {
        if (frozen && (double) fields[1].invokeExact(.05*x, .05*z, false) * 7 +
                (double) fields[2].invokeExact(.2*x, .2*z, false) < .3 &&
                (double) fields[2].invokeExact(.09*x, .09*z, false) < .8) base = .2f;
        if (y <= 80) return base;
        double u = x / 8f, v = z / 8f;
        float offset = (float) ((double) fields[0].invokeExact(u,v,false) * 8);
        return base - (offset + y - 80) * .05f / 40f;
    }

    public static void main(String[] args) throws Throwable {
        var zoom = new BiomeZoom(2357701890557313181L);
        MethodHandle[] oracle = args.length > 1 ? new MethodHandle[] {
                noise(1234,0), noise(3456,-2,-1,0), noise(2345,0) } : null;
        int samples = 0;
        try (var file = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(args[0]))))) {
            for (int i = 0; i < 65; i++) {
                String key = new String(file.readNBytes(file.readUnsignedByte()), java.nio.charset.StandardCharsets.US_ASCII);
                var biome = McBiome.byKey(key);
                boolean frozen = key.endsWith("frozen_ocean");
                if (BiomeClimate.humidity(biome) != file.readFloat()) throw new AssertionError(key);
                float base = frozen ? key.contains("deep_") ? .5f : 0f
                        : (float) BiomeClimate.temperature(biome, 0, 0, 0, 63);
                for (int n = 0; n < 256 * 23; n++) {
                    int x=file.readInt(), y=file.readInt(), z=file.readInt();
                    float nativeTemp=file.readFloat();
                    int weather=file.readUnsignedByte(), corner=file.readUnsignedByte();
                    float api=(float) BiomeClimate.temperature(biome,x,y,z,63);
                    float actual = oracle == null ? api : direct(oracle,base,frozen,x,y,z);
                    if (nativeTemp != api || nativeTemp != actual || corner != zoom.corner(x,y,z) ||
                            weather != 0 && weather != (api < .15f ? 2 : 1))
                        throw new AssertionError(key+" "+x+" "+y+" "+z+" native="+nativeTemp+
                                " API="+api+" reference="+actual+" quart="+corner+"/"+zoom.corner(x,y,z));
                    samples++;
                }
            }
            if (file.read() != -1) throw new AssertionError("extra climate rows");
        }
        System.out.println("PASS "+samples+" climate samples across 65 biomes, original noise="+(oracle != null));
    }
}
