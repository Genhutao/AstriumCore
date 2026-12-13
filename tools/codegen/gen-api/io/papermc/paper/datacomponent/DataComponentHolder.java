package io.papermc.paper.datacomponent;

public interface DataComponentHolder extends io.papermc.paper.datacomponent.DataComponentView {
    <T extends java.lang.Object> void setData(io.papermc.paper.datacomponent.DataComponentType.Valued<T> p0, io.papermc.paper.datacomponent.DataComponentBuilder<T> p1);
    <T extends java.lang.Object> void setData(io.papermc.paper.datacomponent.DataComponentType.Valued<T> p0, T p1);
    void setData(io.papermc.paper.datacomponent.DataComponentType.NonValued p0);
}
