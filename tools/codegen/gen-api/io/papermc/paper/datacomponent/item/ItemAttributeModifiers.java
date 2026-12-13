package io.papermc.paper.datacomponent.item;

public interface ItemAttributeModifiers {
    static io.papermc.paper.datacomponent.item.ItemAttributeModifiers.Builder itemAttributes() { throw new UnsupportedOperationException("stub"); }
    java.util.List<io.papermc.paper.datacomponent.item.ItemAttributeModifiers.Entry> modifiers();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.ItemAttributeModifiers> {
        default io.papermc.paper.datacomponent.item.ItemAttributeModifiers.Builder addModifier(org.bukkit.attribute.Attribute p0, org.bukkit.attribute.AttributeModifier p1) { throw new UnsupportedOperationException("stub"); }
        default io.papermc.paper.datacomponent.item.ItemAttributeModifiers.Builder addModifier(org.bukkit.attribute.Attribute p0, org.bukkit.attribute.AttributeModifier p1, org.bukkit.inventory.EquipmentSlotGroup p2) { throw new UnsupportedOperationException("stub"); }
        default io.papermc.paper.datacomponent.item.ItemAttributeModifiers.Builder addModifier(org.bukkit.attribute.Attribute p0, org.bukkit.attribute.AttributeModifier p1, io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay p2) { throw new UnsupportedOperationException("stub"); }
        io.papermc.paper.datacomponent.item.ItemAttributeModifiers.Builder addModifier(org.bukkit.attribute.Attribute p0, org.bukkit.attribute.AttributeModifier p1, org.bukkit.inventory.EquipmentSlotGroup p2, io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay p3);
    }
    public interface Entry {
        org.bukkit.attribute.Attribute attribute();
        org.bukkit.attribute.AttributeModifier modifier();
        default org.bukkit.inventory.EquipmentSlotGroup getGroup() { throw new UnsupportedOperationException("stub"); }
        io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay display();
    }
}
