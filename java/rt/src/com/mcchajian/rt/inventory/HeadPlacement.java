package com.mcchajian.rt.inventory;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.BlockStateCatalog;
import java.util.Map;
import org.bukkit.Material;

/** Standing heads use sixteen rotations, wall heads use a different block. */
final class HeadPlacement {
    private HeadPlacement() {}

    static int stateFor(Material item, int face, float yaw) {
        Material wall = switch (item) {
            case WITHER_SKELETON_SKULL -> Material.WITHER_SKELETON_WALL_SKULL;
            case SKELETON_SKULL -> Material.SKELETON_WALL_SKULL;
            case PLAYER_HEAD -> Material.PLAYER_WALL_HEAD;
            case ZOMBIE_HEAD -> Material.ZOMBIE_WALL_HEAD;
            case CREEPER_HEAD -> Material.CREEPER_WALL_HEAD;
            case PIGLIN_HEAD -> Material.PIGLIN_WALL_HEAD;
            case DRAGON_HEAD -> Material.DRAGON_WALL_HEAD;
            default -> null;
        };
        if (wall == null) return PlacementStateTable.stateFor(item, face, PlacementStateTable.yawBucket(yaw));
        if (face < 1 || face > 5 || !Float.isFinite(yaw)) return PlacementStateTable.NOT_PLACEABLE;
        int block = BlockRegistry.blockIndexOfDirect(face == 1 ? item : wall);
        if (block < 0) return PlacementStateTable.NOT_PLACEABLE;
        int base = BlockRegistry.defaultState(block);
        var property = switch (face) {
            case 1 -> Map.of("rotation", Integer.toString(Math.round(yaw * 16f / 360f) & 15));
            case 2 -> Map.of("facing", "north");
            case 3 -> Map.of("facing", "south");
            case 4 -> Map.of("facing", "west");
            default -> Map.of("facing", "east");
        };
        int state = BlockStateCatalog.definition(block).with(base, property);
        return state > 0 ? state : PlacementStateTable.NOT_PLACEABLE;
    }
}
