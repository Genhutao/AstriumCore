package probe;

import io.papermc.paper.event.entity.FishHookStateChangeEvent;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerFishEvent.State;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

@SuppressWarnings({"deprecation", "removal"})
public final class FishingProbe extends JavaPlugin implements Listener {
    private static final String ACTOR = "FishActor", WATCH = "FishWatcher";
    private final EnumMap<State, Integer> count = new EnumMap<>(State.class);
    private final Set<String> errors = new LinkedHashSet<>();
    private String mode = "-", order = "", caught = "-", hand = "-";
    private int launches, clicks, hits, bobbing, attachments, damage, breaks, amount, initial, paid;
    private boolean off, open;
    private FishHook hook;
    private Item reward, loose;
    private int tick, lured, bite, missed;
    private int result = -1;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void check(boolean ok, String why) {
        if (!ok) errors.add(why);
    }

    private static String name(ItemStack item) {
        return item == null || item.getType().isAir() ? "AIR" : item.getType().name();
    }

    private void setup(Player player, String option, boolean otherHand) {
        if (player.getFishHook() != null) player.getFishHook().remove();
        off = otherHand;
        mode = option;
        launches = clicks = hits = bobbing = attachments = damage = breaks = amount = initial = paid = 0;
        tick = lured = bite = missed = 0;
        result = -1;
        open = false;
        order = "";
        caught = hand = "-";
        count.clear();
        errors.clear();
        hook = null;
        reward = null;
        ItemStack rod = new ItemStack(Material.FISHING_ROD);
        if (mode.equals("break")) rod.setDurability((short)63);
        if (mode.equals("lure")) rod.addEnchantment(Enchantment.LURE, 3);
        if (mode.equals("treasure") || mode.equals("history"))
            rod.addUnsafeEnchantment(Enchantment.LUCK_OF_THE_SEA, 100);
        var inventory = player.getInventory();
        inventory.clear();
        inventory.setHeldItemSlot(0);
        inventory.setItemInMainHand(off ? new ItemStack(Material.APPLE, 4) : rod);
        inventory.setItemInOffHand(off ? rod : new ItemStack(Material.APPLE, 3));
        // A delayed pickup from an earlier cast can land next to the rod.
        // Exercise both possible component formats regardless of the loot roll.
        if (mode.equals("creative")) {
            var book = new ItemStack(Material.ENCHANTED_BOOK);
            var stored = (EnchantmentStorageMeta) book.getItemMeta();
            stored.addStoredEnchant(Enchantment.MENDING, 1, true);
            check(book.setItemMeta(stored), "book");
            inventory.setItem(9, book);
            var bottle = new ItemStack(Material.POTION);
            var water = (PotionMeta) bottle.getItemMeta();
            water.setBasePotionType(PotionType.WATER);
            check(bottle.setItemMeta(water), "water");
            inventory.setItem(10, bottle);
        }
        player.updateInventory();
    }

    @EventHandler public void interact(PlayerInteractEvent event) {
        if (event.getPlayer().getName().equals(ACTOR) && name(event.getItem()).equals("FISHING_ROD")) {
            clicks++;
            if (mode.equals("interact")) event.setCancelled(true);
        }
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof FishHook line)) return;
        launches++;
        check(line == hook, "launchIdentity");
        order += "P";
        if (mode.equals("launchcancel")) event.setCancelled(true);
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (event.getEntity() != hook) return;
        hits++;
        if (mode.equals("hitcancel")) event.setCancelled(true);
    }

    @EventHandler public void change(FishHookStateChangeEvent event) {
        check(event.getEntity() == hook, "stateIdentity");
        check(event.getEntity().getState() != event.getNewHookState(), "stateOrder");
        if (event.getNewHookState() == FishHook.HookState.BOBBING) bobbing++;
        if (event.getNewHookState() == FishHook.HookState.HOOKED_ENTITY) attachments++;
    }

    @EventHandler public void damage(PlayerItemDamageEvent event) {
        if (!event.getPlayer().getName().equals(ACTOR) || event.getItem().getType() != Material.FISHING_ROD) return;
        damage++;
        paid += event.getDamage();
        if (mode.equals("wearcancel")) event.setCancelled(true);
        if (mode.equals("wearremove") && reward != null) reward.remove();
        if (mode.equals("wearswap")) event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.GOLD_INGOT));
    }

    @EventHandler public void broken(PlayerItemBreakEvent event) {
        if (event.getPlayer().getName().equals(ACTOR) && event.getBrokenItem().getType() == Material.FISHING_ROD) breaks++;
    }

    private void cast(PlayerFishEvent event) {
        hook = event.getHook();
        var player = event.getPlayer();
        tick = Bukkit.getCurrentTick();
        hand = String.valueOf(event.getHand());
        check(player.getFishHook() == hook && hook.getShooter() == player && hook.getOwnerUniqueId().equals(player.getUniqueId()), "castIdentity");
        check(hook.getState() == FishHook.HookState.UNHOOKED && hook.getHookedEntity() == null && !hook.isDead(), "castState");
        check(hook.getEntityId() > 0 && hook.getType() == EntityType.FISHING_BOBBER, "castId");
        check(hook.getMinWaitTime() == 100 && hook.getMaxWaitTime() == 600 && hook.getMinLureTime() == 20
                && hook.getMaxLureTime() == 80 && hook.getMinLureAngle() == 0 && hook.getMaxLureAngle() == 360
                && hook.getApplyLure() && hook.isSkyInfluenced() && hook.isRainInfluenced(), "defaults");
        if (mode.equals("cancel")) event.setCancelled(true);
        if (mode.equals("swap")) player.getInventory().setItemInMainHand(new ItemStack(Material.CARROT, 2));
        if (mode.equals("remove")) hook.remove();
        if (mode.equals("natural")) return;
        if (mode.equals("entity") || mode.equals("entitycancel") || mode.equals("manual") || mode.equals("hitcancel"))
            hook.setVelocity(new Vector(0, -.1, .95));
        if (mode.equals("cow")) hook.setVelocity(new Vector(0, -.20, .95));
        if (mode.equals("ground")) hook.setVelocity(new Vector(0, -.55, -.3));
        if (mode.equals("empty")) hook.setVelocity(new Vector(0, .8, 0));
        boolean longWait = mode.equals("hold") || mode.equals("weather");
        hook.setWaitTime(longWait ? 1200 : 4, longWait ? 1200 : 4);
        if (mode.equals("history")) hook.setLureTime(45, 45);
        else hook.setLureTime(5, 5);
        hook.setLureAngle(0, 0);
        if (mode.equals("lure")) hook.setWaitTime(304, 304);
        if (!mode.equals("weather")) {
            hook.setRainInfluenced(false);
            hook.setSkyInfluenced(false);
        }
        if (mode.equals("forced")) {
            hook.setApplyLure(false);
            hook.setBiteChance(.125);
            hook.setTimeUntilBite(7);
            check(hook.getTimeUntilBite() == 7 && hook.getBiteChance() == .125 && !hook.getApplyLure(), "force");
        }
    }

    @EventHandler public void fish(PlayerFishEvent event) {
        Player player = event.getPlayer();
        if (!player.getName().equals(ACTOR)) return;
        State state = event.getState();
        int n = count.merge(state, 1, Integer::sum);
        boolean handEvent = state != State.LURED && state != State.BITE && state != State.FAILED_ATTEMPT;
        EquipmentSlot expected = handEvent ? off ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND : null;
        check(event.getHand() == expected, "hand" + state);
        if (state != State.FISHING) check(event.getHook() == hook && player.getFishHook() == hook, "hook" + state);
        switch (state) {
            case FISHING -> { order += "F"; cast(event); }
            case LURED -> {
                order += "L";
                lured = Bukkit.getCurrentTick();
                if (mode.equals("lurecancel") && n == 1) event.setCancelled(true);
            }
            case BITE -> {
                order += "B";
                bite = Bukkit.getCurrentTick();
                open = hook.isInOpenWater();
                if (mode.equals("bitecancel") && n == 1) event.setCancelled(true);
            }
            case FAILED_ATTEMPT -> { order += "M"; missed = Bukkit.getCurrentTick(); }
            case CAUGHT_FISH -> {
                order += "C";
                if (!(event.getCaught() instanceof Item drop)) {
                    errors.add("missingItem");
                    return;
                }
                check(drop.getWorld() == hook.getWorld(), "caughtWorld");
                reward = drop;
                initial = event.getExpToDrop();
                check(initial >= 1 && initial <= 6, "initialXp");
                caught = name(drop.getItemStack());
                check(!caught.equals("AIR"), "airCatch");
                if (mode.equals("catchcancel") && n == 1) event.setCancelled(true);
                if (mode.equals("catchswap")) player.getInventory().setItemInMainHand(new ItemStack(Material.POTATO));
                if (mode.equals("rewrite") || mode.equals("catchcancel")) {
                    drop.setItemStack(new ItemStack(Material.DIAMOND, 2));
                    event.setExpToDrop(11);
                    check(hook.retrieve(expected) == 0, "recursiveCatch");
                }
                amount = event.getExpToDrop();
            }
            case CAUGHT_ENTITY -> {
                order += "E";
                check(event.getCaught() != null && event.getCaught().getEntityId() == hook.getHookedEntity().getEntityId(), "hooked");
                caught = event.getCaught().getType().name();
                if (mode.equals("entitycancel") && n == 1) event.setCancelled(true);
            }
            case IN_GROUND -> order += "G";
            case REEL_IN -> { order += "R"; if (mode.equals("reelcancel") && n == 1) event.setCancelled(true); }
        }
    }

    private static int diamonds(Player player) {
        int total = 0;
        for (var item : player.getInventory().getStorageContents())
            if (item != null && item.getType() == Material.DIAMOND) total += item.getAmount();
        return total;
    }

    private String state(Player player) {
        var inv = player.getInventory();
        var rod = off ? inv.getItemInOffHand() : inv.getItemInMainHand();
        var other = off ? inv.getItemInMainHand() : inv.getItemInOffHand();
        FishHook line = player.getFishHook();
        String extra = "";
        if (line != null && line.isValid()) {
            check(line == hook && line.getWorld() == player.getWorld(), "worldIdentity");
            check(line.getWorld().getEntity(line.getUniqueId()) == line
                    && Bukkit.getEntity(line.getUniqueId()) == line, "uuid");
            check(line.getWorld().getEntitiesByClass(FishHook.class).contains(line), "byClass");
            check(line.getWorld().getNearbyEntities(line.getLocation(), .6, .6, .6).contains(line), "nearby");
            Entity target = line.getHookedEntity();
            extra = " state=" + line.getState() + " wait=" + line.getWaitTime() + " eta=" + line.getTimeUntilBite()
                    + " ground=" + line.isOnGround() + " wet=" + line.isInWater() + " open=" + line.isInOpenWater()
                    + " viewers=" + line.getTrackedBy().size() + " target=" + (target == null ? 0 : target.getEntityId())
                    + " x=" + line.getX() + " y=" + line.getY() + " z=" + line.getZ() + " chance=" + line.getBiteChance();
        }
        if (loose != null && loose.isValid()) {
            extra += " dropId=" + loose.getEntityId() + " dropZ=" + loose.getZ();
        }
        if (reward != null && reward.isValid()) {
            var spot = reward.getLocation();
            var speed = reward.getVelocity();
            extra += " drop=" + spot.getX() + "/" + spot.getY() + "/" + spot.getZ()
                    + " velocity=" + speed.getX() + "/" + speed.getY() + "/" + speed.getZ()
                    + " stack=" + name(reward.getItemStack()) + "/" + reward.getItemStack().getAmount();
        }
        return "FH mode=" + mode + " now=" + Bukkit.getCurrentTick() + " tick=" + tick + " hand=" + hand
                + " casts=" + count.getOrDefault(State.FISHING, 0) + " clicks=" + clicks + " launch=" + launches
                + " hits=" + hits + " attached=" + attachments + " bobbing=" + bobbing + " bobber="
                + (line != null) + " dead=" + (hook != null && hook.isDead()) + " wire=" + (hook == null ? 0 : hook.getEntityId())
                + " uuid=" + (hook == null ? "-" : hook.getUniqueId()) + " lured=" + lured + " bite=" + bite
                + " missed=" + missed + " openAtBite=" + open + " caught=" + caught + " initial=" + initial
                + " xp=" + amount + " damage=" + damage + " breaks=" + breaks + " paid=" + paid + " rod=" + name(rod)
                + " wear=" + (rod == null ? 0 : rod.getDurability()) + " other=" + name(other)
                + " amount=" + (other == null ? 0 : other.getAmount()) + " diamonds=" + diamonds(player) + " api=" + result
                + " order=" + (order.isEmpty() ? "-" : order) + extra
                + " errors=" + (errors.isEmpty() ? "-" : String.join(",", errors)) + " end";
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var player = Bukkit.getPlayerExact(ACTOR);
            String op = args.length == 0 ? "state" : args[0];
            var viewer = Bukkit.getPlayerExact(WATCH);
            if (op.equals("gone")) {
                sender.sendMessage("FH dead=" + (hook != null && hook.isDead()) + " online=" + (player != null)
                        + " left=" + (hook == null || Bukkit.getEntity(hook.getUniqueId()) == null) + " errors=- end");
                return true;
            }
            switch (op) {
                case "setup" -> setup(player, args[1], args.length > 2 && args[2].equals("off"));
                case "hide" -> viewer.hidePlayer(this, player);
                case "show" -> viewer.showPlayer(this, player);
                case "remove" -> { if (player.getFishHook() != null) player.getFishHook().remove(); }
                case "reset" -> hook.resetFishingState();
                case "force" -> hook.setTimeUntilBite(4);
                case "attach" -> hook.setHookedEntity(viewer);
                case "pull" -> result = hook.pullHookedEntity() ? 1 : 0;
                case "detach" -> hook.setHookedEntity(null);
                case "retrieve" -> result = hook.retrieve(off ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND);
                case "clear" -> { player.getInventory().clear(); player.updateInventory(); }
                case "drop" -> {
                    var at = new org.bukkit.Location(player.getWorld(), .5, 153.01, 3.5);
                    loose = player.getWorld().dropItem(at, new ItemStack(Material.EMERALD, 1));
                    loose.setVelocity(new Vector());
                    loose.setPickupDelay(500);
                }
                case "cleanup" -> { if (loose != null && loose.isValid()) loose.remove(); }
                case "state" -> {}
                default -> throw new IllegalArgumentException(op);
            }
            sender.sendMessage(state(player));
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
