package com.mcchajian.rt.entity;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.inventory.VillagerTrades;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.entity.Villager;
import org.bukkit.entity.memory.MemoryKey;
import org.bukkit.event.entity.VillagerCareerChangeEvent;
import org.bukkit.inventory.MerchantRecipe;

/** Live Bukkit villager operations, including optimistic updates from listeners. */
public final class VillagerActions {
    private VillagerActions() {}

    private static VillagerState current(Villager villager) {
        var state = VillagerState.read(villager);
        if (state == null) throw new IllegalStateException("Villager is no longer in the world");
        return state;
    }

    private static void committed(boolean result) {
        if (!result) throw new IllegalStateException("Villager changed during operation");
    }

    @SuppressWarnings("unchecked")
    static Object invoke(Villager v, String operation, Object[] args) {
        var state = current(v);
        return switch (operation) {
            case "getMemory" -> memory(v,(MemoryKey<?>)args[0],false,null);
            case "setMemory" -> memory(v,(MemoryKey<?>)args[0],true,args[1]);
            case "getProfession" -> state.profession();
            case "getVillagerLevel" -> state.level();
            case "getVillagerType" -> state.type();
            case "getVillagerExperience" -> state.experience();
            case "getRestocksToday" -> state.restocks();
            case "setProfession" -> {
                var job = (Villager.Profession) args[0];
                if (job != state.profession()) {
                    // The ledger owns both offers and player reputation. Preserve
                    // that envelope; reset() only replaces offers for the new job.
                    committed(state.apply(state.type(),job,state.level(),state.experience(),state.restocks(),null));
                    VillagerTrades.reset(v);
                }
                yield null;
            }
            case "setVillagerType" -> {
                committed(state.apply((Villager.Type)args[0],state.profession(),
                        state.level(),state.experience(),state.restocks(),null));
                yield null;
            }
            case "setVillagerLevel" -> {
                committed(state.apply((int)args[0],state.experience(),state.restocks(),null));
                yield null;
            }
            case "setVillagerExperience" -> {
                committed(state.apply(state.level(),(int)args[0],state.restocks(),null));
                yield null;
            }
            case "setRestocksToday" -> {
                committed(state.apply(state.level(),state.experience(),(int)args[0],null));
                yield null;
            }
            case "increaseLevel" -> {
                int amount = (int)args[0];
                if (amount <= 0 || amount > 5-state.level())
                    throw new IllegalArgumentException("Villager level would be outside 1..5");
                boolean employed = state.profession() != Villager.Profession.NONE &&
                        state.profession() != Villager.Profession.NITWIT;
                if (!employed) {
                    committed(state.apply(state.level()+amount,state.experience(),state.restocks(),null));
                    yield false;
                }
                for (int step=0; step<amount; ++step) {
                    var before = step == 0 ? state : current(v);
                    if (before.profession() != state.profession() || before.level() != state.level()+step)
                        throw new IllegalStateException("Villager changed profession or level during promotion");
                    committed(before.apply(before.level()+1,before.experience(),before.restocks(),null));
                    VillagerTrades.addTrades(v,2);
                }
                yield true;
            }
            case "addTrades" -> {
                int count = (int)args[0];
                if (count <= 0) throw new IllegalArgumentException("Trade count must be positive");
                yield VillagerTrades.addTrades(v,count);
            }
            case "resetOffers" -> { VillagerTrades.reset(v); yield null; }
            case "restock" -> { VillagerTrades.restock(v); yield null; }
            case "updateDemand" -> { VillagerTrades.updateDemand(v); yield null; }
            case "getReputation", "getReputations", "setReputation", "setReputations", "clearReputations" ->
                    VillagerTrades.reputation(v,operation,args);
            case "getRecipes" -> VillagerTrades.book(v).getRecipes();
            case "getRecipe" -> VillagerTrades.book(v).getRecipe((int)args[0]);
            case "setRecipes" -> { VillagerTrades.book(v).setRecipes((List<MerchantRecipe>)args[0]); yield null; }
            case "setRecipe" -> { VillagerTrades.book(v).setRecipe((int)args[0],(MerchantRecipe)args[1]); yield null; }
            case "getRecipeCount" -> VillagerTrades.book(v).getRecipeCount();
            case "isTrading" -> VillagerTrades.book(v).isTrading();
            case "getTrader" -> VillagerTrades.book(v).getTrader();
            case "shakeHead" -> {
                committed(NativeBridge.villagerShake(((McWorld)v.getWorld()).dimensionId(),v.getEntityId()));
                yield null;
            }
            default -> throw new UnsupportedOperationException("Unsupported villager operation: " + operation);
        };
    }

    /** Never expose a mutable reference to the resident's own destination. */
    private static Location memory(Villager actor, MemoryKey<?> key, boolean write, Object value) {
        if (key == null) throw new IllegalArgumentException("Missing memory key");
        int index = key == MemoryKey.HOME ? 0 : key == MemoryKey.JOB_SITE ? 1 :
                key == MemoryKey.POTENTIAL_JOB_SITE ? 2 : -1;
        if (index < 0) {
            if (write) throw new UnsupportedOperationException("Unsupported villager memory " + key.getKey());
            return null;
        }
        var world = (McWorld)actor.getWorld();
        long packed = 0;
        if (write && value != null) {
            if (!(value instanceof Location location) || location.getWorld() != world ||
                    !(Math.abs(location.getX()) <= 30000000 && Math.abs(location.getZ()) <= 30000000 &&
                      location.getY() >= world.getMinHeight() && location.getY() < world.getMaxHeight()))
                throw new IllegalArgumentException("Invalid villager destination");
            packed = ((location.getBlockX() & 0x3ffffffL) << 38) | ((location.getBlockZ() & 0x3ffffffL) << 12)
                    | (location.getBlockY() & 4095L);
        }
        int action = !write ? 0 : value == null ? 2 : 1;
        var result = NativeBridge.villagerMemory(world.dimensionId(),actor.getEntityId(),index,action,packed);
        if (write) {
            if (result != 1) throw new IllegalArgumentException("Invalid or occupied villager destination");
            return null;
        }
        return result == Long.MIN_VALUE ? null :
                new Location(world,result >> 38, result << 52 >> 52, result << 26 >> 38);
    }

    /** Returns the requested or amended job id. The caller rechecks the physical site and revision. */
    public static int career(int dimension, int wire, int job) {
        var jobs = Villager.Profession.values();
        if (job < 0 || job >= jobs.length) return -1;
        var actor = MobViews.villager(dimension,wire);
        if (actor == null) return -1;
        var reason = job == 0 ? VillagerCareerChangeEvent.ChangeReason.LOSING_JOB :
                VillagerCareerChangeEvent.ChangeReason.EMPLOYED;
        var event = new VillagerCareerChangeEvent(actor,jobs[job],reason);
        var manager = BukkitBridge.pluginManager();
        if (manager != null) manager.call(event);
        if (event.isCancelled() || !actor.isValid()) return -1;
        int selected = event.getProfession().ordinal();
        return selected >= 0 && selected < jobs.length && jobs[selected] == event.getProfession() ? selected : -1;
    }

    public static void work(int dimension, int wire, boolean restock) {
        var actor = MobViews.villager(dimension,wire);
        if (actor == null) return;
        if (restock) VillagerTrades.restock(actor);
        else VillagerTrades.reset(actor);
    }
}
