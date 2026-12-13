package io.papermc.paper.datacomponent.item;

public interface FoodProperties extends io.papermc.paper.datacomponent.BuildableDataComponent<io.papermc.paper.datacomponent.item.FoodProperties, io.papermc.paper.datacomponent.item.FoodProperties.Builder> {
    static io.papermc.paper.datacomponent.item.FoodProperties.Builder food() { throw new UnsupportedOperationException("stub"); }
    int nutrition();
    float saturation();
    boolean canAlwaysEat();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.FoodProperties> {
        io.papermc.paper.datacomponent.item.FoodProperties.Builder canAlwaysEat(boolean p0);
        io.papermc.paper.datacomponent.item.FoodProperties.Builder saturation(float p0);
        io.papermc.paper.datacomponent.item.FoodProperties.Builder nutrition(int p0);
    }
}
