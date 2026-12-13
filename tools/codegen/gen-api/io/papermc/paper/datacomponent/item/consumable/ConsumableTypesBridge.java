package io.papermc.paper.datacomponent.item.consumable;

public interface ConsumableTypesBridge {
    java.util.Optional<io.papermc.paper.datacomponent.item.consumable.ConsumableTypesBridge> BRIDGE = null;
    static io.papermc.paper.datacomponent.item.consumable.ConsumableTypesBridge bridge() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.ApplyStatusEffects applyStatusEffects(java.util.List<org.bukkit.potion.PotionEffect> p0, float p1);
    io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.RemoveStatusEffects removeStatusEffects(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.potion.PotionEffectType> p0);
    io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.ClearAllStatusEffects clearAllStatusEffects();
    io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.PlaySound playSoundEffect(net.kyori.adventure.key.Key p0);
    io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.TeleportRandomly teleportRandomlyEffect(float p0);
}
