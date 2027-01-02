package probe;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.ShulkerBox;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Standalone Paper API exercising detached tile state and separate item / tile PDC. */
@SuppressWarnings("deprecation")
public final class ShulkerStateProbe extends JavaPlugin {
    private static final NamespacedKey KEY = new NamespacedKey("portable", "marker");

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static ItemStack create(Material color) {
        ItemStack item = new ItemStack(color);
        var meta = (BlockStateMeta) item.getItemMeta();
        check(!meta.hasBlockState(), "initial");
        var state = (ShulkerBox) meta.getBlockState();
        check(!state.isPlaced() && state.getType() == color && state.getInventory().getSize() == 27,
                "detached");
        check(state.getInventory().getLocation() == null, "item location");
        state.customName(Component.text("Vault"));
        state.setLock("Key");
        state.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, 71);
        state.getInventory().setItem(26, new ItemStack(Material.DIAMOND, 3));
        check(!meta.hasBlockState() && ((ShulkerBox)meta.getBlockState()).getInventory().isEmpty(), "eager write");
        meta.setBlockState(state);
        state.getInventory().clear();
        state.setLock("Other");
        state.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, 74);
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, 73);
        check(meta.hasBlockState() && item.setItemMeta(meta), "set state");
        meta.clearBlockState();
        check(!meta.hasBlockState() && ((ShulkerBox)meta.getBlockState()).getInventory().isEmpty(), "clear state");
        check(meta.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER) == 73, "item PDC cleared");
        return item;
    }

    private static void verify(ShulkerBox state, boolean placed) {
        check(state.isPlaced() == placed, "isPlaced");
        check(state.isLocked() && state.getLock().equals("Key"), "lock");
        check(Component.text("Vault").equals(state.customName()), "name");
        check(state.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER) == 71, "block PDC");
        var item = state.getSnapshotInventory().getItem(26);
        check(item != null && item.getType() == Material.DIAMOND && item.getAmount() == 3, "slot");
    }

    private static void inspect(ItemStack item) {
        var meta = (BlockStateMeta) item.getItemMeta();
        verify((ShulkerBox)meta.getBlockState(), false);
        check(meta.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER) == 73, "item PDC");
        check(item.getData(DataComponentTypes.CONTAINER).contents().size() == 27, "component");
        check(ItemStack.deserializeBytes(item.serializeAsBytes()).equals(item), "bytes");
        check(ItemStack.deserialize(item.serialize()).equals(item), "map");
        var detached = item.clone();
        detached.setData(DataComponentTypes.CONTAINER,
                ItemContainerContents.containerContents(List.of(new ItemStack(Material.EMERALD, 4))));
        var changed = (ShulkerBox)((BlockStateMeta)detached.getItemMeta()).getBlockState();
        check(changed.getInventory().getItem(0).getAmount() == 4 && changed.getInventory().getItem(26) == null,
                "old contents alias");
        check(changed.getLock().equals("Key"), "lost lock");
        verify((ShulkerBox)meta.getBlockState(), false);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1) return false;
        var inventory = player.getInventory();
        try {
            switch (args[0]) {
                case "seed" -> {
                    var item = create(Material.RED_SHULKER_BOX);
                    inspect(item);
                    inventory.clear();
                    inventory.setItem(0, item);
                    inventory.setItem(1, new ItemStack(Material.DIAMOND_PICKAXE));
                    var key = new ItemStack(Material.STICK);
                    key.editMeta(meta -> meta.customName(Component.text("Key")));
                    inventory.setItem(2, key);
                    player.updateInventory();
                }
                case "check" -> inspect(inventory.getItem(0));
                case "all" -> {
                    int total = 0;
                    for (Material type : Material.values()) {
                        if (type == Material.SHULKER_BOX || !type.isLegacy() && type.name().endsWith("_SHULKER_BOX")) {
                            inspect(create(type));
                            ++total;
                        }
                    }
                    check(total == 17, "colors");
                }
                case "world" -> {
                    var block = player.getWorld().getBlockAt(15, -59, 5);
                    var state = (ShulkerBox) block.getState();
                    verify(state, true);
                    inspect(block.getDrops().iterator().next());
                    inspect(state.getDrops().iterator().next());
                    state.setLock("Edited");
                    state.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, 72);
                    var changed = (BlockStateMeta)state.getDrops().iterator().next().getItemMeta();
                    var saved = (ShulkerBox) changed.getBlockState();
                    check(saved.getLock().equals("Edited") &&
                            saved.getPersistentDataContainer().get(KEY, PersistentDataType.INTEGER) == 72, "edited copy");
                    verify((ShulkerBox)block.getState(), true);
                }
                default -> { return false; }
            }
            sender.sendMessage("BS " + args[0] + " OK");
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure.getClass().getSimpleName());
        }
        return true;
    }
}
