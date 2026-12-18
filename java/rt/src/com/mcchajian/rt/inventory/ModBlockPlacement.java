package com.mcchajian.rt.inventory;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.builtin.BlockStates;
import com.mcchajian.rt.mixin.RealShadowRuntime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.block.BlockBehavior;

/**
 * 第 49 轮（B3-3）：模组方块的放置状态解析与相邻形状更新。
 *
 * <p>B3-1 让模组方块拥有真实 StateDefinition（楼梯 80 态/门 64 态/栅栏 32 态/柱 3 态…），
 * 但物品放置仍一律写 default state（楼梯永远朝北/下半、门少上半、栅栏无连接）。本类按原版
 * {@code getStateForPlacement} / {@code updateShape} 语义、基于属性名通用识别方块形状
 * （不依赖方块类）：楼梯 facing/half、柱 axis、台阶 type、活板门 facing/half、栅栏门 facing、
 * 门两格（下半 + 上半）、栅栏/墙四侧连接；放置后与破坏后对相邻模组栅栏/墙做连接重算，
 * 破坏门一半时移除另一半。第 52 轮：模组楼梯的 shape（straight / inner_left|right /
 * outer_left|right）按原版 StairsBlock.updateShape 逻辑，在放置/破坏后对中心与同层 3x3
 * 邻域内所有模组楼梯重算（可逆：拆掉相邻楼梯后恢复 straight）。
 *
 * <p>形状识别只使用真实属性表（{@link RealShadowRuntime#runtimeBlockDefaultProps}），
 * 属性值来自原版枚举序列化名；未知形状（按钮/压力板/告示牌等）回退 default state。
 * 放置结果统一经 {@link RealShadowRuntime#runtimeBlockStateFor}（完整属性 token 精确查表），
 * 不伪造 state id。
 */
final class ModBlockPlacement {
    private ModBlockPlacement() {}

    /** 放置后待写出的伴随块（门上半格）：低 16 位 state，16..19 dx+8，20..23 dy+8，24..27 dz+8。 */
    private static final ThreadLocal<Long> SECONDARY = new ThreadLocal<>();

    private static final String[] FACE_NAMES = {"down", "up", "north", "south", "west", "east"};

    // ------------------------------------------------------------------ 放置

    /**
     * 解析模组方块物品在 (tx,ty,tz) 的放置 state。
     *
     * @param face         点击面（0=DOWN 1=UP 2=NORTH 3=SOUTH 4=WEST 5=EAST）
     * @param yaw          玩家 yaw（MC 约定 0=南 90=西 180=北 270=东）
     * @param clickOffsetY 点击位置 y 相对目标方块原点（0..1；侧面上半/下半判定）
     * @return 目标 state；0 = 本次放置应被拒绝（如门上方被挡）；伴随块见 {@link #takeSecondary()}
     */
    static int resolve(final String modId, final int defaultState, final int tx, final int ty,
                       final int tz, final int face, final float yaw,
                       final float clickOffsetY) {
        SECONDARY.remove();
        final Map<String, String> def = RealShadowRuntime.runtimeBlockDefaultProps(modId);
        if (def == null || def.isEmpty()) {
            return defaultState;
        }
        final int resolved;
        if (def.containsKey("shape") && def.containsKey("half") && def.containsKey("facing")) {
            resolved = resolveStairs(modId, def, defaultState, face, yaw, clickOffsetY);
        } else if (def.containsKey("hinge") && def.containsKey("half")
                && def.containsKey("facing") && def.containsKey("open")) {
            resolved = resolveDoor(modId, def, defaultState, tx, ty, tz, face, yaw, clickOffsetY);
        } else if (def.containsKey("type") && def.containsKey("waterlogged")) {
            resolved = resolveSlab(modId, def, defaultState, tx, ty, tz, face, clickOffsetY);
        } else if (def.containsKey("in_wall") && def.containsKey("facing")) {
            final Map<String, String> ov = new HashMap<>();
            ov.put("facing", horizontalFacing(yaw));
            ov.put("open", "false");
            ov.put("powered", "false");
            ov.put("in_wall", "false");
            resolved = stateFor(modId, def, ov, defaultState);
        } else if (def.containsKey("half") && def.containsKey("open")
                && def.containsKey("facing") && def.containsKey("powered")) {
            resolved = resolveTrapdoor(modId, def, defaultState, face, yaw, clickOffsetY);
        } else if (def.containsKey("axis") && !def.containsKey("facing")) {
            final Map<String, String> ov = new HashMap<>();
            ov.put("axis", axisOfFace(face));
            resolved = stateFor(modId, def, ov, defaultState);
        } else if (def.containsKey("north") && def.containsKey("east")
                && def.containsKey("south") && def.containsKey("west")) {
            // 栅栏 / 墙：连接态由四邻（含刚放下的自身是同类则相接）计算。
            final Map<String, String> ov = new HashMap<>();
            for (final String dir : new String[] {"north", "east", "south", "west"}) {
                if (def.containsKey(dir)) {
                    final boolean conn = connectsTo(modId, neighborState(tx, ty, tz, dir), dir);
                    ov.put(dir, sideValue(def, dir, conn));
                }
            }
            if (def.containsKey("up")) {
                final int above = NativeBridge.storeGet(tx, ty + 1, tz);
                ov.put("up", above != 0 && isSolidState(above) ? "true" : "false");
            }
            resolved = stateFor(modId, def, ov, defaultState);
        } else {
            resolved = defaultState;
        }
        return resolved > 0 ? resolved : defaultState;
    }

    /** 取走并清空本线程最近一次放置的伴随块（door 上半格）。 */
    static long takeSecondary() {
        final Long v = SECONDARY.get();
        SECONDARY.remove();
        return v == null ? 0L : v.longValue();
    }

    private static int resolveStairs(final String modId, final Map<String, String> def,
                                     final int defaultState, final int face, final float yaw,
                                     final float clickOffsetY) {
        final Map<String, String> ov = new HashMap<>();
        ov.put("facing", horizontalFacing(yaw));
        // StairBlock: clickedFace == DOWN || (clickedFace != UP && clickY - posY > 0.5) -> TOP
        final boolean top = face == 0 || (face != 1 && clickOffsetY > 0.5f);
        ov.put("half", top ? "top" : "bottom");
        ov.put("shape", "straight");
        return stateFor(modId, def, ov, defaultState);
    }

    private static int resolveDoor(final String modId, final Map<String, String> def,
                                   final int defaultState, final int tx, final int ty,
                                   final int tz, final int face, final float yaw,
                                   final float clickOffsetY) {
        // DoorBlock.getStateForPlacement: 上方必须可替换，否则返回 null（拒绝、不扣物品）。
        final int above = NativeBridge.storeGet(tx, ty + 1, tz);
        if (!isReplaceableForDoorTop(above)) {
            return 0;
        }
        final String facing = horizontalFacing(yaw);
        final String hinge = "left";  // 邻门铰链推断未建模（边界）
        final Map<String, String> lower = new HashMap<>();
        lower.put("facing", facing);
        lower.put("half", "lower");
        lower.put("hinge", hinge);
        lower.put("open", "false");
        lower.put("powered", "false");
        final int lowerState = stateFor(modId, def, lower, defaultState);
        final Map<String, String> upper = new HashMap<>(lower);
        upper.put("half", "upper");
        final int upperState = stateFor(modId, def, upper, 0);
        if (lowerState <= 0 || upperState <= 0) {
            return 0;
        }
        SECONDARY.set(Long.valueOf(packSecondary(upperState, 0, 1, 0)));
        return lowerState;
    }

    private static int resolveSlab(final String modId, final Map<String, String> def,
                                   final int defaultState, final int tx, final int ty,
                                   final int tz, final int face, final float clickOffsetY) {
        final int cur = NativeBridge.storeGet(tx, ty, tz);
        final String curId = BlockStates.blockIdOfState(cur);
        if (modId.equals(curId) && def.containsKey("type")) {
            final Map<String, String> ov = new HashMap<>();
            ov.put("type", "double");
            ov.put("waterlogged", "false");
            return stateFor(modId, def, ov, defaultState);
        }
        final boolean top = face == 0 || (face != 1 && clickOffsetY > 0.5f);
        final Map<String, String> ov = new HashMap<>();
        ov.put("type", top ? "top" : "bottom");
        return stateFor(modId, def, ov, defaultState);
    }

    private static int resolveTrapdoor(final String modId, final Map<String, String> def,
                                       final int defaultState, final int face, final float yaw,
                                       final float clickOffsetY) {
        final Map<String, String> ov = new HashMap<>();
        if (face >= 2) {
            // 侧面点击：facing = 点击面，half 取点击高度
            ov.put("facing", FACE_NAMES[face]);
            ov.put("half", clickOffsetY > 0.5f ? "top" : "bottom");
        } else {
            // 上/下点击：facing = 玩家朝向的反方向
            ov.put("facing", opposite(horizontalFacing(yaw)));
            ov.put("half", face == 1 ? "bottom" : "top");
        }
        ov.put("open", "false");
        ov.put("powered", "false");
        return stateFor(modId, def, ov, defaultState);
    }

    // ------------------------------------------------------------------ 形状更新

    /**
     * 方块变化后的模组形状更新：返回扁平 {@code {x,y,z,newState, ...}}。
     *
     * @param oldState 变化前中心 state（0 = 新放置/未知）
     * @param newState 变化后中心 state（0 = 破坏）
     */
    static int[] neighborUpdates(final int oldState, final int newState, final int x,
                                 final int y, final int z) {
        final List<Integer> out = new ArrayList<>();
        final String oldId = oldState != 0 ? BlockStates.blockIdOfState(oldState) : null;
        final Map<String, String> oldProps = oldState != 0
                ? RealShadowRuntime.runtimeBlockStatePropsMap(oldState) : null;
        final String newId = newState != 0 ? BlockStates.blockIdOfState(newState) : null;
        // 1) 门伴随半格：破坏（或替换）门的一半时，另一格一并移除。
        if (oldId != null && oldProps != null && oldProps.containsKey("hinge")
                && oldProps.containsKey("half") && !oldId.equals(newId)) {
            final int otherY = "lower".equals(oldProps.get("half")) ? y + 1 : y - 1;
            final int otherState = NativeBridge.storeGet(x, otherY, z);
            if (oldId.equals(BlockStates.blockIdOfState(otherState))) {
                out.add(Integer.valueOf(x));
                out.add(Integer.valueOf(otherY));
                out.add(Integer.valueOf(z));
                out.add(Integer.valueOf(0));
            }
        }
        // 1b) 第 52 轮：模组楼梯 shape。StairsBlock.getStairsShape：shape 取决于朝向
        //     前方（facing）与后方（facing.opposite）的楼梯及一个拐角格；变化点可能影响
        //     中心或同层 3x3 邻域内任意楼梯，统一重算（仅模组楼梯；原版楼梯形状由既有
        //     方块刻处理，不做交叉推断）。
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                final int sx = x + dx;
                final int sz = z + dz;
                final int sState = (dx == 0 && dz == 0)
                        ? newState : NativeBridge.storeGet(sx, y, sz);
                if (sState == 0) {
                    continue;
                }
                final String sId = BlockStates.blockIdOfState(sState);
                if (sId == null || sId.startsWith("minecraft:")) {
                    continue;
                }
                final Map<String, String> sProps =
                        RealShadowRuntime.runtimeBlockStatePropsMap(sState);
                if (sProps == null || !sProps.containsKey("shape")
                        || !sProps.containsKey("facing") || !sProps.containsKey("half")) {
                    continue;
                }
                final Map<String, String> sDef =
                        RealShadowRuntime.runtimeBlockDefaultProps(sId);
                if (sDef == null || !sDef.containsKey("shape")) {
                    continue;
                }
                final String desiredShape = stairsShape(sState, sx, y, sz);
                if (desiredShape == null || desiredShape.equals(sProps.get("shape"))) {
                    continue;
                }
                final Map<String, String> full = new LinkedHashMap<>(sProps);
                full.put("shape", desiredShape);
                final int desired = stateForFull(sId, sDef, full);
                if (desired > 0 && desired != sState) {
                    out.add(Integer.valueOf(sx));
                    out.add(Integer.valueOf(y));
                    out.add(Integer.valueOf(sz));
                    out.add(Integer.valueOf(desired));
                }
            }
        }
        // 2) 四邻模组栅栏/墙：重新计算连接态（放/破方块、放/破栅栏都走这里）。
        final String[] dirs = {"north", "east", "south", "west"};
        for (final String dir : dirs) {
            final int nx = x + dirX(dir);
            final int nz = z + dirZ(dir);
            final int nState = NativeBridge.storeGet(nx, y, nz);
            if (nState == 0) {
                continue;
            }
            final String nId = BlockStates.blockIdOfState(nState);
            if (nId == null || nId.startsWith("minecraft:")) {
                continue;  // 仅模组方块（原版形状更新属既有红石/方块刻范围）
            }
            Map<String, String> nProps = RealShadowRuntime.runtimeBlockStatePropsMap(nState);
            if (nProps == null || !nProps.containsKey("north") || !nProps.containsKey("east")
                    || !nProps.containsKey("south") || !nProps.containsKey("west")) {
                continue;
            }
            final Map<String, String> def = RealShadowRuntime.runtimeBlockDefaultProps(nId);
            if (def == null) {
                continue;
            }
            final Map<String, String> full = new LinkedHashMap<>(nProps);
            for (final String d : dirs) {
                if (def.containsKey(d)) {
                    full.put(d, sideValue(def, d, connectsTo(nId, neighborState(nx, y, nz, d), d)));
                }
            }
            if (def.containsKey("up")) {
                final int above = NativeBridge.storeGet(nx, y + 1, nz);
                full.put("up", above != 0 && isSolidState(above) ? "true" : "false");
            }
            final int desired = stateForFull(nId, def, full);
            if (desired > 0 && desired != nState) {
                out.add(Integer.valueOf(nx));
                out.add(Integer.valueOf(y));
                out.add(Integer.valueOf(nz));
                out.add(Integer.valueOf(desired));
            }
        }
        final int[] arr = new int[out.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = out.get(i).intValue();
        }
        return arr;
    }

    // ------------------------------------------------------------------ 通用工具

    private static String sideValue(final Map<String, String> def, final String dir,
                                    final boolean conn) {
        final String sample = def.get(dir);
        if ("true".equals(sample) || "false".equals(sample)) {
            return conn ? "true" : "false";
        }
        if (conn) {
            return "low";
        }
        return "none";
    }

    /**
     * 原版 StairsBlock.getStairsShape 语义（仅模组楼梯邻居可识别；原版楼梯不参与推断）：
     *   front = pos + facing；若 front 为同 half 楼梯且轴不同、且 canTakeShape(pos, front.facing.opposite)：
     *       front.facing == facing.ccw ? outer_left : outer_right；
     *   back  = pos + facing.opposite；若 back 为同 half 楼梯且轴不同、且 canTakeShape(pos, back.facing)：
     *       back.facing == facing.ccw ? inner_left : inner_right；
     *   否则 straight。
     */
    private static String stairsShape(final int state, final int x, final int y, final int z) {
        final Map<String, String> props = RealShadowRuntime.runtimeBlockStatePropsMap(state);
        if (props == null) {
            return null;
        }
        final String facing = props.get("facing");
        final String half = props.get("half");
        if (facing == null || half == null) {
            return null;
        }
        final String ccw = counterClockwise(facing);
        final int front = NativeBridge.storeGet(x + dirX(facing), y, z + dirZ(facing));
        final String frontFacing = neighbourStairFacing(front, half);
        if (frontFacing != null && !sameAxis(frontFacing, facing)
                && canTakeShape(x, y, z, opposite(frontFacing), facing, half)) {
            return frontFacing.equals(ccw) ? "outer_left" : "outer_right";
        }
        final String backDir = opposite(facing);
        final int back = NativeBridge.storeGet(x + dirX(backDir), y, z + dirZ(backDir));
        final String backFacing = neighbourStairFacing(back, half);
        if (backFacing != null && !sameAxis(backFacing, facing)
                && canTakeShape(x, y, z, backFacing, facing, half)) {
            return backFacing.equals(ccw) ? "inner_left" : "inner_right";
        }
        return "straight";
    }

    /** 相邻方块是模组楼梯且 half 相同 → 返回其 facing；否则 null。 */
    private static String neighbourStairFacing(final int state, final String half) {
        if (state == 0) {
            return null;
        }
        final String id = BlockStates.blockIdOfState(state);
        if (id == null || id.startsWith("minecraft:")) {
            return null;
        }
        final Map<String, String> props = RealShadowRuntime.runtimeBlockStatePropsMap(state);
        if (props == null || !props.containsKey("shape") || !props.containsKey("facing")
                || !props.containsKey("half")) {
            return null;
        }
        return half.equals(props.get("half")) ? props.get("facing") : null;
    }

    /** StairsBlock.canTakeShape：pos+dir 处不是与当前楼梯同 facing+half 的楼梯。 */
    private static boolean canTakeShape(final int x, final int y, final int z,
                                        final String dir, final String facing,
                                        final String half) {
        final int other = NativeBridge.storeGet(x + dirX(dir), y, z + dirZ(dir));
        if (other == 0) {
            return true;
        }
        final String id = BlockStates.blockIdOfState(other);
        if (id == null || id.startsWith("minecraft:")) {
            return true;
        }
        final Map<String, String> props = RealShadowRuntime.runtimeBlockStatePropsMap(other);
        if (props == null || !props.containsKey("shape")) {
            return true;
        }
        return !facing.equals(props.get("facing")) || !half.equals(props.get("half"));
    }

    private static String counterClockwise(final String dir) {
        switch (dir) {
            case "north": return "west";
            case "west": return "south";
            case "south": return "east";
            case "east": return "north";
            default: return dir;
        }
    }

    private static boolean sameAxis(final String a, final String b) {
        final boolean ax = "east".equals(a) || "west".equals(a);
        final boolean bx = "east".equals(b) || "west".equals(b);
        return ax == bx;
    }

    private static boolean connectsTo(final String modId, final int neighborState,
                                      final String dir) {
        if (neighborState == 0) {
            return false;
        }
        final String nId = BlockStates.blockIdOfState(neighborState);
        if (nId == null || "minecraft:air".equals(nId) || "minecraft:cave_air".equals(nId)
                || "minecraft:void_air".equals(nId)) {
            return false;
        }
        final Map<String, String> nProps = RealShadowRuntime.runtimeBlockStatePropsMap(
                neighborState);
        if (nId.equals(modId)) {
            return true;  // 同种栅栏/墙相接
        }
        if (nProps != null) {
            if (nProps.containsKey("in_wall") && nProps.containsKey("facing")) {
                // FenceGateBlock.connectsToDirection：gate facing 轴 == 朝向栅栏方向的顺时针轴
                final String gateFacing = nProps.get("facing");
                final String axis = ("east".equals(gateFacing) || "west".equals(gateFacing))
                        ? "x" : "z";
                // dir 为邻居相对中心的方向；原版传入的是"从邻居指向中心"的方向（取反）。
                final String fromNeighbor = opposite(dir);
                final String cw = clockwise(fromNeighbor);
                final String cwAxis = ("east".equals(cw) || "west".equals(cw)) ? "x" : "z";
                return axis.equals(cwAxis);
            }
            if (nProps.containsKey("north") && nProps.containsKey("east")) {
                return true;  // 其它模组栅栏
            }
            if (nProps.containsKey("up")) {
                return true;  // 墙与栅栏相接
            }
        }
        if (nId.startsWith("minecraft:")) {
            if (exceptionForConnection(nId)) {
                return false;
            }
            return BlockBehavior.isSolid(neighborState);
        }
        return modSolid(nId);
    }

    private static boolean exceptionForConnection(final String id) {
        return id.endsWith("_leaves") || id.contains("leaves") || id.equals("minecraft:barrier")
                || id.equals("minecraft:carved_pumpkin") || id.equals("minecraft:jack_o_lantern")
                || id.equals("minecraft:melon") || id.equals("minecraft:pumpkin")
                || id.contains("shulker_box");
    }

    private static boolean modSolid(final String id) {
        final String p = id.substring(id.indexOf(':') + 1);
        return !(p.contains("leaves") || p.contains("sapling") || p.contains("flower")
                || p.contains("grass") || p.contains("plant") || p.contains("sign")
                || p.contains("torch") || p.contains("button") || p.contains("pressure_plate")
                || p.contains("rail") || p.contains("carpet") || p.contains("vine")
                || p.contains("water") || p.contains("lava") || p.contains("cloud")
                || p.contains("spore") || p.contains("blossom") || p.contains("goldenrod")
                || p.contains("bluebonnet") || p.contains("violet") || p.contains("mushroom")
                || p.contains("rope") || p.contains("flint"));
    }

    private static boolean isSolidState(final int state) {
        final String id = BlockStates.blockIdOfState(state);
        if (id == null) {
            return false;
        }
        if (id.startsWith("minecraft:")) {
            return BlockBehavior.isSolid(state);
        }
        return modSolid(id);
    }

    private static int neighborState(final int x, final int y, final int z, final String dir) {
        return NativeBridge.storeGet(x + dirX(dir), y, z + dirZ(dir));
    }

    private static int dirX(final String dir) {
        if ("east".equals(dir)) return 1;
        if ("west".equals(dir)) return -1;
        return 0;
    }

    private static int dirZ(final String dir) {
        if ("south".equals(dir)) return 1;
        if ("north".equals(dir)) return -1;
        return 0;
    }

    private static String opposite(final String dir) {
        switch (dir) {
            case "north": return "south";
            case "south": return "north";
            case "east": return "west";
            case "west": return "east";
            case "up": return "down";
            case "down": return "up";
            default: return dir;
        }
    }

    /** Direction.getClockWise()（yaw+90）：NORTH→EAST→SOUTH→WEST→NORTH。 */
    private static String clockwise(final String dir) {
        switch (dir) {
            case "north": return "east";
            case "east": return "south";
            case "south": return "west";
            case "west": return "north";
            default: return dir;
        }
    }

    /** 玩家水平朝向：Direction.fromYRot(yaw)（0=南 90=西 180=北 270=东）。 */
    private static String horizontalFacing(final float yaw) {
        final int bucket = ((int) Math.floor(yaw / 90.0f + 0.5f)) & 3;
        switch (bucket) {
            case 0: return "south";
            case 1: return "west";
            case 2: return "north";
            case 3: return "east";
            default: return "south";
        }
    }

    private static String axisOfFace(final int face) {
        if (face <= 1) return "y";
        if (face == 2 || face == 3) return "z";
        return "x";
    }

    private static boolean isReplaceableForDoorTop(final int state) {
        if (state == 0) {
            return true;
        }
        final String id = BlockStates.blockIdOfState(state);
        if (id == null) {
            return false;
        }
        if (id.startsWith("minecraft:")) {
            return BlockBehavior.isReplaceable(state);
        }
        return false;
    }

    private static int stateFor(final String modId, final Map<String, String> def,
                                final Map<String, String> overrides, final int fallback) {
        final Map<String, String> merged = new LinkedHashMap<>(def);
        merged.putAll(overrides);
        final int st = stateForFull(modId, def, merged);
        return st > 0 ? st : fallback;
    }

    private static int stateForFull(final String modId, final Map<String, String> def,
                                    final Map<String, String> full) {
        final StringBuilder token = new StringBuilder();
        for (final Map.Entry<String, String> e : full.entrySet()) {
            if (!def.containsKey(e.getKey()) || e.getValue() == null) {
                continue;
            }
            if (token.length() > 0) {
                token.append(',');
            }
            token.append(e.getKey()).append('=').append(e.getValue());
        }
        return RealShadowRuntime.runtimeBlockStateFor(modId, token.toString());
    }

    private static long packSecondary(final int state, final int dx, final int dy,
                                      final int dz) {
        return (state & 0xFFFFL)
                | (((long) (dx + 8) & 0xFL) << 16)
                | (((long) (dy + 8) & 0xFL) << 20)
                | (((long) (dz + 8) & 0xFL) << 24);
    }
}
