package com.mcchajian.rt.bukkit;

import org.bukkit.block.BlockFace;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * A finite segment with a reusable slab test. DDA chooses cells, then each cell's
 * occupied boxes decide contact. An inside hit samples just past the start.
 */
final class VoxelRay {
    private static final double EPSILON = 1.0e-7;
    private static final double INSIDE = 0.001;

    interface CellVisitor {
        /** Return true to stop traversal. */
        boolean visit(int x, int y, int z);
    }

    record Contact(Vector point, BlockFace face, double distanceSquared) {}

    private final double x, y, z, endX, endY, endZ, dx, dy, dz;
    private final double nearX, nearY, nearZ;
    private BlockFace face;
    private double time;

    VoxelRay(double x, double y, double z, double endX, double endY, double endZ) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.endX = endX;
        this.endY = endY;
        this.endZ = endZ;
        dx = endX - x;
        dy = endY - y;
        dz = endZ - z;
        nearX = x + dx * INSIDE;
        nearY = y + dy * INSIDE;
        nearZ = z + dz * INSIDE;
    }

    VoxelRay(Vector start, Vector delta) {
        this(start.getX(), start.getY(), start.getZ(), start.getX() + delta.getX(),
                start.getY() + delta.getY(), start.getZ() + delta.getZ());
    }

    private static double first(double origin, int step, double increment) {
        double frac = origin - Math.floor(origin);
        return increment * (step > 0 ? 1 - frac : frac);
    }

    private static int sign(double value) {
        return value > 0 ? 1 : value < 0 ? -1 : 0;
    }

    // At a tie the order is Z, Y, X. Only the traversal interval is extended.
    // All contact tests use the original endpoints.
    void walk(int minY, int maxY, CellVisitor cells) {
        if (dx == 0 && dy == 0 && dz == 0) return;
        double ax = x - EPSILON * dx, ay = y - EPSILON * dy, az = z - EPSILON * dz;
        double bx = endX + EPSILON * dx, by = endY + EPSILON * dy, bz = endZ + EPSILON * dz;
        if ((ay < minY && by < minY) || (ay >= maxY && by >= maxY)) return;
        if (ay < minY || ay >= maxY) {
            // Skip the unbounded vertical void. Retain the last outside cell for boundary ties.
            double edge = ay < minY ? minY - 0.5 : maxY + 0.5;
            double t = Math.max(0, (edge - ay) / (by - ay));
            ax += t * (bx - ax);
            az += t * (bz - az);
            if (t > 0) ay = edge;
        }
        double vx = bx - ax, vy = by - ay, vz = bz - az;
        if (!Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) return;
        if (Math.abs(ax) > 30000001 || Math.abs(az) > 30000001) return;
        int ix = (int) Math.floor(ax), iy = (int) Math.floor(ay), iz = (int) Math.floor(az);
        int sx = sign(vx), sy = sign(vy), sz = sign(vz);
        double tx = sx == 0 ? Double.MAX_VALUE : sx / vx;
        double ty = sy == 0 ? Double.MAX_VALUE : sy / vy;
        double tz = sz == 0 ? Double.MAX_VALUE : sz / vz;
        double nx = first(ax, sx, tx), ny = first(ay, sy, ty), nz = first(az, sz, tz);
        for (;;) {
            if (iy >= minY && iy < maxY) {
                if (cells.visit(ix, iy, iz)) return;
            } else if (iy < minY ? sy <= 0 : sy >= 0) {
                return;
            }
            if (nx > 1 && ny > 1 && nz > 1) return;
            if (nz <= nx && nz <= ny) {
                iz += sz;
                nz += tz;
            } else if (ny <= nx) {
                iy += sy;
                ny += ty;
            } else {
                ix += sx;
                nx += tx;
            }
            if (ix < -30000000 || ix >= 30000000 || iz < -30000000 || iz >= 30000000) return;
        }
    }

    private BlockFace oppositeMotion() {
        float ax = Math.abs((float) dx), ay = Math.abs((float) dy), az = Math.abs((float) dz);
        if (ay >= ax && ay >= az) return dy > 0 ? BlockFace.DOWN : BlockFace.UP;
        if (az >= ax) return dz > 0 ? BlockFace.NORTH : BlockFace.SOUTH;
        return dx > 0 ? BlockFace.WEST : BlockFace.EAST;
    }

    private void plane(double t, BlockFace entry, double u, double v,
                       double u1, double u2, double v1, double v2) {
        if (0 < t && t < time && u1 - EPSILON < u && u < u2 + EPSILON
                && v1 - EPSILON < v && v < v2 + EPSILON) {
            time = t;
            face = entry;
        }
    }

    // Called only during clip(). A point within any component takes priority.
    boolean box(int bx, int by, int bz, double x0, double y0, double z0, double x1, double y1, double z1) {
        if (nearX - bx >= x0 && nearX - bx < x1 && nearY - by >= y0 && nearY - by < y1
                && nearZ - bz >= z0 && nearZ - bz < z1) {
            time = INSIDE;
            face = oppositeMotion();
            return true;
        }
        planes(bx, by, bz, x0, y0, z0, x1, y1, z1);
        return false;
    }

    Vector entry(BoundingBox bounds) {
        time = 1;
        face = null;
        planes(0, 0, 0, bounds.getMinX(), bounds.getMinY(), bounds.getMinZ(),
                bounds.getMaxX(), bounds.getMaxY(), bounds.getMaxZ());
        return face == null ? null : new Vector(x + time * dx, y + time * dy, z + time * dz);
    }

    private void planes(int bx, int by, int bz, double x0, double y0, double z0, double x1, double y1, double z1) {
        if (Math.abs(dx) > EPSILON) {
            double t = (bx + (dx > 0 ? x0 : x1) - x) / dx;
            plane(t, dx > 0 ? BlockFace.WEST : BlockFace.EAST,
                    y + t * dy, z + t * dz, by + y0, by + y1, bz + z0, bz + z1);
        }
        if (Math.abs(dy) > EPSILON) {
            double t = (by + (dy > 0 ? y0 : y1) - y) / dy;
            plane(t, dy > 0 ? BlockFace.DOWN : BlockFace.UP,
                    z + t * dz, x + t * dx, bz + z0, bz + z1, bx + x0, bx + x1);
        }
        if (Math.abs(dz) > EPSILON) {
            double t = (bz + (dz > 0 ? z0 : z1) - z) / dz;
            plane(t, dz > 0 ? BlockFace.NORTH : BlockFace.SOUTH,
                    x + t * dx, y + t * dy, bx + x0, bx + x1, by + y0, by + y1);
        }
    }

    Contact clip(BlockShapes shape, int bx, int by, int bz, boolean full) {
        if (dx * dx + dy * dy + dz * dz < EPSILON) return null;
        time = 1;
        face = null;
        if (full) box(bx, by, bz, 0, 0, 0, 1, 1, 1);
        else shape.trace(this, bx, by, bz);
        if (face == null) return null;
        double px = x + time * dx, py = y + time * dy, pz = z + time * dz;
        double ux = px - x, uy = py - y, uz = pz - z;
        return new Contact(new Vector(px, py, pz), face, ux * ux + uy * uy + uz * uz);
    }

    Contact cell(int state, int above, int bx, int by, int bz, int kind, boolean fluids) {
        boolean column = BlockShapes.fluid(state) == BlockShapes.fluid(above);
        Contact hit = clip(BlockShapes.at(state, kind, bx, bz), bx, by, bz,
                column && BlockShapes.dependsOnAbove(state, kind));
        if (hit != null) {
            Contact interaction = clip(BlockShapes.at(state, BlockShapes.INTERACTION, bx, bz), bx, by, bz, false);
            if (interaction != null && interaction.distanceSquared < hit.distanceSquared) {
                hit = new Contact(hit.point, interaction.face, hit.distanceSquared);
            }
        }
        if (fluids && BlockShapes.fluid(state) != 0) {
            Contact liquid = clip(BlockShapes.at(state, BlockShapes.FLUID, bx, bz), bx, by, bz,
                    column && BlockShapes.dependsOnAbove(state, BlockShapes.FLUID));
            if (liquid != null && (hit == null || liquid.distanceSquared < hit.distanceSquared)) return liquid;
        }
        return hit;
    }
}
