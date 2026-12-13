package io.papermc.paper.datacomponent.item;

public interface PotionContents {
    static io.papermc.paper.datacomponent.item.PotionContents.Builder potionContents() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.potion.PotionType potion();
    org.bukkit.Color customColor();
    java.util.List<org.bukkit.potion.PotionEffect> customEffects();
    java.lang.String customName();
    java.util.List<org.bukkit.potion.PotionEffect> allEffects();
    org.bukkit.Color computeEffectiveColor();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.PotionContents> {
        io.papermc.paper.datacomponent.item.PotionContents.Builder potion(org.bukkit.potion.PotionType p0);
        io.papermc.paper.datacomponent.item.PotionContents.Builder customColor(org.bukkit.Color p0);
        io.papermc.paper.datacomponent.item.PotionContents.Builder customName(java.lang.String p0);
        io.papermc.paper.datacomponent.item.PotionContents.Builder addCustomEffect(org.bukkit.potion.PotionEffect p0);
        io.papermc.paper.datacomponent.item.PotionContents.Builder addCustomEffects(java.util.List<org.bukkit.potion.PotionEffect> p0);
    }
}
