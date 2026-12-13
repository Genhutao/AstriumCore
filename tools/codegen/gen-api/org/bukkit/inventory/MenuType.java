package org.bukkit.inventory;

public interface MenuType extends org.bukkit.Keyed, io.papermc.paper.world.flag.FeatureDependant {
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.InventoryViewBuilder<org.bukkit.inventory.InventoryView>> GENERIC_9X1 = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.InventoryViewBuilder<org.bukkit.inventory.InventoryView>> GENERIC_9X2 = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> GENERIC_9X3 = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.InventoryViewBuilder<org.bukkit.inventory.InventoryView>> GENERIC_9X4 = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.InventoryViewBuilder<org.bukkit.inventory.InventoryView>> GENERIC_9X5 = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> GENERIC_9X6 = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> GENERIC_3X3 = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.CrafterView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.CrafterView>> CRAFTER_3X3 = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.AnvilView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.AnvilView>> ANVIL = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.BeaconView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.BeaconView>> BEACON = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.FurnaceView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.FurnaceView>> BLAST_FURNACE = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.BrewingStandView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.BrewingStandView>> BREWING_STAND = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> CRAFTING = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.EnchantmentView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.EnchantmentView>> ENCHANTMENT = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.FurnaceView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.FurnaceView>> FURNACE = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> GRINDSTONE = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> HOPPER = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.LecternView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.LecternView>> LECTERN = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.LoomView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.LoomView>> LOOM = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.MerchantView, org.bukkit.inventory.view.builder.MerchantInventoryViewBuilder<org.bukkit.inventory.view.MerchantView>> MERCHANT = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> SHULKER_BOX = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> SMITHING = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.FurnaceView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.FurnaceView>> SMOKER = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.InventoryView>> CARTOGRAPHY_TABLE = null;
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.view.StonecutterView, org.bukkit.inventory.view.builder.LocationInventoryViewBuilder<org.bukkit.inventory.view.StonecutterView>> STONECUTTER = null;
    org.bukkit.inventory.InventoryView create(org.bukkit.entity.HumanEntity p0, net.kyori.adventure.text.Component p1);
    org.bukkit.inventory.MenuType.Typed<org.bukkit.inventory.InventoryView, org.bukkit.inventory.view.builder.InventoryViewBuilder<org.bukkit.inventory.InventoryView>> typed();
    <V extends org.bukkit.inventory.InventoryView, B extends org.bukkit.inventory.view.builder.InventoryViewBuilder<V>> org.bukkit.inventory.MenuType.Typed<V, B> typed(java.lang.Class<V> p0) throws java.lang.IllegalArgumentException;
    java.lang.Class<? extends org.bukkit.inventory.InventoryView> getInventoryViewClass();
    static <T extends org.bukkit.inventory.MenuType> T get(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public interface Typed<V extends org.bukkit.inventory.InventoryView, B extends org.bukkit.inventory.view.builder.InventoryViewBuilder<V>> extends org.bukkit.inventory.MenuType {
        default V create(org.bukkit.entity.HumanEntity p0) { throw new UnsupportedOperationException("stub"); }
        V create(org.bukkit.entity.HumanEntity p0, java.lang.String p1);
        V create(org.bukkit.entity.HumanEntity p0, net.kyori.adventure.text.Component p1);
        B builder();
    }
}
