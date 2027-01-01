package probe;

import com.destroystokyo.paper.event.player.PlayerReadyArrowEvent;
import io.papermc.paper.event.entity.EntityLoadCrossbowEvent;
import io.papermc.paper.event.player.PlayerStopUsingItemEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.CrossbowMeta;
import org.bukkit.plugin.java.JavaPlugin;
import static io.papermc.paper.datacomponent.DataComponentTypes.*;

@SuppressWarnings({"deprecation","removal"})
public final class CrossbowProbe extends JavaPlugin implements Listener {
    private String mode = "normal", hand = "-", fault = "-", targets = "-";
    private int ready, loads, shoots, launches, wear, hits, damages, broken, tick, stops, melee;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void verify(boolean ok, String reason) {
        if (!Bukkit.isPrimaryThread()) fault = "thread";
        else if (!ok && fault.equals("-")) fault = reason;
    }

    @EventHandler public void load(EntityLoadCrossbowEvent event) {
        ++loads;
        hand = event.getHand().name();
        var player = (Player) event.getEntity();
        tick = player.getHandRaisedTime();
        verify(event.getCrossbow().getItemMeta() instanceof CrossbowMeta bow && !bow.hasChargedProjectiles()
                && event.shouldConsumeItem(), "load");
        if (mode.equals("load-veto")) event.setCancelled(true);
        if (mode.equals("free")) event.setConsumeItem(false);
        if (mode.equals("swap-load")) player.getInventory().setItemInMainHand(new ItemStack(Material.STICK));
    }

    @EventHandler public void ready(PlayerReadyArrowEvent event) {
        ++ready;
        verify(event.getArrow().getType() == Material.ARROW && event.getBow().getType() == Material.CROSSBOW, "ready");
        if (mode.equals("ready-veto")) event.setCancelled(true);
        if (mode.equals("swap-ammo")) event.getPlayer().getInventory().setItem(8, new ItemStack(Material.STICK));
    }

    @EventHandler public void stop(PlayerStopUsingItemEvent event) {
        if (event.getItem().getType() == Material.CROSSBOW) ++stops;
    }

    @EventHandler public void shoot(EntityShootBowEvent event) {
        ++shoots;
        var arrow = (Arrow) event.getProjectile();
        hand = event.getHand().name();
        verify(event.getBow().getItemMeta() instanceof CrossbowMeta bow && !bow.hasChargedProjectiles()
                && event.getForce() == 1 && event.getConsumable().getType() == Material.ARROW
                && arrow.getShooter() == event.getEntity() && arrow.isShotFromCrossbow() && arrow.isCritical(), "shoot");
        boolean free = event.getConsumable().hasData(INTANGIBLE_PROJECTILE)
                || ((Player) event.getEntity()).getGameMode() == GameMode.CREATIVE;
        verify(arrow.getPickupStatus() == (free ? AbstractArrow.PickupStatus.CREATIVE_ONLY :
                AbstractArrow.PickupStatus.ALLOWED), "pickup");
        verify(arrow.getPierceLevel() == event.getBow().getEnchantmentLevel(Enchantment.PIERCING), "pierce");
        if (mode.equals("shoot-veto") || mode.equals("volley-veto") && shoots == 2) event.setCancelled(true);
        if (mode.equals("swap-shot")) ((Player) event.getEntity()).getInventory().setItemInMainHand(new ItemStack(Material.STICK));
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof Arrow arrow)) return;
        ++launches;
        verify(arrow.isShotFromCrossbow() && arrow.getWeapon().getType() == Material.CROSSBOW, "launch");
        if (mode.equals("launch-veto")) event.setCancelled(true);
    }

    @EventHandler public void wear(PlayerItemDamageEvent event) {
        if (event.getItem().getType() != Material.CROSSBOW) return;
        ++wear;
        verify(event.getDamage() == 1, "wear");
        if (mode.equals("wear-veto")) event.setCancelled(true);
    }

    @EventHandler public void broken(PlayerItemBreakEvent event) {
        if (event.getBrokenItem().getType() == Material.CROSSBOW) ++broken;
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof Arrow arrow)) return;
        ++hits;
        verify(arrow.isShotFromCrossbow(), "impact");
    }

    @EventHandler public void hurt(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player) ++melee;
        if (!(event.getDamager() instanceof Arrow arrow)) return;
        ++damages;
        targets += "/" + event.getEntity().getEntityId();
        int expectedPierce = mode.equals("team") ? 0 : 1;
        verify(arrow.isShotFromCrossbow() && arrow.getPierceLevel() == expectedPierce
                && event.getFinalDamage() > 0, "damage");
        event.setDamage(3);
    }

    private String describe(ItemStack bow) {
        if (bow == null || bow.getType().isAir()) return "-";
        if (!(bow.getItemMeta() instanceof CrossbowMeta meta)) return bow.getType().name();
        var shots = meta.getChargedProjectiles();
        var data = bow.getData(CHARGED_PROJECTILES);
        verify(data != null && data.projectiles().equals(shots) &&
                meta.hasChargedProjectiles() == !shots.isEmpty(), "component");
        StringBuilder flags = new StringBuilder();
        for (var shot : shots) {
            verify(shot.getAmount() == 1 && shot.getType() == Material.ARROW, "shot-item");
            flags.append(shot.hasData(INTANGIBLE_PROJECTILE) ? 'F' : 'P');
            shot.setAmount(19);
        }
        for (var shot : meta.getChargedProjectiles()) verify(shot.getAmount() == 1, "alias");
        return "C/" + bow.getDurability() + "/" + (shots.isEmpty() ? "-" : flags.toString());
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        try {
            var inv = player.getInventory();
            switch (args[0]) {
                case "prepare" -> {
                    for (var arrow : player.getWorld().getEntitiesByClass(Arrow.class)) arrow.remove();
                    mode = args[1];
                    inv.clear();
                    inv.setHeldItemSlot(0);
                    var bow = new ItemStack(Material.CROSSBOW);
                    if (mode.equals("quick")) bow.addUnsafeEnchantment(Enchantment.QUICK_CHARGE, 3);
                    if (mode.startsWith("volley")) bow.addUnsafeEnchantment(Enchantment.MULTISHOT, 1);
                    if (mode.equals("pierce")) bow.addUnsafeEnchantment(Enchantment.PIERCING, 1);
                    if (mode.equals("broken")) bow.setDurability((short)(Material.CROSSBOW.getMaxDurability() - 1));
                    if (mode.equals("offhand")) inv.setItemInOffHand(bow);
                    else inv.setItemInMainHand(bow);
                    if (!mode.equals("empty")) inv.setItem(8, new ItemStack(Material.ARROW, 3));
                    player.updateInventory();
                    loads = ready = shoots = launches = wear = hits = damages = broken = tick = stops = 0;
                    targets = hand = "-";
                }
                case "hold" -> player.setActiveItemRemainingTime(72000 - Integer.parseInt(args[1]));
                case "mode" -> mode = args[1];
                case "clear" -> {
                    for (var arrow : player.getWorld().getEntitiesByClass(Arrow.class)) arrow.remove();
                }
                case "board" -> {
                    var other = getServer().getPlayerExact("DeathVictim");
                    var boards = getServer().getScoreboardManager();
                    player.setScoreboard(boards.getMainScoreboard());
                    other.setScoreboard(boards.getMainScoreboard());
                    if (!args[1].equals("main")) {
                        var board = boards.getNewScoreboard();
                        var party = board.registerNewTeam("party");
                        party.addEntry(player.getName());
                        party.addEntry(other.getName());
                        party.setAllowFriendlyFire(false);
                        Player owner = args[1].equals("target") ? other : player;
                        owner.setScoreboard(board);
                        verify(owner.getScoreboard() == board && board.getEntryTeam(other.getName()) == party
                                && !party.allowFriendlyFire(), "private-board");
                    }
                }
                case "state" -> {}
                default -> throw new IllegalArgumentException("unknown action");
            }
            int count = 0, arrows = 0, stuck = 0, recoverable = 0, crossbow = 0;
            for (var item : inv.getStorageContents()) {
                if (item != null && item.getType() == Material.ARROW) count += item.getAmount();
            }
            for (var arrow : player.getWorld().getEntitiesByClass(Arrow.class)) {
                ++arrows;
                if (arrow.isInBlock()) ++stuck;
                if (arrow.getPickupStatus() == AbstractArrow.PickupStatus.ALLOWED) ++recoverable;
                if (arrow.isShotFromCrossbow()) ++crossbow;
            }
            var victim = getServer().getPlayerExact("DeathVictim");
            var shield = victim == null ? null : victim.getInventory().getItemInOffHand();
            String target = victim == null ? "-" : victim.getHealth() + "/" + victim.isBlocking() + "/" +
                    (shield == null ? "-" : shield.getType() + "/" + shield.getDurability());
            sender.sendMessage("CB mode=" + mode + " hand=" + hand + " main=" + describe(inv.getItemInMainHand()) +
                    " off=" + describe(inv.getItemInOffHand()) + " ammo=" + count + " active=" + player.isHandRaised() +
                    " tick=" + tick + " stops=" + stops + " load=" + loads + "/" + ready + " fire=" +
                    shoots + "/" + launches + "/" + wear + "/" + broken + " live=" + arrows + "/" + stuck +
                    "/" + recoverable + "/" + crossbow + " hits=" + hits + " targets=" + targets + " damage=" +
                    damages + " melee=" + melee + " victim=" + target + " fault=" + fault + " end");
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("CB failure=" + failure.getClass().getName() + " end");
        }
        return true;
    }
}
