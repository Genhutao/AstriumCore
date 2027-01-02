package com.mcchajian.rt.command.builtin;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McPlayer;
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
 *   <li>{@code if|unless block|blocks|score|entity|biome|dimension|loaded|function|predicate|data|items ...}：
 *       逐上下文求值条件，不满足的上下文被过滤；全部不满足时发 {@code Condition failed: ...}
 *       并返回 false；</li>
 *   <li>{@code if|unless items entity <targets> <slot> <item_predicate>}：任一目标玩家的该槽位
 *       物品匹配谓词为真（空槽/无目标为假）；{@code items block <x> <y> <z> <slot>
 *       <item_predicate>}：容器 BE 该槽位物品匹配为真（非 BE 为假、非容器 BE 明确报错）；
 *       槽位支持 {@code weapon.mainhand/weapon.offhand/armor.head|chest|legs|feet}、
 *       {@code mainhand/offhand/head/chest/legs/feet/hotbar.N/inventory.N/0..40}（实体）与
 *       {@code container.N/0..53}（方块容器）；物品谓词支持 {@code *}（任意非空物品）、
 *       物品 id、{@code #物品标签}（真实 item tag 表）、数量和受支持的物品组件条件。</li>
 *   <li>{@code if|unless loaded <x> <y> <z>}：区块 (x&gt;&gt;4, z&gt;&gt;4) 是否已在权威 store
 *       加载（含 forceload/懒加载，不触发加载）；坐标支持绝对/相对/局部，需位置源；无 store
 *       或 native 未绑定时明确报错；</li>
 *   <li>{@code if|unless function <name>}：以当前 {@code as} 身份与 {@code at/positioned} 位置
 *       上下文执行数据包函数；函数真实 {@code /return} 成功为真（{@code return 0} 真、
 *       {@code return fail} 与未 return 为假）；未知函数/宏/深度超限明确报错；</li>
 *   <li>{@code if|unless data block <x> <y> <z> <path>}：读容器 BE 真实 NBT 视图
 *       （round 134 的只读快照，支持路径查询；非 BE 方块 → 条件为 false；非容器 BE →
 *       明确报 "has no NBT view"）；{@code data entity <target> <path>}：玩家 NBT 只读子集；
 *       {@code data storage <id> <path>}：条件返回路径命中数，0 个为假。</li>
 *   <li>{@code align <axes>}（round 141）：按当前执行位置对指定轴向下取整（{@code x}/{@code y}/
 *       {@code z} 的非重复子集，任意顺序；不改锚点/朝向/维度）；</li>
 *   <li>{@code store (result|success) &lt;target&gt; ...}（round 141）：记录存储位置，分支
 *       执行完后写入输出值（成功=1/失败=0；result 为命令 result，失败=0）。真实支持
 *       {@code score <targets> <objective>}（真实主计分板，选择器按分支执行者解析/字面记分
 *       持有者）、{@code bossbar <id> (value|max)}（真实 KeyedBossBar：value 夹到 0..max，
 *       max 至少 1）、{@code storage <id> <path> <type> <scale>}（真实 CommandStorage；
 *       byte/short/int/long 取 floor(result×scale) 并做范围校验，float/double 存
 *       (float)/(double)(result×scale)；按 Snbt 路径写入/覆盖，storage 不存在则创建）；
 *       {@code block}：容器 Items[n].Slot/count，按声明位置解析目标，整批原子提交；
 *       玩家 NBT 只读。{@code store} 可以用 {@code run} 或 {@code if/unless} 条件结束；
 *       store 在 fork 后逐分支应用（同一位置后执行分支覆盖先前值）；</li>
 *   <li>{@code run <command...>}：剩余文本经 {@link CommandRegistry#dispatch} 递归分发。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：控制台可用 {@code positioned} 绝对位置或 {@code at} 建立位置源，
 * 不会因此获得玩家身份。显式维度下的世界读写仅开放给 {@link #DIMENSION_COMMANDS}
 * 中已接入维度存储的命令。{@code on vehicle|passengers} 使用在线玩家的实际骑乘关系，
 * 未支持 {@code on owner|controller}、执行子命令 {@code summon}
 * 等，遇到明确报 "Unsupported execute subcommand/condition"，不静默忽略；
 * {@code store ... run <cmd>} 的精确 result 由命令显式报告（{@code /fill}/{@code /clone}
 * 方块数、{@code /random} 取值、{@code /scoreboard players get} 分数、嵌套
 * {@code /execute store ... run} 分支和），其余命令按 vanilla {@code SINGLE_SUCCESS}
 * 约定（成功=1/失败=0）；{@code /function} 透传显式返回值和失败状态，未返回时沿用默认值；
 * storage 数值转换越界明确报错（不静默回绕），
 * 与 vanilla 溢出的细节差异是本运行时诚实边界；条件求值全部读当前真实状态
 * （方块 state、主计分板分数、在线玩家、存档群系、已挂载维度；{@code if data}
 * 读容器 BE 快照/玩家 NBT 子集/命令存储，非容器 BE 与无宿主时明确报错，不伪装条件失败）。
 *
 * <p>权限：{@code minecraft.command.execute}（默认 OP）。
 */
public final class ExecuteCommand implements BuiltinCommand {

    private static final List<String> KEYWORDS = List.of(
            "as", "at", "on", "positioned", "rotated", "facing", "anchored", "align", "store",
            "in", "if", "unless", "run");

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
        return "/execute [as <targets>] [at <targets>] [on vehicle|passengers]"
                + " [positioned <x y z>|as <targets>]"
                + " [rotated <yaw> <pitch>|as <targets>] [facing <x y z>|entity <targets>"
                + " [feet|eyes]] [anchored feet|eyes] [align <axes>] [in <dimension>]"
                + " [store result|success <target> ...] [if|unless <condition>] [run <command...>]";
    }

    @Override
    public String description() {
        return "按 as/at/positioned/rotated/facing/anchored/if/unless 修改执行上下文后递归执行命令";
    }

    /** Keep an entity's coordinates distinct from an execute cursor used for distance and sorting. */
    private interface Cursor {
        Ctx context();
        CommandSender delegate();
    }

    static Player actualPlayer(final Player player) {
        return player instanceof Cursor cursor ? cursor.context().base : player;
    }

    static int sourceDimension(final Player player) {
        if (player instanceof Cursor cursor) return cursor.context().dimensionId();
        if (player == null) return 0;
        // A network sender can be a reply-capturing Player proxy. Its entity ID still belongs
        // to the actual native player even though the proxy is not an McPlayer.
        try {
            return NativeBridge.playerDimension(player.getEntityId());
        } catch (final LinkageError | UnsupportedOperationException standalone) {
            // Pure Java command tests can use players with neither a native store nor a pool id.
            return 0;
        }
    }

    static int commandDimension(final CommandSender sender) {
        return sender instanceof Cursor cursor ? cursor.context().dimensionId()
                : sourceDimension(CommandSupport.senderPlayer(sender));
    }

    static World commandWorld(final CommandSender sender, final World original) {
        if (sender instanceof Cursor cursor && cursor.context().dimension != null) {
            return CommandSupport.inDimension(original, cursor.context().dimensionId());
        }
        return original;
    }

    /** Preserve a positioned console as a console. Never fabricate a player for relative coordinates. */
    static Location commandOrigin(final CommandSender sender) {
        if (sender instanceof Cursor cursor) {
            final Location origin = currentLocation(cursor.context());
            return origin == null ? null : origin.clone();
        }
        return sender instanceof Player player ? player.getLocation() : null;
    }

    static Location explicitPosition(final CommandSender sender) {
        return sender instanceof Cursor ? commandOrigin(sender) : null;
    }

    private static Ctx initialContext(final CommandSender sender) {
        if (sender instanceof Cursor cursor) return cursor.context();
        return new Ctx(CommandSupport.senderPlayer(sender), null, false, null, List.of());
    }

    static String dimensionName(final int id) {
        return switch (id) {
            case 0 -> "minecraft:overworld";
            case 1 -> "minecraft:the_nether";
            case 2 -> "minecraft:the_end";
            default -> throw new IllegalArgumentException("Player dimension unavailable");
        };
    }

    /** 一次执行的上下文：执行者玩家 + 可选覆盖位置/朝向 + 锚点 + 维度（B2）。 */
    private record Ctx(Player base, Location location, boolean anchoredEyes, String dimension,
                       List<BoundStore> stores) {
        Ctx withPosition(final Location pos) {
            return new Ctx(base, pos, anchoredEyes, dimension, stores);
        }

        Ctx withStore(final BoundStore store) {
            final List<BoundStore> next = new ArrayList<>(stores.size() + 1);
            next.addAll(stores);
            next.add(store);
            return new Ctx(base, location, anchoredEyes, dimension, List.copyOf(next));
        }

        CommandSender sender(final CommandSender original) {
            if (location == null && !anchoredEyes && dimension == null) {
                return base == null ? original : base;
            }
            return positionedSender(original, this);
        }

        CommandSender resolver(final CommandSender original, final String token) {
            return "@p".equals(token) || "@n".equals(token) || (token.startsWith("@") && token.length() > 2)
                    ? sender(original) : base != null ? actualPlayer(base) : original;
        }

        int dimensionId() {
            if (dimension != null) return ExecuteCommand.dimensionId(dimension);
            return sourceDimension(base);
        }

        Ctx as(final Player target) {
            if (base == target || (base == null && location == null)) {
                return new Ctx(target, location, anchoredEyes, dimension, stores);
            }
            // Changing the actor does not move the command origin. "at" moves it explicitly.
            final int oldDimension = dimensionId();
            final String dim = dimension != null || oldDimension == sourceDimension(target)
                    ? dimension : dimensionName(oldDimension);
            return new Ctx(target, currentLocation(this), anchoredEyes, dim, stores);
        }

        Ctx at(final Player target, final Location position) {
            final int targetDimension = sourceDimension(target);
            final String dim = targetDimension == dimensionId() ? dimension : dimensionName(targetDimension);
            return new Ctx(base, position.clone(), anchoredEyes, dim, stores);
        }

        Ctx inDimension(final String target) {
            final int from = dimensionId();
            final int to = ExecuteCommand.dimensionId(target);
            final Location pos = currentLocation(this);
            Location adjusted = location;
            if (pos != null && (from == 1) != (to == 1)) {
                final double ratio = to == 1 ? 0.125d : 8.0d;
                adjusted = pos.clone();
                adjusted.setX(pos.getX() * ratio);
                adjusted.setZ(pos.getZ() * ratio);
            }
            return new Ctx(base, adjusted, anchoredEyes, target, stores);
        }
    }

    /** 条件求值失败（数据源缺失/目标不存在等）→ 明确报错，不伪装条件不成立。 */
    private static final class ConditionError extends Exception {
        private static final long serialVersionUID = 1L;

        ConditionError(final String message) {
            super(message);
        }
    }

    // An empty masked comparison can succeed with 0, so failure needs a distinct value.
    private static final int NO_MATCH = -1;

    private static int match(final boolean passed) {
        return passed ? 1 : NO_MATCH;
    }

    private static int count(final int affected) {
        return affected > 0 ? affected : NO_MATCH;
    }

    private interface Condition {
        int result(CommandSender sender, Ctx ctx) throws ConditionError;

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
        List<Ctx> contexts = List.of(initialContext(sender));
        final ForkBudget forks = new ForkBudget();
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
                    for (final Ctx ctx : contexts) next.add(ctx.inDimension(dim));
                    contexts = next;
                    i += 2;
                    break;
                }
                case "run": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Missing command after 'run' in /execute");
                    }
                    return dispatchAll(sender, contexts, join(args, i + 1));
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
                    contexts = requirePositionContexts(sender, contexts, "align");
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
                        next.add(ctx.withPosition(aligned));
                    }
                    if (next.isEmpty()) {
                        return false;
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "store": {
                    try {
                        final ParsedStore parsed = parseStore(args, i + 1);
                        if (parsed.next == args.length) {
                            return CommandSupport.error(sender,
                                    "execute store requires a final run <command> or if/unless <condition>");
                        }
                        final List<Ctx> next = new ArrayList<>(contexts.size());
                        for (final Ctx ctx : contexts) {
                            next.add(ctx.withStore(bindStore(sender, ctx, parsed.spec)));
                        }
                        contexts = next;
                        i = parsed.next;
                    } catch (final IllegalArgumentException | ConditionError ex) {
                        return CommandSupport.error(sender, ex.getMessage());
                    }
                    break;
                }
                case "on": {
                    final String relation = i + 1 < args.length ? CommandSupport.lower(args[i + 1]) : "";
                    final boolean vehicle = "vehicle".equals(relation);
                    if (!vehicle && !"passengers".equals(relation)) {
                        return CommandSupport.error(sender, "Expected on vehicle|passengers in /execute");
                    }
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final List<Player> targets = RideCommand.related(ctx.base, vehicle);
                        if (!forks.permits(sender, next.size(), targets.size())) {
                            return CommandSupport.error(sender, "Command fork limit (" + forks.limit + ") exceeded");
                        }
                        for (final Player target : targets) next.add(ctx.as(target));
                    }
                    if (next.isEmpty()) {
                        return CommandSupport.error(sender, "No online player for relation " + relation);
                    }
                    contexts = next;
                    i += 2;
                    break;
                }
                case "as": {
                    if (i + 1 >= args.length) {
                        return CommandSupport.error(sender,
                                "Missing target after 'as' in /execute");
                    }
                    final String token = args[i + 1];
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final List<Player> targets = resolve(sender, ctx.resolver(sender, token), token,
                                next.size(), forks);
                        if (targets == null) return false;
                        for (final Player target : targets) {
                            next.add(ctx.as(target));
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
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        final List<Player> targets = resolve(sender, ctx.resolver(sender, token), token,
                                next.size(), forks);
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
                            next.add(ctx.at(target, loc));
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
                    if ("as".equals(CommandSupport.lower(args[i + 1]))) {
                        if (i + 2 >= args.length) {
                            return CommandSupport.error(sender,
                                    "Missing target after 'positioned as'");
                        }
                        final String token = args[i + 2];
                        final List<Ctx> next = new ArrayList<>();
                        for (final Ctx ctx : contexts) {
                            final List<Player> targets = resolve(sender, ctx.resolver(sender, token), token,
                                next.size(), forks);
                            if (targets == null) {
                                return false;
                            }
                            final Location current = currentLocation(ctx);
                            for (final Player target : targets) {
                                final Location targetLoc = target.getLocation();
                                if (targetLoc == null || targetLoc.getWorld() == null) {
                                    continue;
                                }
                                // positioned as copies only the coordinates. "at" changes the world.
                                final World world = current != null ? current.getWorld()
                                        : CommandSupport.inDimension(targetLoc.getWorld(), ctx.dimensionId());
                                final Location placed = new Location(world,
                                        targetLoc.getX(), targetLoc.getY(), targetLoc.getZ(),
                                        current == null ? 0.0f : current.getYaw(),
                                        current == null ? 0.0f : current.getPitch());
                                next.add(ctx.withPosition(placed));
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
                        Location origin = currentLocation(ctx);
                        if (origin == null) {
                            if (relative(xs) || relative(ys) || relative(zs)) {
                                return CommandSupport.error(sender,
                                        "Cannot resolve positioned coordinates without a source position.");
                            }
                            origin = new Location(CommandSupport.world(sender), 0, 0, 0);
                        }
                        try {
                            final Location resolved = resolvePosition(origin, ctx,
                                    ctx.base == null ? 0.0d : ctx.base.getEyeHeight(), xs, ys, zs);
                            // The local coordinate consumed the prior anchor. The new origin is at feet.
                            next.add(new Ctx(ctx.base, resolved, false, ctx.dimension, ctx.stores));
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
                    contexts = requirePositionContexts(sender, contexts, "rotated");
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
                            final List<Player> targets = resolve(sender, ctx.resolver(sender, token), token,
                                next.size(), forks);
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
                                next.add(ctx.withPosition(rotated));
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
                        next.add(ctx.withPosition(rotated));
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
                    contexts = requirePositionContexts(sender, contexts, "facing");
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
                            final List<Player> targets = resolve(sender, ctx.resolver(sender, token), token,
                                next.size(), forks);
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
                                next.add(ctx.withPosition(faced));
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
                            next.add(ctx.withPosition(faced));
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
                    contexts = requirePositionContexts(sender, contexts, "anchored");
                    if (contexts == null) {
                        return false;
                    }
                    final boolean eyes = "eyes".equals(anchor);
                    final List<Ctx> next = new ArrayList<>();
                    for (final Ctx ctx : contexts) {
                        next.add(new Ctx(ctx.base, currentLocation(ctx), eyes, ctx.dimension, ctx.stores));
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
                    final boolean terminal = i == args.length;
                    final List<Ctx> kept = new ArrayList<>();
                    int total = 0;
                    boolean stored = true;
                    for (final Ctx ctx : contexts) {
                        final int affected;
                        try {
                            affected = condition.result(sender, ctx);
                        } catch (ConditionError ex) {
                            return CommandSupport.error(sender, ex.getMessage());
                        }
                        final boolean passed = (affected != NO_MATCH) != negate;
                        final int result = passed ? (negate ? 1 : affected) : 0;
                        if (passed) {
                            kept.add(ctx);
                            total += result;
                        }
                        if (terminal || !passed) {
                            stored &= applyStores(sender, ctx, passed, result);
                        }
                    }
                    if (!stored) return false;
                    if (kept.isEmpty()) {
                        return CommandSupport.error(sender, "Condition failed: "
                                + (negate ? "unless " : "if ") + condition.describe());
                    }
                    if (terminal) {
                        CommandResults.report(total);
                        CommandSupport.send(sender, "Test passed, count: " + total);
                        return true;
                    }
                    contexts = kept;
                    break;
                }
                default:
                    return CommandSupport.error(sender, "Unsupported execute subcommand: "
                            + args[i] + " (supported: " + String.join(", ", KEYWORDS) + ")");
            }
        }
        return CommandSupport.error(sender, "Missing 'run <command>' in /execute");
    }

    // ---------------------------------------------------------------- contexts

    private static List<Ctx> requirePositionContexts(final CommandSender sender,
                                                   final List<Ctx> contexts,
                                                   final String what) {
        if (contexts.getFirst().base == null && contexts.getFirst().location == null) {
            CommandSupport.error(sender, "execute " + what + " requires a player executor"
                    + " or position source; use execute positioned <x y z> " + what + " ...");
            return null;
        }
        return contexts;
    }

    private static Location currentLocation(final Ctx ctx) {
        final Location location = ctx.location != null ? ctx.location
                : ctx.base == null ? null : ctx.base.getLocation();
        if (location == null || ctx.dimension == null) return location;
        final World mapped = CommandSupport.inDimension(location.getWorld(), ctx.dimensionId());
        if (mapped == location.getWorld()) return location;
        final Location copy = location.clone();
        copy.setWorld(mapped);
        return copy;
    }

    // ---------------------------------------------------------------- conditions

    private static CommandItemPredicate.Argument parseItemPredicate(final String[] args, final int index)
            throws ConditionError {
        try {
            return CommandItemPredicate.parse(args, index);
        } catch (final IllegalArgumentException invalid) {
            throw new ConditionError(invalid.getMessage());
        }
    }

    /** 容器槽位（if items block）：container.N 或裸 0..53。 */
    private static int parseContainerSlot(final String token) throws ConditionError {
        final String t = CommandSupport.lower(token);
        if ("container.*".equals(t)) return -1;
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

    private static int[] itemSlots(final String token) throws ConditionError {
        return switch (CommandSupport.lower(token)) {
            case "weapon.*" -> new int[] {-1, 40};
            case "armor.*" -> new int[] {36, 37, 38, 39};
            case "hotbar.*" -> java.util.stream.IntStream.range(0, 9).toArray();
            case "inventory.*" -> java.util.stream.IntStream.range(9, 36).toArray();
            case "container.*" -> java.util.stream.IntStream.range(0, 36).toArray();
            case "enderchest.*" -> java.util.stream.IntStream.range(EnderSlots.FIRST, EnderSlots.LIMIT).toArray();
            default -> {
                final Integer slot = ItemCommand.parseSlot(token);
                if (slot == null) throw new ConditionError("Unknown item slot: " + token
                        + " (expected mainhand/offhand/head/chest/legs/feet/hotbar.N/inventory.N/"
                        + "0..40/weapon.mainhand/weapon.offhand/armor.*/container.0..35/enderchest.0..26)");
                yield new int[]{slot};
            }
        };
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

    /** if data 返回路径命中的标签数；/data get 仍要求恰好一项。 */
    private static int dataPathMatches(final Nbt.CompoundTag root,
                                           final List<Snbt.PathNode> path,
                                           final String pathRaw) throws ConditionError {
        final List<Nbt.Tag> tags;
        try {
            tags = Snbt.get(root, path);
        } catch (final IllegalArgumentException ex) {
            throw new ConditionError("Invalid NBT path: " + ex.getMessage());
        }
        return count(tags.size());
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
                    public int result(final CommandSender src, final Ctx ctx) throws ConditionError {
                        final Location origin = requireLocation(src, ctx, "if block");
                        final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                xs, ys, zs);
                        final BlockStates.Resolved resolved;
                        try {
                            resolved = BlockStates.resolveFilter(blockToken);
                        } catch (BlockStates.BlockStateException ex) {
                            throw new ConditionError(ex.getMessage());
                        }
                        final int dim = ctx.dimensionId();
                        final int x = pos.getBlockX(), y = pos.getBlockY(), z = pos.getBlockZ();
                        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000
                                || y < (dim == 0 ? -64 : 0) || y >= (dim == 0 ? 320 : 256)) {
                            throw new ConditionError("if block: That position is out of this world!");
                        }
                        final int rawState;
                        try {
                            rawState = NativeBridge.worldStateInDimension(dim, x, y, z);
                        } catch (final LinkageError | RuntimeException unavailable) {
                            throw new ConditionError("if block: block data source unavailable");
                        }
                        if (rawState < 0) throw new ConditionError("if block: That position is not loaded");
                        return match(BlockStates.matches(resolved, rawState));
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
                    public int result(final CommandSender src, final Ctx ctx) throws ConditionError {
                        final Location origin = requireLocation(src, ctx, "if blocks");
                        final int[] c = new int[9];
                        for (int k = 0; k < c.length; k += 3) {
                            final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                    coordTokens[k], coordTokens[k + 1], coordTokens[k + 2]);
                            c[k] = pos.getBlockX();
                            c[k + 1] = pos.getBlockY();
                            c[k + 2] = pos.getBlockZ();
                        }
                        final int minX = Math.min(c[0], c[3]);
                        final int minY = Math.min(c[1], c[4]);
                        final int minZ = Math.min(c[2], c[5]);
                        final int maxX = Math.max(c[0], c[3]);
                        final int maxY = Math.max(c[1], c[4]);
                        final int maxZ = Math.max(c[2], c[5]);
                        if ((long) maxX - minX >= 32768 || (long) maxY - minY >= 32768
                                || (long) maxZ - minZ >= 32768) {
                            throw new ConditionError("if blocks: area too large (maximum 32768)");
                        }
                        final int sizeX = maxX - minX + 1;
                        final int sizeY = maxY - minY + 1;
                        final int sizeZ = maxZ - minZ + 1;
                        final long volume = (long) sizeX * sizeY * sizeZ;
                        if (volume > 32768L) {
                            throw new ConditionError("if blocks: area too large (" + volume
                                    + " blocks; maximum 32768)");
                        }
                        final int compared;
                        try {
                            compared = NativeBridge.worldCompareBlocks(ctx.dimensionId(),
                                    minX, minY, minZ, c[6], c[7], c[8], sizeX, sizeY, sizeZ, masked);
                        } catch (final LinkageError | RuntimeException unavailable) {
                            throw new ConditionError("if blocks: block data source unavailable");
                        }
                        if (compared == -2) throw new ConditionError("if blocks: That position is out of this world!");
                        if (compared == -3) throw new ConditionError("if blocks: That position is not loaded");
                        if (compared < NO_MATCH) throw new ConditionError(
                                "if blocks: Container data unavailable or comparison limit exceeded");
                        return compared;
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
                            lo, hi, desc, null, null), p + 5);
                }
                if (!"<".equals(opToken) && !"<=".equals(opToken) && !"=".equals(opToken)
                        && !">=".equals(opToken) && !">".equals(opToken)) {
                    throw new ConditionError("Unsupported score comparison: " + args[p + 3]
                            + " (supported: matches <range>, < <= = >= > <integer>)");
                }
                if (p + 4 >= args.length) {
                    throw new ConditionError("Missing score value after '" + opToken + "'");
                }
                if (p + 5 < args.length && !KEYWORDS.contains(CommandSupport.lower(args[p + 5]))) {
                    final String rhs = args[p + 4], rhsObjective = args[p + 5];
                    final String description = "score " + targetToken + " " + objectiveName
                            + " " + opToken + " " + rhs + " " + rhsObjective;
                    return new ParsedCondition(scoreCondition(targetToken, objectiveName, opToken,
                            0, 0, description, rhs, rhsObjective), p + 6);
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
                        lo, hi, desc, null, null), p + 5);
            }
            case "entity": {
                if (p + 1 >= args.length) {
                    throw new ConditionError("Usage: if|unless entity <targets>");
                }
                final String token = args[p + 1];
                final String desc = "entity " + token;
                return new ParsedCondition(new Condition() {
                    @Override
                    public int result(final CommandSender src, final Ctx ctx)
                            throws ConditionError {
                        final CommandSender resolver = ctx.resolver(src, token);
                        try {
                            return count(EntityQueries.find(resolver, token).size());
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
                if (p + 3 >= args.length) {
                    throw new ConditionError("Usage: if|unless loaded <x> <y> <z>");
                }
                final String xs = args[p + 1];
                final String ys = args[p + 2];
                final String zs = args[p + 3];
                final String desc = "loaded " + xs + " " + ys + " " + zs;
                return new ParsedCondition(new Condition() {
                    @Override
                    public int result(final CommandSender src, final Ctx ctx)
                            throws ConditionError {
                        final Location origin = requireLocation(src, ctx, "if loaded");
                        final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                xs, ys, zs);
                        try {
                            // Loaded is a chunk predicate. A valid sampling height keeps it independent
                            // of the requested Y, even in the Nether and the End.
                            return match(NativeBridge.worldStateInDimension(ctx.dimensionId(),
                                    pos.getBlockX(), 0, pos.getBlockZ()) >= 0);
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
            case "predicate": {
                if (p + 1 >= args.length) throw new ConditionError("Usage: if|unless predicate <name>");
                String id = args[p + 1];
                final java.util.function.Predicate<CommandSender> predicate;
                try {
                    predicate = CommandPredicates.compile(id);
                } catch (IllegalArgumentException | IllegalStateException ex) {
                    throw new ConditionError(ex.getMessage());
                }
                return new ParsedCondition(new Condition() {
                    @Override
                    public int result(CommandSender src, Ctx ctx) throws ConditionError {
                        try {
                            return match(CommandPredicates.evaluate(predicate, ctx.sender(src)));
                        } catch (IllegalArgumentException ex) {
                            throw new ConditionError(ex.getMessage());
                        }
                    }

                    @Override public String describe() { return "predicate " + id; }
                }, p + 2);
            }
            case "function": {
                if (p + 1 >= args.length) {
                    throw new ConditionError("Usage: if|unless function <name>");
                }
                final String fn = args[p + 1];
                final String desc = "function " + fn;
                return new ParsedCondition(new Condition() {
                    @Override
                    public int result(final CommandSender src, final Ctx ctx)
                            throws ConditionError {
                        // 与 run 相同：函数以当前 as 身份 + at/positioned 位置上下文执行。
                        final CommandSender effective = ctx.sender(src);
                        if (!effective.hasPermission("minecraft.command.function")) {
                            throw new ConditionError(CommandSupport.PERMISSION_DENIED);
                        }
                        final CommandFunctions.Result result;
                        try {
                            result = CommandFunctions.callFromCommand(effective, fn);
                        } catch (final IllegalArgumentException | IllegalStateException ex) {
                            throw new ConditionError(ex.getMessage() == null
                                    ? String.valueOf(ex) : ex.getMessage());
                        }
                        // 必须真实 /return 成功：return 0 为真；return fail / 未 return 为假。
                        return match(result.returned() && !result.failed());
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
                        final int slot = parseContainerSlot(slotToken);
                        final var argument = parseItemPredicate(args, p + 6);
                        final String predToken = argument.text();
                        final CommandItemPredicate predicate = argument.filter();
                        final String desc = "items block " + xs + " " + ys + " " + zs + " "
                                + slotToken + " " + predToken;
                        return new ParsedCondition(new Condition() {
                            @Override
                            public int result(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final Location origin = requireLocation(src, ctx,
                                        "if items block");
                                final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                        xs, ys, zs);
                                try {
                                    final var block = ContainerItems.open(ctx.dimensionId(),
                                            pos.getBlockX(), pos.getBlockY(), pos.getBlockZ());
                                    return count(block.matchingCount(predicate, slot));
                                } catch (final IllegalArgumentException error) {
                                    if ("The target block is not a block entity".equals(error.getMessage())) {
                                        return NO_MATCH;
                                    }
                                    throw new ConditionError("if items block: " + error.getMessage());
                                }
                            }

                            @Override
                            public String describe() {
                                return desc;
                            }
                        }, argument.next());
                    }
                    case "entity": {
                        if (p + 4 >= args.length) {
                            throw new ConditionError("Usage: if|unless items entity <targets>"
                                    + " <slot> <item_predicate>");
                        }
                        final String token = args[p + 2];
                        final String slotToken = args[p + 3];
                        final int[] slots = itemSlots(slotToken);
                        final var argument = parseItemPredicate(args, p + 4);
                        final String predToken = argument.text();
                        final CommandItemPredicate predicate = argument.filter();
                        final String desc = "items entity " + token + " " + slotToken + " "
                                + predToken;
                        return new ParsedCondition(new Condition() {
                            @Override
                            public int result(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final CommandSender resolver = ctx.resolver(src, token);
                                final List<Player> found;
                                try {
                                    found = CommandSupport.playerTargets(resolver, token);
                                } catch (IllegalArgumentException ex) {
                                    throw new ConditionError(ex.getMessage());
                                }
                                int matched = 0;
                                for (final Player target : found) {
                                    try {
                                        if (EnderSlots.contains(slots[0])) {
                                            matched += EnderSlots.count(target, slots, predicate);
                                            continue;
                                        }
                                        for (final int slot : slots) {
                                            final var stack = ItemCommand.viewSlot(target, slot);
                                            if (stack != null && predicate.accepts(stack.id())
                                                    && predicate.test(stack.count(), predicate.needsComponents()
                                                            ? ItemCommand.copySlot(target, slot) : null)) {
                                                matched += stack.count();
                                            }
                                        }
                                    } catch (RuntimeException ex) {
                                        throw new ConditionError("if items entity: inventory"
                                                + " unavailable for " + target.getName() + ": "
                                                + ex.getMessage());
                                    }
                                }
                                return count(matched);
                            }

                            @Override
                            public String describe() {
                                return desc;
                            }
                        }, argument.next());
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
                            public int result(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final Location origin = requireLocation(src, ctx,
                                        "if data block");
                                final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                        xs, ys, zs);
                                final String[] berr = new String[1];
                                final Nbt.CompoundTag root = DataCommand.readBlockNbt(ctx.dimensionId(),
                                        pos.getBlockX(), pos.getBlockY(), pos.getBlockZ(), berr);
                                if (root == null) {
                                    if ("The target block is not a block entity"
                                            .equals(berr[0])) {
                                        return NO_MATCH;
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
                            public int result(final CommandSender src, final Ctx ctx)
                                    throws ConditionError {
                                final CommandSender resolver = ctx.resolver(src, token);
                                final Nbt.CompoundTag root;
                                try {
                                    var selected = EntityQueries.single(resolver, token, null);
                                    root = EntityQueries.nbt(selected, path.getFirst().key);
                                } catch (final IllegalArgumentException ex) {
                                    throw new ConditionError(ex.getMessage());
                                }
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
                            public int result(final CommandSender src, final Ctx ctx)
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
                final BiomeSelection selection = BiomeSelection.parse(biomeToken);
                if (selection == null) throw new ConditionError("Unknown biome: " + biomeToken);
                final String desc = "biome " + xs + " " + ys + " " + zs + " " + biomeToken;
                return new ParsedCondition(new Condition() {
                    @Override
                    public int result(final CommandSender src, final Ctx ctx) throws ConditionError {
                        final Location origin = requireLocation(src, ctx, "if biome");
                        final Location pos = resolvePosition(origin, ctx, eyeHeight(ctx),
                                xs, ys, zs);
                        try {
                            final int wire = NativeBridge.worldBiomeWireAt(ctx.dimensionId(),
                                    pos.getBlockX(), pos.getBlockY(), pos.getBlockZ());
                            final String key = wire < 0 ? null : NativeBridge.worldBiomeWireKey(wire);
                            if (key == null) {
                                throw new ConditionError("Biome data source unavailable at "
                                        + pos.getBlockX() + ", " + pos.getBlockY() + ", " + pos.getBlockZ());
                            }
                            return match(selection.members().contains(key));
                        } catch (final LinkageError | RuntimeException ex) {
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
                final String normalized = normalizeDimension(token);
                if (normalized == null) throw new ConditionError("Unknown dimension: " + token);
                final String desc = "dimension " + token;
                return new ParsedCondition(new Condition() {
                    @Override
                    public int result(final CommandSender src, final Ctx ctx) {
                        final int dim = ctx.dimensionId();
                        final String actual = dim == 1 ? "minecraft:the_nether"
                                : dim == 2 ? "minecraft:the_end" : "minecraft:overworld";
                        return match(normalized.equals(actual));
                    }

                    @Override
                    public String describe() {
                        return desc;
                    }
                }, p + 2);
            }
            default:
                throw new ConditionError("Unsupported execute condition: " + args[p]
                        + " (supported: block, blocks, score, entity, biome, dimension, loaded, function, predicate, items, data)");
        }
    }

    private static Condition scoreCondition(final String targetToken, final String objectiveName,
                                            final String compareOp, final int lo, final int hi,
                                            final String desc, final String rhs,
                                            final String rhsObjective) {
        return new Condition() {
            @Override
            public int result(final CommandSender src, final Ctx ctx) throws ConditionError {
                final Server server = CommandSupport.server(src);
                if (server == null || server.getScoreboardManager() == null) {
                    throw new ConditionError("Scoreboard is unavailable.");
                }
                final Scoreboard board = server.getScoreboardManager().getMainScoreboard();
                if (board == null) {
                    throw new ConditionError("Main scoreboard is unavailable.");
                }
                final CommandSender resolver = ctx.sender(src);
                final Integer value = readScore(board, resolver, targetToken, objectiveName);
                final Integer other = rhs == null ? Integer.valueOf(lo)
                        : readScore(board, resolver, rhs, rhsObjective);
                if (value == null || other == null) return NO_MATCH;
                return match(switch (compareOp) {
                    case "matches" -> value >= lo && value <= hi;
                    case "<" -> value < other;
                    case "<=" -> value <= other;
                    case "=" -> value.intValue() == other.intValue();
                    case ">=" -> value >= other;
                    case ">" -> value > other;
                    default -> throw new ConditionError("Unsupported score comparison: " + compareOp);
                });
            }

            @Override
            public String describe() {
                return desc;
            }
        };
    }

    private static Integer readScore(final Scoreboard board, final CommandSender resolver,
                                     final String token, final String objectiveName)
            throws ConditionError {
        final Objective objective = board.getObjective(objectiveName);
        if (objective == null) {
            throw new ConditionError("Unknown scoreboard objective: " + objectiveName);
        }
        try {
            final var targets = ScoreHolders.resolve(resolver, board, token);
            if (targets.isEmpty()) return null;
            if (targets.size() != 1) throw new ConditionError("Only one score holder is allowed");
            final Score score = ScoreHolders.existing(objective, targets.getFirst());
            return score == null ? null : score.getScore();
        } catch (final IllegalArgumentException invalid) {
            throw new ConditionError(invalid.getMessage());
        }
    }

    static int[] parseScoreRange(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        final int dots = raw.indexOf("..");
        if (dots < 0) {
            final Integer single = CommandSupport.parseInt(raw);
            return single == null ? null : new int[] {single.intValue(), single.intValue()};
        }
        if (raw.length() == 2) return null;
        final Integer lo = dots == 0 ? Integer.valueOf(Integer.MIN_VALUE)
                : CommandSupport.parseInt(raw.substring(0, dots));
        final Integer hi = dots + 2 == raw.length() ? Integer.valueOf(Integer.MAX_VALUE)
                : CommandSupport.parseInt(raw.substring(dots + 2));
        return lo == null || hi == null || lo > hi ? null : new int[] {lo, hi};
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
            final double upX = -Math.sin(yaw) * Math.sin(pitch);
            final double upY = Math.cos(pitch);
            final double upZ = Math.cos(yaw) * Math.sin(pitch);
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

    static boolean anchoredEyes(final Player source) {
        return source instanceof Cursor cursor && cursor.context().anchoredEyes;
    }

    static boolean relative(final String token) {
        return token.startsWith("~") || token.startsWith("^");
    }

    /** Resolve a command argument relative to the execution cursor, not to every selected target. */
    static Location commandPosition(final Player source, final Location origin, final String[] args, final int offset) {
        if (origin == null) {
            for (int i = offset; i < offset + 3; ++i) {
                if (relative(args[i])) {
                    throw new IllegalArgumentException("Relative coordinates require a position source.");
                }
            }
        }
        final Ctx ctx = new Ctx(source, origin, anchoredEyes(source), null, List.of());
        try {
            return resolvePosition(origin == null ? new Location(null, 0, 0, 0) : origin, ctx,
                    ctx.anchoredEyes ? eyeHeight(ctx) : 0, args[offset], args[offset + 1], args[offset + 2]);
        } catch (ConditionError bad) {
            throw new IllegalArgumentException(bad.getMessage());
        }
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
    static float[] lookAngles(final Location origin, final double eyeOffset,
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

    private static final class ForkBudget {
        int limit = -1;

        boolean permits(final CommandSender sender, final int produced, final int requested) {
            if (limit < 0 && produced == 0 && requested <= 1) return true;
            if (limit < 0) limit = CommandSupport.commandLimit(sender, "max_command_forks", 65_536);
            return CommandResults.reserveForks(requested, limit) && requested <= limit - produced;
        }
    }

    private static List<Player> resolve(final CommandSender reporter, final CommandSender resolver,
                                        final String token, final int produced, final ForkBudget forks) {
        try {
            final List<Player> targets = CommandSupport.playerTargets(resolver, token);
            if (!forks.permits(reporter, produced, targets.size())) {
                CommandSupport.error(reporter, "Command fork limit (" + forks.limit + ") exceeded");
                return null;
            }
            return targets;
        } catch (IllegalArgumentException ex) {
            CommandSupport.error(reporter, ex.getMessage());
            return null;
        }
    }

    private static boolean dispatchAll(final CommandSender sender, final List<Ctx> contexts,
                                       final String commandLine) {
        boolean succeeded = false;
        boolean stored = true;
        int total = 0;
        for (final Ctx ctx : contexts) {
            final CommandSender effective = ctx.sender(sender);
            boolean ok = false;
            try {
                ok = dispatchNested(effective, commandLine);
                ok &= CommandResults.lastSuccess();
            } catch (final RuntimeException ex) {
                CommandSupport.error(sender, "Command failed: " + ex.getMessage());
                ok = false;
            }
            final int result = ok ? CommandResults.lastOrDefault(true) : 0;
            succeeded |= ok;
            total += result;
            stored &= applyStores(sender, ctx, ok, result);
            if (contexts.size() > 1 && CommandResults.forksExhausted()) {
                CommandResults.report(0);
                return false;
            }
        }
        CommandResults.report(stored ? total : 0);
        return succeeded && stored;
    }

    // Keep admission, adapter identity checks, and the help message in one registry.
    // Never bypass a plugin override or a built-in command's permission check.
    private static final Map<String, Class<? extends BuiltinCommand>> DIMENSION_COMMANDS;
    private static final String DIMENSION_HELP;
    static {
        final Map<String, Class<? extends BuiltinCommand>> commands = new LinkedHashMap<>();
        commands.put("tp", TeleportCommand.class);
        commands.put("teleport", TeleportCommand.class);
        commands.put("locate", LocateCommand.class);
        commands.put("fillbiome", FillBiomeCommand.class);
        commands.put("spawnpoint", SpawnPointCommand.class);
        commands.put("setblock", SetBlockCommand.class);
        commands.put("fill", FillCommand.class);
        commands.put("clone", CloneCommand.class);
        commands.put("data", DataCommand.class);
        commands.put("item", ItemCommand.class);
        commands.put("loot", LootCommand.class);
        commands.put("place", PlaceCommand.class);
        commands.put("summon", SummonCommand.class);
        commands.put("spreadplayers", SpreadPlayersCommand.class);
        commands.put("execute", ExecuteCommand.class);
        commands.put("function", FunctionCommand.class);
        commands.put("return", ReturnCommand.class);
        commands.put("scoreboard", ScoreboardCommand.class);
        commands.put("tag", TagCommand.class);
        commands.put("team", TeamCommand.class);
        commands.put("random", RandomCommand.class);
        commands.put("say", SayCommand.class);
        commands.put("ride", RideCommand.class);
        commands.put("forceload", ForceloadCommand.class);
        commands.put("particle", ParticleCommand.class);
        commands.put("playsound", PlaysoundCommand.class);
        commands.put("stopsound", StopsoundCommand.class);
        commands.put("effect", EffectCommand.class);
        DIMENSION_HELP = String.join(", ", commands.keySet());
        DIMENSION_COMMANDS = Map.copyOf(commands);
    }

    /**
     * Shared by execute run, function lines and return run. An explicit dimension must
     * survive every nested dispatch, including macros and function conditions. Keep the
     * ordinary registry path for senders without a dimension override.
     */
    public static boolean dispatchNested(final CommandSender sender, final String commandLine) {
        if (!(sender instanceof Cursor cursor)) return CommandRegistry.dispatch(sender, commandLine);
        final Ctx ctx = cursor.context();
        if (ctx.dimension == null) return CommandRegistry.dispatch(sender, commandLine);
        String line = commandLine.strip();
        if (line.startsWith("/")) line = line.substring(1);
        int split = 0;
        while (split < line.length() && !Character.isWhitespace(line.charAt(split))) ++split;
        final String label = CommandSupport.lower(line.substring(0, split));
        final String name = label.startsWith("minecraft:") ? label.substring(10) : label;
        if (ctx.dimensionId() == 0 && !DIMENSION_COMMANDS.containsKey(name)) {
            return CommandRegistry.dispatch(sender, commandLine);
        }
        boolean handled = false;
        CommandResults.begin();
        try {
            handled = dispatchInDimension(sender, ctx, label, name, line, split);
            return handled;
        } finally {
            CommandResults.end(handled);
        }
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
        String bx, by, bz;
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

    private record ParsedStore(StoreSpec spec, int next) {}

    private static ParsedStore parseStore(final String[] args, int idx) {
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
                spec.bx = args[idx++];
                spec.by = args[idx++];
                spec.bz = args[idx++];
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
        return new ParsedStore(spec, idx);
    }

    @FunctionalInterface
    private interface StoreWriter {
        String write(int value);
    }

    private record BoundStore(boolean success, StoreWriter writer) {}

    /** Resolve selectors, coordinates and the dimension at store declaration, before later forks. */
    private static BoundStore bindStore(final CommandSender sender, final Ctx ctx,
                                        final StoreSpec spec) throws ConditionError {
        final StoreWriter writer = switch (spec.kind) {
            case "score" -> {
                final CommandSender resolver = ctx.sender(sender);
                final var server = CommandSupport.server(resolver);
                if (server == null || server.getScoreboardManager() == null) {
                    throw new ConditionError("Scoreboard is unavailable.");
                }
                final Scoreboard board = server.getScoreboardManager().getMainScoreboard();
                if (board == null) throw new ConditionError("Main scoreboard is unavailable.");
                final Objective objective = board.getObjective(spec.objective);
                if (objective == null) throw new ConditionError("Unknown scoreboard objective: " + spec.objective);
                if (!objective.isModifiable()) throw new ConditionError("Cannot modify a read-only scoreboard objective: "
                        + spec.objective);
                final List<String> holders;
                try {
                    holders = ScoreHolders.resolve(resolver, board, spec.targets);
                } catch (IllegalArgumentException invalid) {
                    throw new ConditionError(invalid.getMessage());
                }
                if (holders.isEmpty()) throw new ConditionError("No player was found matching " + spec.targets);
                yield value -> {
                    if (board.getObjective(spec.objective) != objective) {
                        return "Scoreboard objective changed during execution: " + spec.objective;
                    }
                    for (String holder : holders) objective.getScore(holder).setScore(value);
                    return null;
                };
            }
            case "bossbar" -> value -> BossBarCommand.storeBossBar(spec.targets,
                    spec.bossbarMax, value);
            case "storage" -> {
                final String id = CommandStorage.normalizeId(spec.targets);
                yield value -> {
                    final Nbt.Tag tag = storageNumericTag(spec.type, value, spec.scale);
                    try {
                        DataCommand.setAt(CommandStorage.open(id), spec.pathNodes, tag, spec.pathRaw);
                        CommandStorage.save(id);
                    } catch (final RuntimeException ex) {
                        CommandStorage.reload(id);
                        throw ex;
                    }
                    return null;
                };
            }
            case "block" -> {
                final List<Snbt.PathNode> path = spec.pathNodes;
                if (path.size() != 3 || !"Items".equals(path.get(0).key)
                        || path.get(1).key != null
                        || !("count".equals(path.get(2).key) || "Slot".equals(path.get(2).key))) {
                    throw new ConditionError("store block requires Items[index].count or Items[index].Slot");
                }
                if ("float".equals(spec.type) || "double".equals(spec.type)) {
                    throw new ConditionError("store block Items requires an integral type");
                }
                final int dimension = ctx.dimensionId();
                final Location pos = resolveBlockTarget(ctx, spec.bx, spec.by, spec.bz);
                final int x = pos.getBlockX(), y = pos.getBlockY(), z = pos.getBlockZ();
                yield value -> {
                    final Nbt.Tag tag = storageNumericTag(spec.type, value, spec.scale);
                    final ContainerItems block = ContainerItems.open(dimension, x, y, z);
                    DataCommand.setAt(block.root, path, tag, spec.pathRaw);
                    block.commitNbt();
                    return null;
                };
            }
            case "entity" -> {
                final List<Player> targets = CommandSupport.playerTargets(ctx.sender(sender), spec.targets);
                if (targets.isEmpty()) throw new ConditionError("No entity was found: " + spec.targets);
                if (targets.size() != 1) throw new ConditionError("Only one entity is allowed");
                throw new ConditionError("Unable to modify player data");
            }
            default -> throw new ConditionError("Unknown store target: " + spec.kind);
        };
        return new BoundStore(spec.success, writer);
    }

    static Location containerPosition(final CommandSender sender, final String[] args, final int index) {
        final Ctx source = initialContext(sender);
        final int dimension = source.dimensionId();
        if (dimension < 0 || dimension > 2) throw new IllegalArgumentException("Unknown command dimension");
        final Ctx ctx = new Ctx(source.base, source.location, source.anchoredEyes,
                dimensionName(dimension), List.of());
        try {
            return resolveBlockTarget(ctx, args[index], args[index + 1], args[index + 2]);
        } catch (final ConditionError ex) {
            throw new IllegalArgumentException(ex.getMessage());
        }
    }

    private static Location resolveBlockTarget(final Ctx ctx, final String bx,
                                                final String by, final String bz)
            throws ConditionError {
        final Location origin = currentLocation(ctx);
        for (final String token : List.of(bx, by, bz)) {
            if (relative(token)) {
                if (origin == null) throw new ConditionError("Block coordinates require a position source");
            } else if (CommandSupport.parseInt(token) == null) {
                throw new ConditionError("Invalid coordinate: " + token);
            }
        }
        final Location pos = resolvePosition(origin != null ? origin : new Location(null, 0, 0, 0),
                ctx, eyeHeight(ctx), bx, by, bz);
        if (!inBuildArea(pos, ctx.dimensionId())) {
            throw new ConditionError("That position is out of this world!");
        }
        return pos;
    }

    /** A Vec3 destination centers only absolute integer X/Z. Relative and local offsets stay exact. */
    static Location dropPosition(final CommandSender sender, final String[] args, final int index) {
        final Ctx ctx = initialContext(sender);
        final int dimension = ctx.dimensionId();
        if (dimension < 0 || dimension > 2) throw new IllegalArgumentException("Unknown command dimension");
        final Location pos = commandPosition(CommandSupport.senderPlayer(sender), currentLocation(ctx), args, index);
        pos.add(CommandSupport.parseInt(args[index]) == null ? 0 : 0.5d, 0,
                CommandSupport.parseInt(args[index + 2]) == null ? 0 : 0.5d);
        if (!inBuildArea(pos, dimension)) throw new IllegalArgumentException("That position is out of this world!");
        return pos;
    }

    private static boolean inBuildArea(final Location pos, final int dimension) {
        // Comparisons also reject NaN and infinities produced by adding a very large offset.
        return pos.getX() >= -30_000_000 && pos.getX() < 30_000_000
                && pos.getZ() >= -30_000_000 && pos.getZ() < 30_000_000
                && pos.getY() >= (dimension == 0 ? -64 : 0) && pos.getY() < (dimension == 0 ? 320 : 256);
    }

    private static boolean applyStores(final CommandSender sender, final Ctx ctx,
                                       final boolean success, final int result) {
        boolean ok = true;
        for (final BoundStore store : ctx.stores) {
            try {
                final String error = store.writer.write(!success ? 0 : store.success ? 1 : result);
                if (error != null) {
                    CommandSupport.error(sender, error);
                    ok = false;
                }
            } catch (final RuntimeException ex) {
                CommandSupport.error(sender, ex.getMessage());
                ok = false;
            }
        }
        return ok;
    }

    /**
     * store storage 数值转换：value 为整数；byte/short/int/long 取 floor(value * scale)
     * 并做范围校验（越界明确报错，不静默回绕）；float/double 存 (float)/(double)(value*scale)。
     */
    private static Nbt.Tag storageNumericTag(final String type, final int value,
                                             final double scale) {
        final double scaled = (double) value * scale;
        if (!Double.isFinite(scaled) || ("float".equals(type) && !Float.isFinite((float) scaled))
                || ("long".equals(type) && (scaled < -0x1p63 || scaled >= 0x1p63))) {
            throw new IllegalArgumentException("Scaled value " + scaled
                    + " is out of range for type " + type);
        }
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

    /** World-changing commands must explicitly support the selected native dimension. */
    private static boolean dispatchInDimension(final CommandSender sender, final Ctx ctx,
                                               final String label, final String cmd,
                                               final String line, final int split) {
        final Class<? extends BuiltinCommand> expected = DIMENSION_COMMANDS.get(cmd);
        if (expected == null) {
            return CommandSupport.error(sender, "/execute in " + ctx.dimension
                    + " supports only " + DIMENSION_HELP + " in this runtime");
        }
        if (!(CommandRegistry.commandMap().getCommand(label) instanceof BuiltinCommandAdapter adapter)
                || !expected.isInstance(adapter.builtin())) {
            return CommandSupport.error(sender, "Dimension command unavailable: " + cmd);
        }
        if (!sender.hasPermission(adapter.builtin().permission())) {
            return CommandSupport.error(sender, CommandSupport.PERMISSION_DENIED);
        }
        final String[] args = split == line.length()
                ? new String[0] : line.substring(split).stripLeading().split("\\s+");
        final int dimension = ctx.dimensionId();
        final BuiltinCommand command = adapter.builtin();
        if (command instanceof BlockEditCommand edit) return edit.executeInDimension(sender, args, dimension);
        if (command instanceof TeleportCommand tp) return tp.executeInDimension(sender, args, dimension);
        if (command instanceof LocateCommand) return LocateCommand.executeInDimension(sender, args, dimension);
        if (command instanceof FillBiomeCommand) return FillBiomeCommand.executeInDimension(sender, args, dimension);
        if (command instanceof SpawnPointCommand) return SpawnPointCommand.executeInDimension(sender, args, dimension);
        return command.execute(sender, cmd, args);
    }

    /**
     * Snapshot the execution origin once for the whole nested dispatch, including function lines.
     * A cursor never inherits stores: only the declaring branch writes its final result.
     * Flatten prior cursors but retain the original reply-capturing sender and its permissions.
     */
    private static CommandSender positionedSender(final CommandSender original, final Ctx ctx) {
        final Player base = ctx.base;
        final CommandSender delegate = base != null ? base
                : original instanceof Cursor prior ? prior.delegate() : original;
        final Location location = currentLocation(ctx);
        final Ctx nested = new Ctx(base, location, ctx.anchoredEyes, ctx.dimension, List.of());
        final InvocationHandler handler = (proxy, method, methodArgs) -> {
            final String name = method.getName();
            if (method.getDeclaringClass() == Cursor.class) {
                return switch (name) {
                    case "context" -> nested;
                    case "delegate" -> delegate;
                    default -> throw new UnsupportedOperationException(name);
                };
            }
            if (method.getDeclaringClass() == Object.class) {
                switch (name) {
                    case "equals":
                        return Boolean.valueOf(proxy == (methodArgs == null ? null : methodArgs[0]));
                    case "hashCode":
                        return Integer.valueOf(System.identityHashCode(proxy));
                    case "toString":
                        if (base == null || location == null) return "ExecuteContext(" + delegate.getName() + ")";
                        return "ExecuteContext(" + base.getName() + " @ "
                                + location.getBlockX() + "," + location.getBlockY() + ","
                                + location.getBlockZ() + " yaw=" + location.getYaw()
                                + " pitch=" + location.getPitch() + ")";
                    default:
                        break;
                }
            }
            final boolean noArgs = methodArgs == null || methodArgs.length == 0;
            if (base != null && location != null && !noArgs && methodArgs.length == 1
                    && "getLocation".equals(name)) {
                if (methodArgs[0] == null) return null;
                final Location target = (Location) methodArgs[0];
                target.setWorld(location.getWorld());
                target.setX(location.getX());
                target.setY(location.getY());
                target.setZ(location.getZ());
                target.setYaw(location.getYaw());
                target.setPitch(location.getPitch());
                return target;
            }
            if (base != null && location != null && noArgs) {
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
                return method.invoke(delegate, methodArgs);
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
        final Class<?> type = base != null ? Player.class
                : delegate instanceof org.bukkit.command.ConsoleCommandSender
                        ? org.bukkit.command.ConsoleCommandSender.class : CommandSender.class;
        return (CommandSender) Proxy.newProxyInstance(ExecuteCommand.class.getClassLoader(),
                new Class<?>[] {type, Cursor.class}, handler);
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
        if ("on".equals(previous)) return List.of("vehicle", "passengers");
        if ("store".equals(previous)) return List.of("result", "success");
        if ("result".equals(previous) || "success".equals(previous)) {
            return List.of("score", "storage", "block", "bossbar");
        }
        if ("in".equals(previous) || "dimension".equals(previous)) {
            return List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end");
        }
        if ("align".equals(previous)) return List.of("x", "y", "z", "xy", "xz", "yz", "xyz");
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
                    "loaded", "function", "predicate", "data", "items");
        }
        if ("data".equals(previous)) {
            return List.of("block", "entity", "storage");
        }
        if ("items".equals(previous)) {
            return List.of("block", "entity");
        }
        if ("predicate".equals(previous)) return CommandPredicates.ids();
        if ("function".equals(previous)) {
            return CommandFunctions.listDatapackFunctions(args[args.length - 1]);
        }
        final String first = CommandSupport.lower(args[0]);
        if (!"run".equals(first) && args.length >= 2 && !"positioned".equals(previous)) {
            return KEYWORDS;
        }
        return List.of();
    }
}
