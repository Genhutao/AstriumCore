package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.builtin.BlockStates;
import com.mcchajian.rt.command.builtin.BukkitLootTable;
import com.mcchajian.rt.inventory.BlockExperience;
import com.mcchajian.rt.inventory.ItemComponentCodec;
import com.mcchajian.rt.inventory.ItemMetaImpl;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.BlockBehavior;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;

/** Read the loot context once. The play bridge reserves all resulting entities
 * before it conditionally removes the live block and a matching other half. */
final class NaturalBlockBreak {
    private NaturalBlockBreak() {}
    private static final int MAX_DROPS = 128;
    private static final int FIRE = 1009, DESTROY = 2001;

    static boolean apply(McBlock block, ItemStack tool, boolean effects, boolean experience, boolean force) {
        if (!(block.getWorld() instanceof McWorld world)) {
            throw new IllegalStateException("Natural block breaks require a live world");
        }
        int x = block.getX(), y = block.getY(), z = block.getZ();
        long[] change = McBlock.prepareChange(world, x, y, z, 0);
        if (change == null || BlockStates.isAir((int) change[1])) return false;
        int state = (int) change[1];
        Material material = BlockRegistry.materialOfState(state);
        if (material == Material.WATER || material == Material.LAVA) return false;
        boolean harvest = BukkitLootTable.canHarvest(state, tool);
        Map<String, String> props = BlockStates.statePropsOf(state);
        int after = replacement(block, world.dimensionId(), material, props, tool, harvest);
        int sibling = sibling(block, props);
        int lootState = state;
        // Only the lower half of a door/plant and the head of a bed carry
        // their item. A stale or unrelated neighbor is never an extra drop.
        if (sibling > 0 && material == BlockRegistry.materialOfState(sibling)) {
            Map<String, String> other = BlockStates.statePropsOf(sibling);
            boolean vertical = "upper".equals(props.get("half")) && "lower".equals(other.get("half")) &&
                    props.entrySet().stream().allMatch(entry -> entry.getKey().equals("half") ||
                            entry.getKey().equals("waterlogged") || entry.getValue().equals(other.get(entry.getKey())));
            boolean bed = "foot".equals(props.get("part")) && "head".equals(other.get("part")) &&
                    props.get("facing").equals(other.get("facing"));
            if (vertical || bed) lootState = sibling;
        }
        final List<ItemStack> loot;
        try {
            loot = harvest ? block.dropsAt(lootState, tool, null) : List.of();
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException unsupported) {
            // A stale or unrepresentable portable inventory must stay in the world.
            if (com.mcchajian.rt.inventory.ContainerContents.isShulker(material)) return false;
            throw unsupported;
        }
        int xp = harvest && experience ? BlockExperience.sample(material, tool) : 0;
        int event = 0;
        if (force || (harvest && effects)) {
            event = material == Material.FIRE || material == Material.SOUL_FIRE ? FIRE : DESTROY;
        }

        int count = 0;
        for (ItemStack item : loot) {
            if (item == null || item.isEmpty()) continue;
            if (item.getAmount() > (MAX_DROPS - count) * 64) return false;
            count += (item.getAmount() + 63) / 64;
        }
        int[] stacks = new int[count * 2];
        byte[][] patches = new byte[count][];
        int index = 0;
        for (ItemStack item : loot) {
            if (item == null || item.isEmpty()) continue;
            int id = item.isModItem() ? item.getModItemRuntimeId() : ItemRegistryIds.idOf(item.getType());
            if (id <= 0) return false;
            byte[] patch = null;
            if (item.hasItemMeta()) {
                if (!(item.getItemMeta() instanceof ItemMetaImpl meta)) return false;
                patch = ItemComponentCodec.encodePatch(meta);
                if (Arrays.equals(patch, ItemComponentCodec.EMPTY_PATCH)) patch = null;
            }
            for (int remaining = item.getAmount(); remaining > 0; remaining -= 64) {
                stacks[index * 2] = id;
                stacks[index * 2 + 1] = Math.min(remaining, 64);
                patches[index++] = patch;
            }
        }
        // An insufficient harvest tier still removes the block, returning false.
        return NativeBridge.worldBreakNaturally(world.dimensionId(), x, y, z, state, after,
                change[2], sibling, stacks, patches, xp, event) && harvest;
    }

    private static int replacement(McBlock block, int dimension, Material material, Map<String, String> props,
                                   ItemStack tool, boolean harvest) {
        if ("true".equals(props.get("waterlogged")) || material == Material.KELP ||
                material == Material.KELP_PLANT || material == Material.SEAGRASS ||
                material == Material.TALL_SEAGRASS || material == Material.BUBBLE_COLUMN) {
            return BlockRegistry.stateOfMaterial(Material.WATER);
        }
        if (harvest && material == Material.ICE && dimension != 1 &&
                (tool == null || tool.getEnchantmentLevel(Enchantment.SILK_TOUCH) == 0)) {
            int below = block.stateAt(0, -1, 0);
            Material base = BlockRegistry.materialOfState(below);
            if (BlockBehavior.isSolid(below) || base == Material.WATER || base == Material.LAVA)
                return BlockRegistry.stateOfMaterial(Material.WATER);
        }
        if (harvest && material == Material.TURTLE_EGG) {
            int eggs = Integer.parseInt(props.getOrDefault("eggs", "1"));
            if (eggs > 1) return RegistryBlockData.stateOf(Bukkit.createBlockData(
                    "minecraft:turtle_egg[eggs=" + (eggs - 1) + ",hatch=" + props.getOrDefault("hatch", "0") + "]"));
        }
        return 0;
    }

    private static int sibling(McBlock block, Map<String, String> props) {
        if ("lower".equals(props.get("half"))) return block.stateAt(0, 1, 0);
        if ("upper".equals(props.get("half"))) return block.stateAt(0, -1, 0);
        String part = props.get("part");
        if (part == null) return -1;
        int direction = part.equals("foot") ? 1 : -1;
        return switch (props.getOrDefault("facing", "")) {
            case "north" -> block.stateAt(0, 0, -direction);
            case "south" -> block.stateAt(0, 0, direction);
            case "east" -> block.stateAt(direction, 0, 0);
            case "west" -> block.stateAt(-direction, 0, 0);
            default -> -1;
        };
    }
}
