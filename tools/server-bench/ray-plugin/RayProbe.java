package probe;

import io.papermc.paper.math.Position;
import io.papermc.paper.raytracing.BlockCollisionMode;
import io.papermc.paper.raytracing.RayTraceTarget;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Pose;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BlockIterator;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

@SuppressWarnings({"deprecation", "removal"})
public final class RayProbe extends JavaPlugin {
    private static final Vector EAST = new Vector(7.25, 0, -0.0);
    private int checks;

    private void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        checks++;
    }

    private void invalid(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { checks++; return; }
        throw new AssertionError("Expected invalid argument");
    }

    private void hit(RayTraceResult hit, Block block, BlockFace face, double x, double y, double z) {
        check(hit != null, "missed " + block);
        check(block.equals(hit.getHitBlock()) && hit.getHitEntity() == null,
                "expected block " + block + ", actual " + hit);
        check(hit.getHitBlockFace() == face, "expected face " + face + ", actual " + hit);
        check(hit.getHitPosition().distanceSquared(new Vector(x, y, z)) < 1e-12, "wrong contact " + hit);
    }

    private void terrain(World w) {
        // Negative, non-spawn coordinates. The ray crosses the x = -160 chunk seam.
        int x = -160, y = 214, z = -188;
        w.getChunkAt((x - 1) >> 4, z >> 4);
        w.getChunkAt(x >> 4, z >> 4);
        for (int i = -4; i < 14; i++) w.getBlockAt(x+i, y, z).setType(Material.AIR, false);
        Block slab = w.getBlockAt(x, y, z);
        Block stone = w.getBlockAt(x+4, y, z);
        slab.setType(Material.OAK_SLAB, false);
        stone.setType(Material.STONE, false);
        check(slab.getType() == Material.OAK_SLAB && stone.getType() == Material.STONE, "test states");
        check(slab.getWorld() == w && slab.equals(w.getBlockAt(x, y, z)), "block world");
        check(slab.getBoundingBox().equals(new BoundingBox(x, y, z, x+1, y+0.5, z+1)), "slab bounds");
        var shape = slab.getCollisionShape();
        check(shape.overlaps(new BoundingBox(0, 0.4, 0, 1, 0.6, 1)), "slab overlap");
        check(!shape.overlaps(new BoundingBox(0, 0.5, 0, 1, 0.8, 1)), "touch at slab edge");
        shape.getBoundingBoxes().iterator().next().expand(10);
        check(!shape.overlaps(new BoundingBox(0, 0.5, 0, 1, 0.8, 1)), "defensive copy");
        var bottom = new Location(w, x-2.5, y+0.25, z+0.5);
        var top = new Location(w, x-2.5, y+0.75, z+0.5);
        var copy = top.clone();
        hit(w.rayTraceBlocks(bottom, EAST, 12), slab, BlockFace.WEST, x, y+0.25, z+0.5);
        hit(w.rayTraceBlocks(top, EAST, 12), stone, BlockFace.WEST, x+4, y+0.75, z+0.5);
        hit(w.rayTraceBlocks(bottom, EAST, 12, FluidCollisionMode.NEVER, true),
                slab, BlockFace.WEST, x, y+0.25, z+0.5);
        hit(stone.rayTrace(bottom, EAST, 12, FluidCollisionMode.NEVER),
                stone, BlockFace.WEST, x+4, y+0.25, z+0.5);
        check(slab.rayTrace(top, EAST, 12, FluidCollisionMode.NEVER) == null, "partial block");
        check(w.rayTraceBlocks(bottom, EAST, 2.5) == null, "endpoint excluded");
        check(w.rayTraceBlocks(bottom, EAST, -1) == null, "negative reach");
        hit(w.rayTraceBlocks(Position.fine(bottom.getX(), bottom.getY(), bottom.getZ()), EAST, 12,
                FluidCollisionMode.NEVER, false, b -> !b.equals(slab)),
                stone, BlockFace.WEST, x+4, y+0.25, z+0.5);
        hit(w.rayTrace(top, EAST, 12, FluidCollisionMode.NEVER, false, 0.2, e -> false),
                stone, BlockFace.WEST, x+4, y+0.75, z+0.5);
        check(w.rayTraceBlocks(bottom, EAST, 12, FluidCollisionMode.NEVER, false, b -> false) == null,
                "block predicate");
        hit(w.rayTrace(builder -> builder.start(bottom).direction(EAST).maxDistance(12)
                        .targets(RayTraceTarget.BLOCK, RayTraceTarget.ENTITY)
                        .blockCollisionMode(BlockCollisionMode.COLLIDER)
                        .blockFilter(stone::equals).entityFilter(e -> false).raySize(0.05)),
                stone, BlockFace.WEST, x+4, y+0.25, z+0.5);
        Location altered = bottom.clone();
        Vector axis = EAST.clone();
        hit(w.rayTrace(builder -> {
            builder.start(altered).direction(axis).targets(RayTraceTarget.BLOCK).maxDistance(12)
                    .ignorePassableBlocks(true).blockCollisionMode(BlockCollisionMode.VISUAL);
            altered.setX(300);
            axis.zero();
        }), slab, BlockFace.WEST, x, y+0.25, z+0.5);
        check(top.equals(copy) && EAST.getX() == 7.25, "ray mutated arguments");
        // Fluids, waterlogged blocks and outline versus collider.
        slab.setType(Material.WATER, false);
        hit(w.rayTraceBlocks(bottom, EAST, 12, FluidCollisionMode.SOURCE_ONLY),
                slab, BlockFace.WEST, x, y+0.25, z+0.5);
        hit(w.rayTraceBlocks(bottom, EAST, 12), stone, BlockFace.WEST, x+4, y+0.25, z+0.5);
        slab.setBlockData(Bukkit.createBlockData("minecraft:water[level=3]"), false);
        hit(w.rayTraceBlocks(bottom, EAST, 12, FluidCollisionMode.SOURCE_ONLY),
                stone, BlockFace.WEST, x+4, y+0.25, z+0.5);
        hit(w.rayTraceBlocks(bottom, EAST, 12, FluidCollisionMode.ALWAYS),
                slab, BlockFace.WEST, x, y+0.25, z+0.5);
        slab.setBlockData(Bukkit.createBlockData("minecraft:oak_slab[type=bottom,waterlogged=true]"), false);
        hit(w.rayTraceBlocks(top, EAST, 12, FluidCollisionMode.ALWAYS),
                slab, BlockFace.WEST, x, y+0.75, z+0.5);
        hit(w.rayTraceBlocks(top, EAST, 12, FluidCollisionMode.NEVER),
                stone, BlockFace.WEST, x+4, y+0.75, z+0.5);
        slab.setType(Material.TORCH, false);
        check(slab.isPassable() && slab.getCollisionShape().getBoundingBoxes().isEmpty(), "torch passable");
        hit(w.rayTraceBlocks(bottom, EAST, 12), slab, BlockFace.WEST, x+0.375, y+0.25, z+0.5);
        hit(w.rayTraceBlocks(bottom, EAST, 12, FluidCollisionMode.NEVER, true),
                stone, BlockFace.WEST, x+4, y+0.25, z+0.5);
        var inside = new Location(w, x+4.5, y+0.5, z+0.5);
        hit(w.rayTraceBlocks(inside, new Vector(0, -2, 0), 4), stone, BlockFace.UP, x+4.5, y+0.496, z+0.5);
        hit(w.rayTraceBlocks(new Location(w, x+8.5, y+0.5, z+0.5), new Vector(-1, 0, 0), 8),
                stone, BlockFace.EAST, x+5, y+0.5, z+0.5);
        check(!w.isChunkLoaded(4096, 4096), "unloaded prerequisite");
        check(w.rayTraceBlocks(new Location(w, 65537, y, 65537), EAST, 900000) == null
                && !w.isChunkLoaded(4096, 4096), "ray loaded terrain");
        invalid(() -> w.rayTraceBlocks(bottom, new Vector(), 8));
        invalid(() -> w.rayTraceBlocks(bottom, new Vector(Double.NaN, 0, 0), 8));
        invalid(() -> w.rayTraceBlocks(bottom, EAST, 8, null));
        invalid(() -> w.rayTraceBlocks(new Location(null, 0, 0, 0), EAST, 2));
        invalid(() -> w.rayTrace(builder -> builder.start(bottom).direction(EAST).maxDistance(8)));
        invalid(() -> w.rayTrace(builder -> builder.raySize(-0.1)));
        invalid(() -> w.rayTrace(builder -> builder.maxDistance(-1)));
    }

    private void attributes(Player p) {
        var health = Objects.requireNonNull(p.getAttribute(Attribute.MAX_HEALTH));
        var speed = Objects.requireNonNull(p.getAttribute(Attribute.MOVEMENT_SPEED));
        var scale = Objects.requireNonNull(p.getAttribute(Attribute.SCALE));
        check(health.getBaseValue() == 20 && health.getDefaultValue() == 20, "health base");
        check(speed.getBaseValue() == (double) 0.1f && speed.getDefaultValue() == 0.7, "speed defaults");
        check(scale.getBaseValue() == 1, "initial scale");
        var flat = new AttributeModifier(new NamespacedKey("probe", "flat"),
                5, AttributeModifier.Operation.ADD_NUMBER);
        var total = new AttributeModifier(new NamespacedKey("probe", "total"),
                0.2, AttributeModifier.Operation.MULTIPLY_SCALAR_1);
        var factor = new AttributeModifier(new NamespacedKey("probe", "factor"),
                0.5, AttributeModifier.Operation.ADD_SCALAR);
        try {
            health.addTransientModifier(total);
            health.addModifier(factor);
            health.addTransientModifier(flat);
            invalid(() -> health.addTransientModifier(flat));
            check(health.getValue() == 45 && p.getMaxHealth() == 45, "modifier order " + health.getValue());
            health.removeModifier(flat.getKey());
            check(health.getValue() == 36 && health.getModifiers().size() == 2, "remove by key");
            scale.setBaseValue(99);
            check(scale.getBaseValue() == 99 && scale.getValue() == 16, "clamp computed scale");
            scale.setBaseValue(0.5);
            check(p.getWidth() == 0.3f && p.getHeight() == 0.9f && p.getEyeHeight() == 0.81f,
                    "scaled: " + p.getWidth() + "/" + p.getHeight() + "/" + p.getEyeHeight());
            p.setPose(Pose.SNEAKING, true);
            check(p.hasFixedPose() && p.getPose() == Pose.SNEAKING && p.getHeight() == 0.75f
                    && p.getEyeHeight() == 0.635f && p.getEyeHeight(true) == 1.62, "sneak");
            check(p.getBoundingBox().getHeight() == 0.75, "pose bounds");
            p.setPose(Pose.SWIMMING, true);
            check(p.getHeight() == 0.3f && p.getEyeHeight() == 0.2f, "swim");
            p.setPose(Pose.SLEEPING, true);
            check(p.getWidth() == 0.2f && p.getHeight() == 0.2f && p.getEyeHeight() == 0.2f, "sleep");
        } finally {
            p.setPose(Pose.STANDING, false);
            scale.setBaseValue(1.0);
            health.removeModifier(flat);
            health.removeModifier(total);
            health.removeModifier(factor);
        }
        check(health.getValue() == 20 && p.getHeight() == 1.8f && !p.hasFixedPose(), "restored");
    }

    private void players(Player source) {
        World w = source.getWorld();
        Player target = Objects.requireNonNull(Bukkit.getPlayerExact("RayTarget"));
        int y = 176;
        for (int x = 0; x < 16; x++) {
            w.getBlockAt(x, y-1, 2).setType(Material.STONE, false);
            w.getBlockAt(x, y, 2).setType(Material.AIR, false);
            w.getBlockAt(x, y+1, 2).setType(Material.AIR, false);
        }
        check(source.teleport(new Location(w, 1.5, y, 2.5, -90, 0)), "teleport observer");
        check(target.teleport(new Location(w, 7.5, y, 2.5, 90, 0)), "teleport target");
        Location eye = source.getEyeLocation();
        check(Math.abs(eye.getX() - 1.5) < 0.001 && eye.getDirection().getX() > 0.999, "eye " + eye);
        Vector direction = eye.getDirection();
        var hits = w.getNearbyEntities(eye, 12, 1, 2);
        check(hits.contains(target) && hits.contains(source), "nearby players " + hits.size());
        var ray = w.rayTraceEntities(eye, direction, 12, e -> e != source);
        check(ray != null && ray.getHitEntity() == target && ray.getHitBlock() == null
                && ray.getHitBlockFace() == BlockFace.WEST, "entity " + ray);
        check(Math.abs(ray.getHitPosition().getX() - target.getBoundingBox().getMinX()) < 1e-8, "target edge");
        check(w.rayTraceEntities(eye, direction, 3, target::equals) == null, "distance");
        check(w.rayTraceEntities(eye, direction, 12, e -> false) == null, "entity filter");
        check(w.rayTraceEntities(eye, direction, 12).getHitEntity() == source, "inside source");
        var offset = eye.clone().add(0, 0, 0.4);
        check(w.rayTraceEntities(offset, direction, 12, target::equals) == null, "ray width miss");
        check(w.rayTraceEntities(offset, direction, 12, 0.2, target::equals).getHitEntity() == target,
                "ray width hit");
        check(w.rayTrace(builder -> builder.targets(RayTraceTarget.ENTITY).start(eye)
                .direction(direction).maxDistance(12).entityFilter(target::equals)).getHitEntity() == target,
                "builder entity");
        check(source.getTargetEntity(12) == target && source.hasLineOfSight(target), "player sees target");
        check(source.getTargetEntityInfo(12).getEntity() == target, "legacy entity");
        check(source.rayTraceEntities(12).getHitEntity() == target, "player entity");
        check(source.hasLineOfSight(target.getEyeLocation()), "line to eye");
        check(!source.hasLineOfSight(eye.clone().add(129, 0, 0)), "too far");
        invalid(() -> source.getTargetEntity(0));
        invalid(() -> source.getTargetEntity(121));
        Block near = w.getBlockAt(5, y+1, 2), far = w.getBlockAt(11, y+1, 2);
        far.setType(Material.STONE, false);
        check(w.rayTrace(eye, direction, 14, FluidCollisionMode.NEVER, false, 0,
                target::equals).getHitEntity() == target, "entity before stone");
        near.setType(Material.GLASS, false);
        check(!source.hasLineOfSight(target), "blocked sight");
        check(source.getTargetEntity(12) == null && source.getTargetEntity(12, true) == target,
                "ignore blocks");
        check(near.equals(source.getTargetBlock(12)) && near.equals(source.getTargetBlockExact(12)),
                "target block");
        check(source.getTargetBlockFace(12) == BlockFace.WEST, "target face");
        var legacy = source.getTargetBlockInfo(12);
        check(near.equals(legacy.getBlock()) && legacy.getBlockFace() == BlockFace.WEST
                && near.getRelative(BlockFace.WEST).equals(legacy.getRelativeBlock()), "legacy block");
        hit(source.rayTraceBlocks(14), near, BlockFace.WEST, 5, eye.getY(), 2.5);
        hit(w.rayTrace(eye, direction, 14, FluidCollisionMode.NEVER, false, 0, target::equals),
                near, BlockFace.WEST, 5, eye.getY(), 2.5);
        List<Block> path = source.getLineOfSight(null, 20);
        check(path.size() == 5 && path.getFirst().getX() == 1 && path.getLast().equals(near), "path " + path);
        check(source.getLastTwoTargetBlocks(null, 12).equals(path.subList(3, 5)), "last two");
        check(source.getTargetBlock(Set.of(Material.AIR, Material.GLASS), 20).equals(far), "mask");
        var iterator = new BlockIterator(source, 4);
        for (Block cell : path) check(iterator.hasNext() && iterator.next().equals(cell), "iterator " + cell);
        check(!iterator.hasNext(), "extra cell");
        check(new HashSet<>(path).contains(w.getBlockAt(5, y+1, 2)), "world and position hash");
        for (BlockFace side : BlockFace.values()) {
            check(near.getRelative(side, 0).equals(near) && near.getFace(near.getRelative(side)) == side, side.name());
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            checks = 0;
            if (args[0].equals("players")) {
                check(sender == Bukkit.getPlayerExact(sender.getName()), "plugin sender is a different player");
                players((Player) sender);
                attributes((Player) sender);
                Bukkit.getScheduler().runTaskLater(this, () -> sender.sendMessage("RAY later ok"), 3);
            }
            else terrain(Objects.requireNonNull(Bukkit.getWorld(args[0])));
            sender.sendMessage("RAY " + args[0] + " ok " + checks);
        } catch (Throwable problem) {
            problem.printStackTrace();
            sender.sendMessage("PROBE ERROR " + problem);
        }
        return true;
    }
}
