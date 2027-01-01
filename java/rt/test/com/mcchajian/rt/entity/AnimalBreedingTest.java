package com.mcchajian.rt.entity;

import com.mcchajian.rt.inventory.InventoryBridge;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import java.lang.reflect.Proxy;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.entity.Animals;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityEnterLoveModeEvent;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.inventory.ItemStack;

/** Standalone Java check in a clean world, independent of a running native host. */
public final class AnimalBreedingTest {
    private static void check(boolean value, String context) {
        if (!value) throw new AssertionError(context);
    }

    private static Animals handle() {
        return (Animals)Proxy.newProxyInstance(Animals.class.getClassLoader(), new Class<?>[]{Animals.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getType")) return EntityType.COW;
                    throw new AssertionError(method.getName());
                });
    }

    private static void events() {
        var first = handle();
        var second = handle();
        var child = handle();
        var love = new EntityEnterLoveModeEvent(first, null, 600);
        EntityEvent generic = love;
        check(generic.getEntity() == first && love.getEntity() == first && love.getHumanEntity() == null
                && !love.isCancelled() && love.getTicksInLove() == 600, "love constructor and bridge");
        love.setCancelled(true);
        love.setTicksInLove(480);
        check(love.isCancelled() && love.getTicksInLove() == 480, "love edit and cancellation");
        var stack = new ItemStack(Material.WHEAT);
        var event = new EntityBreedEvent(child, first, second, null, stack, 5);
        generic = event;
        check(generic.getEntity() == child && event.getEntity() == child && event.getEntityType() == EntityType.COW
                && event.getMother() == first && event.getFather() == second && event.getBreeder() == null
                && event.getBredWith() == stack && event.getExperience() == 5 && !event.isCancelled(), "breed view");
        check(event.getHandlers() == EntityBreedEvent.getHandlerList()
                && love.getHandlers() == EntityEnterLoveModeEvent.getHandlerList()
                && event.getHandlers() != love.getHandlers(), "handler lists");
        event.setExperience(0);
        event.setCancelled(true);
        try {
            event.setExperience(-1);
            throw new AssertionError("negative XP");
        } catch (IllegalArgumentException expected) {
            check(event.getExperience() == 0 && event.isCancelled(), "negative XP mutated the event");
        }
        check(MobViews.origin(4) == CreatureSpawnEvent.SpawnReason.BREEDING
                && MobViews.origin(3) == CreatureSpawnEvent.SpawnReason.EGG, "spawn origin");
    }

    public static void main(String[] args) {
        var foods = Map.ofEntries(
                Map.entry(EntityType.COW, Tag.ITEMS_COW_FOOD),
                Map.entry(EntityType.MOOSHROOM, Tag.ITEMS_COW_FOOD),
                Map.entry(EntityType.CHICKEN, Tag.ITEMS_CHICKEN_FOOD),
                Map.entry(EntityType.PIG, Tag.ITEMS_PIG_FOOD),
                Map.entry(EntityType.SHEEP, Tag.ITEMS_SHEEP_FOOD),
                Map.entry(EntityType.GOAT, Tag.ITEMS_GOAT_FOOD),
                Map.entry(EntityType.RABBIT, Tag.ITEMS_RABBIT_FOOD),
                Map.entry(EntityType.ARMADILLO, Tag.ITEMS_ARMADILLO_FOOD),
                Map.entry(EntityType.BEE, Tag.ITEMS_BEE_FOOD),
                Map.entry(EntityType.CAMEL, Tag.ITEMS_CAMEL_FOOD),
                Map.entry(EntityType.FOX, Tag.ITEMS_FOX_FOOD),
                Map.entry(EntityType.OCELOT, Tag.ITEMS_OCELOT_FOOD),
                Map.entry(EntityType.STRIDER, Tag.ITEMS_STRIDER_FOOD));
        int compared = 0, accepted = 0;
        for (var food : foods.entrySet()) {
            var type = food.getKey();
            check(Animals.class.isAssignableFrom(type.getEntityClass()), "missing animal API for " + type);
            for (var material : Material.values()) {
                boolean expected = food.getValue().isTagged(material);
                check(AnimalFoods.matches(type, material) == expected, type + "/" + material);
                ++compared;
                if (!expected) continue;
                int id = ItemRegistryIds.idOf(material);
                check(id > 0 && InventoryBridge.placementMaterial(id) == material
                        && AnimalFoods.matches(type, new ItemStack(material, 1)), "wire item " + material);
                ++accepted;
            }
        }
        check(!AnimalFoods.matches(EntityType.COW, new ItemStack(Material.WHEAT, 0))
                && !AnimalFoods.matches(EntityType.COW, null)
                && !AnimalFoods.matches(EntityType.ZOMBIE, Material.WHEAT)
                && !AnimalFoods.matches(EntityType.COW, new ItemStack(Material.CARROT)), "invalid foods");
        events();
        System.out.println("PASS species=" + foods.size() + " comparisons=" + compared + " accepted=" + accepted);
    }
}
