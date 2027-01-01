package org.bukkit.inventory;

import com.mcchajian.rt.inventory.MenuDescriptor;
import io.papermc.paper.world.flag.FeatureDependant;
import net.kyori.adventure.text.Component;
import org.bukkit.Keyed;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.view.*;
import org.bukkit.inventory.view.builder.InventoryViewBuilder;
import org.bukkit.inventory.view.builder.LocationInventoryViewBuilder;
import org.bukkit.inventory.view.builder.MerchantInventoryViewBuilder;

/** Registered 1.21.11 menu identities. Keys and view classes do not depend on an online player. */
public interface MenuType extends Keyed, FeatureDependant {
    Typed<InventoryView, InventoryViewBuilder<InventoryView>> GENERIC_9X1 =
            new MenuDescriptor<>("generic_9x1", InventoryView.class);
    Typed<InventoryView, InventoryViewBuilder<InventoryView>> GENERIC_9X2 =
            new MenuDescriptor<>("generic_9x2", InventoryView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> GENERIC_9X3 =
            new MenuDescriptor<>("generic_9x3", InventoryView.class);
    Typed<InventoryView, InventoryViewBuilder<InventoryView>> GENERIC_9X4 =
            new MenuDescriptor<>("generic_9x4", InventoryView.class);
    Typed<InventoryView, InventoryViewBuilder<InventoryView>> GENERIC_9X5 =
            new MenuDescriptor<>("generic_9x5", InventoryView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> GENERIC_9X6 =
            new MenuDescriptor<>("generic_9x6", InventoryView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> GENERIC_3X3 =
            new MenuDescriptor<>("generic_3x3", InventoryView.class);
    Typed<CrafterView, LocationInventoryViewBuilder<CrafterView>> CRAFTER_3X3 =
            new MenuDescriptor<>("crafter_3x3", CrafterView.class);
    Typed<AnvilView, LocationInventoryViewBuilder<AnvilView>> ANVIL =
            new MenuDescriptor<>("anvil", AnvilView.class);
    Typed<BeaconView, LocationInventoryViewBuilder<BeaconView>> BEACON =
            new MenuDescriptor<>("beacon", BeaconView.class);
    Typed<FurnaceView, LocationInventoryViewBuilder<FurnaceView>> BLAST_FURNACE =
            new MenuDescriptor<>("blast_furnace", FurnaceView.class);
    Typed<BrewingStandView, LocationInventoryViewBuilder<BrewingStandView>> BREWING_STAND =
            new MenuDescriptor<>("brewing_stand", BrewingStandView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> CRAFTING =
            new MenuDescriptor<>("crafting", InventoryView.class);
    Typed<EnchantmentView, LocationInventoryViewBuilder<EnchantmentView>> ENCHANTMENT =
            new MenuDescriptor<>("enchantment", EnchantmentView.class);
    Typed<FurnaceView, LocationInventoryViewBuilder<FurnaceView>> FURNACE =
            new MenuDescriptor<>("furnace", FurnaceView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> GRINDSTONE =
            new MenuDescriptor<>("grindstone", InventoryView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> HOPPER =
            new MenuDescriptor<>("hopper", InventoryView.class);
    Typed<LecternView, LocationInventoryViewBuilder<LecternView>> LECTERN =
            new MenuDescriptor<>("lectern", LecternView.class);
    Typed<LoomView, LocationInventoryViewBuilder<LoomView>> LOOM =
            new MenuDescriptor<>("loom", LoomView.class);
    Typed<MerchantView, MerchantInventoryViewBuilder<MerchantView>> MERCHANT =
            new MenuDescriptor<>("merchant", MerchantView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> SHULKER_BOX =
            new MenuDescriptor<>("shulker_box", InventoryView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> SMITHING =
            new MenuDescriptor<>("smithing", InventoryView.class);
    Typed<FurnaceView, LocationInventoryViewBuilder<FurnaceView>> SMOKER =
            new MenuDescriptor<>("smoker", FurnaceView.class);
    Typed<InventoryView, LocationInventoryViewBuilder<InventoryView>> CARTOGRAPHY_TABLE =
            new MenuDescriptor<>("cartography_table", InventoryView.class);
    Typed<StonecutterView, LocationInventoryViewBuilder<StonecutterView>> STONECUTTER =
            new MenuDescriptor<>("stonecutter", StonecutterView.class);

    InventoryView create(HumanEntity player, Component title);
    Typed<InventoryView, InventoryViewBuilder<InventoryView>> typed();
    <V extends InventoryView, B extends InventoryViewBuilder<V>> Typed<V, B> typed(Class<V> type);
    Class<? extends InventoryView> getInventoryViewClass();

    interface Typed<V extends InventoryView, B extends InventoryViewBuilder<V>> extends MenuType {
        default V create(HumanEntity player) { return builder().build(player); }
        V create(HumanEntity player, String title);
        V create(HumanEntity player, Component title);
        B builder();
    }
}
