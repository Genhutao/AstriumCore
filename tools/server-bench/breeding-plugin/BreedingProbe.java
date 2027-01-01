package probe;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Cow;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityEnterLoveModeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Server-side half of the real interaction probe. Compile against the unmodified Paper API. */
@SuppressWarnings({"deprecation", "removal"})
public final class BreedingProbe extends JavaPlugin implements Listener {
    private Cow a, b, child;
    private UUID owner, breeder;
    private String mode = "allow", errors = "-";
    private int love, breed, spawn, xp;
    private boolean preparing;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void check(boolean condition, String label) {
        if (!condition && errors.equals("-")) errors = label;
    }

    private boolean parent(Object value) {
        return value != null && (value == a || value == b);
    }

    private void pending(Cow calf) {
        var world = calf.getWorld();
        check(!calf.isValid() && !calf.isInWorld() && !calf.isDead(), "pending");
        check(calf.getEntitySpawnReason() == SpawnReason.BREEDING && !calf.isAdult()
                && calf.getAge() == -24000 && !calf.canBreed(), "newborn");
        check(world.getEntity(calf.getUniqueId()) == null && !world.getEntitiesByClass(Cow.class).contains(calf),
                "premature_publication");
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (!(event.getEntity() instanceof Cow cow)) return;
        if (preparing && event.getSpawnReason() == SpawnReason.COMMAND) {
            if (a == null) a = cow;
            else b = cow;
        } else if (event.getSpawnReason() == SpawnReason.BREEDING && cow == child) {
            ++spawn;
            pending(cow);
            check(breed > 0 && event.getSpawnReason() == cow.getEntitySpawnReason(), "order");
            if (mode.equals("cancel_spawn")) event.setCancelled(true);
        }
    }

    @EventHandler public void love(EntityEnterLoveModeEvent event) {
        if (!parent(event.getEntity())) return;
        ++love;
        var cow = event.getEntity();
        check(Bukkit.isPrimaryThread() && event.getHumanEntity() == Bukkit.getPlayer(owner), "human");
        check(cow.isAdult() && cow.getAge() == 0 && cow.canBreed() && !cow.isLoveMode()
                && cow.getBreedCause() == null && event.getTicksInLove() == 600, "before_love");
        check(cow.isBreedItem(Material.WHEAT) && cow.isBreedItem(new ItemStack(Material.WHEAT))
                && !cow.isBreedItem(Material.STONE) && !cow.isBreedItem(new ItemStack(Material.CARROT)), "food");
        event.setTicksInLove(480);
        if (mode.equals("cancel_love")) event.setCancelled(true);
        if (mode.equals("swap")) ((Player)event.getHumanEntity()).getInventory()
                .setItemInMainHand(new ItemStack(Material.CARROT, 7));
    }

    @EventHandler public void breed(EntityBreedEvent event) {
        if (!parent(event.getFather()) && !parent(event.getMother())) return;
        ++breed;
        check(Bukkit.isPrimaryThread() && parent(event.getFather()) && parent(event.getMother())
                && event.getFather() != event.getMother(), "parents");
        check(owner.equals(a.getBreedCause()) && owner.equals(b.getBreedCause()), "causes");
        check(a.isLoveMode() && b.isLoveMode() && a.getLoveModeTicks() <= 480 && b.getLoveModeTicks() <= 480,
                "duration");
        breeder = event.getBreeder() == null ? null : event.getBreeder().getUniqueId();
        check(event.getBreeder() == Bukkit.getPlayer(owner), "breeder");
        var food = event.getBredWith();
        check(food != null && food.getType() == Material.WHEAT && food.getAmount() == 1, "bred_with");
        check(event.getExperience() >= 1 && event.getExperience() <= 7, "default_xp");
        child = (Cow)event.getEntity();
        pending(child);
        xp = mode.equals("zero_xp") ? 0 : 5;
        event.setExperience(xp);
        if (mode.equals("cancel_breed")) event.setCancelled(true);
    }

    private void setup(Player p) {
        a = b = child = null;
        breeder = null;
        owner = p.getUniqueId();
        errors = "-";
        mode = "allow";
        love = breed = spawn = xp = 0;
        p.getInventory().setItemInMainHand(new ItemStack(Material.WHEAT, 16));
        p.getInventory().setItemInOffHand(new ItemStack(Material.AIR));
        preparing = true;
        try {
            Bukkit.dispatchCommand(p, "summon cow ~-0.65 ~ ~2");
            Bukkit.dispatchCommand(p, "summon cow ~0.65 ~ ~2");
        } finally {
            preparing = false;
        }
        check(a != null && b != null && a.isValid() && b.isValid() && a != b, "summon");
    }

    private static int id(Cow value) { return value == null ? 0 : value.getEntityId(); }
    private static int age(Cow value) { return value == null ? 0 : value.getAge(); }
    private static int ticks(Cow value) { return value == null ? 0 : value.getLoveModeTicks(); }
    private int cause(Cow value) { return value != null && owner.equals(value.getBreedCause()) ? 1 : 0; }

    private void report(Player p) {
        var hand = p.getInventory().getItemInMainHand();
        var off = p.getInventory().getItemInOffHand();
        int orbs = 0;
        boolean live = child != null && child.isValid();
        if (child != null) {
            var world = child.getWorld();
            check(live == (world.getEntity(child.getUniqueId()) == child) && live != child.isDead(), "settlement");
            for (var orb : world.getEntitiesByClass(ExperienceOrb.class)) {
                if (orb.getSpawnReason() == ExperienceOrb.SpawnReason.BREED &&
                        child.getUniqueId().equals(orb.getSourceEntityId())) orbs += orb.getExperience();
            }
        }
        p.sendMessage("BREED mode=" + mode + " a=" + id(a) + " b=" + id(b) + " love=" + love
                + " breed=" + breed + " spawn=" + spawn + " child=" + id(child) + " xp=" + xp
                + " breeder=" + (breeder == null ? "-" : breeder) + " held=" + hand.getAmount()
                + " causes=" + (cause(a) + cause(b)) + " errors=" + errors + " live=" + live
                + " ageA=" + age(a) + " ageB=" + age(b) + " ageChild=" + (live ? age(child) : 0)
                + " ticksA=" + ticks(a) + " ticksB=" + ticks(b) + " orbs=" + orbs
                + " item=" + hand.getType() + " off=" + (off == null ? 0 : off.getAmount())
                + " offitem=" + (off == null ? Material.AIR : off.getType())
                + " owner=" + (owner == null ? "-" : owner)
                + " uuid=" + (child == null ? "-" : child.getUniqueId()) + " end");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length != 1) return false;
        try {
            switch (args[0]) {
                case "setup" -> setup(p);
                case "offhand" -> {
                    mode = "offhand";
                    p.getInventory().setItemInMainHand(new ItemStack(Material.CARROT, 7));
                    p.getInventory().setItemInOffHand(new ItemStack(Material.WHEAT, 9));
                }
                case "read" -> {}
                case "allow", "cancel_love", "cancel_breed", "cancel_spawn", "swap", "zero_xp" -> mode = args[0];
                default -> { return false; }
            }
            report(p);
        } catch (Throwable error) {
            error.printStackTrace();
            sender.sendMessage("BREED errors=" + error.getClass().getSimpleName() + " end");
        }
        return true;
    }
}
