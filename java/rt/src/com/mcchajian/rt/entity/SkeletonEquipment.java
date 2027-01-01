package com.mcchajian.rt.entity;

import java.lang.reflect.Proxy;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** Native archers currently wield one fixed, non-dropping bow. Return independent item snapshots. */
final class SkeletonEquipment {
    private SkeletonEquipment() {}

    static boolean supported(EntityType type) {
        return switch (type) {
            case SKELETON, STRAY, BOGGED, PARCHED -> true;
            default -> false;
        };
    }

    static ItemStack item(boolean bow) {
        return new ItemStack(bow ? Material.BOW : Material.AIR);
    }

    static EntityEquipment view(LivingEntity owner) {
        return (EntityEquipment) Proxy.newProxyInstance(EntityEquipment.class.getClassLoader(),
                new Class<?>[] {EntityEquipment.class}, (self, method, args) -> switch (method.getName()) {
            case "getHolder" -> owner;
            case "getItem" -> item(args[0] == EquipmentSlot.HAND && owner.isValid());
            case "getItemInMainHand", "getItemInHand" -> item(owner.isValid());
            case "getItemInOffHand", "getHelmet", "getChestplate", "getLeggings", "getBoots" -> item(false);
            case "getArmorContents" -> new ItemStack[] {item(false), item(false), item(false), item(false)};
            case "getDropChance", "getItemInMainHandDropChance", "getItemInHandDropChance", "getItemInOffHandDropChance",
                    "getHelmetDropChance", "getChestplateDropChance", "getLeggingsDropChance", "getBootsDropChance" -> 0f;
            case "equals" -> self == args[0];
            case "hashCode" -> System.identityHashCode(self);
            case "toString" -> "SkeletonEquipment[" + owner.getEntityId() + "]";
            default -> throw new UnsupportedOperationException("Read-only skeleton equipment: " + method.getName());
        });
    }
}
