package io.papermc.paper.datacomponent;

public interface DataComponentView {
    <T extends java.lang.Object> T getData(io.papermc.paper.datacomponent.DataComponentType.Valued<T> p0);
    <T extends java.lang.Object> T getDataOrDefault(io.papermc.paper.datacomponent.DataComponentType.Valued<? extends T> p0, T p1);
    boolean hasData(io.papermc.paper.datacomponent.DataComponentType p0);
}
