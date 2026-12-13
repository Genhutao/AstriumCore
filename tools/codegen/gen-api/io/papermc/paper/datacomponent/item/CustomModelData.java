package io.papermc.paper.datacomponent.item;

public interface CustomModelData {
    static io.papermc.paper.datacomponent.item.CustomModelData.Builder customModelData() { throw new UnsupportedOperationException("stub"); }
    java.util.List<java.lang.Float> floats();
    java.util.List<java.lang.Boolean> flags();
    java.util.List<java.lang.String> strings();
    java.util.List<org.bukkit.Color> colors();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.CustomModelData> {
        io.papermc.paper.datacomponent.item.CustomModelData.Builder addFloat(float p0);
        io.papermc.paper.datacomponent.item.CustomModelData.Builder addFloats(java.util.List<java.lang.Float> p0);
        io.papermc.paper.datacomponent.item.CustomModelData.Builder addFlag(boolean p0);
        io.papermc.paper.datacomponent.item.CustomModelData.Builder addFlags(java.util.List<java.lang.Boolean> p0);
        io.papermc.paper.datacomponent.item.CustomModelData.Builder addString(java.lang.String p0);
        io.papermc.paper.datacomponent.item.CustomModelData.Builder addStrings(java.util.List<java.lang.String> p0);
        io.papermc.paper.datacomponent.item.CustomModelData.Builder addColor(org.bukkit.Color p0);
        io.papermc.paper.datacomponent.item.CustomModelData.Builder addColors(java.util.List<org.bukkit.Color> p0);
    }
}
