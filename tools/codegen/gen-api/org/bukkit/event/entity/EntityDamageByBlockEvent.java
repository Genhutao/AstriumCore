package org.bukkit.event.entity;

public class EntityDamageByBlockEvent extends org.bukkit.event.entity.EntityDamageEvent {
    private final org.bukkit.block.Block damager = null;
    private final org.bukkit.block.BlockState damagerState = null;
    public EntityDamageByBlockEvent() throws java.lang.Throwable { super((org.bukkit.entity.Entity) null, (org.bukkit.event.entity.EntityDamageEvent.DamageCause) null, 0d); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.Block getDamager() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.BlockState getDamagerBlockState() { throw new UnsupportedOperationException("stub"); }
}
