package probe;

import com.destroystokyo.paper.entity.villager.Reputation;
import com.destroystokyo.paper.entity.villager.ReputationType;
import io.papermc.paper.event.player.PlayerTradeEvent;
import java.util.Comparator;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.VillagerAcquireTradeEvent;
import org.bukkit.event.entity.VillagerReplenishTradeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.view.MerchantView;
import org.bukkit.plugin.java.JavaPlugin;

public final class VillagerTradeProbe extends JavaPlugin implements Listener {
    private int clicks, trades, granted, refills;
    private String mode = "normal", error = "-";
    private Villager saved;

    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this, this); }

    private void check(boolean condition, String why) {
        if (!Bukkit.isPrimaryThread() || !condition) {
            error = why;
            throw new AssertionError(why);
        }
    }

    @EventHandler public void interact(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof Villager v)) return;
        check(v.isValid(), "invalid-resident");
        ++clicks;
        if (mode.equals("cancel-interact")) event.setCancelled(true);
    }

    @EventHandler public void trade(PlayerTradeEvent event) {
        var v = (Villager) event.getVillager();
        check(v == event.getMerchant() && v.getTrader() == event.getPlayer() &&
                event.getPlayer().getOpenInventory() instanceof MerchantView view &&
                view.getMerchant() == v && view.getTopInventory().getMerchant() == v, "trade-identity");
        ++trades;
        if (mode.equals("cancel-buy")) event.setCancelled(true);
        if (mode.equals("stale")) v.setVillagerExperience(v.getVillagerExperience() + 1);
    }

    @EventHandler public void grant(VillagerAcquireTradeEvent event) {
        ++granted;
        check(event.getEntity() instanceof Villager && event.getRecipe().getResult() != null, "grant");
        if (mode.equals("cancel-offer")) event.setCancelled(true);
        if (mode.equals("grant-edit")) {
            var recipe = new MerchantRecipe(new ItemStack(Material.GOLD_INGOT, 4), 5);
            recipe.addIngredient(new ItemStack(Material.WHEAT, 12));
            event.setRecipe(recipe);
        }
    }

    @EventHandler public void refill(VillagerReplenishTradeEvent event) {
        check(event.getEntity() instanceof Villager && event.getBonus() > 0, "restock");
        ++refills;
        if (mode.equals("cancel-refill")) event.setCancelled(true);
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try {
            Player p = (Player) sender;
            var nearby = p.getWorld().getEntitiesByClass(Villager.class);
            if (saved == null || !saved.isValid()) saved = nearby.stream().min(Comparator.comparingDouble(
                    v -> v.getLocation().distanceSquared(p.getLocation()))).orElseThrow();
            Villager v = saved;
            var id = p.getUniqueId();
            switch (args[0]) {
                case "status" -> {}
                case "mode" -> mode = args[1];
                case "farm" -> {
                    v.setProfession(Villager.Profession.FARMER);
                    p.getInventory().clear();
                    p.getInventory().setItem(0, new ItemStack(Material.WHEAT, 64));
                    p.getInventory().setItem(1, new ItemStack(Material.WHEAT, 36));
                    p.updateInventory();
                }
                case "restock" -> v.restock();
                case "demand" -> v.updateDemand();
                case "stock" -> v.getRecipe(0).setUses(Integer.parseInt(args[1]));
                case "reset" -> v.resetOffers();
                case "rank" -> v.increaseLevel(Integer.parseInt(args[1]));
                case "xp" -> v.setVillagerExperience(Integer.parseInt(args[1]));
                case "job" -> v.setProfession(Villager.Profession.valueOf(args[1]));
                case "trust" -> {
                    var reputation = v.getReputation(id);
                    reputation.setReputation(ReputationType.MAJOR_POSITIVE, Integer.parseInt(args[1]));
                    v.setReputation(id, reputation);
                    reputation.setReputation(ReputationType.MAJOR_POSITIVE, 0);
                    check(v.getReputation(id).getReputation(ReputationType.MAJOR_POSITIVE)
                            == Integer.parseInt(args[1]), "reputation-alias");
                }
                case "custom" -> {
                    var sword = new ItemStack(Material.DIAMOND_SWORD);
                    var damage = (Damageable) sword.getItemMeta();
                    damage.setDamage(17);
                    sword.setItemMeta(damage);
                    var recipe = new MerchantRecipe(sword, 0, 6, true, 8, .05f);
                    recipe.addIngredient(new ItemStack(Material.EMERALD, 3));
                    v.setRecipes(List.of(recipe));
                }
                case "all" -> {
                    int jobs = 0;
                    for (var job : Villager.Profession.values()) {
                        v.setVillagerLevel(1);
                        v.setVillagerExperience(0);
                        v.setProfession(job);
                        if (job == Villager.Profession.NONE || job == Villager.Profession.NITWIT) {
                            check(v.getRecipeCount() == 0, "unemployed");
                            continue;
                        }
                        ++jobs;
                        check(v.getRecipeCount() == 2, "novice-" + job);
                        check(v.increaseLevel(4) && v.getVillagerLevel() == 5 && v.getRecipeCount() == 10,
                                "master-" + job + "-" + v.getRecipeCount());
                        for (var recipe : v.getRecipes())
                            check(!recipe.getIngredients().isEmpty() && !recipe.getResult().isEmpty(), "empty");
                    }
                    check(jobs == 13, "jobs");
                }
                case "novice" -> {
                    v.setVillagerLevel(1);
                    v.setVillagerExperience(0);
                    v.setProfession(Villager.Profession.LIBRARIAN);
                    p.getInventory().clear();
                    p.getInventory().setItem(0, new ItemStack(Material.EMERALD, 32));
                    p.getInventory().setItem(1, new ItemStack(Material.BOOK, 3));
                    p.updateInventory();
                }
                case "save" -> p.saveData();
                default -> throw new IllegalArgumentException(args[0]);
            }
            int count = v.getRecipeCount();
            var first = count == 0 ? null : v.getRecipe(0);
            var rep = v.getReputation(id);
            var trader = v.getTrader();
            sender.sendMessage("RES wire=" + v.getEntityId() + " uuid=" + v.getUniqueId() + " job=" +
                    v.getProfession().name() + " level=" + v.getVillagerLevel() + " xp=" + v.getVillagerExperience() +
                    " restocks=" + v.getRestocksToday() + " offers=" + count + " uses=" +
                    (first == null ? -1 : first.getUses()) + " demand=" + (first == null ? -1 : first.getDemand()) +
                    " result=" + (first == null ? "-" : first.getResult().getType()) + " price=" +
                    (first == null ? -1 : first.getAdjustedIngredient1().getAmount()) + " trader=" +
                    (trader == null ? "-" : trader.getName()) + " rep=" + rep.getReputation(ReputationType.TRADING) +
                    " trust=" + rep.getReputation(ReputationType.MAJOR_POSITIVE) +
                    " clicks=" + clicks + " buys=" + trades + " grants=" + granted + " refills=" + refills +
                    " error=" + error + " end");
        } catch (Throwable problem) {
            problem.printStackTrace();
            sender.sendMessage("PROBE ERROR " + problem);
        }
        return true;
    }
}
