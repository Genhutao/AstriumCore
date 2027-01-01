package probe;

import java.util.Arrays;
import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled against Paper. The protocol client drives real placement, veto and mutation paths. */
@SuppressWarnings({"deprecation", "removal"})
public final class CrystalProbe extends JavaPlugin implements Listener {
    private static final String PLAYER = "CrystalRunner";
    private int clicks, places, spawns, cancelled;
    private String mode = "allow", hand = "-", action = "-", item = "-", errors = "-";
    private EnderCrystal candidate;
    private int hits, primes, incoming;
    private float radius = -1;
    private String direct = "-", cause = "-", attacker = "-", incomingType = "-";

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void check(boolean value, String label) {
        if (!value && errors.equals("-")) errors = label;
    }

    @EventHandler public void interact(PlayerInteractEvent event) {
        var player = event.getPlayer();
        if (!player.getName().equals(PLAYER) || event.getMaterial() != Material.END_CRYSTAL
                || event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ++clicks;
        var inv = player.getInventory();
        hand = String.valueOf(event.getHand());
        action = event.getAction().name();
        item = event.getMaterial().name();
        check(Bukkit.isPrimaryThread() && player == Bukkit.getPlayerExact(PLAYER), "actor");
        check(event.getHand() == EquipmentSlot.HAND || event.getHand() == EquipmentSlot.OFF_HAND, "hand");
        boolean off = event.getHand() == EquipmentSlot.OFF_HAND;
        check(event.getItem() != null && event.getItem().equals(off ? inv.getItemInOffHand() : inv.getItemInMainHand()), "stack");
        check(event.getClickedBlock() != null && event.getBlockFace() != null, "clicked_block");
        if (mode.equals("cancel")) {
            event.setCancelled(true);
            ++cancelled;
        }
    }

    private void pending(EnderCrystal entity) {
        check(Bukkit.isPrimaryThread() && entity.getEntityId() > 0 && !entity.isValid() && !entity.isDead(),
                "proposed_state");
        check(entity.getWorld().getEntity(entity.getUniqueId()) == null, "published_too_early");
    }

    @EventHandler public void place(EntityPlaceEvent event) {
        var player = event.getPlayer();
        if (!(event.getEntity() instanceof EnderCrystal entity) || player == null || !player.getName().equals(PLAYER)) return;
        ++places;
        candidate = entity;
        pending(entity);
        check(player == Bukkit.getPlayerExact(PLAYER) && entity.getWorld() == player.getWorld()
                && hand.equals(event.getHand().name()), "place_actor");
        var position = event.getBlock().getLocation().add(.5, 1, .5);
        check(event.getBlockFace() != null && entity.getLocation().distanceSquared(position) == 0
                && !entity.isShowingBottom() && entity.getBeamTarget() == null, "place_defaults");
        switch (mode) {
            case "deny" -> { event.setCancelled(true); ++cancelled; }
            case "swap" -> {
                var carrots = new ItemStack(Material.CARROT, 7);
                if (event.getHand() == EquipmentSlot.OFF_HAND) player.getInventory().setItemInOffHand(carrots);
                else player.getInventory().setItemInMainHand(carrots);
                player.updateInventory();
            }
            case "move" -> check(player.teleport(player.getLocation().add(.75, 0, 0)), "move");
            case "edit" -> {
                entity.setShowingBottom(true);
                entity.setBeamTarget(new Location(player.getWorld(), 0, 128, 0));
            }
        }
    }

    @EventHandler public void spawn(EntitySpawnEvent event) {
        if (!(event.getEntity() instanceof EnderCrystal entity) || candidate == null
                || !candidate.getUniqueId().equals(entity.getUniqueId())) return;
        ++spawns;
        pending(entity);
        check(entity == candidate && event.getLocation().distanceSquared(entity.getLocation()) == 0, "spawn_actor");
        if (mode.equals("spawncancel")) { event.setCancelled(true); ++cancelled; }
    }

    @EventHandler public void damage(org.bukkit.event.entity.EntityDamageByEntityEvent event) {
        if (candidate == null) return;
        if (event.getEntity() instanceof Player player && event.getDamager() == candidate) {
            check(event.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_EXPLOSION
                    && player.getWorld() == candidate.getWorld(), "incoming");
            ++incoming;
            incomingType = event.getDamageSource().getDamageType().getKey().getKey();
            return;
        }
        if (event.getEntity() != candidate) return;
        ++hits;
        cause = event.getCause().name();
        direct = event.getDamager().getType().name();
        var source = event.getDamageSource();
        check(Bukkit.isPrimaryThread() && source.getDirectEntity() == event.getDamager()
                && source.getCausingEntity() != null && candidate.isValid() && event.getDamage() > 0, "hit_actor");
        attacker = source.getCausingEntity() == null ? "-" : source.getCausingEntity().getName();
        if (mode.equals("hitcancel")) {
            event.setCancelled(true);
            ++cancelled;
        }
    }

    @EventHandler public void prime(org.bukkit.event.entity.ExplosionPrimeEvent event) {
        if (event.getEntity() != candidate) return;
        ++primes;
        check(Bukkit.isPrimaryThread() && candidate.isValid() && event.getRadius() == 6f && !event.getFire(), "prime");
        if (mode.equals("primecancel")) {
            event.setCancelled(true);
            ++cancelled;
        } else if (mode.equals("small")) {
            event.setRadius(1.5f);
            event.setFire(false);
        }
        radius = event.getRadius();
    }

    private void setup(Player player, String which) {
        hits = primes = incoming = 0;
        radius = -1;
        direct = cause = attacker = incomingType = "-";
        clicks = places = spawns = cancelled = 0;
        hand = action = item = errors = "-";
        mode = "allow";
        candidate = null;
        boolean off = which.equals("offhand");
        var crystals = new ItemStack(Material.END_CRYSTAL, off ? 6 : 8);
        if (which.equals("custom")) {
            var meta = crystals.getItemMeta();
            meta.setDisplayName("Preserve crystal");
            check(crystals.setItemMeta(meta), "custom");
        }
        var inv = player.getInventory();
        inv.setItemInMainHand(off ? new ItemStack(Material.CARROT, 7) : crystals);
        inv.setItemInOffHand(off ? crystals : null);
        player.updateInventory();
    }

    private static int count(ItemStack stack) {
        return stack == null || stack.getType() == Material.AIR ? 0 : stack.getAmount();
    }

    private static Material type(ItemStack stack) {
        return count(stack) == 0 ? Material.AIR : stack.getType();
    }

    private static String coordinates(Location pos) {
        return pos == null ? "-" : pos.getBlockX() + "," + pos.getBlockY() + "," + pos.getBlockZ();
    }

    private void published(EnderCrystal entity) {
        var world = entity.getWorld();
        var pos = entity.getLocation();
        check(Bukkit.getEntity(entity.getUniqueId()) == entity && world.getEntity(entity.getUniqueId()) == entity
                && world.getEntitiesByClass(EnderCrystal.class).contains(entity)
                && world.getNearbyEntities(pos, .2, .2, .2).contains(entity)
                && Arrays.asList(entity.getChunk().getEntities()).contains(entity), "world_identity");
        check(!entity.isDead() && entity.getWidth() == 2 && entity.getHeight() == 2
                && entity.getBoundingBox().contains(pos.toVector()), "geometry");
        var beam = entity.getBeamTarget();
        if (beam != null) {
            check(beam.getWorld() == world, "beam_world");
            var other = entity.getBeamTarget();
            beam.add(1, 1, 1);
            check(entity.getBeamTarget().equals(other), "beam_alias");
        }
        check(entity.getTrackedBy().stream().allMatch(viewer -> viewer.getWorld() == world), "tracking");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        var player = Bukkit.getPlayerExact(PLAYER);
        if (player == null || args.length != 1) return false;
        switch (args[0]) {
            case "setup", "custom", "offhand" -> setup(player, args[0]);
            case "allow", "cancel", "deny", "spawncancel", "move", "swap", "edit",
                    "hitcancel", "primecancel", "small" -> mode = args[0];
            case "read", "list" -> { }
            case "remove" -> candidate.remove();
            case "shield" -> candidate.setInvulnerable(true);
            case "unshield" -> candidate.setInvulnerable(false);
            case "clear" -> {
                candidate.setShowingBottom(false);
                candidate.setBeamTarget(null);
            }
            default -> { return false; }
        }
        var main = player.getInventory().getItemInMainHand();
        var off = player.getInventory().getItemInOffHand();
        var at = player.getLocation();
        boolean valid = candidate != null && candidate.isValid();
        if (valid) published(candidate);
        var wires = new TreeSet<Integer>();
        for (var entity : player.getWorld().getEntitiesByClass(EnderCrystal.class)) wires.add(entity.getEntityId());
        var viewers = new TreeSet<String>();
        if (valid) for (var viewer : candidate.getTrackedBy()) viewers.add(viewer.getName());
        sender.sendMessage("CRE mode=" + mode + " clicks=" + clicks + " places=" + places + " spawns=" + spawns
                + " hand=" + hand + " action=" + action + " item=" + item + " held=" + count(main) + " off=" + count(off)
                + " helditem=" + type(main) + " offitem=" + type(off)
                + " named=" + (main != null && main.hasItemMeta() && main.getItemMeta().hasDisplayName())
                + " x=" + at.getX() + " y=" + at.getY() + " z=" + at.getZ()
                + " cancelled=" + cancelled + " wire=" + (candidate == null ? 0 : candidate.getEntityId())
                + " valid=" + valid + " uuid=" + (candidate == null ? "-" : candidate.getUniqueId())
                + " bottom=" + (valid && candidate.isShowingBottom())
                + " beam=" + (valid ? coordinates(candidate.getBeamTarget()) : "-")
                + " invulnerable=" + (valid && candidate.isInvulnerable())
                + " count=" + wires.size() + " viewers=" + (viewers.isEmpty() ? "-" : String.join(",", viewers))
                + " hits=" + hits + " primes=" + primes + " radius=" + radius
                + " direct=" + direct + " cause=" + cause + " attacker=" + attacker
                + " incoming=" + incoming + " incomingType=" + incomingType
                + " errors=" + errors + " end");
        return true;
    }
}
