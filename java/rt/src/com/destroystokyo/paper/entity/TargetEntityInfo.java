package com.destroystokyo.paper.entity;

import org.bukkit.entity.Entity;
import org.bukkit.util.Vector;

@Deprecated
public class TargetEntityInfo {
    private final Entity entity;
    private final Vector hit;

    public TargetEntityInfo(Entity entity, Vector hit) {
        this.entity = entity;
        this.hit = hit;
    }

    public Entity getEntity() { return entity; }
    public Vector getHitVector() { return hit; }
}
