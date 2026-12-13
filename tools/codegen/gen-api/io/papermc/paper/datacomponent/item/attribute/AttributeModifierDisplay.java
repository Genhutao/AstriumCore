package io.papermc.paper.datacomponent.item.attribute;

public interface AttributeModifierDisplay {
    static io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay.Default reset() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay.Hidden hidden() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay.OverrideText override(net.kyori.adventure.text.ComponentLike p0) { throw new UnsupportedOperationException("stub"); }
    public interface Default extends io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay {
    }
    public interface Hidden extends io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay {
    }
    public interface OverrideText extends io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay {
        net.kyori.adventure.text.Component text();
    }
}
