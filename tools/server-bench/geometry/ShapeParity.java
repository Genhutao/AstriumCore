package com.mcchajian.rt.bukkit;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.zip.GZIPInputStream;
import org.bukkit.block.BlockBehavior;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.VoxelShape;

/** Compare bridge lookups with an unoptimized, position-specific NMS capture. */
public final class ShapeParity {
    private static int lookups, components, collisions, bounds;
    private static int state, kind, x, y, z;

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError("state=" + state + " kind=" + kind
                + " pos=" + x + "," + y + "," + z + " " + reason);
    }

    private static void check(DataInputStream in) throws IOException {
        int count = in.readUnsignedByte();
        VoxelShape shape = BlockShapes.at(state, kind, x, z);
        Collection<BoundingBox> boxes = shape.getBoundingBoxes();
        require(boxes.size() == count, "component count");
        BoundingBox outer = null;
        for (BoundingBox actual : boxes) {
            BoundingBox expected = new BoundingBox(in.readDouble(), in.readDouble(), in.readDouble(),
                    in.readDouble(), in.readDouble(), in.readDouble());
            if (!expected.equals(actual)) require(false, "expected " + expected + ", got " + actual);
            if (outer == null) outer = expected;
            else outer.union(expected);
            components++;
        }
        if (kind == BlockShapes.COLLISION) {
            VoxelShape api = BlockBehavior.collisionShape(state, x, z);
            require(api.getBoundingBoxes().equals(boxes), "collision fast path");
            require(BlockBehavior.isPassable(state) == boxes.isEmpty(), "passability");
            if (outer != null) {
                require(api.overlaps(outer), "shape missed its bounds");
                BoundingBox outside = outer.clone().shift(4, 0, 0);
                require(!api.overlaps(outside), "unexpected overlap");
                Collection<BoundingBox> copy = api.getBoundingBoxes();
                copy.iterator().next().shift(9, 0, 0);
                copy.clear();
                require(api.getBoundingBoxes().equals(boxes), "mutable shape leaked");
            }
            collisions++;
        }
        if (kind == BlockShapes.OUTLINE) {
            BoundingBox expected = outer == null ? new BoundingBox() : outer.shift(x, y, z);
            BoundingBox actual = BlockBehavior.boundingBox(x, y, z, state);
            if (!expected.equals(actual)) require(false, "bounds expected " + expected + ", got " + actual);
            actual.shift(3, 9, 2);
            require(expected.equals(BlockBehavior.boundingBox(x, y, z, state)), "mutable bounds leaked");
            bounds++;
        }
        lookups++;
    }

    public static void main(String[] args) throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(Files.newInputStream(Path.of(args[0])))))) {
            int positions = in.readInt();
            require(positions >= 5, "position count");
            for (int i = 0; i < positions; i++) {
                x = in.readInt();
                y = in.readInt();
                z = in.readInt();
                for (state = 0; state < 29671; state++) {
                    for (kind = 0; kind < 5; kind++) check(in);
                }
            }
            require(in.read() == -1, "trailing oracle data");
        }
        System.out.println("PASS lookups=" + lookups + " components=" + components
                + " collisions=" + collisions + " bounds=" + bounds);
    }
}
