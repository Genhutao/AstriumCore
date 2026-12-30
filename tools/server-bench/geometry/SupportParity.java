package com.mcchajian.rt.bukkit;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockSupport;

/** Verify the two independent data exporters with every axial face and support predicate. */
public final class SupportParity {
    public static void main(String[] args) throws Exception {
        int tests = 0;
        BlockFace[] directions = {BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH,
                BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST};
        BlockSupport[] types = {BlockSupport.FULL, BlockSupport.CENTER, BlockSupport.RIGID};
        try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(args[0]))))) {
            for (int state = 0; state < 29671; ++state) {
                int mask = input.readInt();
                for (var face : directions) {
                    for (var type : types) {
                        if (BlockDataFaces.sturdy(state, face, type) != ((mask & 1) != 0)) {
                            throw new AssertionError("state=" + state + " face=" + face + " type=" + type);
                        }
                        ++tests;
                        mask >>>= 1;
                    }
                }
            }
            if (input.read() != -1) throw new AssertionError("Unexpected state count");
        }
        System.out.println("PASS Bukkit face support tests=" + tests);
    }
}
