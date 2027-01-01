package probe;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Tests pending-spawn, live and detached handles using only the public Paper API. */
public final class SunlightProbe extends JavaPlugin implements Listener {
    private static final NamespacedKey LABEL = new NamespacedKey("solar", "marker");
    private static final class Case {
        final LivingEntity mob;
        int bare, first, attempts, maxFire, ticks;
        Case(LivingEntity mob) { this.mob = mob; }
    }
    private final Map<String, Case> cases = new LinkedHashMap<>();
    private String armed, error = "-";

    private void check(boolean ok, String message) {
        if (!ok && error.equals("-")) error = message;
    }

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, () -> {
            for (var entry : cases.entrySet()) {
                Case c = entry.getValue();
                if (!c.mob.isValid()) continue;
                c.maxFire = Math.max(c.maxFire, c.mob.getFireTicks());
                if (entry.getKey().equals("break") && c.bare == 0 && c.mob.getEquipment().getHelmet().isEmpty()) {
                    c.bare = Bukkit.getCurrentTick();
                }
            }
        }, 1L, 1L);
    }

    private static Boolean flag(LivingEntity mob) {
        if (mob instanceof Zombie z) return z.shouldBurnInDay();
        if (mob instanceof AbstractSkeleton s) return s.shouldBurnInDay();
        if (mob instanceof Phantom p) return p.shouldBurnInDay();
        return null;
    }

    private static void enable(LivingEntity mob, boolean value) {
        if (mob instanceof Zombie z) z.setShouldBurnInDay(value);
        else if (mob instanceof AbstractSkeleton s) s.setShouldBurnInDay(value);
        else if (mob instanceof Phantom p) p.setShouldBurnInDay(value);
        else throw new UnsupportedOperationException("burn flag " + mob.getType());
    }

    private static String label(ItemStack item) {
        if (item == null || item.isEmpty()) return "-";
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(LABEL, PersistentDataType.STRING, "-");
    }

    private static int wear(ItemStack item) {
        return item.getItemMeta() instanceof Damageable m ? m.getDamage() : 0;
    }

    private static ItemStack helmet(String label, int damage, boolean durable) {
        ItemStack stack = new ItemStack(Material.IRON_HELMET);
        var meta = (Damageable) stack.getItemMeta();
        meta.getPersistentDataContainer().set(LABEL, PersistentDataType.STRING, label);
        meta.setDamage(damage);
        meta.setUnbreakable(durable);
        if (!stack.setItemMeta(meta)) throw new AssertionError("helmet-meta");
        return stack;
    }

    private void equip(LivingEntity entity, String mode) {
        var equipment = entity.getEquipment();
        check(equipment.getHolder() == entity && equipment.getHelmet().isEmpty(), "pending-holder");
        Boolean prior = flag(entity);
        boolean expected = switch (entity.getType()) {
            case HUSK, PARCHED, ZOMBIFIED_PIGLIN -> false;
            default -> true;
        };
        if (prior != null) {
            check(prior == expected, "default-" + entity.getType());
            enable(entity, !expected);
            check(flag(entity) == !expected, "flag-mutation");
            enable(entity, switch (mode) {
                case "off", "saved" -> false;
                case "force" -> true;
                default -> expected;
            });
        }
        switch (mode) {
            case "saved", "wear", "break", "cancelled", "unbreakable" -> {
                int damage = mode.equals("break") ? Material.IRON_HELMET.getMaxDurability() - 1 : 17;
                var item = helmet(mode, damage, mode.equals("unbreakable"));
                equipment.setHelmet(item, true);
                item.setAmount(0);
                ItemStack head = equipment.getItem(EquipmentSlot.HEAD);
                var armor = equipment.getArmorContents();
                check(head.getAmount() == 1 && label(head).equals(mode) && wear(head) == damage &&
                        armor.length == 4 && head.equals(armor[3]), "head-roundtrip-" + mode);
                head.setAmount(0);
                armor[3].setAmount(0);
                check(equipment.getHelmet().getAmount() == 1, "head-alias");
            }
            case "block" -> equipment.setItem(EquipmentSlot.HEAD, new ItemStack(Material.STONE, 7), true);
            case "pumpkin", "clear", "unhat", "air", "silent" ->
                    equipment.setItem(EquipmentSlot.HEAD, new ItemStack(Material.CARVED_PUMPKIN));
        }
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (armed == null || event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.COMMAND) return;
        String mode = armed;
        armed = null;
        LivingEntity entity = event.getEntity();
        cases.put(mode, new Case(entity));
        check(Bukkit.isPrimaryThread() && !entity.isValid(), "spawn-state");
        try {
            equip(entity, mode);
        } catch (RuntimeException | LinkageError | AssertionError ex) {
            ex.printStackTrace();
            check(false, "pending-" + mode + "-" + ex.getClass().getSimpleName());
        }
        if (mode.equals("cancelled")) event.setCancelled(true);
    }

    @EventHandler public void combust(EntityCombustEvent event) {
        for (var entry : cases.entrySet()) {
            Case c = entry.getValue();
            if (c.mob != event.getEntity()) continue;
            check(Bukkit.isPrimaryThread() && c.mob.isValid() && event.getDuration() == 8f &&
                    event.getClass() == EntityCombustEvent.class && !event.isCancelled() &&
                    c.mob.getEquipment().getHelmet().isEmpty(), "combust-" + entry.getKey());
            if (++c.attempts == 1) c.first = Bukkit.getCurrentTick();
            switch (entry.getKey()) {
                case "rewrite" -> {
                    if (c.attempts == 1) event.setDuration(3.5f);
                    else event.setCancelled(true);
                }
                case "allow" -> { if (c.attempts != 1) event.setCancelled(true); }
                case "refresh" -> { /* Deliberately allow repeated attempts. */ }
                case "override" -> {
                    if (c.attempts == 1) c.mob.setFireTicks(25);
                    else event.setCancelled(true);
                }
                case "supply" -> c.mob.getEquipment().setHelmet(new ItemStack(Material.CARVED_PUMPKIN));
                case "halt" -> enable(c.mob, false);
                case "break" -> {
                    check(c.bare > 0 && c.first >= c.bare, "burned-on-break-tick");
                    event.setCancelled(true);
                }
                case "cancel", "force", "clear", "unhat", "air", "silent" -> event.setCancelled(true);
                default -> {
                    check(false, "unexpected-combust-" + entry.getKey());
                    event.setCancelled(true);
                }
            }
            return;
        }
    }

    @EventHandler public void damage(EntityDamageEvent event) {
        for (Case c : cases.values()) {
            if (c.mob != event.getEntity()) continue;
            if (event.getCause() == EntityDamageEvent.DamageCause.FIRE_TICK) ++c.ticks;
            event.setCancelled(true);
            return;
        }
    }

    private String state(String mode, Case c) {
        var e = c.mob;
        if (!e.isValid()) return " mode=" + mode + " id=" + e.getEntityId() + " alive=false";
        var eq = e.getEquipment();
        var hat = eq.getHelmet();
        var hand = eq.getItemInMainHand();
        check(eq.getHolder() == e && hat.equals(eq.getItem(EquipmentSlot.HEAD)) &&
                hat.equals(eq.getArmorContents()[3]), "equipment-snapshot");
        return " mode=" + mode + " id=" + e.getEntityId() + " alive=true type=" + e.getType() +
                " flag=" + flag(e) + " hat=" + hat.getType() + " count=" + (hat.isEmpty() ? 0 : hat.getAmount()) +
                " mark=" + label(hat) + " wear=" + (hat.isEmpty() ? 0 : wear(hat)) +
                " unbreakable=" + (!hat.isEmpty() && hat.getItemMeta().isUnbreakable()) +
                " main=" + hand.getType() + " attempts=" + c.attempts + " first=" + c.first + " bare=" + c.bare +
                " sky=" + e.getEyeLocation().getBlock().getLightFromSky() +
                " ticks=" + c.ticks + " fire=" + e.getFireTicks() + " max=" + c.maxFire;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            String op = args[0], mode = args[1];
            Case c = cases.get(mode);
            if (op.equals("arm")) {
                armed = mode;
                c = null;
            } else if (op.equals("restore")) {
                var world = Bukkit.getWorld("world");
                for (LivingEntity entity : world.getLivingEntities()) {
                    if (!(entity instanceof Zombie) || !mode.equals(label(entity.getEquipment().getHelmet()))) continue;
                    check(c == null, "duplicate-saved-mob");
                    cases.put(mode, c = new Case(entity));
                }
                check(c != null, "missing-saved-mob");
            } else {
                if (c == null) throw new IllegalArgumentException("No case " + mode);
                var equipment = c.mob.getEquipment();
                switch (op) {
                    case "clear" -> equipment.setItem(EquipmentSlot.HEAD, null);
                    case "air" -> equipment.setItem(EquipmentSlot.HEAD, new ItemStack(Material.AIR), false);
                    case "unhat" -> equipment.setHelmet(null);
                    case "silent" -> equipment.setHelmet(null, true);
                    case "swap" -> equipment.setHelmet(helmet("swap", 29, false));
                    case "stale" -> {
                        check(!c.mob.isValid() && equipment.getHelmet().isEmpty(), "stale-read");
                        try {
                            equipment.setHelmet(new ItemStack(Material.GOLDEN_HELMET));
                            check(false, "stale-write");
                        } catch (IllegalStateException expected) {}
                    }
                    case "invalid" -> {
                        var before = equipment.getHelmet();
                        try {
                            equipment.setHelmet(new ItemStack(Material.IRON_HELMET, 2));
                            check(false, "accepted-illegal-count");
                        } catch (IllegalArgumentException expected) {}
                        check(before.equals(equipment.getHelmet()), "invalid-replaced-item");
                    }
                    case "read" -> {}
                    default -> throw new IllegalArgumentException("Unknown operation " + op);
                }
            }
            sender.sendMessage("SUN" + (c == null ? " armed=" + armed : state(mode, c)) +
                    " now=" + Bukkit.getCurrentTick() + " errors=" + error + " end");
        } catch (RuntimeException | AssertionError | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
