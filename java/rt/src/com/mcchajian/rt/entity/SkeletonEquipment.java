package com.mcchajian.rt.entity;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.inventory.MobHeadSlot;
import java.lang.reflect.Proxy;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/** The head slot is mutable. The fixed, non-dropping bows and stone swords are read-only. */
final class SkeletonEquipment {
    private SkeletonEquipment() {}

    static boolean supported(EntityType type) {
        return switch (type) {
            case SKELETON, STRAY, BOGGED, PARCHED -> true;
            default -> false;
        };
    }

    static boolean hasHead(EntityType type) {
        return supported(type) || switch (type) {
            case WITHER_SKELETON, ZOMBIE, DROWNED, ZOMBIE_VILLAGER, HUSK, ZOMBIFIED_PIGLIN,
                    PHANTOM, ZOMBIE_HORSE, ZOMBIE_NAUTILUS -> true;
            default -> false;
        };
    }

    private static byte[] access(LivingEntity owner, int op, byte[] data) {
        MobViews.requirePrimary();
        if (!(owner.getWorld() instanceof McWorld world)) return null;
        try {
            // During CreatureSpawnEvent the wire is reserved, but isValid() is still false.
            return NativeBridge.mobHead(world.dimensionId(), owner.getEntityId(), op, data);
        } catch (UnsatisfiedLinkError legacy) {
            if (op == 0) return null;
            throw new UnsupportedOperationException("Native mob head slots are unavailable", legacy);
        }
    }

    static boolean burnFlag(LivingEntity owner, int op) {
        byte[] data = access(owner, op, null);
        if (data == null || data.length != 1) throw new IllegalStateException("Mob is no longer in the world");
        return data[0] != 0;
    }

    private static ItemStack helmet(LivingEntity owner) {
        return MobHeadSlot.decode(access(owner, 0, null));
    }

    private static void setHelmet(LivingEntity owner, ItemStack stack) {
        byte[] value = MobHeadSlot.encode(stack);
        if (access(owner, 1, value) == null) throw new IllegalStateException("Cannot update this mob's head slot");
    }

    static ItemStack item(boolean bow) {
        return new ItemStack(bow ? Material.BOW : Material.AIR);
    }

    static EntityEquipment view(LivingEntity owner) {
        Material weapon = supported(owner.getType()) ? Material.BOW :
                owner.getType() == EntityType.WITHER_SKELETON ? Material.STONE_SWORD : Material.AIR;
        return (EntityEquipment) Proxy.newProxyInstance(EntityEquipment.class.getClassLoader(),
                new Class<?>[] {EntityEquipment.class}, (self, method, args) -> switch (method.getName()) {
            case "getHolder" -> owner;
            case "getItem" -> args[0] == EquipmentSlot.HEAD ? helmet(owner) :
                    new ItemStack(args[0] == EquipmentSlot.HAND && owner.isValid() ? weapon : Material.AIR);
            case "getItemInMainHand", "getItemInHand" -> new ItemStack(owner.isValid() ? weapon : Material.AIR);
            case "getItemInOffHand", "getChestplate", "getLeggings", "getBoots" -> item(false);
            case "getHelmet" -> helmet(owner);
            case "getArmorContents" -> new ItemStack[] {item(false), item(false), item(false), helmet(owner)};
            case "setHelmet" -> {
                setHelmet(owner, (ItemStack)args[0]);
                yield null;
            }
            case "setItem" -> {
                if (args[0] != EquipmentSlot.HEAD) throw new UnsupportedOperationException("Only the head slot is writable");
                setHelmet(owner, (ItemStack)args[1]);
                yield null;
            }
            case "getDropChance", "getItemInMainHandDropChance", "getItemInHandDropChance", "getItemInOffHandDropChance",
                    "getHelmetDropChance", "getChestplateDropChance", "getLeggingsDropChance", "getBootsDropChance" -> 0f;
            case "equals" -> self == args[0];
            case "hashCode" -> System.identityHashCode(self);
            case "toString" -> "SkeletonEquipment[" + owner.getEntityId() + "]";
            default -> throw new UnsupportedOperationException("Unsupported mob equipment operation: " + method.getName());
        });
    }
}
