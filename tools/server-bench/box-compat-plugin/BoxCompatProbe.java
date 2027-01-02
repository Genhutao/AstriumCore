package probe;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ChargedProjectiles;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionType;

/** The probe grants a single pair at the start. All later transfers are ordinary client clicks. */
public final class BoxCompatProbe extends JavaPlugin {
    private static ItemStack make(boolean full) {
        var contents = new ArrayList<>(Collections.nCopies(27, ItemStack.empty()));
        contents.set(0, new ItemStack(Material.DIAMOND, 3));
        var sword = new ItemStack(Material.DIAMOND_SWORD);
        var damage = (Damageable) sword.getItemMeta();
        damage.setDamage(17);
        damage.addEnchant(Enchantment.SHARPNESS, 2, true);
        sword.setItemMeta(damage);
        contents.set(2, sword);
        var book = new ItemStack(Material.ENCHANTED_BOOK);
        var enchants = (EnchantmentStorageMeta) book.getItemMeta();
        enchants.addStoredEnchant(Enchantment.MENDING, 1, true);
        book.setItemMeta(enchants);
        contents.set(3, book);
        var potion = new ItemStack(Material.SPLASH_POTION);
        potion.editMeta(PotionMeta.class, m -> m.setBasePotionType(PotionType.HEALING));
        contents.set(4, potion);
        var bow = new ItemStack(Material.CROSSBOW);
        bow.setData(DataComponentTypes.CHARGED_PROJECTILES,
                ChargedProjectiles.chargedProjectiles(List.of(new ItemStack(Material.ARROW))));
        contents.set(5, bow);
        if (full) contents.set(26, new ItemStack(Material.STONE, 7));
        var box = new ItemStack(full ? Material.RED_SHULKER_BOX : Material.BLUE_SHULKER_BOX);
        box.setData(DataComponentTypes.CONTAINER, ItemContainerContents.containerContents(contents));
        return box;
    }

    private static void check(ItemStack box, boolean full) {
        var slots = box.getData(DataComponentTypes.CONTAINER).contents();
        if (box.getAmount() != 1 || slots.size() != (full ? 27 : 6)) throw new AssertionError("length");
        for (int i = 0; i < slots.size(); i++) {
            var item = slots.get(i);
            boolean ok = switch (i) {
                case 0 -> item.getType() == Material.DIAMOND && item.getAmount() == 3;
                case 2 -> item.getType() == Material.DIAMOND_SWORD && item.getAmount() == 1
                    && ((Damageable)item.getItemMeta()).getDamage() == 17
                    && item.getItemMeta().getEnchantLevel(Enchantment.SHARPNESS) == 2;
                case 3 -> item.getType() == Material.ENCHANTED_BOOK && item.getAmount() == 1
                    && ((EnchantmentStorageMeta)item.getItemMeta()).getStoredEnchantLevel(Enchantment.MENDING) == 1;
                case 4 -> item.getType() == Material.SPLASH_POTION && item.getAmount() == 1
                    && ((PotionMeta)item.getItemMeta()).getBasePotionType() == PotionType.HEALING;
                case 5 -> {
                    var shots = item.getData(DataComponentTypes.CHARGED_PROJECTILES).projectiles();
                    yield item.getType() == Material.CROSSBOW && item.getAmount() == 1 && shots.size() == 1
                        && shots.getFirst().getType() == Material.ARROW && shots.getFirst().getAmount() == 1;
                }
                case 26 -> item.getType() == Material.STONE && item.getAmount() == 7;
                default -> item.isEmpty();
            };
            if (!ok) throw new AssertionError("slot-" + i);
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1) return false;
        var inv = player.getInventory();
        if (args[0].equals("sync")) {
            player.updateInventory();
            sender.sendMessage("BOX sync end");
            return true;
        }
        if (args[0].equals("seed")) {
            inv.clear();
            inv.setItem(0, make(true));
            inv.setItem(2, make(false));
            player.updateInventory();
        } else if (!args[0].equals("check")) return false;
        int red = -1, blue = -1;
        for (int i = 0; i < inv.getSize(); i++) {
            var item = inv.getItem(i);
            if (item == null || item.isEmpty()) continue;
            if (item.getType() == Material.RED_SHULKER_BOX && red == -1) {
                check(item, true);
                red = i;
            } else if (item.getType() == Material.BLUE_SHULKER_BOX && blue == -1) {
                check(item, false);
                blue = i;
            } else throw new AssertionError("duplicate-or-foreign-stack-" + i);
        }
        if (red < 0 || blue < 0) throw new AssertionError("missing");
        sender.sendMessage("BOX " + args[0] + " red=" + red + " blue=" + blue + " end");
        return true;
    }
}
