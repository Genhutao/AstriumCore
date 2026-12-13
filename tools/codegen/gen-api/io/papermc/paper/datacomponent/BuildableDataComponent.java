package io.papermc.paper.datacomponent;

public interface BuildableDataComponent<C extends io.papermc.paper.datacomponent.BuildableDataComponent<C, B>, B extends io.papermc.paper.datacomponent.DataComponentBuilder<C>> {
    B toBuilder();
}
