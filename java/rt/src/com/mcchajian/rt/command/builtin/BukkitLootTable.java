package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.LootTables;
import com.mcchajian.rt.inventory.BlockHarvest;
import com.mcchajian.rt.inventory.LootInventory;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;

/** Plugin loot holds the resource key, never a stale copy of the table from an old pack. */
public final class BukkitLootTable implements LootTable {
    private static final int SLOTS = 512;
    private record Entry(long generation, NamespacedKey key, BukkitLootTable table) {}
    private static final AtomicReferenceArray<Entry> CACHE = new AtomicReferenceArray<>(SLOTS);
    private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();

    private final NamespacedKey key;
    private final String id;

    private BukkitLootTable(NamespacedKey key) {
        this.key = key;
        id = key.toString();
    }

    public static LootTable lookup(NamespacedKey key) {
        if (key == null) throw new IllegalArgumentException("NamespacedKey cannot be null");
        long generation = CommandFunctions.resourceGeneration();
        int hash = key.hashCode();
        int slot = (hash ^ hash >>> 16) & (SLOTS - 1);
        Entry entry = CACHE.get(slot);
        if (entry != null && entry.generation == generation && entry.key.equals(key)) return entry.table;
        if (!LootTables.exists(key.toString())) return null;
        var table = new BukkitLootTable(key);
        CACHE.set(slot, new Entry(generation, key, table));
        return table;
    }

    @Override public NamespacedKey getKey() { return key; }
    @Override public String toString() { return id; }
    @Override public int hashCode() { return key.hashCode(); }
    @Override public boolean equals(Object value) {
        return value instanceof BukkitLootTable other && other.key.equals(key);
    }

    private static boolean burning(Entity entity) {
        if (entity == null) return false;
        try {
            return entity.getFireTicks() > 0;
        } catch (UnsupportedOperationException | IllegalStateException unavailable) {
            return false;
        }
    }

    private static int enter() {
        Integer previous = DEPTH.get();
        int depth = previous == null ? 0 : previous;
        if (depth >= 16) throw new IllegalStateException("Too many nested loot calls");
        DEPTH.set(depth + 1);
        return depth;
    }

    private static void leave(int previous) {
        if (previous == 0) DEPTH.remove();
        else DEPTH.set(previous);
    }

    /** A null tool bypasses the tier check, as in CraftBlock and CraftBlockState.
     * Explicit air, a real empty hand or the wrong tier can still fail it. */
    public static boolean canHarvest(int state, ItemStack tool) {
        if (tool == null) return true;
        String id = BlockStates.blockIdOfState(state);
        return id != null && BlockHarvest.isCorrectTool(id, state, BlockHarvest.heldOf(tool));
    }

    /** Match the queried snapshot, even when its live position has changed. */
    public static List<ItemStack> blockDrops(int state, ItemStack tool, Entity entity,
                                             org.bukkit.Location origin) {
        if (BlockStates.isAir(state) || !canHarvest(state, tool)) return List.of();
        int previous = enter();
        try {
            int dimension = origin != null && origin.getWorld() instanceof McWorld live ? live.dimensionId() : 0;
            return LootTables.evaluateBlock(BlockStates.blockIdOfState(state), BlockStates.statePropsOf(state),
                    LootTables.ToolInfo.forCommand(tool), BlockStates.statePropsKnown(state),
                    entity == null ? null : EntityQueries.type(entity), burning(entity),
                    origin == null ? null : condition -> PredicateLocation.matchesLoot(condition, dimension, origin));
        } finally {
            leave(previous);
        }
    }

    /** A game catch uses the actual tool and the open-water history of this approach. */
    public static List<ItemStack> fishing(org.bukkit.Location origin, ItemStack rod, float luck, boolean openWater) {
        int dimension = ((McWorld) origin.getWorld()).dimensionId();
        return LootTables.apiRoll("minecraft:gameplay/fishing", ThreadLocalRandom.current(), luck,
                condition -> PredicateLocation.matchesLoot(condition, dimension, origin),
                "minecraft:fishing_bobber", false, 0, false, false, LootTables.ToolInfo.forCommand(rod), openWater);
    }

    @SuppressWarnings("deprecation")
    private List<ItemStack> roll(Random rng, LootContext context) {
        if (context == null) throw new IllegalArgumentException("LootContext cannot be null");
        var origin = context.getLocation();
        if (origin.getWorld() == null) throw new IllegalArgumentException("Loot world unavailable");
        int dimension = origin.getWorld() instanceof McWorld world ? world.dimensionId() : 0;
        Entity entity = context.getLootedEntity();
        var killer = context.getKiller();
        ItemStack weapon = null;
        if (killer != null) {
            var inventory = killer.getInventory();
            weapon = inventory instanceof PlayerInventoryImpl live
                    ? live.copyForCommand(-1) : inventory.getItemInMainHand();
        }
        int looting = context.getLootingModifier();
        if (looting == LootContext.DEFAULT_LOOT_MODIFIER) {
            looting = weapon == null ? 0 : weapon.getEnchantmentLevel(Enchantment.LOOTING);
        }
        boolean smelts = weapon != null && weapon.getEnchantmentLevel(Enchantment.FIRE_ASPECT) > 0;
        return LootTables.apiRoll(id, rng, context.getLuck(),
                condition -> PredicateLocation.matchesLoot(condition, dimension, origin),
                entity == null ? null : EntityQueries.type(entity), killer != null, looting, burning(entity), smelts,
                null, entity instanceof org.bukkit.entity.FishHook hook ? hook.isInOpenWater() : null);
    }

    @Override public Collection<ItemStack> populateLoot(Random random, LootContext context) {
        int previous = enter();
        try {
            return roll(random == null ? ThreadLocalRandom.current() : random, context);
        } finally {
            leave(previous);
        }
    }

    @Override public void fillInventory(Inventory inventory, Random random, LootContext context) {
        if (inventory == null) throw new IllegalArgumentException("Inventory cannot be null");
        int previous = enter();
        try {
            Random rng = random == null ? ThreadLocalRandom.current() : random;
            List<ItemStack> loot = roll(rng, context);
            if (LootGenerateEvent.getHandlerList().getRegisteredListeners().length > 0) {
                var event = new LootGenerateEvent(context.getLocation().getWorld(), context.getLootedEntity(),
                        inventory.getHolder(false), this, context, loot, true);
                Bukkit.getPluginManager().callEvent(event);
                if (event.isCancelled()) return;
            }
            LootInventory.fill(inventory, loot, rng);
        } finally {
            leave(previous);
        }
    }
}
