package com.mcchajian.rt.bukkit;

import io.papermc.paper.math.Position;
import io.papermc.paper.raytracing.BlockCollisionMode;
import io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder;
import io.papermc.paper.raytracing.RayTraceTarget;
import java.util.EnumSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Shared entry points for World, Block and live entity ray queries. */
final class WorldRays {
    private WorldRays() {}

    private static <T> T required(T value, String name) {
        if (value == null) throw new IllegalArgumentException(name + " must not be null");
        return value;
    }

    private static void validate(McWorld world, Position start, Vector direction, double distance) {
        if (required(start, "start") instanceof Location location && !world.equals(location.getWorld())) {
            throw new IllegalArgumentException("Location start cannot be in a different world");
        }
        if (!start.isFinite()) throw new IllegalArgumentException("Location start is not finite");
        required(direction, "direction").checkFinite();
        if (!(direction.lengthSquared() > 0)) throw new IllegalArgumentException("Direction must be nonzero");
        if (!Double.isFinite(distance)) throw new IllegalArgumentException("Distance must be finite");
    }

    static BlockCollisionMode mode(boolean ignorePassable) {
        return ignorePassable ? BlockCollisionMode.COLLIDER : BlockCollisionMode.OUTLINE;
    }

    static RayTraceResult blocks(McWorld world, Position start, Vector direction, double distance,
                                 FluidCollisionMode fluid, BlockCollisionMode mode,
                                 Predicate<? super Block> filter, Block only) {
        validate(world, start, direction, distance);
        required(fluid, "fluidCollisionMode");
        int kind = switch (required(mode, "blockCollisionMode")) {
            case OUTLINE -> BlockShapes.OUTLINE;
            case COLLIDER -> BlockShapes.COLLISION;
            case VISUAL -> BlockShapes.VISUAL;
        };
        if (distance < 0) return null;
        VoxelRay ray = new VoxelRay(start.toVector(), direction.clone().normalize().multiply(distance));
        BlockWalk walk = new BlockWalk(world, ray, kind, fluid, filter);
        if (only == null) {
            ray.walk(world.getMinHeight(), world.getMaxHeight(), walk);
        } else {
            walk.visit(only.getX(), only.getY(), only.getZ());
        }
        return walk.result;
    }

    private static final class BlockWalk implements VoxelRay.CellVisitor {
        private final McWorld world;
        private final VoxelRay ray;
        private final int kind;
        private final FluidCollisionMode fluid;
        private final Predicate<? super Block> filter;
        private int chunkX = Integer.MIN_VALUE, chunkZ;
        private RayTraceResult result;

        BlockWalk(McWorld world, VoxelRay ray, int kind, FluidCollisionMode fluid,
                  Predicate<? super Block> filter) {
            this.world = world;
            this.ray = ray;
            this.kind = kind;
            this.fluid = fluid;
            this.filter = filter;
        }

        @Override public boolean visit(int x, int y, int z) {
            if (chunkX != (x >> 4) || chunkZ != (z >> 4)) {
                chunkX = x >> 4;
                chunkZ = z >> 4;
                if (!world.isChunkLoaded(chunkX, chunkZ)) return true;
            }
            int state = world.stateAt(x, y, z);
            if (BlockShapes.air(state)) return false;
            Block block = null;
            if (filter != null) {
                block = world.getBlockAt(x, y, z);
                if (!filter.test(block)) return false;
            }
            boolean fluids = fluid == FluidCollisionMode.ALWAYS
                    || (fluid == FluidCollisionMode.SOURCE_ONLY && BlockShapes.source(state));
            int above = 0;
            if (y + 1 < world.getMaxHeight() && (BlockShapes.dependsOnAbove(state, kind)
                    || (fluids && BlockShapes.dependsOnAbove(state, BlockShapes.FLUID)))) {
                above = world.stateAt(x, y + 1, z);
            }
            VoxelRay.Contact hit = ray.cell(state, above, x, y, z, kind, fluids);
            if (hit == null) return false;
            if (block == null) block = world.getBlockAt(x, y, z);
            result = new RayTraceResult(hit.point(), block, hit.face());
            return true;
        }
    }

    static RayTraceResult entities(McWorld world, Position start, Vector direction, double distance,
                                   double size, Predicate<? super Entity> filter) {
        validate(world, start, direction, distance);
        if (distance < 0) return null;
        Vector from = start.toVector();
        Vector delta = direction.clone().normalize().multiply(distance);
        BoundingBox area = BoundingBox.of(from, from).expandDirectional(delta).expand(size);
        double best = Double.MAX_VALUE;
        RayTraceResult result = null;
        for (Entity entity : world.getNearbyEntities(area, filter)) {
            RayTraceResult contact = entity.getBoundingBox().expand(size).rayTrace(from, direction, distance);
            if (contact == null) continue;
            Vector point = contact.getHitPosition();
            double squared = point.distanceSquared(from);
            if (squared < best) {
                best = squared;
                result = new RayTraceResult(point, entity, contact.getHitBlockFace());
            }
        }
        return result;
    }

    static RayTraceResult combined(McWorld world, Position start, Vector direction, double distance,
                                   FluidCollisionMode fluid, BlockCollisionMode mode, double size,
                                   Predicate<? super Entity> entities, Predicate<? super Block> blocks) {
        RayTraceResult block = blocks(world, start, direction, distance, fluid, mode, blocks, null);
        if (block == null) return entities(world, start, direction, distance, size, entities);
        Vector from = start.toVector();
        double limit = from.distance(block.getHitPosition());
        RayTraceResult entity = entities(world, start, direction, limit, size, entities);
        return entity != null && from.distanceSquared(entity.getHitPosition()) < limit * limit ? entity : block;
    }

    static RayTraceResult configured(McWorld world, Consumer<PositionedRayTraceConfigurationBuilder> configure) {
        Builder builder = new Builder();
        configure.accept(builder);
        required(builder.start, "start");
        required(builder.direction, "direction");
        if (builder.maximum < 0) throw new IllegalArgumentException("Max distance must be set");
        if (builder.targets.isEmpty()) throw new IllegalArgumentException("At least one target must be specified");
        if (!builder.targets.contains(RayTraceTarget.ENTITY)) {
            return blocks(world, builder.start, builder.direction, builder.maximum,
                    builder.fluid, builder.mode, builder.blocks, null);
        }
        if (!builder.targets.contains(RayTraceTarget.BLOCK)) {
            return entities(world, builder.start, builder.direction, builder.maximum, builder.size, builder.entities);
        }
        return combined(world, builder.start, builder.direction, builder.maximum, builder.fluid, builder.mode,
                builder.size, builder.entities, builder.blocks);
    }

    private static final class Builder implements PositionedRayTraceConfigurationBuilder {
        private Location start;
        private Vector direction;
        private double maximum = -1, size;
        private FluidCollisionMode fluid = FluidCollisionMode.NEVER;
        private BlockCollisionMode mode = BlockCollisionMode.OUTLINE;
        private Predicate<? super Entity> entities;
        private Predicate<? super Block> blocks;
        private EnumSet<RayTraceTarget> targets = EnumSet.noneOf(RayTraceTarget.class);

        @Override public Builder start(Location value) {
            start = required(value, "start").clone();
            return this;
        }

        @Override public Builder direction(Vector value) {
            direction = required(value, "direction").clone();
            return this;
        }

        @Override public Builder maxDistance(double value) {
            if (!(value >= 0)) throw new IllegalArgumentException("maxDistance must be non-negative");
            maximum = value;
            return this;
        }

        @Override public Builder fluidCollisionMode(FluidCollisionMode value) {
            fluid = required(value, "fluidCollisionMode");
            return this;
        }

        @Override public Builder blockCollisionMode(BlockCollisionMode value) {
            mode = required(value, "blockCollisionMode");
            return this;
        }

        @Override public Builder ignorePassableBlocks(boolean value) {
            mode = WorldRays.mode(value);
            return this;
        }

        @Override public Builder raySize(double value) {
            if (!(value >= 0)) throw new IllegalArgumentException("raySize must be non-negative");
            size = value;
            return this;
        }

        @Override public Builder entityFilter(Predicate<? super Entity> value) {
            entities = required(value, "entityFilter");
            return this;
        }

        @Override public Builder blockFilter(Predicate<? super Block> value) {
            blocks = required(value, "blockFilter");
            return this;
        }

        @Override public Builder targets(RayTraceTarget first, RayTraceTarget... others) {
            targets = EnumSet.of(required(first, "first"), required(others, "others"));
            return this;
        }
    }
}
