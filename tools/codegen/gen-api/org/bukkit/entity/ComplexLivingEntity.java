package org.bukkit.entity;

public interface ComplexLivingEntity extends org.bukkit.entity.LivingEntity {
    java.util.Set<org.bukkit.entity.ComplexEntityPart> getParts();
}
