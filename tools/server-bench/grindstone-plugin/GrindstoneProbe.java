package probe;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemEnchantments;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.Repairable;
import org.bukkit.plugin.java.JavaPlugin;

/** Unmodified Paper API on the compile path. All client clicks come from the wire probe. */
public final class GrindstoneProbe extends JavaPlugin {
    private static ItemStack tool(int wear, Enchantment enchantment, int level, Enchantment curse) {
        ItemStack stack = new ItemStack(Material.DIAMOND_SWORD);
        stack.editMeta(Damageable.class, meta -> {
            meta.setDamage(wear);
            ((Repairable) meta).setRepairCost(31);
            meta.addEnchant(enchantment, level, true);
            meta.addEnchant(curse, 1, true);
        });
        return stack;
    }

    private static ItemStack book(boolean cursed) {
        ItemStack stack = new ItemStack(Material.ENCHANTED_BOOK);
        stack.setData(DataComponentTypes.STORED_ENCHANTMENTS,
                ItemEnchantments.itemEnchantments().add(Enchantment.SHARPNESS, 2));
        if (cursed) stack.editMeta(EnchantmentStorageMeta.class, meta ->
                meta.addStoredEnchant(Enchantment.VANISHING_CURSE, 1, false));
        return stack;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1) return false;
        try {
            PlayerInventory inv = player.getInventory();
            if (args[0].equals("seal")) {
                for (int i = 0; i < 2; i++) {
                    ItemStack item = inv.getItem(i);
                    if (item != null && !item.isEmpty()) throw new AssertionError("hotbar not empty");
                    inv.setItem(i, new ItemStack(Material.DIRT, 64));
                }
                sender.sendMessage("GS sealed");
                return true;
            }
            if (args[0].equals("verify")) {
                int books = 0;
                for (int i = 0; i < 36; i++) {
                    ItemStack item = inv.getItem(i);
                    if (item == null || item.getType() != Material.ENCHANTED_BOOK) continue;
                    EnchantmentStorageMeta meta = (EnchantmentStorageMeta) item.getItemMeta();
                    if (meta.hasEnchants() || meta.getStoredEnchantLevel(Enchantment.SHARPNESS) != 2
                            || !meta.hasStoredEnchant(Enchantment.VANISHING_CURSE)
                            || !meta.hasConflictingStoredEnchant(Enchantment.SMITE)
                            || !meta.getStoredEnchants().equals(
                                item.getData(DataComponentTypes.STORED_ENCHANTMENTS).enchantments()))
                        throw new AssertionError("stored component mismatch");
                    books += item.getAmount();
                }
                sender.sendMessage("GS books=" + books);
                return true;
            }
            for (int i = 0; i < 36; ++i) inv.setItem(i, null);
            switch (args[0]) {
                case "tools" -> {
                    inv.setItem(0, tool(1350, Enchantment.SHARPNESS, 2, Enchantment.VANISHING_CURSE));
                    inv.setItem(1, tool(1450, Enchantment.UNBREAKING, 1, Enchantment.BINDING_CURSE));
                    inv.setItem(2, new ItemStack(Material.DIRT));
                }
                case "book" -> inv.setItem(0, book(false));
                case "cursed" -> inv.setItem(0, book(true));
                case "transfer" -> {
                    inv.setItem(0, new ItemStack(Material.DIAMOND_SWORD));
                    inv.setItem(1, book(false));
                }
                case "pair", "full" -> {
                    ItemStack stone = new ItemStack(Material.STONE);
                    stone.addUnsafeEnchantment(Enchantment.SHARPNESS, 1);
                    inv.setItem(0, stone);
                    inv.setItem(1, stone.clone());
                    if (args[0].equals("full")) {
                        inv.setItem(2, new ItemStack(Material.STONE, 63));
                        for (int i = 3; i < 36; i++) inv.setItem(i, new ItemStack(Material.DIRT, 64));
                    }
                }
                default -> throw new AssertionError("bad fixture");
            }
            sender.sendMessage("GS ready " + args[0]);
        } catch (Throwable error) {
            error.printStackTrace();
            sender.sendMessage("PROBE ERROR " + error);
        }
        return true;
    }
}
