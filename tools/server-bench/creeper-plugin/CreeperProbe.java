package probe;

import com.destroystokyo.paper.event.entity.CreeperIgniteEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.entity.CreeperPowerEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled against Paper; all gameplay transitions use live Bukkit handles or client inputs. */
@SuppressWarnings({"removal", "deprecation"})
public final class CreeperProbe extends JavaPlugin implements Listener {
    private static final String RUNNER = "CreeperRunner";
    private static final NamespacedKey KEY = new NamespacedKey("creepercheck", "marker");
    private String mode = "watch", errors = "-", order = "", who = "-";
    private EquipmentSlot hand = EquipmentSlot.HAND;
    private Creeper active;
    private int primes, blasts, blocks, hurt, hurtMob, flames;
    private float radius;
    private String location = "-";
    private double amount;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String message) {
        if (!ok && errors.equals("-")) errors = message;
    }

    private static boolean empty(ItemStack item) { return item == null || item.isEmpty(); }
    private static int count(ItemStack item) { return empty(item) ? 0 : item.getAmount(); }

    private static String mark(ItemStack item) {
        return empty(item) || !item.hasItemMeta() ? "-" :
                item.getItemMeta().getPersistentDataContainer().getOrDefault(KEY, PersistentDataType.STRING, "-");
    }

    private static int damage(ItemStack item) {
        return !empty(item) && item.getType() == Material.FLINT_AND_STEEL
                && item.getItemMeta() instanceof Damageable meta ? meta.getDamage() : -1;
    }

    private static String tag(Entity e) {
        return e == null ? "-" : e instanceof Player player ? player.getName() : e.getType().name();
    }

    private static void swap(Player player) {
        var inv = player.getInventory();
        var main = inv.getItemInMainHand();
        inv.setItemInMainHand(inv.getItemInOffHand());
        inv.setItemInOffHand(main);
        player.updateInventory();
    }

    @EventHandler public void click(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() != active || !RUNNER.equals(event.getPlayer().getName())) return;
        order += "I";
        check(Bukkit.isPrimaryThread() && event.getHand() == hand && active.isValid(), "interact");
        if (mode.equals("deny")) event.setCancelled(true);
        if (mode.equals("clickswap")) swap(event.getPlayer());
    }

    @EventHandler public void ignite(CreeperIgniteEvent event) {
        if (event.getEntity() != active) return;
        order += event.isIgnited() ? "L" : "U";
        check(event.isIgnited() != active.isIgnited(), "ignite-order");
        if (mode.equals("cancel")) event.setCancelled(true);
        if (mode.equals("rewrite")) event.setIgnited(!event.isIgnited());
        if (mode.equals("stale")) active.setExplosionRadius(4);
        if (mode.equals("swaphand")) swap(Bukkit.getPlayerExact(RUNNER));
        if (mode.equals("recursive")) active.ignite();
    }

    @EventHandler public void power(CreeperPowerEvent event) {
        if (event.getEntity() != active) return;
        check(event.getLightning() == null, "false-lightning");
        order += switch (event.getCause()) {
            case SET_ON -> "T";
            case SET_OFF -> "F";
            default -> "?";
        };
        if (mode.equals("powercancel")) event.setCancelled(true);
        if (mode.equals("powerstale")) active.setExplosionRadius(4);
    }

    @EventHandler public void wear(PlayerItemDamageEvent event) {
        if (!RUNNER.equals(event.getPlayer().getName())) return;
        order += "W";
        check(event.getOriginalDamage() == 1 && event.getDamage() == 1 && "tool".equals(mark(event.getItem())),
                "durability");
        if (mode.equals("wearcancel")) event.setCancelled(true);
        if (mode.equals("double")) event.setDamage(2);
        if (mode.equals("wearswap")) swap(event.getPlayer());
        if (mode.equals("wearstale")) active.setExplosionRadius(4);
        if (mode.equals("clone")) {
            var inv = event.getPlayer().getInventory();
            if (hand == EquipmentSlot.HAND) inv.setItemInMainHand(inv.getItemInMainHand().clone());
            else inv.setItemInOffHand(inv.getItemInOffHand().clone());
        }
    }

    @EventHandler public void broken(PlayerItemBreakEvent event) {
        if (!RUNNER.equals(event.getPlayer().getName())) return;
        order += "B";
        var inv = event.getPlayer().getInventory();
        check("tool".equals(mark(event.getBrokenItem())) && active.isIgnited() &&
                empty(hand == EquipmentSlot.HAND ? inv.getItemInMainHand() : inv.getItemInOffHand()), "break");
    }

    @EventHandler public void prime(ExplosionPrimeEvent event) {
        if (event.getEntity() != active) return;
        ++primes;
        order += "P";
        radius = event.getRadius();
        location = active.getX() + "," + active.getY() + "," + active.getZ();
        who = tag(active.getIgniter());
        check(active.isValid() && !event.getFire() && radius == Math.min(32,
                active.getExplosionRadius() * (active.isPowered() ? 2 : 1)), "prime");
        if (mode.equals("primecancel")) event.setCancelled(true);
        if (mode.equals("small")) event.setRadius(1f);
        if (mode.equals("fire")) event.setFire(true);
        if (mode.equals("invalid")) event.setRadius(Float.NaN);
    }

    @EventHandler public void hit(EntityDamageByEntityEvent event) {
        if (event.getDamager() != active || active == null) return;
        check(event.getCause() == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION &&
                event.getDamageSource().getDirectEntity() == active &&
                event.getDamageSource().getCausingEntity() == active, "blast-source");
        if (event.getEntity() instanceof Player player && player.getName().equals(RUNNER)) {
            ++hurt;
            amount = event.getDamage();
            if (mode.equals("rewritehit")) event.setDamage(2);
            else event.setCancelled(true);
        } else if (event.getEntity() instanceof Cow) {
            ++hurtMob;
            event.setCancelled(true);
        }
    }

    @EventHandler public void blast(EntityExplodeEvent event) {
        if (event.getEntity() != active) return;
        order += "E";
        ++blasts;
        blocks += event.blockList().size();
        check(active.isValid() && event.getLocation().getWorld() == active.getWorld(), "blast");
        if (mode.equals("blockcancel")) event.setCancelled(true);
        if (mode.equals("filter")) event.blockList().removeIf(b -> b.getX() == 0);
    }

    @EventHandler public void fire(BlockIgniteEvent event) {
        if (event.getIgnitingEntity() != active || active == null) return;
        ++flames;
        check(event.getCause() == BlockIgniteEvent.IgniteCause.EXPLOSION, "ignition");
        event.setCancelled(true);
    }

    private void reset(String next) {
        mode = next;
        who = errors = "-";
        order = "";
        primes = blasts = blocks = hurt = hurtMob = flames = 0;
        radius = 0;
        amount = 0;
    }

    private void equipment(Player player, String[] args) {
        reset("reset");
        active.setIgnited(false);
        active.setMaxFuseTicks(1800);
        active.setExplosionRadius(3);
        active.setFuseTicks(0);
        hand = args[2].equals("off") ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
        boolean tool = args[3].equals("tool");
        var stack = new ItemStack(tool ? Material.FLINT_AND_STEEL : Material.FIRE_CHARGE, Integer.parseInt(args[4]));
        var meta = stack.getItemMeta();
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "tool");
        if (tool) ((Damageable)meta).setDamage(Integer.parseInt(args[5]));
        if (args[1].equals("unbreakable")) meta.setUnbreakable(true);
        if (!stack.setItemMeta(meta) || !"tool".equals(mark(stack))) throw new AssertionError("marker");
        var inv = player.getInventory();
        inv.clear();
        inv.setHeldItemSlot(0);
        var other = new ItemStack(Material.CARROT, 7);
        inv.setItemInMainHand(hand == EquipmentSlot.HAND ? stack : other);
        inv.setItemInOffHand(hand == EquipmentSlot.HAND ? other : stack);
        player.updateInventory();
        reset(args[1]);
    }

    private void reject(Runnable change) {
        try {
            change.run();
            check(false, "bounds");
        } catch (IllegalArgumentException expected) { }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var player = Bukkit.getPlayerExact(RUNNER);
            switch (args[0]) {
                case "watch" -> {
                    int wire = Integer.parseInt(args[1]);
                    active = player.getWorld().getEntitiesByClass(Creeper.class).stream()
                            .filter(mob -> mob.getEntityId() == wire).findFirst().orElseThrow();
                    reset("watch");
                    check(active.getWorld().getEntity(active.getUniqueId()) == active, "lookup");
                }
                case "stats" -> { }
                case "mode" -> reset(args[1]);
                case "equip" -> equipment(player, args);
                case "power" -> active.setPowered(Boolean.parseBoolean(args[1]));
                case "fuse" -> active.setFuseTicks(Integer.parseInt(args[1]));
                case "max" -> active.setMaxFuseTicks(Integer.parseInt(args[1]));
                case "radius" -> active.setExplosionRadius(Integer.parseInt(args[1]));
                case "ignite" -> active.ignite();
                case "light" -> active.ignite(player);
                case "cow" -> active.ignite(player.getWorld().getEntitiesByClass(Cow.class).stream()
                        .findFirst().orElseThrow());
                case "defuse" -> active.setIgnited(false);
                case "explode" -> active.explode();
                case "bounds" -> {
                    reject(() -> active.setExplosionRadius(-1));
                    reject(() -> active.setExplosionRadius(33));
                    reject(() -> active.setMaxFuseTicks(0));
                    reject(() -> active.setMaxFuseTicks(32768));
                    reject(() -> active.setFuseTicks(-1));
                    reject(() -> active.setFuseTicks(active.getMaxFuseTicks() + 1));
                }
                case "expired" -> {
                    check(!active.isValid(), "still-alive");
                    try {
                        active.setPowered(true);
                        check(false, "stale");
                    } catch (IllegalStateException expected) { }
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
            boolean valid = active != null && active.isValid();
            var inv = player.getInventory();
            var main = inv.getItemInMainHand();
            var off = inv.getItemInOffHand();
            var held = hand == EquipmentSlot.HAND ? main : off;
            sender.sendMessage("CP mode=" + mode + " order=" + (order.isEmpty() ? "-" : order) +
                    " alive=" + valid + " wire=" + (active == null ? 0 : active.getEntityId()) +
                    " pos=" + (valid ? active.getX() + "," + active.getY() + "," + active.getZ() : location) +
                    " powered=" + (valid && active.isPowered()) + " lit=" + (valid && active.isIgnited()) +
                    " owner=" + (valid ? tag(active.getIgniter()) : "-") + " who=" + who +
                    " max=" + (valid ? active.getMaxFuseTicks() : -1) +
                    " fuse=" + (valid ? active.getFuseTicks() : -1) +
                    " radius=" + (valid ? active.getExplosionRadius() : -1) +
                    " primes=" + primes + " first=" + radius + " blasts=" + blasts + " blocks=" + blocks +
                    " hurt=" + hurt + " mob=" + hurtMob + " amount=" + amount + " flames=" + flames +
                    " main=" + count(main) + " off=" + count(off) + " mark=" + mark(held) +
                    " damage=" + damage(held) + " hp=" + player.getHealth() + " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
