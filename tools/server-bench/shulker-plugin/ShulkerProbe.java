package probe;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.ShulkerBox;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Compile only against Paper. All movement, clicks, mining and pickup use the real host. */
public final class ShulkerProbe extends JavaPlugin implements Listener {
    private static final String RUNNER = "BoxCarrier", RECEIVER = "BoxReceiver";
    private static final NamespacedKey KEY = new NamespacedKey("portable", "marker");
    private static final Component NAME = Component.text("Expedition");
    private static final Material RED = Material.RED_SHULKER_BOX;
    private int places, breaks, opens, seen;
    private String mode = "allow", error = "-", hand = "-";

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private static void check(boolean ok, String failure) {
        if (!ok) throw new AssertionError(failure);
    }

    private static ItemStack box(int diamonds) {
        var items = new ArrayList<>(Collections.nCopies(27, ItemStack.empty()));
        items.set(0, new ItemStack(Material.DIAMOND, diamonds));
        var sword = new ItemStack(Material.DIAMOND_SWORD);
        var damage = (Damageable) sword.getItemMeta();
        damage.setDamage(17);
        damage.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, 1701);
        check(sword.setItemMeta(damage), "sword-meta");
        items.set(8, sword);
        items.set(26, new ItemStack(Material.STONE, 7));
        var result = new ItemStack(RED);
        var meta = result.getItemMeta();
        meta.customName(NAME);
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.INTEGER, 2302);
        check(result.setItemMeta(meta), "box-meta");
        result.setData(DataComponentTypes.CONTAINER, ItemContainerContents.containerContents(items));
        return result;
    }

    private static int verify(ItemStack stack) {
        check(stack != null && stack.getType() == RED && stack.getAmount() == 1, "box");
        check(NAME.equals(stack.getItemMeta().customName()), "name");
        check(Integer.valueOf(2302).equals(stack.getItemMeta().getPersistentDataContainer()
                .get(KEY, PersistentDataType.INTEGER)), "outer-pdc");
        var slots = stack.getData(DataComponentTypes.CONTAINER).contents();
        check(slots.size() == 27, "size");
        int count = slots.getFirst().getAmount();
        check(count > 0 && slots.equals(box(count).getData(DataComponentTypes.CONTAINER).contents()), "items");
        return count;
    }

    private static int single(Collection<ItemStack> items) {
        check(items.size() == 1, "count");
        return verify(items.iterator().next());
    }

    private static int playerBox(Player player) {
        int n = 0;
        for (var stack : player.getInventory().getContents()) {
            if (stack == null || stack.getType() != RED) continue;
            check(n == 0, "duplicate");
            n = verify(stack);
        }
        return n;
    }

    @EventHandler public void place(BlockPlaceEvent event) {
        if (event.getItemInHand().getType() != RED) return;
        ++places;
        hand = event.getHand().name();
        try {
            seen = verify(event.getItemInHand());
            if (mode.equals("deny")) event.setCancelled(true);
            if (mode.equals("swap")) {
                event.getPlayer().getInventory().setItemInMainHand(box(5));
                event.getPlayer().updateInventory();
            }
        } catch (Throwable ex) { fail(ex); event.setCancelled(true); }
    }

    @EventHandler public void mine(BlockBreakEvent event) {
        if (event.getBlock().getType() != RED) return;
        ++breaks;
        try {
            seen = single(event.getBlock().getDrops());
            if (mode.equals("veto")) event.setCancelled(true);
            if (mode.equals("suppress")) event.setDropItems(false);
            if (mode.equals("stale")) {
                var state = (ShulkerBox) event.getBlock().getState();
                var inv = state.getInventory();
                inv.setItem(0, new ItemStack(Material.DIAMOND, seen + 1));
                check(single(state.getDrops()) == seen, "snapshot");
                check(single(event.getBlock().getDrops()) == seen + 1, "live");
            }
        } catch (Throwable ex) { fail(ex); event.setCancelled(true); }
    }

    @EventHandler public void open(InventoryOpenEvent event) {
        if (event.getInventory().getType() == InventoryType.SHULKER_BOX) ++opens;
    }

    private void fail(Throwable ex) {
        if (error.equals("-")) error = ex.getClass().getSimpleName();
        ex.printStackTrace();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player admin) || args.length < 1) return false;
        try {
            Player carrier = Bukkit.getPlayerExact(RUNNER), receiver = Bukkit.getPlayerExact(RECEIVER);
            var inv = carrier.getInventory();
            Block block = admin.getWorld().getBlockAt(args.length > 1 ? Integer.parseInt(args[1]) : 15, -59, 5);
            int result = 0;
            switch (args[0]) {
                case "seed" -> {
                    inv.clear();
                    receiver.getInventory().clear();
                    inv.setItem(0, box(3));
                    inv.setItem(1, new ItemStack(Material.DIAMOND_PICKAXE));
                    inv.setItem(2, new ItemStack(Material.BLUE_SHULKER_BOX));
                    carrier.updateInventory();
                    receiver.updateInventory();
                    mode = "allow";
                }
                case "read" -> { }
                case "verify" -> {
                    result = single(block.getDrops());
                    var frozen = (ShulkerBox) block.getState();
                    check(single(frozen.getDrops()) == result, "old-snapshot");
                    frozen.getSnapshotInventory().setItem(0, new ItemStack(Material.DIAMOND, result + 2));
                    check(single(frozen.getDrops()) == result + 2, "snapshot-edit");
                    check(single(block.getDrops()) == result, "snapshot-leaked");
                    try {
                        frozen.getInventory().setItem(12, new ItemStack(Material.BLUE_SHULKER_BOX));
                        throw new AssertionError("nested");
                    } catch (IllegalArgumentException | IllegalStateException ok) { }
                    check(single(block.getDrops()) == result, "nested-leaked");
                }
                case "push", "observe" -> {
                    var hopper = ((org.bukkit.block.Hopper)admin.getWorld().getBlockAt(10, -58, 5)
                            .getState()).getInventory();
                    var slots = ((ShulkerBox)admin.getWorld().getBlockAt(10, -59, 5)
                            .getState()).getInventory();
                    if (args[0].equals("push")) {
                        hopper.setItem(0, new ItemStack(Material.BLUE_SHULKER_BOX));
                        hopper.setItem(1, new ItemStack(Material.DIAMOND, 2));
                    }
                    check(hopper.getItem(0).getType() == Material.BLUE_SHULKER_BOX, "blue-left");
                    check(!slots.contains(Material.BLUE_SHULKER_BOX), "hopper-nested");
                    result = slots.getItem(0) == null ? 0 : slots.getItem(0).getAmount();
                    check(result == 0 || slots.getItem(0).getType() == Material.DIAMOND, "hopper-id");
                }
                case "extract" -> {
                    var hopper = ((org.bukkit.block.Hopper)admin.getWorld().getBlockAt(10, -60, 5)
                            .getState()).getInventory();
                    var slots = ((ShulkerBox)admin.getWorld().getBlockAt(10, -59, 5)
                            .getState()).getInventory();
                    result = hopper.getItem(0) == null ? 0 : hopper.getItem(0).getAmount();
                    if (result == 2) check(slots.isEmpty() && hopper.getItem(0).getType() == Material.DIAMOND,
                            "hopper-out");
                }
                case "natural" -> {
                    var packed = single(block.getDrops());
                    if (block.breakNaturally()) result = packed;
                }
                default -> mode = args[0];
            }
            var tool = inv.getItem(1);
            int wear = tool != null && tool.getType() == Material.DIAMOND_PICKAXE ?
                    ((Damageable)tool.getItemMeta()).getDamage() : -1;
            sender.sendMessage("SB mode=" + mode + " places=" + places + " hand=" + hand + " breaks=" + breaks +
                    " seen=" + seen + " opens=" + opens + " wear=" + wear + " carrier=" + playerBox(carrier) +
                    " receiver=" + playerBox(receiver) + " result=" + result + " errors=" + error + " end");
        } catch (Throwable ex) {
            fail(ex);
            sender.sendMessage("PROBE ERROR " + error);
        }
        return true;
    }
}
