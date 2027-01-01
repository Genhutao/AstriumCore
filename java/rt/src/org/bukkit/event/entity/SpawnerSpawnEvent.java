package org.bukkit.event.entity;

import org.bukkit.block.CreatureSpawner;
import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;

/** Dispatched before the creature is admitted to the world. */
public class SpawnerSpawnEvent extends EntitySpawnEvent {
    private final CreatureSpawner spawner;

    public SpawnerSpawnEvent(Entity entity, CreatureSpawner spawner) {
        super(entity);
        this.spawner = spawner;
    }

    public CreatureSpawner getSpawner() { return spawner; }
    public static HandlerList getHandlerList() { return EntitySpawnEvent.getHandlerList(); }
}
