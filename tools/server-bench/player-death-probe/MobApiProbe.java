package probe;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/** Public API only. All expected IDs and UUIDs come from the client's Add Entity. */
@SuppressWarnings({"deprecation", "removal"})
public final class MobApiProbe extends JavaPlugin implements Listener {
    private LivingEntity saved;
    private int hits, deaths;
    private boolean valid = true;
    private boolean emptyAtEnable;
    private int joins, bootstrapHits;

    @Override public void onEnable() {
        emptyAtEnable = Bukkit.getOnlinePlayers().isEmpty()
                && Bukkit.getWorlds().stream().allMatch(w -> w.getPlayers().isEmpty());
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void join(org.bukkit.event.player.PlayerJoinEvent event) { ++joins; }

    @EventHandler public void damage(org.bukkit.event.entity.EntityDamageEvent event) {
        if (joins == 0) ++bootstrapHits;
    }

    private void checkProduction(World world, List<Entity> entities) {
        require(emptyAtEnable && bootstrapHits == 0 && joins == Bukkit.getOnlinePlayers().size(),
                "unexpected startup events " + emptyAtEnable + "/" + joins + "/" + bootstrapHits);
        require(selected(entities, Player.class).equals(world.getPlayers())
                && entities.stream().map(Entity::getEntityId).distinct().count() == entities.size()
                && entities.stream().map(Entity::getUniqueId).distinct().count() == entities.size(),
                "duplicate or unpublished actor");
    }

    private static void require(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void damage(EntityDamageByEntityEvent event) {
        if (saved == null || event.getEntity().getEntityId() != saved.getEntityId()) return;
        ++hits;
        valid &= Bukkit.isPrimaryThread() && event.getEntity() == saved
                && Bukkit.getEntity(saved.getUniqueId()) == saved && saved.isValid();
        event.setDamage(1000);
    }

    @EventHandler public void death(EntityDeathEvent event) {
        if (saved == null || event.getEntity().getEntityId() != saved.getEntityId()) return;
        ++deaths;
        valid &= Bukkit.isPrimaryThread() && event.getEntity() == saved && event.getEntity().isDead();
    }

    private static String inspect(String[] args) {
        UUID uuid = UUID.fromString(args[1]);
        int id = Integer.parseInt(args[2]);
        EntityType type = EntityType.valueOf(args[3]);
        World.Environment dimension = World.Environment.valueOf(args[4]);
        World world = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == dimension)
                .findFirst().orElseThrow();
        Entity entity = world.getEntity(uuid);
        require(entity instanceof LivingEntity && type.getEntityClass().isInstance(entity),
                "missing type " + type + " got " + entity);
        LivingEntity mob = (LivingEntity) entity;
        require(mob.getEntityId() == id && mob.getType() == type && mob.getUniqueId().equals(uuid)
                && mob.isValid() && mob.isInWorld() && !mob.isDead() && mob.getWorld() == world, "identity");
        require(Bukkit.getEntity(uuid) == mob && Bukkit.getServer().getEntity(uuid) == mob, "global lookup");
        require(world.getEntity(new UUID(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits() ^ 1)) == null,
                "malformed UUID");
        for (World other : Bukkit.getWorlds()) {
            if (other == world) continue;
            require(other.getEntity(uuid) == null && other.getEntities().stream().noneMatch(
                    e -> e.getUniqueId().equals(uuid)), "world leak");
        }
        var all = world.getEntities();
        require(all.stream().filter(e -> e == mob).count() == 1 && world.getEntityCount() == all.size()
                && world.getLivingEntities().contains(mob)
                && world.getEntitiesByClass(type.getEntityClass()).contains(mob)
                && world.getEntitiesByClasses(type.getEntityClass(), LivingEntity.class)
                    .stream().filter(e -> e == mob).count() == 1, "typed lists");
        Location feet = mob.getLocation(), destination = new Location(null, 0, 0, 0);
        require(mob.getLocation(destination) == destination && feet.getWorld() == world
                && destination.distanceSquared(feet) == 0 && feet.getYaw() == mob.getYaw()
                && feet.getPitch() == mob.getPitch() && destination.getYaw() == feet.getYaw()
                && destination.getPitch() == feet.getPitch(), "location");
        var chunk = mob.getChunk();
        require(chunk.getWorld() == world && chunk.getX() == (feet.getBlockX() >> 4)
                && chunk.getZ() == (feet.getBlockZ() >> 4)
                && Arrays.stream(chunk.getEntities()).filter(e -> e == mob).count() == 1, "owner chunk");
        var bounds = mob.getBoundingBox();
        var eyes = mob.getEyeLocation();
        require(Math.abs(bounds.getWidthX() - mob.getWidth()) < 1e-6
                && Math.abs(bounds.getHeight() - mob.getHeight()) < 1e-6
                && Math.abs(eyes.getY() - feet.getY() - mob.getEyeHeight()) < 1e-6
                && eyes.getWorld() == world && mob.getHealth() > 0 && mob.getHealth() <= mob.getMaxHealth()
                && mob.getTicksLived() >= 0, "geometry or health");
        if (type == EntityType.ZOMBIE) {
            require(Math.abs(mob.getWidth() - .6) < 1e-6 && Math.abs(mob.getHeight() - 1.95) < 1e-6
                    && Math.abs(mob.getEyeHeight() - 1.74) < 1e-6, "zombie body");
        }
        var edge = new BoundingBox(bounds.getMaxX() - .001, bounds.getMinY(), bounds.getMinZ(),
                bounds.getMaxX() + .1, bounds.getMaxY(), bounds.getMaxZ());
        require(world.getNearbyEntities(edge, e -> e == mob).size() == 1
                && world.getNearbyEntities(edge.shift(.01, 0, 0), e -> e == mob).isEmpty()
                && world.getNearbyEntitiesByType(type.getEntityClass(), feet, 1).contains(mob)
                && world.getNearbyLivingEntities(feet, 1, e -> e == mob).size() == 1
                && !mob.getNearbyEntities(4, 4, 4).contains(mob), "bounds or self filter");
        var ray = world.rayTraceEntities(feet.clone().add(-2, mob.getHeight() * .5, 0),
                new Vector(1, 0, 0), 4, e -> e == mob);
        require(ray != null && ray.getHitEntity() == mob &&
                Math.abs(ray.getHitPosition().getX() - bounds.getMinX()) < 1e-6, "entity ray");
        Vector velocity = mob.getVelocity();
        velocity.setX(777);
        require(mob.getVelocity().getX() != 777, "aliased velocity");
        Set<Player> viewers = mob.getTrackedBy();
        require(viewers.equals(mob.getTrackedPlayers()), "tracker alias");
        String names = viewers.stream().map(Player::getName).sorted().collect(Collectors.joining(","));
        LivingEntity target = mob instanceof Mob actor ? actor.getTarget() : null;
        return "id=" + id + " trackers=" + (names.isEmpty() ? "-" : names)
                + " age=" + mob.getTicksLived() + " ground=" + mob.isOnGround()
                + " target=" + (target == null ? "-" : target.getName());
    }

    private String arm(String uid) throws InterruptedException {
        saved = (LivingEntity) Bukkit.getEntity(UUID.fromString(uid));
        require(saved != null, "missing actor");
        World world = saved.getWorld();
        int[] denied = {0};
        Thread thread = new Thread(() -> {
            for (Runnable query : List.<Runnable>of(world::getEntities, world::getLivingEntities,
                    () -> world.getEntity(saved.getUniqueId()), saved::getTrackedBy, saved::isValid, saved::getHealth,
                    saved::getLocation, saved::getBoundingBox, saved::getX)) {
                try { query.run(); }
                catch (IllegalStateException expected) { ++denied[0]; }
            }
        }, "mob-view-worker");
        thread.start();
        thread.join(2000);
        require(!thread.isAlive() && denied[0] == 9, "off-thread access " + denied[0]);
        return "armed=" + saved.getEntityId();
    }

    private String stale() {
        require(valid && hits == 1 && deaths == 1 && saved.isDead() && !saved.isValid()
                && saved.getHealth() == 0 && saved.getTrackedBy().isEmpty()
                && Bukkit.getEntity(saved.getUniqueId()) == null
                && !saved.getWorld().getEntities().contains(saved), "stale handle " + hits + "/" + deaths + "/" + valid);
        return "stale=" + saved.getEntityId();
    }


    private ExperienceOrb watched, survivor;
    private int pickups, accepted, changes, firstAge;
    private boolean allow;
    private String orbFailure;

    private static void readOnly(ExperienceOrb orb) {
        int denied = 0;
        for (Runnable change : List.<Runnable>of(() -> orb.setCount(1), () -> orb.setExperience(1), orb::remove)) {
            try { change.run(); }
            catch (IllegalStateException expected) { ++denied; }
        }
        require(denied == 3, "unscoped orb mutation " + denied);
    }

    private static void verifyOrbWorker(ExperienceOrb orb) throws InterruptedException {
        int[] denied = {0};
        Thread worker = new Thread(() -> {
            for (Runnable action : List.<Runnable>of(orb::getCount, orb::getVelocity, orb::getTrackedBy,
                    () -> orb.setCount(50), () -> orb.setExperience(1), orb::remove)) {
                try { action.run(); }
                catch (IllegalStateException expected) { ++denied[0]; }
            }
        }, "orb-view-worker");
        worker.start();
        worker.join(2000);
        require(!worker.isAlive() && denied[0] == 6, "async orb access " + denied[0]);
    }

    private String inspectOrb(String[] args) throws InterruptedException {
        UUID uuid = UUID.fromString(args[1]);
        int id = Integer.parseInt(args[2]);
        World.Environment dimension = World.Environment.valueOf(args[8]);
        World world = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == dimension)
                .findFirst().orElseThrow();
        ExperienceOrb orb = (ExperienceOrb) world.getEntity(uuid);
        require(orb != null && orb.getEntityId() == id && orb.getType() == EntityType.EXPERIENCE_ORB
                && orb.getUniqueId().equals(uuid) && orb.isValid() && orb.isInWorld() && !orb.isDead()
                && orb.getWorld() == world && orb.getServer() == Bukkit.getServer(), "orb identity " + orb);
        require(Bukkit.getEntity(uuid) == orb && Bukkit.getServer().getEntity(uuid) == orb, "global orb lookup");
        require(world.getEntity(new UUID(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits() ^ 1)) == null,
                "malformed orb UUID");
        require(world.getEntity(new UUID(uuid.getMostSignificantBits() ^ 0x0000110400000000L,
                uuid.getLeastSignificantBits())) == null, "item vs orb UUID");
        require(String.valueOf(orb.getSourceEntityId()).equals(args[3])
                && String.valueOf(orb.getTriggerEntityId()).equals(args[4])
                && orb.getSpawnReason().name().equals(args[5]) && !orb.isFromBottle()
                && orb.getExperience() == Integer.parseInt(args[6])
                && orb.getCount() == Integer.parseInt(args[7]), "orb metadata " + orb);
        for (World other : Bukkit.getWorlds()) {
            if (other == world) continue;
            require(other.getEntity(uuid) == null && !other.getEntities().contains(orb), "orb world leak");
        }
        var all = world.getEntities();
        var orbs = world.getEntitiesByClass(ExperienceOrb.class);
        require(all.stream().filter(e -> e == orb).count() == 1 && world.getEntityCount() == all.size()
                && orbs.size() == Integer.parseInt(args[9]) && orbs.contains(orb)
                && !world.getLivingEntities().contains(orb)
                && world.getEntitiesByClasses(ExperienceOrb.class, Entity.class)
                    .stream().filter(e -> e == orb).count() == 1, "orb lists " + orbs);
        Location pos = orb.getLocation(), target = new Location(null, 0, 0, 0, 7, 8);
        require(orb.getLocation(target) == target && pos.getWorld() == world
                && target.distanceSquared(pos) == 0 && pos.getX() == orb.getX() && pos.getY() == orb.getY()
                && pos.getZ() == orb.getZ() && target.getYaw() == orb.getYaw()
                && target.getPitch() == orb.getPitch() && orb.getLocation(null) == null, "orb location");
        var chunk = orb.getChunk();
        require(chunk.getWorld() == world && chunk.getX() == (pos.getBlockX() >> 4)
                && chunk.getZ() == (pos.getBlockZ() >> 4)
                && Arrays.stream(chunk.getEntities()).filter(e -> e == orb).count() == 1, "orb chunk");
        if (pos.getX() == -16.0) {
            require(chunk.getX() == -1 && world.isChunkLoaded(-2, chunk.getZ())
                    && Arrays.stream(world.getChunkAt(-2, chunk.getZ()).getEntities()).noneMatch(e -> e == orb),
                    "negative edge ownership");
        }
        var box = orb.getBoundingBox();
        require(Math.abs(box.getWidthX() - orb.getWidth()) < 1e-6
                && Math.abs(box.getHeight() - orb.getHeight()) < 1e-6
                && Math.abs(orb.getWidth() - .5) < 1e-6 && Math.abs(orb.getHeight() - .5) < 1e-6,
                "orb geometry " + box);
        var edge = new BoundingBox(box.getMaxX() - .001, box.getMinY(), box.getMinZ(),
                box.getMaxX() + .1, box.getMaxY(), box.getMaxZ());
        require(world.getNearbyEntities(edge, e -> e == orb).size() == 1
                && world.getNearbyEntities(edge.shift(.01, 0, 0), e -> e == orb).isEmpty()
                && world.getNearbyEntitiesByType(ExperienceOrb.class, pos, 1).contains(orb)
                && !orb.getNearbyEntities(1, 1, 1).contains(orb), "orb search");
        var tangent = new BoundingBox(box.getMaxX(), box.getMinY(), box.getMinZ(),
                box.getMaxX() + 1, box.getMaxY(), box.getMaxZ());
        require(!world.getNearbyEntities(tangent).contains(orb)
                && world.getNearbyEntities(tangent.shift(-.0001, 0, 0)).contains(orb), "strict horizontal edge");
        var top = new BoundingBox(box.getMinX(), box.getMaxY(), box.getMinZ(),
                box.getMaxX(), box.getMaxY() + 1, box.getMaxZ());
        require(!world.getNearbyEntities(top).contains(orb)
                && world.getNearbyEntities(top.shift(0, -.0001, 0)).contains(orb), "strict vertical edge");
        var ray = world.rayTraceEntities(pos.clone().add(-2, .25, 0), new Vector(1, 0, 0), 4, e -> e == orb);
        require(ray != null && ray.getHitEntity() == orb &&
                Math.abs(ray.getHitPosition().getX() - box.getMinX()) < 1e-6, "orb ray");
        orb.getVelocity().setX(777);
        require(orb.getTicksLived() >= 1 && orb.getVelocity().getX() != 777, "orb dynamics");
        require(orb.getTrackedBy().equals(orb.getTrackedPlayers()), "orb tracker alias");
        String names = orb.getTrackedBy().stream().map(Player::getName).sorted().collect(Collectors.joining(","));
        readOnly(orb);
        if (args[10].equals("watch")) {
            watched = orb;
            checkProduction(world, all);
            checkSources(world, all);
            verifyOrbWorker(orb);
        } else if (args[10].equals("survivor")) {
            survivor = orb;
            firstAge = orb.getTicksLived();
        }
        return "orb=" + id + " trackers=" + (names.isEmpty() ? "-" : names)
                + " age=" + orb.getTicksLived() + " ground=" + orb.isOnGround();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void pickup(PlayerPickupExperienceEvent event) {
        ExperienceOrb orb = event.getExperienceOrb();
        if (watched == null || orb.getEntityId() != watched.getEntityId()) return;
        try {
            ++pickups;
            require(Bukkit.isPrimaryThread() && orb == watched && orb.isValid() && orb.getTicksLived() > 0
                    && orb.getTrackedBy().contains(event.getPlayer()), "event orb");
            if (pickups == 1) {
                require(orb.getExperience() == 5 && orb.getCount() == 2, "initial pickup");
                verifyOrbWorker(orb);
                orb.setExperience(9);
                orb.setCount(1);
            }
            require(Bukkit.getEntity(orb.getUniqueId()) == watched && orb.getWorld().getEntities().contains(orb)
                    && orb.getExperience() == 9 && orb.getCount() == 1, "orb edit lost on reentry");
            if (allow) ++accepted;
            else event.setCancelled(true);
        } catch (Throwable failure) {
            orbFailure = failure.toString();
            failure.printStackTrace();
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void award(PlayerExpChangeEvent event) {
        if (watched == null || !(event.getSource() instanceof ExperienceOrb orb)
                || orb.getEntityId() != watched.getEntityId()) return;
        ++changes;
        if (!Bukkit.isPrimaryThread() || event.getAmount() != 9 || orb != watched
                || Bukkit.getEntity(orb.getUniqueId()) != watched) orbFailure = "award source " + event.getSource();
        event.setAmount(11);
    }

    private String allowPickup() {
        require(orbFailure == null && pickups >= 1 && accepted == 0 && changes == 0 && watched.isValid()
                && watched.getExperience() == 9 && watched.getCount() == 1, "orb hold " + orbFailure);
        readOnly(watched);
        allow = true;
        return "release=" + watched.getEntityId();
    }

    private String verifyPickup() {
        // The survivor occupied a later slot before compaction. Its retained
        // handle must refresh without any preceding bulk world query.
        require(survivor.getTicksLived() > firstAge && survivor.getCount() == 3 && survivor.getExperience() == 11
                && survivor.isValid() && Bukkit.getEntity(survivor.getUniqueId()) == survivor, "orb compaction");
        require(orbFailure == null && pickups >= 2 && accepted == 1 && changes == 1
                && !watched.isValid() && !watched.isInWorld() && watched.isDead() && watched.getTrackedBy().isEmpty()
                && Bukkit.getEntity(watched.getUniqueId()) == null && !watched.getWorld().getEntities().contains(watched),
                "orb receipt " + pickups + "/" + accepted + "/" + changes + "/" + orbFailure);
        readOnly(watched);
        return "gone=" + watched.getEntityId();
    }


    private static List<Entity> selected(List<Entity> all, Class<?>... types) {
        return all.stream().filter(entity -> {
            for (var type : types) if (type != null && type.isInstance(entity)) return true;
            return false;
        }).toList();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void checkSources(World world, List<Entity> all) {
        Location origin = new Location(world, .5, -59, .5);
        var box = BoundingBox.of(origin, 96, 512, 96);
        var nearby = all.stream().filter(e -> e.isValid() && box.overlaps(e.getBoundingBox())).toList();
        for (var type : List.of(Entity.class, Player.class, LivingEntity.class, org.bukkit.entity.HumanEntity.class,
                org.bukkit.entity.Animals.class, org.bukkit.entity.Cow.class, org.bukkit.entity.Item.class,
                ExperienceOrb.class, Mob.class)) {
            require(selected(all, type).equals(List.copyOf(world.getEntitiesByClass(type))), "class source " + type);
            var area = world.getNearbyEntitiesByType(type, origin, 96, 512, 96, entity -> {
                require(type.isInstance(entity), "predicate type " + type);
                return true;
            });
            require(selected(nearby, type).equals(List.copyOf(area)), "nearby source " + type);
        }
        var types = new java.util.LinkedHashSet<Class<?>>();
        for (var entity : all) types.add(entity.getClass());
        for (var type : types) {
            require(selected(all, type).equals(List.copyOf(world.getEntitiesByClasses(type))), "runtime class " + type);
        }
        require(selected(all, LivingEntity.class).equals(world.getLivingEntities()), "living source");
        require(selected(nearby, Player.class).equals(List.copyOf(world.getNearbyPlayers(origin, 96, 512, 96))),
                "nearby players");
        require(selected(nearby, LivingEntity.class).equals(List.copyOf(
                world.getNearbyLivingEntities(origin, 96, 512, 96, living -> true))), "nearby living");
        Class[] mixed = {Player.class, null, org.bukkit.entity.Item.class, Player.class, LivingEntity.class};
        require(selected(all, mixed).equals(List.copyOf(world.getEntitiesByClass(mixed))), "legacy mixed source");
        require(selected(all, mixed).equals(List.copyOf(world.getEntitiesByClasses(mixed))), "mixed source");
        require(selected(all, java.lang.reflect.Proxy.class).equals(List.copyOf(
                world.getEntitiesByClasses(java.lang.reflect.Proxy.class))), "proxy source");
    }

    private String queryFixture(Player player, int orbs) {
        World world = player.getWorld();
        var all = world.getEntities();
        require(selected(all, Player.class).size() == 1 && selected(all, LivingEntity.class).size() == 2
                && selected(all, org.bukkit.entity.Item.class).size() == 1
                && selected(all, ExperienceOrb.class).size() == orbs && all.size() == orbs + 3,
                "query fixture count " + all.size() + " " + all.stream().filter(e -> !(e instanceof ExperienceOrb))
                .map(e -> e.getClass().getSimpleName() + "/" + e.getName() + "#" + e.getEntityId())
                .collect(Collectors.joining(",")));
        checkProduction(world, all);
        checkSources(world, all);
        return "orbs=" + orbs;
    }

    private static String queryCost(Player player, int rounds, boolean bounded) {
        World world = player.getWorld();
        Location origin = new Location(world, .5, -59, .5);
        var raw = java.lang.management.ManagementFactory.getThreadMXBean();
        var bean = raw instanceof com.sun.management.ThreadMXBean mx && mx.isThreadAllocatedMemorySupported()
                && mx.isThreadAllocatedMemoryEnabled() ? mx : null;
        var area = BoundingBox.of(origin, 1, 1, 1);
        require(world.isChunkLoaded(1, 1), "empty fixture chunk");
        var chunk = world.getChunkAt(1, 1);
        int found = 0;
        long allocated = bean == null ? 0 : bean.getCurrentThreadAllocatedBytes();
        long start = System.nanoTime();
        for (int r = 0; r < rounds; r++) {
            if (bounded) {
                found += world.getNearbyEntities(area).size();
                found += world.getNearbyEntities(origin, 1, 1, 1, e -> e == player).size();
                found += world.getNearbyEntitiesByType(ExperienceOrb.class, origin, 1).size();
                found += world.rayTraceEntities(origin.clone().add(-1, .5, 0), new Vector(1, 0, 0), 2,
                        e -> e == player) == null ? 0 : 1;
                found += chunk.getEntities().length;
                found += world.getNearbyEntities(area, e -> e instanceof Player).size();
                continue;
            }
            found += world.getNearbyPlayers(origin, 96).size();
            found += world.getNearbyLivingEntities(origin, 96).size();
            found += world.getEntitiesByClass(org.bukkit.entity.Item.class).size();
            found += world.getLivingEntities().size();
            found += world.getEntitiesByClasses(Player.class, org.bukkit.entity.Item.class).size();
            found += world.getNearbyEntitiesByType(Player.class, origin, 96).size();
        }
        long elapsed = System.nanoTime() - start;
        long bytes = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes() - allocated;
        require(found == rounds * (bounded ? 4 : 9), "query count " + found);
        return "queries=" + (rounds * 6) + " nanos=" + elapsed + " bytes=" + bytes;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            String response = switch (args[0]) {
                case "check" -> inspect(args);
                case "orb" -> inspectOrb(args);
                case "fixture" -> queryFixture((Player) sender, Integer.parseInt(args[1]));
                case "cost" -> queryCost((Player) sender, Integer.parseInt(args[1]), "bounded".equals(args[2]));
                case "release" -> allowPickup();
                case "gone" -> verifyPickup();
                case "arm" -> arm(args[1]);
                case "stale" -> stale();
                default -> throw new IllegalArgumentException(args[0]);
            };
            sender.sendMessage("DP-MOB ok " + response);
        } catch (Throwable t) {
            t.printStackTrace();
            sender.sendMessage("DP-MOB error " + t);
        }
        return true;
    }
}
