package com.mcchajian.rt.inventory;

import java.util.LinkedHashMap;
import org.bukkit.GameMode;
import org.bukkit.inventory.ItemStack;
import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.PlayerProtection;
import com.mcchajian.rt.command.builtin.BlockStates;
import com.mcchajian.rt.inventory.PlayerInventoryImpl.MiningHand;
import com.mcchajian.rt.player.PlayerRegistry;

/**
 * One packet, two consumers: the host tick charges the approved break and
 * the connection later evaluates loot, even if that break wore the tool out.
 * Never hold the queue monitor while reading an inventory or calling plugins.
 */
public final class MiningBreak {
    private record Key(int actor, int dimension, int x, int y, int z, int state) {}
    private static final LinkedHashMap<Key, MiningBreak> PENDING = new LinkedHashMap<>();
    private static final int LIMIT = 4096;
    private static final long TTL_NS = 3_000_000_000L; // Native drop confirmation normally takes 600 ms.

    private final Key key;
    private final MiningHand hand;
    private final long created;
    private boolean claimed, evaluated;

    private MiningBreak(Key key, MiningHand hand, long now) {
        this.key = key;
        this.hand = hand;
        this.created = now;
    }

    // An enqueue failure, rollback or drop veto need not have a second callback.
    private static void expire(long now) {
        while (!PENDING.isEmpty() && now - PENDING.firstEntry().getValue().created >= TTL_NS) {
            PENDING.pollFirstEntry();
        }
    }

    static void capture(int actor, int dimension, int x, int y, int z, int state) {
        var inventory = actor > 0 ? InventoryBridge.inventoryOf(actor) : null;
        if (inventory == null || state <= 0) return;
        var hand = inventory.captureMiningHand();
        var key = new Key(actor, dimension, x, y, z, state);
        synchronized (PENDING) {
            long now = System.nanoTime();
            expire(now);
            PENDING.putLast(key, new MiningBreak(key, hand, now));
            if (PENDING.size() > LIMIT) PENDING.pollFirstEntry();
        }
    }

    /** A managed break supplies its own drop and has no delayed loot sweep. */
    public static MiningBreak claim(int actor, int dimension, int x, int y, int z, int state, boolean managed) {
        if (actor <= 0 || state <= 0) return null;
        synchronized (PENDING) {
            expire(System.nanoTime());
            var result = PENDING.get(new Key(actor, dimension, x, y, z, state));
            if (result == null || result.claimed) return null;
            result.claimed = true;
            if (managed || result.evaluated) PENDING.remove(result.key);
            return result;
        }
    }

    static MiningBreak forDrop(int actor, int dimension, int x, int y, int z, int state) {
        synchronized (PENDING) {
            expire(System.nanoTime());
            var result = PENDING.get(new Key(actor, dimension, x, y, z, state));
            if (result == null || result.evaluated) return null;
            result.evaluated = true;
            if (result.claimed) PENDING.remove(result.key);
            return result;
        }
    }

    /** Read only. Empty hand is a real snapshot and must not fall back to a newly selected tool. */
    public ItemStack original() {
        return hand == null ? null : hand.item().before();
    }

    /** Use the captured hand, including the last use of a worn-out tool. */
    public int experience() {
        if (!BlockRegistry.hasTable()) return 0;
        var block = BlockRegistry.materialOfState(key.state);
        int amount = BlockExperience.sample(block, original());
        return amount > 0 && BlockHarvest.isCorrectTool(block, BlockHarvest.heldOf(original())) ? amount : 0;
    }

    /** Host tick only, after the listeners and any managed two-block commit. */
    public void commit(int experience) {
        var player = PlayerRegistry.get(key.actor);
        if (player == null || !player.isOnline() || player.getGameMode() != GameMode.SURVIVAL ||
                player.getWorld() != BukkitBridge.world(key.dimension)) return;
        // Neither the item-drop flag nor a last-use hand replacement cancels
        // the experience chosen by the listeners for the accepted break.
        if (experience > 0) {
            var trigger = player.getUniqueId();
            if (!NativeBridge.worldBlockExperience(key.dimension, key.x, key.y, key.z, experience,
                    trigger.getMostSignificantBits(), trigger.getLeastSignificantBits())) {
                System.err.println("[mining] experience pool full at " + key + ", amount=" + experience);
            }
        }
        if (hand == null || original().isModItem()) return;
        int amount = BlockHarvest.damagePerBlock(original(), BlockStates.blockIdOfState(key.state), key.state);
        if (amount > 0) PlayerProtection.miningWear(player, hand, amount);
    }
}
