package com.mcchajian.rt.bukkit;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import org.bukkit.util.Vector;

/** Compares the whole traversal, including the first voxel, against BlockGetter.clip. */
public final class RayParity {
    public static void main(String[] args) throws Exception {
        try (var in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(Files.newInputStream(Path.of(args[0])))))) {
            int tests = in.readInt(), hits = 0, errors = 0;
            if (tests != 29671 * 12) throw new AssertionError("oracle size");
            VoxelRay.Contact[] result = new VoxelRay.Contact[1];
            for (int i = 0; i < tests; i++) {
                int state = in.readInt(), x = in.readInt(), y = in.readInt(), z = in.readInt();
                int kind = in.readUnsignedByte(), fluid = in.readUnsignedByte();
                double ox = in.readDouble(), oy = in.readDouble(), oz = in.readDouble();
                double ex = in.readDouble(), ey = in.readDouble(), ez = in.readDouble();
                VoxelRay ray = new VoxelRay(ox, oy, oz, ex, ey, ez);
                result[0] = null;
                ray.walk(-64, 320, (bx, by, bz) -> {
                    if (bx != x || by != y || bz != z || BlockShapes.air(state)) return false;
                    result[0] = ray.cell(state, 0, bx, by, bz, kind,
                            fluid == 2 || (fluid == 1 && BlockShapes.source(state)));
                    return result[0] != null;
                });
                VoxelRay.Contact hit = result[0];
                boolean expected = in.readBoolean();
                String face = expected ? in.readUTF() : "-";
                Vector point = expected ? new Vector(in.readDouble(), in.readDouble(), in.readDouble()) : null;
                if (hit != null) hits++;
                if (expected != (hit != null) || (expected && (!face.equals(hit.face().name())
                        || hit.point().getX() != point.getX() || hit.point().getY() != point.getY()
                        || hit.point().getZ() != point.getZ()))) {
                    if (++errors <= 8) {
                        System.err.println("state=" + state + " case=" + i % 12 + " kind=" + kind
                                + " expected=" + point + " " + face + " got=" + hit);
                    }
                }
            }
            if (errors > 0 || hits == 0 || in.read() != -1) throw new AssertionError("errors=" + errors + " hits=" + hits);
            System.out.println("PASS rays=" + tests + " hits=" + hits);
        }
    }
}
