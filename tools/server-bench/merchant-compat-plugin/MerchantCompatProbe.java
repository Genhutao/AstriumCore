package probe;

import com.destroystokyo.paper.entity.villager.Reputation;
import io.papermc.paper.event.player.PlayerPurchaseEvent;
import io.papermc.paper.event.player.PlayerTradeEvent;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.view.MerchantView;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Public Paper API fixture. All selections and payments come from the network. */
public final class MerchantCompatProbe extends JavaPlugin implements Listener {
    private Villager villager;
    private Merchant merchant;
    private boolean cancel;
    private int attempts, interactions;
    private String error = "-";

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void check(boolean condition, String issue) {
        if (!condition || !Bukkit.isPrimaryThread()) {
            error = issue;
            throw new AssertionError(issue);
        }
    }

    private static ItemStack sword() {
        var sword = new ItemStack(Material.DIAMOND_SWORD);
        var meta = (Damageable) sword.getItemMeta();
        meta.setDamage(17);
        meta.addEnchant(Enchantment.SHARPNESS, 2, true);
        sword.setItemMeta(meta);
        return sword;
    }

    private static ItemStack book() {
        var book = new ItemStack(Material.ENCHANTED_BOOK);
        var meta = (EnchantmentStorageMeta) book.getItemMeta();
        meta.addStoredEnchant(Enchantment.MENDING, 1, true);
        book.setItemMeta(meta);
        return book;
    }

    private static MerchantRecipe recipe(ItemStack result, ItemStack... inputs) {
        var row = new MerchantRecipe(result, 0, 1, false, 1, 0f);
        for (var input : inputs) row.addIngredient(input);
        return row;
    }

    private void prepare(Player customer, boolean resident) {
        check(merchant == null || !merchant.isTrading(), "still-occupied");
        cancel = false;
        attempts = interactions = 0;
        customer.removePotionEffect(PotionEffectType.HERO_OF_THE_VILLAGE);
        if (resident) {
            var residents = customer.getWorld().getEntitiesByClass(Villager.class);
            check(residents.size() == 1, "resident-count");
            villager = residents.iterator().next();
            villager.setVillagerType(Villager.Type.PLAINS);
            villager.setVillagerLevel(1);
            villager.setVillagerExperience(0);
            villager.setProfession(Villager.Profession.LIBRARIAN);
            villager.setReputation(customer.getUniqueId(), new Reputation());
            check(customer.addPotionEffect(new PotionEffect(PotionEffectType.HERO_OF_THE_VILLAGE, 12000, 0)),
                    "hero-effect");
            merchant = villager;
        } else {
            merchant = Bukkit.createMerchant(Component.text("Exchange"));
        }
        merchant.setRecipes(List.of(
                recipe(book(), new ItemStack(Material.EMERALD, 8), new ItemStack(Material.BOOK)),
                recipe(sword(), new ItemStack(Material.EMERALD, 4)),
                recipe(new ItemStack(Material.DIAMOND, 2), sword())));
        var inv = customer.getInventory();
        inv.clear();
        inv.setItem(0, new ItemStack(Material.EMERALD, 16));
        inv.setItem(1, new ItemStack(Material.BOOK, 3));
        customer.updateInventory();
    }

    @EventHandler public void interact(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() == villager) ++interactions;
    }

    @EventHandler public void purchase(PlayerPurchaseEvent event) {
        check((event instanceof PlayerTradeEvent) == (merchant == villager), "purchase-type");
        check(event.getPlayer().getOpenInventory() instanceof MerchantView view &&
                view.getMerchant() == merchant && merchant.getTrader() == event.getPlayer(), "purchase-view");
        ++attempts;
        if (cancel) event.setCancelled(true);
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try {
            Player customer = (Player) sender;
            switch (args[0]) {
                case "resident" -> prepare(customer, true);
                case "market" -> {
                    prepare(customer, false);
                    check(customer.openMerchant(merchant, true) != null, "open-market");
                }
                case "cancel" -> cancel = true;
                case "allow" -> cancel = false;
                case "state" -> {}
                case "save" -> customer.saveData();
                default -> throw new IllegalArgumentException(args[0]);
            }
            var trader = merchant.getTrader();
            sender.sendMessage("QUOTE " + args[0] + " wire=" + (merchant == villager ? villager.getEntityId() : 0)
                    + " resident=" + (merchant == villager ? villager.getUniqueId() : "-")
                    + " hero=" + customer.hasPotionEffect(PotionEffectType.HERO_OF_THE_VILLAGE)
                    + " trader=" + (trader == null ? "-" : trader.getName())
                    + " uses=" + merchant.getRecipe(0).getUses() + "/" + merchant.getRecipe(1).getUses()
                    + "/" + merchant.getRecipe(2).getUses()
                    + " xp=" + (merchant == villager ? villager.getVillagerExperience() : 0)
                    + " attempts=" + attempts + " interactions=" + interactions + " error=" + error + " end");
        } catch (Throwable problem) {
            problem.printStackTrace();
            sender.sendMessage("QUOTE " + args[0] + " error=" + problem.getClass().getSimpleName() + " end");
        }
        return true;
    }
}
