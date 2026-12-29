package com.mcchajian.rt.command.builtin;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

import com.mcchajian.rt.bukkit.McBiomeRegistry;
import com.mcchajian.rt.bukkit.McBlock;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.command.CommandRegistry;
import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.command.CommandStorage;
import com.mcchajian.rt.command.Snbt;
import com.mcchajian.rt.inventory.Nbt;

/**
 * {@code /execute} 子集（第四轮扩展）—— 真实递归分发已注册命令。
 *
 * <p>支持链（按出现顺序依次应用）：
 * <ul>
 *   <li>{@code as <targets>}：替换执行者（权限/身份取目标玩家）；</li>
 *   <li>{@code at <targets>}：替换命令位置/维度（委托 {@link Player} 代理覆盖
 *       {@code getLocation/getWorld/getX/Y/Z/getYaw/getPitch}）；</li>
 *   <li>{@code positioned <x> <y> <z>} / {@code positioned as <targets>}：设置位置
 *       （支持绝对、{@code ~}/{@code ~n} 相对与 {@code ^ ^ ^} 局部坐标）；</li>
 *   <li>{@code rotated <yaw> <pitch>} / {@code rotated as <targets>}：设置朝向；</li>
 *   <li>{@code facing <x> <y> <z>} / {@code facing entity <targets> [feet|eyes]}：朝目标点；</li>
 *   <li>{@code anchored feet|eyes}：局部坐标/朝向起点锚点（eyes 加真实眼高）；</li>
 *   <li>{@code if|unless block|blocks|score|entity|biome|dimension|loaded|function|data|items ...}：
 *       逐上下文求值条件，不满足的上下文被过滤；全部不满足时发 {@code Condition failed: ...}
 *       并返回 false；</li>
 *   <li>{@code if|unless items entity <targets> <slot> <item_predicate>}：任一目标玩家的该槽位
 *       物品匹配谓词为真（空槽/无目标为假）；{@code items block <x> <y> <z> <slot>
 *       <item_predicate>}：容器 BE 该槽位物品匹配为真（非 BE 为假、非容器 BE 明确报错）；
 *       槽位支持 {@code weapon.mainhand/weapon.offhand/armor.head|chest|legs|feet}、
 *       {@code mainhand/offhand/head/chest/legs/feet/hotbar.N/inventory.N/0..40}（实体）与
 *       {@code container.N/0..53}（方块容器）；物品谓词支持 {@code *}（任意非空物品）、
 *       物品 id、{@code #物品标签}（真实 item tag 表）；组件/数量谓词（{@code [...]}）明确
 *       不支持；</li>
 *   <li>{@code if|unless loaded <x> <y> <z>}：区块 (x&gt;&gt;4, z&gt;&gt;4) 是否已在权威 store
 *       加载（含 forceload/懒加载，不触发加载）；坐标支持绝对/相对/局部，需位置源；无 store
 *       或 native 未绑定时明确报错；</li>
 *   <li>{@code if|unless function <name>}：以当前 {@code as} 身份与 {@code at/positioned} 位置
 *       上下文执行数据包函数；函数真实 {@code /return} 成功为真（{@code return 0} 真、
 *       {@code return fail} 与未 return 为假）；未知函数/宏/深度超限明确报错；</li>
 *   <li>{@code if|unless data block <x> <y> <z> <path>}：读容器 BE 真实 NBT 视图
 *       （round 134 的只读快照，支持路径查询；非 BE 方块 → 条件为 false；非容器 BE →
 *       明确报 "has no NBT view"）；{@code data entity <target> <path>}：玩家 NBT 只读子集；
 *       {@code data storage <id> <path>}：命令存储；路径须恰好命中 1 个标签（与
 *       {@code /data get} 单标签语义一致），0 个或多于 1 个 → 条件为 false；</li>
 *   <li>{@code align <axes>}（round 141）：按当前执行位置对指定轴向下取整（{@code x}/{@code y}/
 *       {@code z} 的非重复子集，任意顺序；不改锚点/朝向/维度）；</li>
 *   <li>{@code store (result|success) &lt;target&gt; ...}（round 141）：记录存储位置，分支
 *       执行完后写入输出值（成功=1/失败=0；result 为命令 result，失败=0）。真实支持
 *       {@code score <targets> <objective>}（真实主计分板，选择器按分支执行者解析/字面记分
 *       持有者）、{@code bossbar <id> (value|max)}（真实 KeyedBossBar：value 夹到 0..max，
 *       max 至少 1）、{@code storage <id> <path> <type> <scale>}（真实 CommandStorage；
 *       byte/short/int/long 取 floor(result×scale) 并做范围校验，float/double 存
 *       (float)/(double)(result×scale)；按 Snbt 路径写入/覆盖，storage 不存在则创建）；
 *       {@code block}/{@code entity} 目标明确报不支持（block 写限 /data 容器 Items；玩家
 *       NBT 只读）。{@code store} 必须后接最终 {@code run}（store without run 明确不支持）；
 *       store 在 fork 后逐分支应用（同一位置后执行分支覆盖先前值）；</li>
 *   <li>{@code run <command...>}：剩余文本经 {@link CommandRegistry#dispatch} 递归分发。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：{@code at/positioned/rotated/facing/anchored} 需要 Player 执行者
 * （控制台用 {@code execute as <player> ...}）；未支持 {@code in/on/summon/if predicate}
 * 等，遇到明确报 "Unsupported execute subcommand/condition"，不静默忽略；
 * {@code store ... run <cmd>} 的精确 result 由命令显式报告（{@code /fill}/{@code /clone}
 * 方块数、{@code /random} 取值、{@code /scoreboard players get} 分数、嵌套
 * {@code /execute store ... run} 分支和），其余命令按 vanilla {@code SINGLE_SUCCESS}
 * 约定（成功=1/失败=0）；{@code /function} 的 void/return 输出值未建模（按 1/0）；
 * {@code store} without {@code run}（以条件结尾的输出存储）不支持；{@code store block}
 * 与 {@code store entity} 明确不支持；storage 数值转换越界明确报错（不静默回绕），
 * 与 vanilla 溢出的细节差异是本运行时诚实边界；条件求值全部读当前真实状态
 * （方块 state、主计分板分数、在线玩家、存档群系、单世界维度=overworld；{@code if data}
 * 读容器 BE 快照/玩家 NBT 子集/命令存储，非容器 BE 与无宿主时明确报错，不伪装条件失败）。
 *
 * <p>权限：{@code minecraft.command.execute}（默认 OP）。
 */
public final class ExecuteCommand implements BuiltinCommand {

    private static final List<String> KEYWORDS = List.of(
            "as", "at", "positioned", "rotated", "facing", "anchored", "align", "store",
            "if", "unless", "run");

    @Override
    public String name() {
        return "execute";
    }

    @Override
    public String permission() {
        return "minecraft.command.execute";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/execute [as <targets>] [at <targets>] [positioned <x y z>|as <targets>]"
                + " [rotated <yaw> <pitch>|as <targets>] [facing <x y z>|entity <targets>"
                + " [feet|eyes]] [anchored feet|eyes] [if|unless block|blocks|score|entity|biome|"
                + "dimension ...] run <command...>";
    }

    @Override
    public String description() {
        return "按 as/at/positioned/rotated/facing/anchored/if/unless 修改执行上下文后递归执行命令";
    }

    /** 一次执行的上下文：执行者玩家 + 可选覆盖位置/朝向 + 锚点 + 维度（B2）。 */
    private static final class Ctx {
        final Player base;
        final Location location;
        final boolean anchoredEyes;
        final String dimension;

        Ctx(final Player base, final Location location, final boolean anchoredEyes) {
            // dimension == null：未显式 /execute in → 条件求值时查询玩家真实维度（native）。
            this(base, location, anchoredEyes, null);
        }

        Ctx(final Player base, final Location location, final boolean anchoredEyes,
            final String dimension) {
            this.base = base;
            this.location = location;
            this.anchoredEyes = anchoredEyes;
            this.dimension = dimension;
        }
    }

    /** 条件求值失败（数据源缺失/目标不存在等）→ 明确报错，不伪装条件不成立。 */
    private static final class ConditionError extends Exception {
        private static final long serialVersionUID = 1L;

        ConditionError(final String message) {
            super(message);
        }
    }

    /** 已解析的条件（test 内读取真实运行时状态）。 */
    private interface Condition {
        boolean test(CommandSender sender, Ctx ctx) throws ConditionError;

        String describe();
    }

    private static final class ParsedCondition {
        final Condition condition;
        final int next;

        ParsedCondition(final Condition condition, final int next) {
            this.condition = condition;
            this.next = next;
        }
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        List<Ctx> contexts = null; // null = 原始 sender
        final List<StoreSpec> stores = new ArrayList<>();
        int i = 0;
        while (i < args.length) {
            final String sub = CommandSupport.lower(args[i]);
            switch (sub) {
                case "in": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Usage: in <dimension> ... (overworld, the_nether, the_end)");
                    }
                    final String dim = normalizeDimension(args[i + 1]);
                    if (dim == null) {
                        return CommandSupport.error(sender, "Unknown dimension: " + args[i + 1]
                                + " (supported: minecraft:overworld, minecraft:the_nether, minecraft:the_end)");
                    }
                    final List<Ctx> next = new ArrayList<>();
                    if (contexts == null) {
                        if (sender instanceof Player) {
                            next.add(new Ctx((Player) sender, null, false, dim));
                        } else {
                            next.add(new Ctx(null, null, false, dim));
                        }
                    } else {
                        for (final Ctx ctx : contexts) {
                            next.add(new Ctx(ctx.base, ctx.location, ctx.anchoredEyes, dim));
                        }
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "run": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Missing command after 'run' in /execute");
                    }
                    return dispatchAll(sender, contexts, join(args, i + 1), stores);
                }
                case "align": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "align requires <axes> (e.g. xyz, xz, y)");
                    }
                    final String axesRaw = CommandSupport.lower(args[i + 1]);
                    if (!validAlignAxes(axesRaw)) {
                        return CommandSupport.error(sender, "Invalid axes: " + args[i + 1]
                                + " (expected a non-repeating combination of x, y, z)");
                    }
                    contexts = requirePlayerContexts(sender, contexts, "align");
                    if (contexts == null) {
                        return false;
                    }
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final Location cur = currentLocation(ctx);
                        if (cur == null) {
                            CommandSupport.error(sender, "execute align has no position for "
                                    + (ctx.base == null ? "this context" : ctx.base.getName()));
                            continue;
                        }
                        final Location aligned = cur.clone();
                        if (axesRaw.indexOf('x') >= 0) {
                            aligned.setX(Math.floor(aligned.getX()));
                        }
                        if (axesRaw.indexOf('y') >= 0) {
                            aligned.setY(Math.floor(aligned.getY()));
                        }
                        if (axesRaw.indexOf('z') >= 0) {
                            aligned.setZ(Math.floor(aligned.getZ()));
                        }
                        next.add(new Ctx(ctx.base, aligned, ctx.anchoredEyes, ctx.dimension));
                    }
                    if (next.isEmpty()) {
                        return false;
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "store": {
                    final StoreSpec spec;
                    final int next;
                    try {
                        final Object[] parsed = parseStore(args, i + 1);
                        spec = (StoreSpec) parsed[0];
                        next = ((Integer) parsed[1]).intValue();
                    } catch (final IllegalArgumentException ex) {
                        return CommandSupport.error(sender, ex.getMessage());
                    }
                    stores.add(spec);
                    i = next;
                    break;
                }
                case "as": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Missing target after 'as' in /execute");
                    }
                    final String token = args[i + 1];
                    final List<Ctx> next = new ArrayList<>();
                    if (contexts == null) {
                        final List<Player> targets = resolve(sender, sender, token);
                        if (targets == null) {
                            return false;
                        }
                        for (final Player target : targets) {
                            next.add(new Ctx(target, null, false));
                        }
                    } else {
                        for (final Ctx ctx : contexts) {
                            final List<Player> targets = resolve(sender, ctx.base, token);
                            if (targets == null) {
                                return false;
                            }
                            for (final Player target : targets) {
                                next.add(new Ctx(target, ctx.location, ctx.anchoredEyes, ctx.dimension));
                            }
                        }
                    }
                    if (next.isEmpty()) {
                        return CommandSupport.error(sender,
                                "No player was found matching " + token);
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "at": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Missing target after 'at' in /execute");
                    }
                    final String token = args[i + 1];
                    contexts = requirePlayerContexts(sender, contexts, "at");
                    if (contexts == null) {
                        return false;
                    }
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final List<Player> targets = resolve(sender, ctx.base, token);
                        if (targets == null) {
                            return false;
                        }
                        for (final Player target : targets) {
                            final Location loc = target.getLocation();
                            if (loc == null || loc.getWorld() == null) {
                                CommandSupport.error(sender, "Player " + target.getName()
                                        + " has no valid location.");
                                continue;
                            }
                            next.add(new Ctx(ctx.base, loc.clone(), ctx.anchoredEyes, ctx.dimension));
                        }
                    }
                    if (next.isEmpty()) {
                        return CommandSupport.error(sender,
                                "No player was found matching " + token);
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "positioned": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "positioned requires <x> <y> <z> or 'as <targets>'");
                    }
                    contexts = requirePlayerContexts(sender, contexts, "positioned");
                    if (contexts == null) {
                        return false;
                    }
                    if ("as".equals(CommandSupport.lower(args[i + 1]))) {
                        if (i + 2 >= args.length) {
                            return CommandSupport.error(sender,
                                    "Missing target after 'positioned as'");
                        }
                        final String token = args[i + 2];
                        final List<Ctx> next = new ArrayList<>();
                        for (final Ctx ctx : contexts) {
                            final List<Player> targets = resolve(sender, ctx.base, token);
                            if (targets == null) {
                                return false;
                            }
                            final Location current = currentLocation(ctx);
                            for (final Player target : targets) {
                                final Location targetLoc = target.getLocation();
                                if (targetLoc == null || targetLoc.getWorld() == null) {
                                    continue;
                                }
                                final Location placed = new Location(targetLoc.getWorld(),
                                        targetLoc.getX(), targetLoc.getY(), targetLoc.getZ(),
                                        current == null ? 0.0f : current.getYaw(),
                                        current == null ? 0.0f : current.getPitch());
                                next.add(new Ctx(ctx.base, placed, ctx.anchoredEyes, ctx.dimension));
                            }
                        }
                        if (next.isEmpty()) {
                            return CommandSupport.error(sender,
                                    "No player was found matching " + token);
                        }
                        contexts = next;
                        i += 3;
                        break;
                    }
                    if (i + 3 >= args.length) {
                        return CommandSupport.error(sender,
                                "positioned requires <x> <y> <z> or 'as <targets>'");
                    }
                    final String xs = args[i + 1];
                    final String ys = args[i + 2];
                    final String zs = args[i + 3];
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final Location origin = currentLocation(ctx);
                        if (origin == null) {
                            return CommandSupport.error(sender,
                                    "Cannot resolve positioned coordinates without a source"
                                            + " position.");
                        }
                        try {
                            final Location resolved = resolvePosition(origin, ctx,
                                    ctx.base == null ? 0.0d : ctx.base.getEyeHeight(), xs, ys, zs);
                            next.add(new Ctx(ctx.base, resolved, ctx.anchoredEyes, ctx.dimension));
                        } catch (ConditionError ex) {
                            return CommandSupport.error(sender, ex.getMessage());
                        }
                    }
                    contexts = next;
                    i += 4;
                    break;
                }
                case "rotated": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "rotated requires <yaw> <pitch> or 'as <targets>'");
                    }
                    contexts = requirePlayerContexts(sender, contexts, "rotated");
                    if (contexts == null) {
                        return false;
                    }
                    if ("as".equals(CommandSupport.lower(args[i + 1]))) {
                        if (i + 2 >= args.length) {
                            return CommandSupport.error(sender,
                                    "Missing target after 'rotated as'");
                        }
                        final String token = args[i + 2];
                        final List<Ctx> next = new ArrayList<>();
                        for (final Ctx ctx : contexts) {
                            final List<Player> targets = resolve(sender, ctx.base, token);
                            if (targets == null) {
                                return false;
                            }
                            final Location current = currentLocation(ctx);
                            for (final Player target : targets) {
                                final Location targetLoc = target.getLocation();
                                if (targetLoc == null) {
                                    continue;
                                }
                                final Location rotated = current == null
                                        ? targetLoc.clone()
                                        : new Location(current.getWorld(), current.getX(),
                                                current.getY(), current.getZ(),
                                                targetLoc.getYaw(), targetLoc.getPitch());
                                next.add(new Ctx(ctx.base, rotated, ctx.anchoredEyes, ctx.dimension));
                            }
                        }
                        if (next.isEmpty()) {
                            return CommandSupport.error(sender,
                                    "No player was found matching " + token);
                        }
                        contexts = next;
                        i += 3;
                        break;
                    }
                    if (i + 2 >= args.length) {
                        return CommandSupport.error(sender,
                                "rotated requires <yaw> <pitch> or 'as <targets>'");
                    }
                    final Double yawArg = parseAngle(args[i + 1]);
                    final Double pitchArg = parseAngle(args[i + 2]);
                    if (yawArg == null || pitchArg == null) {
                        return CommandSupport.error(sender, "Invalid rotation: "
                                + (yawArg == null ? args[i + 1] : args[i + 2]));
                    }
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final Location current = currentLocation(ctx);
                        if (current == null) {
                            return CommandSupport.error(sender,
                                    "Cannot apply rotated without a source position.");
                        }
                        final Location rotated = current.clone();
                        rotated.setYaw(relativeOrAbsolute(args[i + 1], current.getYaw()));
                        final float pitch = relativeOrAbsolute(args[i + 2], current.getPitch());
                        rotated.setPitch(Math.max(-90.0f, Math.min(90.0f, pitch)));
                        next.add(new Ctx(ctx.base, rotated, ctx.anchoredEyes, ctx.dimension));
                    }
                    contexts = next;
                    i += 3;
                    break;
                }
                case "facing": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "facing requires <x> <y> <z> or 'entity <targets> [feet|eyes]'");
                    }
                    contexts = requirePlayerContexts(sender, contexts, "facing");
                    if (contexts == null) {
                        return false;
                    }
                    if ("entity".equals(CommandSupport.lower(args[i + 1]))) {
                        if (i + 2 >= args.length) {
                            return CommandSupport.error(sender,
                                    "Missing target after 'facing entity'");
                        }
                        final String token = args[i + 2];
                        String anchor = "feet";
                        int nextIndex = i + 3;
                        if (i + 3 < args.length) {
                            final String anchorToken = CommandSupport.lower(args[i + 3]);
                            if ("feet".equals(anchorToken) || "eyes".equals(anchorToken)) {
                                anchor = anchorToken;
                                nextIndex = i + 4;
                            }
                        }
                        final List<Ctx> next = new ArrayList<>();
                        for (final Ctx ctx : contexts) {
                            final List<Player> targets = resolve(sender, ctx.base, token);
                            if (targets == null) {
                                return false;
                            }
                            final Location origin = currentLocation(ctx);
                            if (origin == null) {
                                return CommandSupport.error(sender,
                                        "Cannot apply facing without a source position.");
                            }
                            for (final Player target : targets) {
                                final Location targetLoc = target.getLocation();
                                if (targetLoc == null) {
                                    continue;
                                }
                                final double ty = targetLoc.getY()
                                        + ("eyes".equals(anchor) ? target.getEyeHeight() : 0.0d);
                                final float[] rot = lookAngles(origin,
                                        ctx.anchoredEyes && ctx.base != null
                                                ? ctx.base.getEyeHeight() : 0.0d,
                                        targetLoc.getX(), ty, targetLoc.getZ());
                                final Location faced = origin.clone();
                                faced.setYaw(rot[0]);
                                faced.setPitch(rot[1]);
                                next.add(new Ctx(ctx.base, faced, ctx.anchoredEyes, ctx.dimension));
                            }
                        }
                        if (next.isEmpty()) {
                            return CommandSupport.error(sender,
                                    "No player was found matching " + token);
                        }
                        contexts = next;
                        i = nextIndex;
                        break;
                    }
                    if (i + 3 >= args.length) {
                        return CommandSupport.error(sender,
                                "facing requires <x> <y> <z> or 'entity <targets> [feet|eyes]'");
                    }
                    final String xs = args[i + 1];
                    final String ys = args[i + 2];
                    final String zs = args[i + 3];
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final Location origin = currentLocation(ctx);
                        if (origin == null) {
                            return CommandSupport.error(sender,
                                    "Cannot apply facing without a source position.");
                        }
                        try {
                            final Location targetPoint = resolvePosition(origin, ctx,
                                    ctx.base == null ? 0.0d : ctx.base.getEyeHeight(),
                                    xs, ys, zs);
                            final float[] rot = lookAngles(origin,
                                    ctx.anchoredEyes && ctx.base != null
                                            ? ctx.base.getEyeHeight() : 0.0d,
                                    targetPoint.getX(), targetPoint.getY(), targetPoint.getZ());
                            final Location faced = origin.clone();
                            faced.setYaw(rot[0]);
                            faced.setPitch(rot[1]);
                            next.add(new Ctx(ctx.base, faced, ctx.anchoredEyes, ctx.dimension));
                        } catch (ConditionError ex) {
                            return CommandSupport.error(sender, ex.getMessage());
                        }
                    }
                    contexts = next;
                    i += 4;
                    break;
                }
                case "anchored": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender, "anchored requires feet|eyes");
                    }
                    final String anchor = CommandSupport.lower(args[i + 1]);
                    if (!"feet".equals(anchor) && !"eyes".equals(anchor)) {
                        return CommandSupport.error(sender, "Invalid anchor: " + args[i + 1]
                                + " (expected feet|eyes)");
                    }
                    contexts = requirePlayerContexts(sender, contexts, "anchored");
                    if (contexts == null) {
                        return false;
                    }
                    final boolean eyes = "eyes".equals(anchor);
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        next.add(new Ctx(ctx.base, currentLocation(ctx), eyes, ctx.dimension));
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "if":
                case "unless": {
                    final boolean negate = "unless".equals(sub);
                    final ParsedCondition parsed;
                    try {
                        parsed = parseCondition(sender, args, i + 1);
                    } catch (ConditionError ex) {
                        return CommandSupport.error(sender, ex.getMessage());
                    }
                    final Condition condition = parsed.condition;
                    i = parsed.next;
                    final List<Ctx> eval;
                    if (contexts == null) {
                        final Player self = CommandSupport.senderPlayer(sender);
                        eval = new ArrayList<>();
                        eval.add(new Ctx(self, self == null ? null : self.getLocation(), false));
                    } else {
                        eval = contexts;
                    }
                    final List<Ctx> kept = new ArrayList<>();
                    for (final Ctx ctx : eval) {
                        boolean result;
                        try {
                            result = condition.test(sender, ctx);
                        } catch (ConditionError ex) {
                            return CommandSupport.error(sender, ex.getMessage());
                        }
                        if (negate) {
                            result = !result;
                        }
                        if (result) {
                            kept.add(ctx);
                        }
                    }
                    if (kept.isEmpty()) {
                        return CommandSupport.error(sender, "Condition failed: "
                                + (negate ? "unless " : "if ") + condition.describe());
                    }
                    if (contexts != null) {
                        contexts = kept;
                    }
                    break;
                }
                default:
                    return CommandSupport.error(sender, "Unsupported execute subcommand: "
                            + args[i] + " (supported: " + String.join(", ", KEYWORDS) + ")");
            }
        }
        if (!stores.isEmpty()) {
            return CommandSupport.error(sender, "execute store requires a final"
                    + " run <command> in this runtime (store without run is not modeled;"
                    + " no output value was stored)");
        }
        return CommandSupport.error(sender, "Missing 'run <command>' in /execute");
    }

    // ---------------------------------------------------------------- contexts

    private static List<Ctx> requirePlayerContexts(final CommandSender sender,
                                                   final List<Ctx> contexts,
                                                   final String what) {
        if (contexts != null) {
            return contexts;
        }
        final Player self = CommandSupport.senderPlayer(sender);
        if (self == null) {
            CommandSupport.error(sender, "execute " + what + " requires a player executor"
                    + " (console has no position); use: execute as <player> " + what + " ...");
            return null;
        }
        final List<Ctx> list = new ArrayList<>();
        list.add(new Ctx(self, self.getLocation(), false));
        return list;
    }

    private static Location currentLocation(final Ctx ctx) {
        if (ctx.location != null) {
            return ctx.location;
        }
        return ctx.base == null ? null : ctx.base.getLocation();
    }

    // ---------------------------------------------------------------- conditions

    /** if items 物品谓词（round 137）：* / 物品 id / #物品标签；组件/数量谓词明确不支持。 */
    private static final class ItemPredicateSpec {
        private final boolean any;
        private final String exactId;
        private final String tagId;

        private ItemPredicateSpec(final boolean any, final String exactId, final String tagId) {
            this.any = any;
            this.exactId = exactId;
            this.tagId = tagId;
        }

        boolean matches(final String normalizedItemId) throws ConditionError {
            if (any) {
                return true;
            }
            if (exactId != null) {
                return exactId.equals(normalizedItemId);
            }
            try {
                return com.mcchajian.rt.NativeBridge.itemTagContains(normalizedItemId, tagId) > 0;
            } catch (final LinkageError | RuntimeException unavailable) {
                throw new ConditionError("if items: item tag lookup unavailable (requires a"
                        + " running host with item tag data): "
                        + (unavailable.getMessage() == null
                                ? unavailable.toString() : unavailable.getMessage()));
            }
        }
    }

    private static ItemPredicateSpec parseItemPredicate(final String token)
            throws ConditionError {
        if ("*".equals(token)) {
            return new ItemPredicateSpec(true, null, null);
        }
        if (token.indexOf('[') >= 0 || token.indexOf(']') >= 0 || token.indexOf('{') >= 0) {
            throw new ConditionError("if items: item predicate components/count are not supported"
                    + " by this runtime (use '*', an item id, or '#tag')");
        }
        if (token.startsWith("#")) {
            final String raw = token.substring(1);
            if (raw.isEmpty()) {
                throw new ConditionError("Unknown item tag: " + token);
            }
            final String tag = raw.indexOf(':') >= 0 ? raw : "minecraft:" + raw;
            return new ItemPredicateSpec(false, null, tag.toLowerCase(Locale.ROOT));
        }
        String lookup = token;
        if (lookup.regionMatches(true, 0, "minecraft:", 0, 10)) {
            lookup = lookup.substring(10);
        }
        final Material material;
        try {
            material = Material.matchMaterial(lookup);
        } catch (final IllegalArgumentException ex) {
            throw new ConditionError("Unknown item: " + token);
        }
        if (material == null) {
            throw new ConditionError("Unknown item: " + token);
        }
        return new ItemPredicateSpec(false, itemIdOf(material), null);
    }

    /** 容器槽位（if items block）：container.N 或裸 0..53。 */
    private static int parseContainerSlot(final String token) throws ConditionError {
        final String t = CommandSupport.lower(token);
        String digits = null;
        if (t.startsWith("container.")) {
            digits = t.substring("container.".length());
        } else if (t.matches("[0-9]+")) {
            digits = t;
        }
        final Integer index = digits == null ? null : CommandSupport.parseInt(digits);
        if (index == null || index.intValue() < 0 || index.intValue() > 53) {
            throw new ConditionError("Unknown item slot: " + token
                    + " (expected container.N or 0..53 for if items block)");
        }
        return index.intValue();
    }

    private static String normalizeItemId(final String raw) {
        final String t = raw.toLowerCase(Locale.ROOT);
        return t.indexOf(':') >= 0 ? t : "minecraft:" + t;
    }

    private static String itemIdOf(final Material material) {
        try {
            final org.bukkit.NamespacedKey key = material.getKey();
            if (key != null && key.getKey() != null && !key.getKey().isEmpty()) {
                final String ns = key.getNamespace();
                return normalizeItemId((ns == null || ns.isEmpty() ? "minecraft" : ns)
                        + ":" + key.getKey());
            }
        } catch (final RuntimeException ignored) {
            // 非注册表 Material（如 legacy）回退到枚举名。
        }
        return "minecraft:" + material.name().toLowerCase(Locale.ROOT);
    }

    /** 解析 if data 路径；非法路径按命令语法错误明确报出。 */
    private static List<Snbt.PathNode> parseDataPath(final String pathRaw)
            throws ConditionError {
        try {
            return Snbt.parsePath(pathRaw);
        } catch (final IllegalArgumentException ex) {
            throw new ConditionError("Invalid NBT path: " + ex.getMessage());
        }
    }

    /** if data 单标签语义：路径恰好命中 1 个标签为真（与 /data get 一致）。 */
    private static boolean dataPathMatches(final Nbt.CompoundTag root,
                                           final List<Snbt.PathNode> path,
                                           final String pathRaw) throws ConditionError {
        final List<Nbt.Tag> tags;
        try {
            tags = Snbt.get(root, path);
        } catch (final IllegalArgumentException ex) {
            throw new ConditionError("Invalid NBT path: " + ex.getMessage());
        }
        return tags.size() == 1;
    }

    private static ParsedCondition parseCondition(final CommandSender sender, final String[] args,
                                                  final int p) throws ConditionError {
        if (p >= args.length) {
            throw new ConditionError("Missing execute condition after if/unless");
        }
        final String kind = CommandSupport.lower(args[p]);
        switch (kind) {
            case "block": {
                if (p + 4 >= args.length) {
                    throw new ConditionError("Usage: if|unless block <x> <y> <z> <block>[state]");
                }
                final String xs = args[p + 1];
                final String ys = args[p + 2];
                final String zs = args[p + 3];
                final String blockToken = args[p + 4];
                final String desc = "block " + xs + " " + ys + " " + zs + " " + blockToken;
                return new ParsedCondition(new Condition() {
                    @Override
                    public boolean test(final CommandSender src, final Ctx ctx) throws ConditionError {
                        final Location origin = requireLocation(src, ctx, "if block");
                        final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                xs, ys, zs);
                        final BlockStates.Resolved resolved;
                        try {
                            resolved = BlockStates.resolve(blockToken);
                        } catch (BlockStates.BlockStateException ex) {
                            throw new ConditionError(ex.getMessage());
                        }
                        final World world = pos.getWorld();
                        final Block block = world.getBlockAt(pos.getBlockX(), pos.getBlockY(),
                                pos.getBlockZ());
                        if (!(block instanceof McBlock)) {
                            throw new ConditionError(
                                    "if block: world does not provide McBlock handles");
                        }
                        final int rawState = ((McBlock) block).rawStateId();
                        // 第 34 轮：模组方块（运行时 state）无属性 token 时按方块类型匹配任意变体
                        // （vanilla `if block` 语义：不带属性 = 匹配该方块的任意 state）；带属性时
                        // 精确匹配解析出的 state。原版方块保持既有精确 state 比较（逐字不变）。
                        if (resolved.material == null && resolved.blockId != null
                                && blockToken.indexOf('[') < 0) {
                            final String actualId = com.mcchajian.rt.mixin.RealShadowRuntime
                                    .runtimeBlockIdForState(rawState);
                            if (actualId != null && actualId.equals(resolved.blockId)) {
                                return true;
                            }
                        }
                        return rawState == resolved.state;
                    }

                    @Override
                    public String describe() {
                        return desc;
                    }
                }, p + 5);
            }
            case "blocks": {
                if (p + 9 >= args.length) {
                    throw new ConditionError("Usage: if|unless blocks <x1> <y1> <z1> <x2> <y2>"
                            + " <z2> <dx> <dy> <dz> [all|masked]");
                }
                final String[] coordTokens = new String[9];
                for (int k = 0; k < 9; k++) {
                    coordTokens[k] = args[p + 1 + k];
                }
                String mode = "all";
                int next = p + 10;
                if (p + 10 < args.length) {
                    final String token = CommandSupport.lower(args[p + 10]);
                    if ("all".equals(token) || "masked".equals(token)) {
                        mode = token;
                        next = p + 11;
                    }
                }
                final boolean masked = "masked".equals(mode);
                final String desc = "blocks " + coordTokens[0] + " " + coordTokens[1] + " "
                        + coordTokens[2] + " .. " + coordTokens[3] + " " + coordTokens[4] + " "
                        + coordTokens[5] + " -> " + coordTokens[6] + " " + coordTokens[7] + " "
                        + coordTokens[8] + " " + mode;
                return new ParsedCondition(new Condition() {
                    @Override
                    public boolean test(final CommandSender src, final Ctx ctx) throws ConditionError {
                        final Location origin = requireLocation(src, ctx, "if blocks");
                        final int[] c = new int[9];
                        for (int k = 0; k < 9; k++) {
                            // 单轴解析：绝对 / ~ 相对当前上下文位置；局部坐标 ^ 不适用于方块坐标。
                            c[k] = (int) Math.floor(parseSingleCoord(coordTokens[k],
                                    k % 3 == 0 ? origin.getX()
                                            : (k % 3 == 1 ? origin.getY() : origin.getZ())));
                        }
                        final World world = origin.getWorld();
                        final int minX = Math.min(c[0], c[3]);
                        final int minY = Math.min(c[1], c[4]);
                        final int minZ = Math.min(c[2], c[5]);
                        final int maxX = Math.max(c[0], c[3]);
                        final int maxY = Math.max(c[1], c[4]);
                        final int maxZ = Math.max(c[2], c[5]);
                        final int sizeX = maxX - minX + 1;
                        final int sizeY = maxY - minY + 1;
                        final int sizeZ = maxZ - minZ + 1;
                        final long volume = (long) sizeX * sizeY * sizeZ;
                        if (volume > 32768L) {
                            throw new ConditionError("if blocks: area too large (" + volume
                                    + " blocks; maximum 32768)");
                        }
                        final int dstX = c[6];
                        final int dstY = c[7];
                        final int dstZ = c[8];
                        final String err = BlockStates.positionError(world, minX, minY, minZ);
                        if (err != null) {
                            throw new ConditionError("if blocks: " + err);
                        }
                        final String err2 = BlockStates.positionError(world,
                                dstX + sizeX - 1, dstY + sizeY - 1, dstZ + sizeZ - 1);
                        if (err2 != null) {
                            throw new ConditionError("if blocks: " + err2);
                        }
                        for (int y = 0; y < sizeY; y++) {
                            for (int z = 0; z < sizeZ; z++) {
                                for (int x = 0; x < sizeX; x++) {
                                    final Block sb = world.getBlockAt(minX + x, minY + y, minZ + z);
                                    final Block db = world.getBlockAt(dstX + x, dstY + y, dstZ + z);
                                    if (!(sb instanceof McBlock) || !(db instanceof McBlock)) {
                                        throw new ConditionError(
                                                "if blocks: world does not provide McBlock handles");
                                    }
                                    final int s = ((McBlock) sb).rawStateId();
                                    if (masked && BlockStates.isAir(s)) {
                                        continue;
                                    }
                                    if (s != ((McBlock) db).rawStateId()) {
                                        return false;
                                    }
                                }
                            }
                        }
                        return true;
                    }

                    @Override
                    public String describe() {
                        return desc;
                    }
                }, next);
            }
            case "score": {
                if (p + 4 >= args.length) {
                    throw new ConditionError("Usage: if|unless score <target> <objective>"
                            + " <matches <range>|<op> <value>>");
                }
                final String targetToken = args[p + 1];
                final String objectiveName = args[p + 2];
                final String opToken = CommandSupport.lower(args[p + 3]);
                final String desc;
                final int lo;
                final int hi;
                final String compareOp;
                if ("matches".equals(opToken)) {
                    if (p + 4 >= args.length) {
                        throw new ConditionError("Missing score range after 'matches'");
                    }
                    final int[] range = parseScoreRange(args[p + 4]);
                    if (range == null) {
                        throw new ConditionError("Invalid score range: " + args[p + 4]);
                    }
                    lo = range[0];
                    hi = range[1];
                    compareOp = "matches";
                    desc = "score " + targetToken + " " + objectiveName + " matches " + args[p + 4];
                    return new ParsedCondition(scoreCondition(targetToken, objectiveName, compareOp,
                            lo, hi, desc), p + 5);
                }
                if (!"<".equals(opToken) && !"<=".equals(opToken) && !"=".equals(opToken)
                        && !">=".equals(opToken) && !">".equals(opToken)) {
                    throw new ConditionError("Unsupported score comparison: " + args[p + 3]
                            + " (supported: matches <range>, < <= = >= > <integer>)");
                }
                if (p + 4 >= args.length) {
                    throw new ConditionError("Missing score value after '" + opToken + "'");
                }
                final Integer value = CommandSupport.parseInt(args[p + 4]);
                if (value == null) {
                    throw new ConditionError("Invalid score value: " + args[p + 4]
                            + " (only integer comparisons and 'matches <range>' are supported)");
                }
                compareOp = opToken;
                lo = value.intValue();
                hi = value.intValue();
                desc = "score " + targetToken + " " + objectiveName + " " + opToken + " "
                        + value;
                return new ParsedCondition(scoreCondition(targetToken, objectiveName, compareOp,
                        lo, hi, desc), p + 5);
            }
            case "entity": {
                if (p + 1 >= args.length) {
                    throw new ConditionError("Usage: if|unless entity <targets>");
                }
                final String token = args[p + 1];
                final String desc = "entity " + token;
                return new ParsedCondition(new Condition() {
                    @Override
                    public boolean test(final CommandSender src, final Ctx ctx)
                            throws ConditionError {
                        final CommandSender resolver = (ctx != null && ctx.base != null)
                                ? ctx.base : src;
                        try {
                            return !CommandSupport.playerTargets(resolver, token).isEmpty();
                        } catch (IllegalArgumentException ex) {
                            throw new ConditionError(ex.getMessage());
                        }
                    }

                    @Override
                    public String describe() {
                        return desc;
                    }
                }, p + 2);
            }
            case "loaded": {
                if (p + 4 >= args.length) {
                    throw new ConditionError("Usage: if|unless loaded <x> <y> <z>");
                }
                final String xs = args[p + 1];
                final String ys = args[p + 2];
                final String zs = args[p + 3];
                final String desc = "loaded " + xs + " " + ys + " " + zs;
                return new ParsedCondition(new Condition() {
                    @Override
                    public boolean test(final CommandSender src, final Ctx ctx)
                            throws ConditionError {
                        final Location origin = requireLocation(src, ctx, "if loaded");
                        final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                xs, ys, zs);
                        try {
                            return com.mcchajian.rt.NativeBridge.worldChunkLoaded(
                                    pos.getBlockX() >> 4, pos.getBlockZ() >> 4);
                        } catch (final LinkageError | RuntimeException unavailable) {
                            throw new ConditionError("if loaded: chunk loaded query unavailable"
                                    + " (requires a running host with store data): "
                                    + (unavailable.getMessage() == null
                                            ? unavailable.toString()
                                            : unavailable.getMessage()));
                        }
                    }

                    @Override
                    public String describe() {
                        return desc;
                    }
                }, p + 4);
            }
            case "function": {
                if (p + 1 >= args.length) {
                    throw new ConditionError("Usage: if|unless function <name>");
                }
                final String fn = args[p + 1];
                final String desc = "function " + fn;
                return new ParsedCondition(new Condition() {
                    @Override
                    public boolean test(final CommandSender src, final Ctx ctx)
                            throws ConditionError {
                        // 与 run 相同：函数以当前 as 身份 + at/positioned 位置上下文执行。
                        final CommandSender effective;
                        if (ctx == null || ctx.base == null) {
                            effective = src;
                        } else if (ctx.location == null && !ctx.anchoredEyes) {
                            effective = ctx.base;
                        } else {
                            effective = positionedPlayer(ctx);
                        }
                        final CommandFunctions.Result result;
                        try {
                            result = CommandFunctions.callFromCommand(effective, fn);
                        } catch (final IllegalArgumentException | IllegalStateException ex) {
                            throw new ConditionError(ex.getMessage() == null
                                    ? String.valueOf(ex) : ex.getMessage());
                        }
                        // 必须真实 /return 成功：return 0 为真；return fail / 未 return 为假。
                        return result.returned() && !result.failed();
                    }

                    @Override
                    public String describe() {
                        return desc;
                    }
                }, p + 2);
            }
            case "items": {
                if (p + 2 >= args.length) {
                    throw new ConditionError("Usage: if|unless items <entity|block> ...");
                }
                final String source = CommandSupport.lower(args[p + 1]);
                switch (source) {
                    case "block": {
                        if (p + 6 >= args.length) {
                            throw new ConditionError("Usage: if|unless items block <x> <y> <z>"
                                    + " <slot> <item_predicate>");
                        }
                        final String xs = args[p + 2];
                        final String ys = args[p + 3];
                        final String zs = args[p + 4];
                        final String slotToken = args[p + 5];
                        final String predToken = args[p + 6];
                        final int slot = parseContainerSlot(slotToken);
                        final ItemPredicateSpec predicate = parseItemPredicate(predToken);
                        final String desc = "items block " + xs + " " + ys + " " + zs + " "
                                + slotToken + " " + predToken;
                        return new ParsedCondition(new Condition() {
                            @Override
                            public boolean test(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final Location origin = requireLocation(src, ctx,
                                        "if items block");
                                final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                        xs, ys, zs);
                                final String[] berr = new String[1];
                                final Nbt.CompoundTag root = DataCommand.readBlockNbt(
                                        pos.getBlockX(), pos.getBlockY(), pos.getBlockZ(), berr);
                                if (root == null) {
                                    if ("The target block is not a block entity"
                                            .equals(berr[0])) {
                                        return false;
                                    }
                                    throw new ConditionError("if items block: " + berr[0]);
                                }
                                final Nbt.Tag items = root.get("Items");
                                if (!(items instanceof Nbt.ListTag)) {
                                    return false;
                                }
                                for (final Nbt.Tag entry : ((Nbt.ListTag) items).values()) {
                                    if (!(entry instanceof Nbt.CompoundTag)) {
                                        continue;
                                    }
                                    final Nbt.CompoundTag c = (Nbt.CompoundTag) entry;
                                    final Double slotValue = Snbt.numericValue(c.get("Slot"));
                                    if (slotValue == null
                                            || slotValue.intValue() != slot) {
                                        continue;
                                    }
                                    final Nbt.Tag idTag = c.get("id");
                                    final String id = idTag instanceof Nbt.StringTag
                                            ? ((Nbt.StringTag) idTag).value() : null;
                                    if (id == null || id.isEmpty()) {
                                        continue;
                                    }
                                    if (predicate.matches(normalizeItemId(id))) {
                                        return true;
                                    }
                                }
                                return false;
                            }

                            @Override
                            public String describe() {
                                return desc;
                            }
                        }, p + 7);
                    }
                    case "entity": {
                        if (p + 4 >= args.length) {
                            throw new ConditionError("Usage: if|unless items entity <targets>"
                                    + " <slot> <item_predicate>");
                        }
                        final String token = args[p + 2];
                        final String slotToken = args[p + 3];
                        final String predToken = args[p + 4];
                        final Integer slot = ItemCommand.parseSlot(slotToken);
                        if (slot == null) {
                            throw new ConditionError("Unknown item slot: " + slotToken
                                    + " (expected mainhand/offhand/head/chest/legs/feet/hotbar.N/"
                                    + "inventory.N/0..40/weapon.mainhand/weapon.offhand/armor.*/"
                                    + "container.0..35)");
                        }
                        final ItemPredicateSpec predicate = parseItemPredicate(predToken);
                        final int slotIndex = slot.intValue();
                        final String desc = "items entity " + token + " " + slotToken + " "
                                + predToken;
                        return new ParsedCondition(new Condition() {
                            @Override
                            public boolean test(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final CommandSender resolver = (ctx != null && ctx.base != null)
                                        ? ctx.base : src;
                                final List<Player> found;
                                try {
                                    found = CommandSupport.playerTargets(resolver, token);
                                } catch (IllegalArgumentException ex) {
                                    throw new ConditionError(ex.getMessage());
                                }
                                for (final Player target : found) {
                                    final ItemStack stack;
                                    try {
                                        stack = ItemCommand.getSlot(target, slotIndex);
                                    } catch (RuntimeException ex) {
                                        throw new ConditionError("if items entity: inventory"
                                                + " unavailable for " + target.getName() + ": "
                                                + ex.getMessage());
                                    }
                                    if (stack == null || stack.getType() == Material.AIR) {
                                        continue;
                                    }
                                    if (predicate.matches(itemIdOf(stack.getType()))) {
                                        return true;
                                    }
                                }
                                return false;
                            }

                            @Override
                            public String describe() {
                                return desc;
                            }
                        }, p + 5);
                    }
                    default:
                        throw new ConditionError("Unsupported execute items source: "
                                + args[p + 1] + " (supported: block, entity)");
                }
            }
            case "data": {
                if (p + 2 >= args.length) {
                    throw new ConditionError("Usage: if|unless data <block|entity|storage> ...");
                }
                final String source = CommandSupport.lower(args[p + 1]);
                switch (source) {
                    case "block": {
                        if (p + 5 >= args.length) {
                            throw new ConditionError(
                                    "Usage: if|unless data block <x> <y> <z> <path>");
                        }
                        final String xs = args[p + 2];
                        final String ys = args[p + 3];
                        final String zs = args[p + 4];
                        final String pathRaw = args[p + 5];
                        final List<Snbt.PathNode> path = parseDataPath(pathRaw);
                        final String desc = "data block " + xs + " " + ys + " " + zs + " "
                                + pathRaw;
                        return new ParsedCondition(new Condition() {
                            @Override
                            public boolean test(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final Location origin = requireLocation(src, ctx,
                                        "if data block");
                                final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                        xs, ys, zs);
                                final String[] berr = new String[1];
                                final Nbt.CompoundTag root = DataCommand.readBlockNbt(
                                        pos.getBlockX(), pos.getBlockY(), pos.getBlockZ(), berr);
                                if (root == null) {
                                    if ("The target block is not a block entity"
                                            .equals(berr[0])) {
                                        return false;
                                    }
                                    throw new ConditionError("if data block: " + berr[0]);
                                }
                                return dataPathMatches(root, path, pathRaw);
                            }

                            @Override
                            public String describe() {
                                return desc;
                            }
                        }, p + 6);
                    }
                    case "entity": {
                        if (p + 3 >= args.length) {
                            throw new ConditionError(
                                    "Usage: if|unless data entity <target> <path>");
                        }
                        final String token = args[p + 2];
                        final String pathRaw = args[p + 3];
                        final List<Snbt.PathNode> path = parseDataPath(pathRaw);
                        final String desc = "data entity " + token + " " + pathRaw;
                        return new ParsedCondition(new Condition() {
                            @Override
                            public boolean test(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final CommandSender resolver = (ctx != null && ctx.base != null)
                                        ? ctx.base : src;
                                final List<Player> found;
                                try {
                                    found = CommandSupport.playerTargets(resolver, token);
                                } catch (IllegalArgumentException ex) {
                                    throw new ConditionError(ex.getMessage());
                                }
                                if (found.isEmpty()) {
                                    throw new ConditionError("No entity was found: " + token);
                                }
                                if (found.size() > 1) {
                                    throw new ConditionError("Only one entity is allowed, but the"
                                            + " provided selector allows more than one");
                                }
                                if (!(found.get(0) instanceof McPlayer)) {
                                    throw new ConditionError("No entity was found: " + token);
                                }
                                final Nbt.CompoundTag root = DataCommand.playerNbt(
                                        (McPlayer) found.get(0));
                                return dataPathMatches(root, path, pathRaw);
                            }

                            @Override
                            public String describe() {
                                return desc;
                            }
                        }, p + 4);
                    }
                    case "storage": {
                        if (p + 3 >= args.length) {
                            throw new ConditionError(
                                    "Usage: if|unless data storage <id> <path>");
                        }
                        final String id = args[p + 2];
                        final String pathRaw = args[p + 3];
                        final List<Snbt.PathNode> path = parseDataPath(pathRaw);
                        final String desc = "data storage " + id + " " + pathRaw;
                        return new ParsedCondition(new Condition() {
                            @Override
                            public boolean test(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final Nbt.CompoundTag root;
                                try {
                                    root = DataCommand.storageRoot(id, false);
                                } catch (RuntimeException ex) {
                                    throw new ConditionError("Failed to read command storage: "
                                            + ex.getMessage());
                                }
                                if (root == null) {
                                    throw new ConditionError(
                                            "Failed to read command storage: " + id);
                                }
                                return dataPathMatches(root, path, pathRaw);
                            }

                            @Override
                            public String describe() {
                                return desc;
                            }
                        }, p + 4);
                    }
                    default:
                        throw new ConditionError("Unsupported execute data source: "
                                + args[p + 1] + " (supported: block, entity, storage)");
                }
            }
            case "biome": {
                if (p + 4 >= args.length) {
                    throw new ConditionError("Usage: if|unless biome <x> <y> <z> <biome>");
                }
                final String xs = args[p + 1];
                final String ys = args[p + 2];
                final String zs = args[p + 3];
                final String biomeToken = args[p + 4];
                final String targetKey;
                try {
                    final Biome registryProbe = Biome.PLAINS;
                    if (registryProbe == null || McBiomeRegistry.lookup(biomeToken) == null) {
                        throw new ConditionError("Unknown biome: " + biomeToken);
                    }
                    targetKey = McBiomeRegistry.getBiome(biomeToken).getKey().asString();
                } catch (IllegalArgumentException ex) {
                    throw new ConditionError("Unknown biome: " + biomeToken);
                }
                final String desc = "biome " + xs + " " + ys + " " + zs + " " + biomeToken;
                return new ParsedCondition(new Condition() {
                    @Override
                    public boolean test(final CommandSender src, final Ctx ctx) throws ConditionError {
                        final Location origin = requireLocation(src, ctx, "if biome");
                        final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                xs, ys, zs);
                        try {
                            final Biome here = pos.getWorld().getBiome(pos.getBlockX(),
                                    pos.getBlockY(), pos.getBlockZ());
                            return here != null
                                    && targetKey.equals(here.getKey().asString());
                        } catch (RuntimeException ex) {
                            throw new ConditionError("Biome data source unavailable: "
                                    + ex.getMessage());
                        }
                    }

                    @Override
                    public String describe() {
                        return desc;
                    }
                }, p + 5);
            }
            case "dimension": {
                if (p + 1 >= args.length) {
                    throw new ConditionError("Usage: if|unless dimension <dimension>");
                }
                final String token = args[p + 1];
                final String normalized = CommandSupport.lower(token).indexOf(':') >= 0
                        ? CommandSupport.lower(token) : "minecraft:" + CommandSupport.lower(token);
                final String desc = "dimension " + token;
                return new ParsedCondition(new Condition() {
                    @Override
                    public boolean test(final CommandSender src, final Ctx ctx) {
                        // B2：显式 /execute in → 用上下文维度；否则查询在线玩家真实维度。
                        final String actual;
                        if (ctx.dimension != null) {
                            actual = ctx.dimension;
                        } else if (ctx.base != null) {
                            int d = 0;
                            try {
                                d = com.mcchajian.rt.NativeBridge.playerDimension(
                                        ctx.base.getEntityId());
                            } catch (final RuntimeException | LinkageError unavailable) {
                                d = 0;  // 纯 Java 自测/未接 native：按 overworld 处理
                            }
                            actual = d == 1 ? "minecraft:the_nether"
                                    : (d == 2 ? "minecraft:the_end" : "minecraft:overworld");
                        } else {
                            actual = "minecraft:overworld";
                        }
                        return normalized.equals(actual);
                    }

                    @Override
                    public String describe() {
                        return desc;
                    }
                }, p + 2);
            }
            default:
                throw new ConditionError("Unsupported execute condition: " + args[p]
                        + " (supported: block, blocks, score, entity, biome, dimension)");
        }
    }

    private static Condition scoreCondition(final String targetToken, final String objectiveName,
                                            final String compareOp, final int lo, final int hi,
                                            final String desc) {
        return new Condition() {
            @Override
            public boolean test(final CommandSender src, final Ctx ctx) throws ConditionError {
                final Server server = CommandSupport.server(src);
                if (server == null || server.getScoreboardManager() == null) {
                    throw new ConditionError("Scoreboard is unavailable.");
                }
                final Scoreboard board = server.getScoreboardManager().getMainScoreboard();
                if (board == null) {
                    throw new ConditionError("Main scoreboard is unavailable.");
                }
                final Objective objective = board.getObjective(objectiveName);
                if (objective == null) {
                    throw new ConditionError("Unknown scoreboard objective: " + objectiveName);
                }
                final String entry;
                if (targetToken.startsWith("@")) {
                    final CommandSender resolver = (ctx != null && ctx.base != null)
                            ? ctx.base : src;
                    final List<Player> targets;
                    try {
                        targets = CommandSupport.playerTargets(resolver, targetToken);
                    } catch (IllegalArgumentException ex) {
                        throw new ConditionError(ex.getMessage());
                    }
                    if (targets.isEmpty()) {
                        return false;
                    }
                    entry = targets.get(0).getName();
                } else {
                    entry = targetToken;
                }
                final Score score = objective.getScore(entry);
                final int value = score.isScoreSet() ? score.getScore() : 0;
                switch (compareOp) {
                    case "matches":
                        return value >= lo && value <= hi;
                    case "<":
                        return value < lo;
                    case "<=":
                        return value <= lo;
                    case "=":
                        return value == lo;
                    case ">=":
                        return value >= lo;
                    case ">":
                        return value > lo;
                    default:
                        throw new ConditionError("Unsupported score comparison: " + compareOp);
                }
            }

            @Override
            public String describe() {
                return desc;
            }
        };
    }

    private static int[] parseScoreRange(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        final int dots = raw.indexOf("..");
        if (dots < 0) {
            final Integer single = CommandSupport.parseInt(raw);
            return single == null ? null : new int[] {single.intValue(), single.intValue()};
        }
        final Integer lo = CommandSupport.parseInt(raw.substring(0, dots));
        final Integer hi = CommandSupport.parseInt(raw.substring(dots + 2));
        return (lo == null || hi == null) ? null : new int[] {lo.intValue(), hi.intValue()};
    }

    private static double eyeHeight(final Ctx ctx) {
        return ctx != null && ctx.base != null ? ctx.base.getEyeHeight() : 0.0d;
    }

    private static Location requireLocation(final CommandSender src, final Ctx ctx,
                                            final String what) throws ConditionError {
        final Location loc = currentLocation(ctx);
        if (loc == null || loc.getWorld() == null) {
            throw new ConditionError("execute " + what + " requires a position source"
                    + " (player sender or positioned/as context)");
        }
        return loc;
    }

    /** 解析三个坐标（绝对 / {@code ~} 相对 / {@code ^} 局部）；局部坐标三轴必须同为 {@code ^}。 */
    private static Location resolvePosition(final Location origin, final Ctx ctx,
                                            final double eyeHeight, final String xs,
                                            final String ys, final String zs)
            throws ConditionError {
        final boolean lx = xs != null && xs.startsWith("^");
        final boolean ly = ys != null && ys.startsWith("^");
        final boolean lz = zs != null && zs.startsWith("^");
        if (lx || ly || lz) {
            if (!(lx && ly && lz)) {
                throw new ConditionError("Local coordinates (^) must be used for all three axes");
            }
            final Double a = parseLocalCoord(xs);
            final Double b = parseLocalCoord(ys);
            final Double c = parseLocalCoord(zs);
            if (a == null || b == null || c == null) {
                throw new ConditionError("Invalid local coordinate");
            }
            final Location eye = origin.clone();
            if (ctx != null && ctx.anchoredEyes) {
                eye.add(0.0d, eyeHeight, 0.0d);
            }
            final double yaw = Math.toRadians(eye.getYaw());
            final double pitch = Math.toRadians(eye.getPitch());
            final double fx = -Math.sin(yaw) * Math.cos(pitch);
            final double fy = -Math.sin(pitch);
            final double fz = Math.cos(yaw) * Math.cos(pitch);
            final double leftX = Math.cos(yaw);
            final double leftZ = Math.sin(yaw);
            final double upX = Math.sin(yaw) * Math.sin(pitch);
            final double upY = Math.cos(pitch);
            final double upZ = -Math.cos(yaw) * Math.sin(pitch);
            final double x = eye.getX() + leftX * a + upX * b + fx * c;
            final double y = eye.getY() + upY * b + fy * c;
            final double z = eye.getZ() + leftZ * a + upZ * b + fz * c;
            return new Location(origin.getWorld(), x, y, z, origin.getYaw(), origin.getPitch());
        }
        final double x = parseSingleCoord(xs, origin.getX());
        final double y = parseSingleCoord(ys, origin.getY());
        final double z = parseSingleCoord(zs, origin.getZ());
        return new Location(origin.getWorld(), x, y, z, origin.getYaw(), origin.getPitch());
    }

    private static double parseSingleCoord(final String token, final double base)
            throws ConditionError {
        if (token == null || token.isEmpty()) {
            throw new ConditionError("Invalid coordinate: (empty)");
        }
        if (token.startsWith("^")) {
            throw new ConditionError("Local coordinates (^) cannot be mixed with absolute/relative"
                    + " coordinates");
        }
        if (token.charAt(0) == '~') {
            if (token.length() == 1) {
                return base;
            }
            final Double off = CommandSupport.parseDouble(token.substring(1));
            if (off == null) {
                throw new ConditionError("Invalid coordinate: " + token);
            }
            return base + off.doubleValue();
        }
        final Double v = CommandSupport.parseDouble(token);
        if (v == null) {
            throw new ConditionError("Invalid coordinate: " + token);
        }
        return v.doubleValue();
    }

    private static Double parseLocalCoord(final String token) {
        if (token == null || token.length() < 1 || token.charAt(0) != '^') {
            return null;
        }
        if (token.length() == 1) {
            return Double.valueOf(0.0d);
        }
        return CommandSupport.parseDouble(token.substring(1));
    }

    /** 朝向角：{@code ~} 相对当前值，否则绝对度数。 */
    private static Double parseAngle(final String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        if (token.charAt(0) == '~') {
            if (token.length() == 1) {
                return Double.valueOf(0.0d);
            }
            return CommandSupport.parseDouble(token.substring(1));
        }
        final Double v = CommandSupport.parseDouble(token);
        if (v == null) {
            return null;
        }
        // 绝对角度直接作为结果；用 NaN 标记不可行，改由 relativeOrAbsolute 处理。
        return Double.valueOf(v.doubleValue());
    }

    private static float relativeOrAbsolute(final String token, final float current) {
        if (token != null && token.charAt(0) == '~') {
            if (token.length() == 1) {
                return current;
            }
            final Double off = CommandSupport.parseDouble(token.substring(1));
            return off == null ? current : (float) (current + off.doubleValue());
        }
        final Double v = CommandSupport.parseDouble(token);
        return v == null ? current : v.floatValue();
    }

    /** 从 origin（可选眼高偏移）看向目标点的 yaw/pitch。 */
    private static float[] lookAngles(final Location origin, final double eyeOffset,
                                      final double tx, final double ty, final double tz) {
        final double ox = origin.getX();
        final double oy = origin.getY() + eyeOffset;
        final double oz = origin.getZ();
        final double dx = tx - ox;
        final double dy = ty - oy;
        final double dz = tz - oz;
        final double horizontal = Math.sqrt(dx * dx + dz * dz);
        final float yaw;
        final float pitch;
        if (horizontal < 1.0e-7d) {
            yaw = origin.getYaw();
            pitch = dy > 0.0d ? -90.0f : (dy < 0.0d ? 90.0f : origin.getPitch());
        } else {
            yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
        }
        return new float[] {yaw, Math.max(-90.0f, Math.min(90.0f, pitch))};
    }

    // ---------------------------------------------------------------- dispatch

    private static List<Player> resolve(final CommandSender reporter, final CommandSender resolver,
                                        final String token) {
        try {
            return CommandSupport.playerTargets(resolver, token);
        } catch (IllegalArgumentException ex) {
            CommandSupport.error(reporter, ex.getMessage());
            return null;
        }
    }

    /** 实际递归分发（每个上下文一次；stores 非空时按分支应用 /execute store）。 */
    private static boolean dispatchAll(final CommandSender sender, final List<Ctx> contexts,
                                       final String commandLine, final List<StoreSpec> stores) {
        final boolean hasStores = stores != null && !stores.isEmpty();
        if (contexts == null) {
            boolean ok;
            try {
                ok = CommandRegistry.dispatch(sender, commandLine);
            } catch (RuntimeException ex) {
                CommandSupport.error(sender, "Command failed: " + ex.getMessage());
                ok = false;
            }
            final int result = ok ? Math.max(0, CommandResults.lastOrDefault(true)) : 0;
            boolean storeOk = true;
            if (hasStores) {
                for (final StoreSpec spec : stores) {
                    final String err = applyStore(sender, spec, ok, result);
                    if (err != null) {
                        CommandSupport.error(sender, err);
                        storeOk = false;
                    }
                }
            }
            // 输出值：始终报告本分支和（无 store 时供外层 store/嵌套 execute 使用）。
            CommandResults.report(ok && storeOk ? result : 0);
            return ok && storeOk;
        }
        boolean handled = false;
        boolean failed = false;
        int summed = 0;
        for (final Ctx ctx : contexts) {
            if (ctx.base == null) {
                failed = true;
                continue;
            }
            if (ctx.dimension != null) {
                final String trimmed = commandLine.trim();
                final int sp = trimmed.indexOf(' ');
                final String firstWord = CommandSupport.lower(
                        sp < 0 ? trimmed : trimmed.substring(0, sp));
                // 显式维度上下文：tp/teleport 一律走 native 维度切换（含回到 overworld，
                // 否则 Java 单世界 /tp 只会改坐标不切维度）；非 overworld 的其它命令
                // 明确拒绝；`in overworld` 的其它命令仍走既有 Java overworld 世界。
                if ("tp".equals(firstWord) || "teleport".equals(firstWord) ||
                    !"minecraft:overworld".equals(ctx.dimension)) {
                    final boolean ok = dispatchInDimension(sender, ctx, commandLine);
                    handled |= ok;
                    if (!ok) {
                        failed = true;
                    }
                    final int res = ok ? 1 : 0;
                    summed += res;
                    if (hasStores) {
                        for (final StoreSpec spec : stores) {
                            final String err = applyStore(ctx.base, spec, ok, res);
                            if (err != null) {
                                CommandSupport.error(sender, err);
                                failed = true;
                            }
                        }
                    }
                    continue;
                }
            }
            final CommandSender effective = (ctx.location == null && !ctx.anchoredEyes)
                    ? ctx.base : positionedPlayer(ctx);
            boolean ok = false;
            try {
                ok = CommandRegistry.dispatch(effective, commandLine);
            } catch (RuntimeException ex) {
                CommandSupport.error(sender, "Command failed for " + ctx.base.getName() + ": "
                        + ex.getMessage());
                failed = true;
            }
            handled |= ok;
            if (!ok) {
                failed = true;
            }
            final int branchResult = ok ? Math.max(0, CommandResults.lastOrDefault(true)) : 0;
            summed += branchResult;
            if (hasStores) {
                for (final StoreSpec spec : stores) {
                    final String err = applyStore(ctx.base, spec, ok, branchResult);
                    if (err != null) {
                        CommandSupport.error(sender, err);
                        failed = true;
                    }
                }
            }
        }
        // 输出值：分支 result 之和（任何分支/store 失败则 result=0）。
        CommandResults.report(failed ? 0 : summed);
        return handled && !failed;
    }

    // ---------------------------------------------------------------- align / store（round 141）

    private static final class StoreSpec {
        boolean success;
        String kind;
        String targets;
        String objective;
        boolean bossbarMax;
        String pathRaw;
        List<Snbt.PathNode> pathNodes;
        String type;
        double scale = 1.0d;
        int bx;
        int by;
        int bz;
    }

    private static boolean validAlignAxes(final String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 3) {
            return false;
        }
        boolean seenX = false;
        boolean seenY = false;
        boolean seenZ = false;
        for (int k = 0; k < raw.length(); k++) {
            final char c = raw.charAt(k);
            if (c == 'x') {
                if (seenX) {
                    return false;
                }
                seenX = true;
            } else if (c == 'y') {
                if (seenY) {
                    return false;
                }
                seenY = true;
            } else if (c == 'z') {
                if (seenZ) {
                    return false;
                }
                seenZ = true;
            } else {
                return false;
            }
        }
        return true;
    }

    private static String parseStoreType(final String raw) {
        final String t = CommandSupport.lower(raw);
        if ("byte".equals(t) || "short".equals(t) || "int".equals(t) || "long".equals(t)
                || "float".equals(t) || "double".equals(t)) {
            return t;
        }
        throw new IllegalArgumentException("Invalid store type: " + raw
                + " (expected byte, short, int, long, float, or double)");
    }

    private static double parseStoreScale(final String raw) {
        final Double v = CommandSupport.parseDouble(raw);
        if (v == null) {
            throw new IllegalArgumentException("Invalid scale: " + raw + " (expected a number)");
        }
        return v.doubleValue();
    }

    private static List<Snbt.PathNode> parseStorePath(final String raw) {
        try {
            return Snbt.parsePath(raw);
        } catch (final IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid NBT path: " + ex.getMessage());
        }
    }

    /** 解析 store 子命令；返回 {StoreSpec, nextIndex}；语法/参数错误抛 IllegalArgumentException。 */
    private static Object[] parseStore(final String[] args, int idx) {
        if (idx + 1 >= args.length) {
            throw new IllegalArgumentException("store requires (result|success) <target> ...");
        }
        final StoreSpec spec = new StoreSpec();
        final String mode = CommandSupport.lower(args[idx++]);
        if ("result".equals(mode)) {
            spec.success = false;
        } else if ("success".equals(mode)) {
            spec.success = true;
        } else {
            throw new IllegalArgumentException("Unknown store mode: " + args[idx - 1]
                    + " (expected result or success)");
        }
        if (idx >= args.length) {
            throw new IllegalArgumentException("store requires (result|success) <target> ...");
        }
        final String kind = CommandSupport.lower(args[idx++]);
        spec.kind = kind;
        switch (kind) {
            case "score":
                if (idx + 1 >= args.length) {
                    throw new IllegalArgumentException(
                            "store score requires <targets> <objective>");
                }
                spec.targets = args[idx++];
                spec.objective = args[idx++];
                break;
            case "bossbar":
                if (idx + 1 >= args.length) {
                    throw new IllegalArgumentException(
                            "store bossbar requires <id> (value|max)");
                }
                spec.targets = args[idx++];
                final String prop = CommandSupport.lower(args[idx++]);
                if ("value".equals(prop)) {
                    spec.bossbarMax = false;
                } else if ("max".equals(prop)) {
                    spec.bossbarMax = true;
                } else {
                    throw new IllegalArgumentException("Invalid bossbar store target: "
                            + args[idx - 1] + " (expected value or max)");
                }
                break;
            case "storage":
                if (idx + 3 >= args.length) {
                    throw new IllegalArgumentException("store storage requires <id> <path>"
                            + " <type> <scale>");
                }
                spec.targets = args[idx++];
                spec.pathRaw = args[idx++];
                spec.pathNodes = parseStorePath(spec.pathRaw);
                spec.type = parseStoreType(args[idx++]);
                spec.scale = parseStoreScale(args[idx++]);
                break;
            case "block":
                if (idx + 5 >= args.length) {
                    throw new IllegalArgumentException("store block requires <x> <y> <z>"
                            + " <path> <type> <scale>");
                }
                final Integer bx = CommandSupport.parseInt(args[idx++]);
                final Integer by = CommandSupport.parseInt(args[idx++]);
                final Integer bz = CommandSupport.parseInt(args[idx++]);
                if (bx == null || by == null || bz == null) {
                    throw new IllegalArgumentException(
                            "Invalid coordinates: expected integer x y z.");
                }
                spec.bx = bx.intValue();
                spec.by = by.intValue();
                spec.bz = bz.intValue();
                spec.pathRaw = args[idx++];
                spec.pathNodes = parseStorePath(spec.pathRaw);
                spec.type = parseStoreType(args[idx++]);
                spec.scale = parseStoreScale(args[idx++]);
                break;
            case "entity":
                if (idx + 3 >= args.length) {
                    throw new IllegalArgumentException("store entity requires <target> <path>"
                            + " <type> <scale>");
                }
                spec.targets = args[idx++];
                spec.pathRaw = args[idx++];
                spec.pathNodes = parseStorePath(spec.pathRaw);
                spec.type = parseStoreType(args[idx++]);
                spec.scale = parseStoreScale(args[idx++]);
                break;
            default:
                throw new IllegalArgumentException("Unknown store target: " + args[idx - 1]
                        + " (expected block, bossbar, entity, score, or storage)");
        }
        return new Object[] {spec, Integer.valueOf(idx)};
    }

    /** 应用一条 store；成功返回 null，失败返回错误文本（不发送聊天）。 */
    private static String applyStore(final CommandSender resolver, final StoreSpec spec,
                                     final boolean success, final int result) {
        final int value = spec.success ? (success ? 1 : 0) : (success ? result : 0);
        switch (spec.kind) {
            case "score":
                return ScoreboardCommand.storeScore(resolver, spec.targets, spec.objective, value);
            case "bossbar":
                return BossBarCommand.storeBossBar(spec.targets, spec.bossbarMax, value);
            case "storage": {
                final String id;
                try {
                    id = CommandStorage.normalizeId(spec.targets);
                } catch (final IllegalArgumentException ex) {
                    return ex.getMessage();
                }
                final Nbt.Tag tag;
                try {
                    tag = storageNumericTag(spec.type, value, spec.scale);
                } catch (final IllegalArgumentException ex) {
                    return ex.getMessage();
                }
                try {
                    final Nbt.CompoundTag root = CommandStorage.open(id);
                    DataCommand.setAt(root, spec.pathNodes, tag, spec.pathRaw);
                    CommandStorage.save(id);
                } catch (final IllegalArgumentException ex) {
                    return ex.getMessage();
                } catch (final RuntimeException ex) {
                    return "Failed to store into command storage " + id + ": "
                            + ex.getMessage();
                }
                return null;
            }
            case "block":
                return "execute store block is not supported by this runtime (block-entity NBT"
                        + " writes are limited to container Items via /data ... block)";
            case "entity":
                return "Unable to modify player data";
            default:
                return "Unknown store target: " + spec.kind;
        }
    }

    /**
     * store storage 数值转换：value 为整数；byte/short/int/long 取 floor(value * scale)
     * 并做范围校验（越界明确报错，不静默回绕）；float/double 存 (float)/(double)(value*scale)。
     */
    private static Nbt.Tag storageNumericTag(final String type, final int value,
                                             final double scale) {
        final double scaled = (double) value * scale;
        switch (type) {
            case "byte": {
                final long v = (long) Math.floor(scaled);
                if (v < -128L || v > 127L) {
                    throw new IllegalArgumentException("Scaled value " + scaled
                            + " is out of range for type byte (-128..127)");
                }
                return new Nbt.ByteTag((byte) v);
            }
            case "short": {
                final long v = (long) Math.floor(scaled);
                if (v < -32768L || v > 32767L) {
                    throw new IllegalArgumentException("Scaled value " + scaled
                            + " is out of range for type short (-32768..32767)");
                }
                return new Nbt.ShortTag((short) v);
            }
            case "int": {
                final long v = (long) Math.floor(scaled);
                if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Scaled value " + scaled
                            + " is out of range for type int");
                }
                return new Nbt.IntTag((int) v);
            }
            case "long": {
                final long v = (long) Math.floor(scaled);
                return new Nbt.LongTag(v);
            }
            case "float":
                return new Nbt.FloatTag((float) scaled);
            case "double":
                return new Nbt.DoubleTag(scaled);
            default:
                throw new IllegalArgumentException("Invalid store type: " + type);
        }
    }

    /** B2：维度 token 归一化（overworld/the_nether/the_end 或带 minecraft: 前缀）。 */
    private static String normalizeDimension(final String token) {
        final String t = CommandSupport.lower(token);
        final String key = t.indexOf(':') >= 0 ? t : "minecraft:" + t;
        if ("minecraft:overworld".equals(key) || "minecraft:the_nether".equals(key)
                || "minecraft:the_end".equals(key)) {
            return key;
        }
        return null;
    }

    private static int dimensionId(final String dimension) {
        if ("minecraft:the_nether".equals(dimension)) {
            return 1;
        }
        if ("minecraft:the_end".equals(dimension)) {
            return 2;
        }
        return 0;
    }

    /**
     * B2：非 overworld 维度上下文里的 {@code run}。本运行时 Java World 仍绑定 overworld
     * （方块/容器命令暂只支持 overworld）；跨维度仅支持 {@code tp/teleport <target> x y z}
     * → native Respawn + 新区块 + Sync Position。
     */
    private static boolean dispatchInDimension(final CommandSender sender, final Ctx ctx,
                                               final String commandLine) {
        final String[] parts = commandLine.trim().split("\\s+");
        final String cmd = parts.length == 0 ? "" : CommandSupport.lower(parts[0]);
        if (!"tp".equals(cmd) && !"teleport".equals(cmd)) {
            return CommandSupport.error(sender,
                    "/execute in " + ctx.dimension + " only supports 'run tp <target> <x> <y> <z>' "
                    + "in this runtime (block/entity commands in non-overworld dimensions are not wired yet)");
        }
        if (parts.length < 5) {
            return CommandSupport.error(sender,
                    "Usage: /execute in <dimension> run tp <target> <x> <y> <z>");
        }
        final CommandSender resolver = ctx.base != null ? ctx.base : sender;
        final List<Player> targets;
        try {
            targets = CommandSupport.playerTargets(resolver, parts[1]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, ex.getMessage());
        }
        if (targets == null || targets.isEmpty()) {
            return CommandSupport.error(sender, "Player not found: " + parts[1]);
        }
        final double x;
        final double y;
        final double z;
        try {
            x = Double.parseDouble(parts[2]);
            y = Double.parseDouble(parts[3]);
            z = Double.parseDouble(parts[4]);
        } catch (NumberFormatException ex) {
            return CommandSupport.error(sender, "Invalid coordinates for dimension teleport");
        }
        final int dimId = dimensionId(ctx.dimension);
        int accepted = 0;
        for (final Player target : targets) {
            try {
                if (com.mcchajian.rt.NativeBridge.dimensionTeleport(target.getEntityId(),
                        dimId, x, y, z)) {
                    accepted++;
                }
            } catch (final RuntimeException | LinkageError unavailable) {
                return CommandSupport.error(sender,
                        "Dimension teleport unavailable (native bridge not ready)");
            }
        }
        if (accepted == 0) {
            return CommandSupport.error(sender,
                    "Dimension teleport rejected (player offline or dimension store unavailable)");
        }
        CommandSupport.send(sender, "Teleported " + accepted + " player(s) to " + ctx.dimension
                + " at " + x + ", " + y + ", " + z);
        return true;
    }

    /**
     * 以 {@code ctx.base} 为底、覆盖位置/朝向读取的 Player 代理。
     * 内层命令的 {@code getLocation/getWorld/getX/Y/Z/getYaw/getPitch} 读到的就是
     * {@code at/positioned/rotated/facing} 的上下文。
     */
    private static Player positionedPlayer(final Ctx ctx) {
        final Player base = ctx.base;
        final Location location = (ctx.location != null) ? ctx.location : base.getLocation();
        final InvocationHandler handler = (proxy, method, methodArgs) -> {
            final String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                switch (name) {
                    case "equals":
                        return Boolean.valueOf(proxy == (methodArgs == null ? null : methodArgs[0]));
                    case "hashCode":
                        return Integer.valueOf(System.identityHashCode(proxy));
                    case "toString":
                        return "ExecuteContext(" + base.getName() + " @ "
                                + location.getBlockX() + "," + location.getBlockY() + ","
                                + location.getBlockZ() + " yaw=" + location.getYaw()
                                + " pitch=" + location.getPitch() + ")";
                    default:
                        break;
                }
            }
            final boolean noArgs = methodArgs == null || methodArgs.length == 0;
            if (noArgs) {
                switch (name) {
                    case "getLocation":
                        return location.clone();
                    case "getWorld":
                        return location.getWorld();
                    case "getX":
                        return Double.valueOf(location.getX());
                    case "getY":
                        return Double.valueOf(location.getY());
                    case "getZ":
                        return Double.valueOf(location.getZ());
                    case "getBlockX":
                        return Integer.valueOf(location.getBlockX());
                    case "getBlockY":
                        return Integer.valueOf(location.getBlockY());
                    case "getBlockZ":
                        return Integer.valueOf(location.getBlockZ());
                    case "getYaw":
                        return Float.valueOf(location.getYaw());
                    case "getPitch":
                        return Float.valueOf(location.getPitch());
                    case "getEyeLocation":
                        return location.clone().add(0.0d, base.getEyeHeight(), 0.0d);
                    default:
                        break;
                }
            }
            try {
                return method.invoke(base, methodArgs);
            } catch (InvocationTargetException ex) {
                final Throwable cause = ex.getCause();
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                if (cause instanceof Error) {
                    throw (Error) cause;
                }
                throw new RuntimeException(cause);
            }
        };
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(),
                new Class<?>[] {Player.class}, handler);
    }

    private static String join(final String[] args, final int from) {
        final StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i] == null ? "" : args[i]);
        }
        return sb.toString();
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return KEYWORDS;
        }
        final String previous = CommandSupport.lower(args[args.length - 2]);
        if ("as".equals(previous) || "at".equals(previous)) {
            return CommandSupport.tabPlayerTargets(sender);
        }
        if ("positioned".equals(previous)) {
            return List.of("~", "~0", "^", "as");
        }
        if ("rotated".equals(previous)) {
            return List.of("~", "0", "90", "as");
        }
        if ("facing".equals(previous)) {
            return List.of("entity", "~");
        }
        if ("anchored".equals(previous)) {
            return List.of("feet", "eyes");
        }
        if ("if".equals(previous) || "unless".equals(previous)) {
            return List.of("block", "blocks", "score", "entity", "biome", "dimension",
                    "loaded", "function", "data", "items");
        }
        if ("data".equals(previous)) {
            return List.of("block", "entity", "storage");
        }
        if ("items".equals(previous)) {
            return List.of("block", "entity");
        }
        if ("function".equals(previous)) {
            return CommandFunctions.listDatapackFunctions(args[args.length - 1]);
        }
        final String first = CommandSupport.lower(args[0]);
        if (!"run".equals(first) && args.length >= 2 && !"positioned".equals(previous)) {
            return List.of("as", "at", "positioned", "rotated", "facing", "anchored", "if",
                    "unless", "run");
        }
        return List.of();
    }
}
