package probe;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;

public final class EnderProbe extends JavaPlugin {
    private int tests;

    private void check(boolean ok, String label) {
        ++tests;
        if (!ok) throw new AssertionError(label);
    }

    private static ItemStack damaged() {
        var tool = new ItemStack(Material.DIAMOND_SWORD);
        var meta = (Damageable) tool.getItemMeta();
        meta.setDamage(53);
        tool.setItemMeta(meta);
        return tool;
    }

    private void inspect(Inventory inv, boolean guest) {
        if (guest) {
            check(inv.getItem(0).equals(new ItemStack(Material.DIRT, 7)), "peer stack");
            check(!inv.contains(Material.DIAMOND_SWORD), "cross-player leak");
            return;
        }
        check(new ItemStack(Material.STONE, 8).equals(inv.getItem(0)), "owner stack");
        check(damaged().equals(inv.getItem(26)), "sword damage");
        check(inv.getItem(6).getAmount() == 5 && inv.getItem(6).getType() == Material.EMERALD, "API edit");
        check(inv.containsAtLeast(new ItemStack(Material.STONE, 1), 8), "amount");
        check(inv.all(Material.STONE).size() == 1, "duplicate stone");
        check(!inv.contains(Material.DIRT), "other player");
    }

    private void run(Player player, String action) {
        var inv = player.getEnderChest();
        check(inv == player.getEnderChest(), "identity");
        check(inv.getHolder() == player && inv.getHolder(false) == player, "owner");
        check(inv.getType() == InventoryType.ENDER_CHEST && inv.getSize() == 27, "kind");
        boolean guest = player.getName().equals("ChestGuest");
        switch (action) {
            case "new" -> {
                check(inv.isEmpty() && inv.getContents().length == 27, "fresh storage");
                check(inv.getLocation() == null && inv.getViewers().isEmpty(), "inactive");
                player.getInventory().clear();
                if (guest) {
                    player.getInventory().setItem(0, new ItemStack(Material.DIRT, 7));
                } else {
                    player.getInventory().setItem(0, new ItemStack(Material.STONE, 8));
                    player.getInventory().setItem(2, damaged());
                }
            }
            case "view" -> {
                check(inv.getViewers().equals(List.of(player)), "viewers");
                var pos = Objects.requireNonNull(inv.getLocation(), "location");
                check(pos.getWorld() == player.getWorld(), "world");
                check(pos.getBlockX() == 2 && pos.getBlockY() == 221 && pos.getBlockZ() == 2, "position");
                pos.setX(-500);
                check(inv.getLocation().getBlockX() == 2, "defensive location");
            }
            case "limit" -> {
                inv.setMaxStackSize(3);
                check(inv.getMaxStackSize() == 3, "limit");
            }
            case "unlimit" -> inv.setMaxStackSize(64);
            case "add" -> {
                check(inv.getItem(6) == null, "previous slot");
                inv.setItem(6, new ItemStack(Material.EMERALD, 4));
            }
            case "borrow" -> inv.getItem(6).setAmount(5);
            case "verify" -> inspect(inv, guest);
            case "craft" -> {
                check(!player.getInventory().contains(Material.OAK_LOG), "existing log");
                player.getInventory().setItem(1, new ItemStack(Material.OAK_LOG, 2));
            }
            case "crafted" -> {
                check(player.getInventory().containsAtLeast(new ItemStack(Material.OAK_LOG), 2), "lost grid");
                check(!player.getInventory().contains(Material.OAK_PLANKS), "stolen preview");
                player.saveData();
            }
            case "deferred" -> {
                player.saveData();
                boolean refused = false;
                try { player.loadData(); } catch (IllegalStateException expected) { refused = true; }
                check(refused, "load with pending menu assets");
            }
            case "saved" -> {
                inspect(inv, guest);
                player.saveData();
                inv.clear();
                check(inv.isEmpty(), "cleared");
                player.loadData();
                inspect(inv, guest);
            }
            case "unchanged" -> {
                var before = inv.getContents();
                boolean refused = false;
                try { player.loadData(); } catch (IllegalStateException expected) { refused = true; }
                check(refused && Arrays.equals(before, inv.getContents()), "invalid reload published");
            }
            case "protected" -> {
                boolean refused = false;
                try { inv.clear(); } catch (IllegalStateException expected) { refused = true; }
                check(refused, "unsupported data overwritten");
                player.saveData();
            }
            case "close" -> check(inv.close() == 1 && inv.close() == 0, "close once");
            case "closed" -> check(inv.getLocation() == null && inv.getViewers().isEmpty(), "stale view");
            case "returned" -> {
                check(inv.getItem(0) == null, "picked up slot");
                check(player.getInventory().containsAtLeast(new ItemStack(Material.STONE), 8), "missing cursor");
                int amount = 0;
                for (var item : player.getInventory().all(Material.STONE).values()) amount += item.getAmount();
                check(amount == 8, "duplicated cursor");
            }
            default -> throw new AssertionError(action);
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            tests = 0;
            run(Objects.requireNonNull(Bukkit.getPlayerExact(args[0])), args[1]);
            sender.sendMessage("ENDER " + args[0] + " " + args[1] + " ok " + tests);
        } catch (Throwable t) {
            t.printStackTrace();
            sender.sendMessage("PROBE ERROR " + t);
        }
        return true;
    }
}
