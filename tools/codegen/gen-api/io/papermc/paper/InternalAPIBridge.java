package io.papermc.paper;

public interface InternalAPIBridge {
    static io.papermc.paper.InternalAPIBridge get() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.damage.DamageEffect getDamageEffect(java.lang.String p0);
    org.bukkit.block.Biome constructLegacyCustomBiome();
    io.papermc.paper.world.damagesource.CombatEntry createCombatEntry(org.bukkit.entity.LivingEntity p0, org.bukkit.damage.DamageSource p1, float p2);
    io.papermc.paper.world.damagesource.CombatEntry createCombatEntry(org.bukkit.damage.DamageSource p0, float p1, io.papermc.paper.world.damagesource.FallLocationType p2, float p3);
    java.util.function.Predicate<io.papermc.paper.command.brigadier.CommandSourceStack> restricted(java.util.function.Predicate<io.papermc.paper.command.brigadier.CommandSourceStack> p0);
    io.papermc.paper.datacomponent.item.ResolvableProfile defaultMannequinProfile();
    com.destroystokyo.paper.SkinParts.Mutable allSkinParts();
    net.kyori.adventure.text.Component defaultMannequinDescription();
    <MODERN extends java.lang.Object, LEGACY extends java.lang.Object> org.bukkit.GameRule<LEGACY> legacyGameRuleBridge(org.bukkit.GameRule<MODERN> p0, java.util.function.Function<LEGACY, MODERN> p1, java.util.function.Function<MODERN, LEGACY> p2, java.lang.Class<LEGACY> p3);
    java.util.Set<org.bukkit.entity.Pose> validMannequinPoses();
}
