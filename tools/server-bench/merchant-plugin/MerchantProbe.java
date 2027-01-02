package probe;

import io.papermc.paper.event.player.PlayerPurchaseEvent;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.view.MerchantView;
import org.bukkit.plugin.java.JavaPlugin;

/** Uses the public API only. Selection, payment and collection are client packets. */
public final class MerchantProbe extends JavaPlugin implements Listener {
    private Merchant book;
    private String mode = "normal";
    private int selects, clicks, purchases, opens, closes;
    private String error = "-";

    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this, this); }

    private void verify(boolean ok, String what) {
        if (!ok || !Bukkit.isPrimaryThread()) {
            error = what;
            throw new AssertionError(what);
        }
    }

    private static ItemStack sword(int damage) {
        var value = new ItemStack(Material.DIAMOND_SWORD);
        var meta = (Damageable) value.getItemMeta();
        meta.setDamage(damage);
        value.setItemMeta(meta);
        return value;
    }

    private static MerchantRecipe exchange(ItemStack result, int uses, ItemStack... costs) {
        var offer = new MerchantRecipe(result, 0, uses, false, 0, 0);
        for (var cost : costs) offer.addIngredient(cost);
        return offer;
    }

    private void setup(Player p, String kind) {
        if (book != null && book.isTrading()) throw new IllegalStateException("previous trader");
        book = switch (kind) {
            case "legacy" -> Bukkit.createMerchant("Market");
            case "builder" -> Bukkit.createMerchant();
            default -> Bukkit.createMerchant(Component.text("Market"));
        };
        MerchantRecipe first = exchange(new ItemStack(Material.DIAMOND, 2), 3,
                new ItemStack(Material.EMERALD, 2), new ItemStack(Material.BOOK));
        first.setSpecialPrice(-1);
        first.setPriceMultiplier(0.5f);
        first.setDemand(2);
        first.setVillagerExperience(7);
        first.setExperienceReward(true);
        MerchantRecipe second = exchange(sword(17), 2, new ItemStack(Material.GOLD_INGOT, 3));
        book.setRecipes(List.of(first, second, second));
        book.setRecipe(2, exchange(new ItemStack(Material.EMERALD, 2), 1, sword(17)));
        first.setUses(3);
        verify(book.getRecipe(0).getUses() == 0 && book.getRecipes().size() == 3 &&
                book.getRecipe(0).getAdjustedIngredient1().getAmount() == 3, "book");
        try {
            book.getRecipes().clear();
            throw new AssertionError("mutable list");
        } catch (UnsupportedOperationException expected) {}
        try {
            book.setRecipe(0, new MerchantRecipe(new ItemStack(Material.COAL), 1));
            throw new AssertionError("missing cost");
        } catch (IllegalArgumentException expected) {}
        verify(book.getRecipe(0).getResult().getType() == Material.DIAMOND, "failed replacement");
        seed(p);
        mode = "normal";
        selects = clicks = purchases = opens = closes = 0;
        error = "-";
    }

    private void seed(Player p) {
        var inv = p.getInventory();
        inv.clear();
        inv.setItem(0, new ItemStack(Material.EMERALD, 12));
        inv.setItem(1, new ItemStack(Material.BOOK, 5));
        inv.setItem(2, new ItemStack(Material.GOLD_INGOT, 7));
        inv.setItem(3, sword(2));
        inv.setItem(4, sword(17));
        p.updateInventory();
    }

    @EventHandler public void open(InventoryOpenEvent e) {
        if (!(e.getView() instanceof MerchantView v)) return;
        verify(v.getMerchant() == book && v.getTopInventory().getMerchant() == book &&
                v.getMenuType() == MenuType.MERCHANT && v.getTopInventory().getSize() == 3, "open");
        ++opens;
        if (mode.equals("deny-open")) e.setCancelled(true);
        if (mode.equals("rename")) e.titleOverride(Component.text("New title"));
    }
    @EventHandler public void close(InventoryCloseEvent e) {
        if (!(e.getView() instanceof MerchantView v)) return;
        verify(v.getMerchant() == book && v.getMerchant().getTrader() == e.getPlayer(), "close");
        ++closes;
    }
    @EventHandler public void select(TradeSelectEvent e) {
        verify(e.getMerchant() == book && e.getView() == e.getWhoClicked().getOpenInventory() &&
                e.getInventory() == e.getView().getTopInventory(), "select");
        ++selects;
        if (mode.equals("deny-select")) e.setCancelled(true);
        if (mode.equals("close-select")) e.getView().close();
    }
    @EventHandler public void click(InventoryClickEvent e) {
        if (!(e.getView() instanceof MerchantView v) || e.getRawSlot() != 2) return;
        verify(e.getSlotType() == InventoryType.SlotType.RESULT && v.getMerchant() == book, "click");
        ++clicks;
        if (mode.equals("deny-click")) e.setCancelled(true);
    }
    @EventHandler public void purchase(PlayerPurchaseEvent e) {
        verify(e.getMerchant() == book && e.getPlayer() == book.getTrader() &&
                e.getPlayer().getOpenInventory() instanceof MerchantView, "buy");
        ++purchases;
        switch (mode) {
            case "cancel" -> e.setCancelled(true);
            case "free-stock" -> { e.setIncreaseTradeUses(false); e.setRewardExp(false); }
            case "replace" -> e.setTrade(exchange(new ItemStack(Material.REDSTONE, 5), 1,
                    new ItemStack(Material.EMERALD, 4), new ItemStack(Material.BOOK, 2)));
            case "touch" -> e.getPlayer().getInventory().setItem(5, new ItemStack(Material.COPPER_INGOT));
            case "exhaust" -> book.getRecipe(0).setUses(3);
            case "close-buy" -> e.getPlayer().closeInventory();
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try {
            var p = (Player) sender;
            String response = "ok";
            switch (args[0]) {
                case "setup" -> setup(p, args.length > 1 ? args[1] : "text");
                case "mode" -> mode = args[1];
                case "guest" -> seed(Bukkit.getPlayerExact(args[1]));
                case "open" -> {
                    var target = args.length == 1 ? p : Bukkit.getPlayerExact(args[1]);
                    var view = target.openMerchant(book, args.length > 2);
                    if (view == null) response = "denied";
                    else verify(view instanceof MerchantView mv && mv.getMerchant() == book &&
                            view == target.getOpenInventory() && book.getTrader() == target, "identity");
                }
                case "builder" -> {
                    var builder = MenuType.MERCHANT.builder().merchant(book).title(Component.text("Before"));
                    var view = builder.copy().title(Component.text("Builder")).build(p);
                    verify(view.getMerchant() == book && !book.isTrading(), "builder");
                    view.open();
                    verify(p.getOpenInventory() == view, "builder identity");
                }
                case "state" -> {
                    var trader = book.getTrader();
                    String selected = "-";
                    if (trader != null) {
                        var top = ((MerchantView) trader.getOpenInventory()).getTopInventory();
                        var recipe = top.getSelectedRecipe();
                        selected = top.getSelectedRecipeIndex() + "/" + (recipe == null ? "-" : recipe.getResult().getType());
                    }
                    response = (trader == null ? "-" : trader.getName()) + " " + selected +
                            " uses=" + book.getRecipe(0).getUses() + "/" + book.getRecipe(1).getUses() + "/" +
                            book.getRecipe(2).getUses() + " events=" + opens + "/" + selects + "/" + clicks +
                            "/" + purchases + "/" + closes + " error=" + error;
                }
                case "change" -> book.getRecipe(0).setSpecialPrice(1);
                case "renamed" -> p.getOpenInventory().setTitle("Other title");
                case "full" -> {
                    for (int i = 0; i < 36; ++i) p.getInventory().setItem(i, new ItemStack(Material.STONE, 64));
                    p.updateInventory();
                }
                case "close" -> p.closeInventory();
                case "save" -> p.saveData();
                default -> throw new IllegalArgumentException(args[0]);
            }
            p.sendMessage("MARKET " + args[0] + " " + response);
        } catch (Throwable error) {
            error.printStackTrace();
            sender.sendMessage("PROBE ERROR " + error);
        }
        return true;
    }
}
