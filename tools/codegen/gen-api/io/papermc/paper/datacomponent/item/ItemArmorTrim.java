package io.papermc.paper.datacomponent.item;

public interface ItemArmorTrim {
    static io.papermc.paper.datacomponent.item.ItemArmorTrim.Builder itemArmorTrim(org.bukkit.inventory.meta.trim.ArmorTrim p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.inventory.meta.trim.ArmorTrim armorTrim();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ItemArmorTrim> {
        io.papermc.paper.datacomponent.item.ItemArmorTrim.Builder armorTrim(org.bukkit.inventory.meta.trim.ArmorTrim p0);
    }
}
