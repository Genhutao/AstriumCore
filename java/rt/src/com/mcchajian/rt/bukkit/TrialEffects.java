package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import java.util.LinkedHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Effect;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.potion.PotionEffectType;

/** Secondary outcomes run only after combat and inventory settlement. */
public final class TrialEffects {
    private TrialEffects() {}

    // Capture before the live mob slot can be released or the player's effects
    // are cleared. Never re-resolve a dead actor via its old pool slot.
    public record Result(LivingEntity source, McWorld world, Location at, double width, double height,
                         boolean infested, boolean oozing, boolean weaving, boolean wind) {}

    private static int depth;

    public static void tick(long now) { TrialWindBlocks.tick(now); }

    static void hurt(McPlayer player) {
        if (depth >= 16 || !player.hasPotionEffect(PotionEffectType.INFESTED) || !(player.getHealth() > 0)) return;
        ++depth;
        try {
            Location at = player.getLocation();
            if (at.getWorld() instanceof McWorld world) {
                NativeBridge.trialOffspring(world.dimensionId(), -1, at.getX(), at.getY(), at.getZ(),
                        player.getWidth(), player.getHeight(), at.getYaw(), at.getPitch());
            }
        } catch (UnsatisfiedLinkError oldHost) {
            // Older bridges still resolve the underlying damage.
        } finally {
            --depth;
        }
    }

    public static Result capture(LivingEntity entity, Location at) {
        if (!(at.getWorld() instanceof McWorld world) || depth >= 16) return null;
        // The native combat path reads Infested at commit for mob targets.
        boolean infested = entity instanceof McPlayer && entity.getLastDamageCause() != null &&
                entity.hasPotionEffect(PotionEffectType.INFESTED);
        boolean oozing = entity.hasPotionEffect(PotionEffectType.OOZING) &&
                !Tag.ENTITY_TYPES_IMMUNE_TO_OOZING.isTagged(entity.getType());
        boolean weaving = entity.hasPotionEffect(PotionEffectType.WEAVING);
        boolean wind = entity.hasPotionEffect(PotionEffectType.WIND_CHARGED);
        if (!infested && !oozing && !weaving && !wind) return null;
        return new Result(entity, world, at.clone(), entity.getWidth(), entity.getHeight(),
                infested, oozing, weaving, wind);
    }

    public static void publish(Result result) {
        if (result == null || depth >= 16) return;
        ++depth;
        try {
            if (result.infested) offspring(result, -1);
            if (result.oozing) {
                Integer maximum = result.world.getGameRuleValue(GameRule.MAX_ENTITY_CRAMMING);
                offspring(result, maximum == null ? 24 : Math.max(0, maximum));
            }
            if (result.weaving && mayWeave(result)) weave(result);
            if (result.wind) TrialWind.burst(result);
        } catch (RuntimeException | LinkageError failure) {
            // Death drops and rewards have already been committed. Do not turn
            // a secondary failure into a retry of the original death.
            System.err.println("[trials] secondary effect failed: " + failure);
        } finally {
            --depth;
        }
    }

    private static void offspring(Result result, int limit) {
        Location at = result.at;
        NativeBridge.trialOffspring(result.world.dimensionId(), limit, at.getX(), at.getY(), at.getZ(),
                result.width, result.height, at.getYaw(), at.getPitch());
    }

    private static boolean mayWeave(Result result) {
        return result.source instanceof McPlayer ||
                !Boolean.FALSE.equals(result.world.getGameRuleValue(GameRule.MOB_GRIEFING));
    }

    private static boolean supported(Block block) {
        return block.isReplaceable() &&
                block.getRelative(BlockFace.DOWN).getBlockData().isFaceSturdy(BlockFace.UP, BlockSupport.FULL);
    }

    private static void weave(Result result) {
        var random = ThreadLocalRandom.current();
        var at = result.at;
        var world = result.world;
        int count = random.nextInt(2, 4);
        var places = new LinkedHashMap<Integer, BlockData>();
        for (int i = 0; i < 15 && places.size() < count; ++i) {
            int key = random.nextInt(27);
            if (places.containsKey(key)) continue;
            int x = at.getBlockX() + key % 3 - 1;
            int y = at.getBlockY() + key / 3 % 3 - 1;
            int z = at.getBlockZ() + key / 9 - 1;
            if (y <= world.getMinHeight() || y >= world.getMaxHeight() || !world.isChunkLoaded(x >> 4,z >> 4)) continue;
            var block = world.getBlockAt(x, y, z);
            if (supported(block)) places.put(key, block.getBlockData());
        }
        for (var entry : places.entrySet()) {
            int key = entry.getKey();
            int x = at.getBlockX() + key % 3 - 1;
            int y = at.getBlockY() + key / 3 % 3 - 1;
            int z = at.getBlockZ() + key / 9 - 1;
            if (!world.isChunkLoaded(x >> 4,z >> 4)) continue;
            var block = world.getBlockAt(x, y, z);
            var old = entry.getValue();
            if (!block.getBlockData().matches(old) || !supported(block)) continue;
            var web = Material.COBWEB.createBlockData();
            var change = new EntityChangeBlockEvent(result.source, block, web);
            var manager = BukkitBridge.pluginManager();
            if (manager != null) manager.call(change);
            if (change.isCancelled() || !mayWeave(result) || !world.isChunkLoaded(x >> 4,z >> 4) ||
                    !block.getBlockData().matches(old) || !supported(block)) continue;
            block.setType(Material.COBWEB);
            if (block.getType() == Material.COBWEB) world.playEffect(block.getLocation(), Effect.SPAWN_COBWEB, 0, 64);
        }
    }
}
