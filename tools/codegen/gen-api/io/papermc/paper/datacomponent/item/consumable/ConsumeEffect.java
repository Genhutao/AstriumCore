package io.papermc.paper.datacomponent.item.consumable;

public interface ConsumeEffect {
    static io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.TeleportRandomly teleportRandomlyEffect(float p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.RemoveStatusEffects removeEffects(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.potion.PotionEffectType> p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.PlaySound playSoundConsumeEffect(net.kyori.adventure.key.Key p0) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.ClearAllStatusEffects clearAllStatusEffects() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.ApplyStatusEffects applyStatusEffects(java.util.List<org.bukkit.potion.PotionEffect> p0, float p1) { throw new UnsupportedOperationException("stub"); }
    public interface TeleportRandomly extends io.papermc.paper.datacomponent.item.consumable.ConsumeEffect {
        float diameter();
    }
    public interface RemoveStatusEffects extends io.papermc.paper.datacomponent.item.consumable.ConsumeEffect {
        io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.potion.PotionEffectType> removeEffects();
    }
    public interface PlaySound extends io.papermc.paper.datacomponent.item.consumable.ConsumeEffect {
        net.kyori.adventure.key.Key sound();
    }
    public interface ClearAllStatusEffects extends io.papermc.paper.datacomponent.item.consumable.ConsumeEffect {
    }
    public interface ApplyStatusEffects extends io.papermc.paper.datacomponent.item.consumable.ConsumeEffect {
        java.util.List<org.bukkit.potion.PotionEffect> effects();
        float probability();
    }
}
