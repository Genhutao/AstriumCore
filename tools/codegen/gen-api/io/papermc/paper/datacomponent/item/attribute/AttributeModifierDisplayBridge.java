package io.papermc.paper.datacomponent.item.attribute;

public interface AttributeModifierDisplayBridge {
    java.util.Optional<io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplayBridge> BRIDGE = null;
    static io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplayBridge bridge() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay.Default reset();
    io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay.Hidden hidden();
    io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay.OverrideText override(net.kyori.adventure.text.ComponentLike p0);
}
