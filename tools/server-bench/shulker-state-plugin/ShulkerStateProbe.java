package probe;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.Arrays;
import java.util.List;
import org.bukkit.entity.Item;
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

    private static byte[] payload(int slot, int revision) {
        byte[] bytes = new byte[2048];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)(slot * 11 + i * 37 + (i >>> 8) * 19 + revision);
        return bytes;
    }

    private static ItemStack large(int revision) {
        var box = new ItemStack(Material.RED_SHULKER_BOX);
        var meta = (BlockStateMeta) box.getItemMeta();
        var state = (ShulkerBox) meta.getBlockState();
        for (int i = 0; i < 27; i++) {
            var item = new ItemStack(Material.STONE, i + 1);
            var data = payload(i, revision);
            item.editMeta(m -> m.getPersistentDataContainer().set(KEY, PersistentDataType.BYTE_ARRAY, data));
            state.getInventory().setItem(i, item);
        }
        meta.setBlockState(state);
        check(box.setItemMeta(meta), "large item");
        return box;
    }

    private static void verifyLarge(ItemStack box, int revision) {
        check(box != null && box.getType() == Material.RED_SHULKER_BOX && box.getAmount() == 1, "lost box");
        var contents = box.getData(DataComponentTypes.CONTAINER).contents();
        check(contents.size() == 27, "truncated container");
        for (int i = 0; i < 27; i++) {
            var item = contents.get(i);
            check(item.getType() == Material.STONE && item.getAmount() == i + 1 &&
                    Arrays.equals(item.getItemMeta().getPersistentDataContainer().get(KEY,
                            PersistentDataType.BYTE_ARRAY), payload(i, revision)), "bad slot " + i);
        }
    }

    private static Item onlyDrop(Player player) {
        var items = player.getWorld().getEntitiesByClass(Item.class);
        check(items.size() == 1, "drop count " + items.size());
        return items.iterator().next();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1) return false;
        var inventory = player.getInventory();
        try {
            switch (args[0]) {
                case "large" -> {
                    var box = large(0);
                    verifyLarge(box, 0);
                    inventory.clear();
                    inventory.setItem(0, box);
                    inventory.setItem(1, new ItemStack(Material.DIAMOND_PICKAXE));
                    player.updateInventory();
                }
                case "largecheck" -> verifyLarge(inventory.getItem(0), 0);
                case "largeground" -> verifyLarge(onlyDrop(player).getItemStack(), 0);
                case "largeedit" -> {
                    var item = onlyDrop(player);
                    verifyLarge(item.getItemStack(), 0);
                    item.setItemStack(large(1));
                    verifyLarge(item.getItemStack(), 1);
                }
                case "largereuse" -> {
                    var item = onlyDrop(player);
                    verifyLarge(item.getItemStack(), 1);
                    item.setItemStack(new ItemStack(Material.EMERALD, 3));
                    check(item.getItemStack().equals(new ItemStack(Material.EMERALD, 3)), "small replacement");
                    item.setItemStack(large(0));
                    verifyLarge(item.getItemStack(), 0);
                    var pos = item.getLocation();
                    item.remove();
                    var spawned = player.getWorld().dropItem(pos, large(0));
                    check(item != spawned && !item.isValid(), "stale item");
                    verifyLarge(onlyDrop(player).getItemStack(), 0);
                }
                case "largeblock", "largenatural" -> {
                    var block = player.getWorld().getBlockAt(15, -59, 5);
                    verifyLarge(block.getDrops().iterator().next(), 0);
                    if (args[0].equals("largenatural")) check(block.breakNaturally(), "natural");
                }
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
