package com.mcchajian.rt.mod;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;

import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.entity.Player;

import com.mcchajian.rt.command.CommandRegistry;
import com.mcchajian.rt.mixin.RealShadowRuntime;

/**
 * <b>重型模组真实内容/命令桥</b>（round3，strict 真实语义）。
 *
 * <h2>做什么</h2>
 * <ol>
 *   <li><b>真实派发 Fabric {@code CommandRegistrationCallback.EVENT}</b>：真实 Fabric API 的
 *       {@code CommandRegistrationCallback} 是纯 Java 接口 + {@code ArrayBackedEvent}（lambda 数组
 *       事件，无 ASM/Mixin 依赖）。全部 19 根重型模组的命令注册都走它，而此前加载器从未派发 →
 *       所有模组命令从未进入进程命令表。本类在全部模组入口点执行完后创建真实 Brigadier
 *       {@code CommandDispatcher<CommandSourceStack>}，调用事件 invoker 的
 *       {@code (dispatcher, buildContext, CommandSelection)} 方法。</li>
 *   <li><b>把 Brigadier 命令树接入进程命令表</b>：遍历 dispatcher 根的子节点，为每个带
 *       {@code executes} 的 literal 注册 {@link ModBrigadierCommand}（继承
 *       {@code org.bukkit.command.Command}）到 {@code SimpleCommandMap}；协议层
 *       {@code NetworkCommandTree}（0x10 命令树）与 {@code CommandBridge}（/命令执行）读同一张表，
 *       因此模组命令真实进入命令树并可被执行。</li>
 *   <li><b>真实执行</b>：{@code ModBrigadierCommand.execute} 构造
 *       {@code CommandSourceStack}（{@code RealShadowRuntime.newCommandSourceStack} 绑定 Bukkit
 *       sender + 玩家坐标），调 {@code dispatcher.execute(line, source)}；模组命令里的
 *       {@code source.sendSuccess(Supplier, boolean)} / {@code sendFailure(Component)} 经
 *       {@code RealShadowRuntime} 真实转成 {@code CommandSender.sendMessage}（协议 0x77
 *       system_chat 回执）；{@code requires(PermissionCheck)} 经真实权限桥判定
 *       （{@code Commands.LEVEL_*} 播种 + {@code PermissionProviderCheck implements Predicate}）。</li>
 *   <li><b>{@code /mod-content [kind]}</b>：真实列举 Java 注册表里由模组 {@code Registry.register}
 *       登记的条目，并逐条给出世界层边界（C++ 方块/物品/实体表是原版静态表，不动态扩展）。</li>
 * </ol>
 *
 * <h2>诚实边界</h2>
 * <ul>
 *   <li>命令处理器若需要真实 {@code ServerLevel}/{@code MinecraftServer}（如 graveyard 的
 *       {@code /chronicle reset} → {@code ChronicleState.get(server)}、streams 的方块读写），
 *       本运行时没有这些对象：{@code getServer()} 返回 null，处理器会在 null 上失败，本类把它
 *       转成明确的 {@code Command failed: ...} 回执（不伪造成功）。</li>
 *   <li>{@code /mod-content} 列出的是 Java 注册表真实数据；模组方块/物品/实体**不在** C++ 世界表，
 *       不能放置/给予/生成（命令层的三态识别由 command 层另行接入，见 round3 文档）。</li>
 * </ul>
 */
public final class ModContentBridge {

    private static final String PREFIX = "[mod] ";
    private static final String CMD_CALLBACK =
            "net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback";
    private static final String CMD_SELECTION = "net.minecraft.class_2170$class_5364";
    private static final String COMMANDS_CLASS = "net.minecraft.class_2170";

    /** 已派发的 dispatcher（按命名空间 loader 去重；命令执行时按 label 查找）。 */
    private static final Map<String, Object> SOURCES = new LinkedHashMap<String, Object>();
    private static final Map<String, CommandDispatcher<?>> DISPATCHERS_BY_LABEL =
            new LinkedHashMap<String, CommandDispatcher<?>>();
    private static final List<String> MOD_COMMAND_LABELS = new ArrayList<String>();
    private static volatile boolean fired;
    private static volatile String lastStatus = "not-fired";

    private ModContentBridge() {
    }

    /** 诊断：桥状态（未派发 / fired / failed:...）。 */
    public static String status() {
        return lastStatus;
    }

    /**
     * 模组入口点执行前补种静态真实表（幂等；由 {@link ModLoader#initializeAll()} 在阶段 A 之前调用）。
     * 目前只有 DispenserBlock.DISPENSER_REGISTRY（field_10919，Map）—— 生成器未播种；fish 的
     * initCommon 在模组入口点内立刻读它并用 registerBehavior 写入。放在 ModContentBridge 的
     * onModsInitialized 里太晚（那时 fish 入口点已失败）。
     */
    public static synchronized void preInitSeeds() {
        if (preSeedsDone) {
            return;
        }
        final Map<ShadowNamespace.Kind, ModClassLoader> loaders = ModLoader.sharedLoaders();
        ModClassLoader primary = loaders.get(ShadowNamespace.Kind.INTERMEDIARY);
        if (primary == null) {
            primary = loaders.get(ShadowNamespace.Kind.NAMED);
        }
        if (primary == null && !loaders.isEmpty()) {
            primary = loaders.values().iterator().next();
        }
        if (primary == null) {
            return;
        }
        preSeedsDone = true;
        try {
            final Class<?> disp = Class.forName("net.minecraft.class_2315", true, primary);
            final Field dispField = disp.getField("field_10919");
            Object table = dispField.get(null);
            if (table == null) {
                table = new LinkedHashMap<Object, Object>();
                dispField.set(null, table);
                System.out.println(PREFIX + "pre-init seed field=DispenserBlock.DISPENSER_REGISTRY");
            }
            try {
                for (Method m : disp.getMethods()) {
                    if (m.getName().equals("setField_10919") && m.getParameterCount() == 1) {
                        m.invoke(null, table);
                        break;
                    }
                }
            } catch (Throwable ignored) {
                // slot mirror optional
            }
            if (table != null) {
                RealShadowRuntime.dispenserRegistryInit(table, null, null);
            }
        } catch (Throwable t) {
            System.out.println(PREFIX + "pre-init seed failed: " + t);
        }
    }

    private static volatile boolean preSeedsDone;

    /** 已注册的模组命令 label（证据/探针日志用）。 */
    public static List<String> modCommandLabels() {
        return new ArrayList<String>(MOD_COMMAND_LABELS);
    }

    /**
     * 由 {@link ModLoader#initializeAll()} 在全部模组入口点执行完后调用（幂等）。
     * 选择 primary（intermediary）共享 loader：真实 Fabric API 模块类在它加载的 jar 里。
     */
    public static synchronized void onModsInitialized() {
        if (fired) {
            return;
        }
        final Map<ShadowNamespace.Kind, ModClassLoader> loaders = ModLoader.sharedLoaders();
        ModClassLoader primary = loaders.get(ShadowNamespace.Kind.INTERMEDIARY);
        if (primary == null) {
            primary = loaders.get(ShadowNamespace.Kind.NAMED);
        }
        if (primary == null && !loaders.isEmpty()) {
            primary = loaders.values().iterator().next();
        }
        if (primary == null) {
            lastStatus = "no-loader";
            return;
        }
        fired = true;
        try {
            // 播种 Commands.LEVEL_*（PermissionCheck）：真实命令的 requires(...) 依赖它们；
            // 之前它们是 null → 任何带 requires 的命令在注册/解析时会 NPE/失败。
            final Class<?> commandsCls = Class.forName(COMMANDS_CLASS, false, primary);
            final String[] levelFields = {
                "field_31837", "field_31838", "field_31839", "field_31840", "field_31841"
            };
            final String[] levelNames = {
                "commands/all", "commands/moderator", "commands/gamemaster",
                "commands/admin", "commands/owner"
            };
            int seeded = 0;
            int seededObjects = 0;
            for (int i = 0; i < levelFields.length; i++) {
                try {
                    final Field f = commandsCls.getField(levelFields[i]);
                    if (f.get(null) != null) {
                        seededObjects++;
                        continue;
                    }
                    final Object check = RealShadowRuntime.newPermissionLevelCheck(levelNames[i]);
                    try {
                        f.set(null, check);
                    } catch (Throwable ignored) {
                        // plain field not writable: try setter
                        try {
                            commandsCls.getMethod("setField_" + levelFields[i].substring(6),
                                    f.getType()).invoke(null, check);
                        } catch (Throwable ignored2) {
                            continue;
                        }
                    }
                    seeded++;
                } catch (Throwable t) {
                    System.out.println(PREFIX + "command-bridge level-seed " + levelFields[i]
                            + " failed: " + t);
                }
            }
            // 同时补 Setter 槽（生成类 getField_ 读 ShadowMemory 槽；模组/生成类其它路径可能读槽）
            for (int i = 0; i < levelFields.length; i++) {
                try {
                    final Object v = commandsCls.getField(levelFields[i]).get(null);
                    if (v == null) {
                        continue;
                    }
                    final String setter = "setField_" + levelFields[i].substring(6);
                    for (Method m : commandsCls.getMethods()) {
                        if (m.getName().equals(setter) && m.getParameterCount() == 1) {
                            m.invoke(null, v);
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                    // best-effort mirror
                }
            }

            // 播种 Permissions.*（class_12099）：命令的 requires(...) 用 Permissions.COMMANDS_*
            // （真实 Permission 对象，class_12088，comp_4942=Identifier("minecraft","commands/...")）；
            // 未播种时它们是 null → Brigadier canUse 的 hasPermission(null) 为 false → 整个命令根
            // 不可见（"Unknown command"）。
            int permSeeded = 0;
            try {
                final Class<?> permsCls = Class.forName("net.minecraft.class_12099", false, primary);
                final String[][] permFields = {
                    {"field_63209", "commands/moderator"},
                    {"field_63210", "commands/gamemaster"},
                    {"field_63211", "commands/admin"},
                    {"field_63212", "commands/owner"},
                    {"field_63213", "commands/entity_selectors"},
                };
                for (String[] pair : permFields) {
                    try {
                        final Field f = permsCls.getField(pair[0]);
                        Object val = f.get(null);
                        if (val == null) {
                            val = RealShadowRuntime.newPermission(pair[1]);
                            f.set(null, val);
                            try {
                                for (Method m : permsCls.getMethods()) {
                                    if (m.getName().equals("setField_" + pair[0].substring(6))
                                            && m.getParameterCount() == 1) {
                                        m.invoke(null, val);
                                        break;
                                    }
                                }
                            } catch (Throwable ignored) {
                                // slot mirror optional
                            }
                            permSeeded++;
                        }
                    } catch (Throwable t) {
                        System.out.println(PREFIX + "command-bridge perm-seed " + pair[0]
                                + " failed: " + t);
                    }
                }
            } catch (Throwable t) {
                System.out.println(PREFIX + "command-bridge perms class missing: " + t);
            }
            System.out.println(PREFIX + "command-bridge seeded policies levels=" + seeded
                    + " permissions=" + permSeeded);

            final Class<?> cb = Class.forName(CMD_CALLBACK, true, primary);
            final Field eventField = cb.getField("EVENT");
            final Object event = eventField.get(null);
            if (event == null) {
                lastStatus = "failed:event-null";
                System.out.println(PREFIX + "command-bridge status=failed event=null callback="
                        + CMD_CALLBACK);
                return;
            }
            final Object invoker = event.getClass().getMethod("invoker").invoke(event);
            if (invoker == null) {
                lastStatus = "failed:invoker-null";
                System.out.println(PREFIX + "command-bridge status=failed invoker=null");
                return;
            }
            // CommandSelection：枚举序 ALL=0, DEDICATED=1, INTEGRATED=2（映射 tiny）
            Object selection = null;
            try {
                final Class<?> selCls = Class.forName(CMD_SELECTION, true, primary);
                final Object[] values = (Object[]) selCls.getMethod("values").invoke(null);
                if (values.length > 1) {
                    selection = values[1];
                } else if (values.length > 0) {
                    selection = values[0];
                }
            } catch (Throwable ignored) {
                // null selection: handlers that ignore it still work
            }
            final CommandDispatcher<Object> dispatcher = new CommandDispatcher<Object>();
            Method register = null;
            for (Method m : invoker.getClass().getMethods()) {
                if (m.getDeclaringClass() == Object.class) {
                    continue;
                }
                if (m.getParameterCount() == 3) {
                    register = m;
                    break;
                }
            }
            if (register == null) {
                lastStatus = "failed:no-invoker-method";
                System.out.println(PREFIX + "command-bridge status=failed invoker-method-missing invoker="
                        + invoker.getClass().getName());
                return;
            }
            register.setAccessible(true);
            register.invoke(invoker, dispatcher, null, selection);

            // 收集并注册 Brigadier 命令到进程命令表（SimpleCommandMap）
            final SimpleCommandMap map = CommandRegistry.commandMap();
            int registered = 0;
            final List<String> labels = new ArrayList<String>();
            for (CommandNode<Object> node : dispatcher.getRoot().getChildren()) {
                if ("help".equals(node.getName())) {
                    continue; // 原版 /help 已有执行器；模组重定义 help 不覆盖
                }
                if (!isInvocable(node)) {
                    continue;
                }
                final String label = node.getName();
                final ModBrigadierCommand cmd = new ModBrigadierCommand(node, dispatcher);
                try {
                    map.register("mod", cmd);
                    registered++;
                    labels.add(label);
                    DISPATCHERS_BY_LABEL.put(label, dispatcher);
                    SOURCES.put(label, dispatcher);
                    if (!MOD_COMMAND_LABELS.contains(label)) {
                        MOD_COMMAND_LABELS.add(label);
                    }
                } catch (Throwable t) {
                    System.out.println(PREFIX + "command-bridge label=" + label
                            + " register failed: " + t);
                }
            }
            // /mod-content：真实列举 Java 注册表里的模组内容（Java-only 边界）
            try {
                final ModContentCommand contentCmd = new ModContentCommand();
                map.register("mcchajian", contentCmd);
                labels.add("mod-content");
                registered++;
                if (!MOD_COMMAND_LABELS.contains("mod-content")) {
                    MOD_COMMAND_LABELS.add("mod-content");
                }
            } catch (Throwable t) {
                System.out.println(PREFIX + "command-bridge mod-content register failed: " + t);
            }
            // 世界层诚实边界三态：/setblock /give /summon 遇到「已由模组在 Java 注册表登记」
            // 的 id 时，明确回复 Java-registered-but-world-layer-vanilla-only（不是 Unknown，也不
            // 伪造成功）；未登记的 id 仍交给原版执行器报 Unknown。只包装命令表条目，不改
            // command/** 源码。
            final int wrapped = wrapVanillaBoundaries(map);
            lastStatus = "fired";
            System.out.println(PREFIX + "command-bridge status=fired callback=real-fabric"
                    + " levels-seeded=" + seeded + " permissions-seeded=" + permSeeded
                    + " commands=" + registered + " labels=" + String.join(",", labels));
            final String contentSummary = RealShadowRuntime.contentSummary();
            if (!"total=0".equals(contentSummary)) {
                System.out.println(PREFIX + "content " + contentSummary);
            }
            // 第 32 轮：配置阶段 Registry Data / Update Tags 模组命名空间同步（动态注册表条目 +
            // 模组标签 -> native 运行时注册表/标签表；与 /mod-content 同一批已加载模组 jar）。
            try {
                ModRegistrySync.syncIntoNative(primary);
            } catch (Throwable t) {
                System.out.println(PREFIX + "registry-sync failed: " + t);
            }
            // 第 34 轮：模组方块真实多变体 state（属性组合 → 15-bit state；在标签扫描之后，工具
            // 类型表已就绪）。默认 state 已随注册镜像，这里只扩展变体并登记属性/硬度/工具需求。
            try {
                RealShadowRuntime.mirrorBlockStatesIntoWorldLayer();
            } catch (Throwable t) {
                System.out.println(PREFIX + "block-states failed: " + t);
            }
            // 第 51 轮：模组实体真实属性（max_health/attack_damage ← Fabric DefaultAttributes）。
            // 必须在全部模组 initialize 之后（属性注册晚于实体类型注册），且早于
            // native mc_mobs_load（用真实 max_health 夹取恢复血量）。
            try {
                RealShadowRuntime.mirrorEntityAttributesIntoWorldLayer();
            } catch (Throwable t) {
                System.out.println(PREFIX + "entity-attributes failed: " + t);
            }
        } catch (Throwable t) {
            Throwable cause = t;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            lastStatus = "failed:" + cause.getClass().getSimpleName() + ":" + cause.getMessage();
            System.out.println(PREFIX + "command-bridge status=failed reason=" + cause
                    + " (top=" + t + ")");
        }
    }

    // ------------------------------------------------------------------ 原版命令诚实边界包装

    /**
     * 包装命令表里的 {@code setblock / give / summon}（替换 SimpleCommandMap.knownCommands
     * 的条目；不改 command/** 源码）：目标 id 在 Java 注册表（RealShadowRuntime.contentFind）里
     * 命中时，输出 "registered by mod in the Java registry ... cannot place/give/summon"；
     * 其他输入原样委托原版执行器（Unknown / 原版行为不变）。
     */
    private static int wrapVanillaBoundaries(final SimpleCommandMap map) {
        try {
            final Field f = SimpleCommandMap.class.getDeclaredField("knownCommands");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            final Map<String, Command> known = (Map<String, Command>) f.get(map);
            int wrapped = 0;
            for (String label : new String[] {"setblock", "give", "summon"}) {
                final Command original = known.get(label);
                if (original == null || original instanceof BoundaryCommand) {
                    continue;
                }
                final BoundaryCommand wrapper = new BoundaryCommand(label, original);
                // 替换裸名与命名空间别名（minecraft:label），保留其它键
                for (Map.Entry<String, Command> e : new ArrayList<Map.Entry<String, Command>>(known.entrySet())) {
                    if (e.getValue() == original
                            && (e.getKey().equals(label) || e.getKey().equals("minecraft:" + label))) {
                        known.put(e.getKey(), wrapper);
                    }
                }
                wrapped++;
            }
            return wrapped;
        } catch (Throwable t) {
            System.out.println(PREFIX + "command-bridge boundary-wrap failed: " + t);
            return 0;
        }
    }

    /** 原版执行器的边界包装：只拦截已注册模组 id，其余原样委托。 */
    static final class BoundaryCommand extends Command {
        private final String kind;
        private final Command original;

        BoundaryCommand(final String label, final Command original) {
            super(label);
            this.kind = label;
            this.original = original;
            setUsage(original.getUsage());
            setDescription(original.getDescription());
            setPermission(original.getPermission());
        }

        @Override
        public boolean execute(final CommandSender sender, final String commandLabel,
                               final String[] args) {
            final String modId = modIdInArgs(kind, args);
            if (modId != null) {
                final String registry = "setblock".equals(kind) ? "minecraft:block"
                        : ("give".equals(kind) ? "minecraft:item" : "minecraft:entity_type");
                final RealShadowRuntime.ContentEntry entry =
                        RealShadowRuntime.contentFind(registry, modId);
                if (entry != null) {
                    // 方块：运行时方块表已镜像的，世界层真的能放下它 —— 放行给原版执行器，
                    // 由世界层给出真实结果（成功就是 Changed the block，不是伪造）。
                    if ("setblock".equals(kind)
                            && RealShadowRuntime.runtimeBlockIndex(modId) > 0) {
                        return original.execute(sender, commandLabel, args);
                    }
                    // 物品：模组物品按运行时 item id 真实进 41 槽背包并随 774 槽位包下发；
                    // 放行给原版 /give 执行器（GiveCommand 走 ModItemRegistry）。
                    if ("give".equals(kind)
                            && com.mcchajian.rt.inventory.ModItemRegistry.runtimeIdFor(modId) > 0) {
                        return original.execute(sender, commandLabel, args);
                    }
                    // 实体：已镜像进运行时生物类型表的模组实体，/summon 真实生成运行时生物。
                    if ("summon".equals(kind)
                            && RealShadowRuntime.runtimeEntityTypeId(modId) > 0) {
                        return original.execute(sender, commandLabel, args);
                    }
                    final String verb = "setblock".equals(kind) ? "place"
                            : ("give".equals(kind) ? "give" : "summon");
                    RealShadowRuntime.commandSendText(sender,
                            "The " + kind + " target '" + modId
                                    + "' is registered by mod in the Java registry ("
                                    + entry.registryId + ", kind=" + entry.kind
                                    + "), but the world layer cannot hold it. "
                                    + entry.worldBoundary());
                    return false;
                }
            }
            return original.execute(sender, commandLabel, args);
        }

        @Override
        public List<String> tabComplete(final CommandSender sender, final String alias,
                                        final String[] args) {
            return original.tabComplete(sender, alias, args);
        }

        private static String modIdInArgs(final String kind, final String[] args) {
            if (args == null) {
                return null;
            }
            int idx;
            if ("setblock".equals(kind)) {
                idx = 3; // /setblock <x> <y> <z> <block>
            } else if ("give".equals(kind)) {
                idx = 1; // /give <player> <item>
            } else {
                idx = 0; // /summon <entity>
            }
            if (args.length <= idx) {
                return null;
            }
            final String token = args[idx].toLowerCase(Locale.ROOT);
            if (token.indexOf(':') < 0 || token.startsWith("@") || token.startsWith("#")) {
                return null;
            }
            if (token.startsWith("minecraft:")) {
                return null;
            }
            return token;
        }
    }

    /** 节点本身或其子节点有 executes 才算可调用命令（纯分组节点只占树不执行）。 */
    private static boolean isInvocable(final CommandNode<Object> node) {
        if (node.getCommand() != null) {
            return true;
        }
        for (CommandNode<Object> child : node.getChildren()) {
            if (isInvocable(child)) {
                return true;
            }
        }
        return false;
    }

    /** 汇总节点子命令路径（用于 usage/tab 提示；深度 ≤ 3，最多 12 条）。 */
    private static List<String> subcommandPaths(final CommandNode<Object> node) {
        final List<String> out = new ArrayList<String>();
        collectPaths(node, "", out, 0);
        return out;
    }

    private static void collectPaths(final CommandNode<Object> node, final String prefix,
                                     final List<String> out, final int depth) {
        if (out.size() >= 12 || depth > 3) {
            return;
        }
        for (CommandNode<Object> child : node.getChildren()) {
            if (out.size() >= 12) {
                return;
            }
            final String path = prefix.isEmpty() ? child.getName() : prefix + " " + child.getName();
            out.add(path);
            collectPaths(child, path, out, depth + 1);
        }
    }

    private static String joinArgs(final String[] args, final int from) {
        final StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(args[i]);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Brigadier 命令适配

    /**
     * 把一个真实 Brigadier 根节点暴露为 Bukkit {@code Command}：执行时走
     * {@code CommandDispatcher.execute(line, CommandSourceStack)}，真实运行模组命令处理器；
     * 处理器反馈通过 {@code CommandSourceStack.sendSuccess/sendFailure} 回到 Bukkit sender。
     */
    static final class ModBrigadierCommand extends Command {
        private final CommandNode<Object> node;
        private final CommandDispatcher<Object> dispatcher;
        private final String sourceLabel;

        ModBrigadierCommand(final CommandNode<Object> node,
                            final CommandDispatcher<Object> dispatcher) {
            super(node.getName());
            this.node = node;
            this.dispatcher = dispatcher;
            this.sourceLabel = "brigadier:" + node.getName();
            final List<String> subs = subcommandPaths(node);
            setUsage("/" + node.getName() + (subs.isEmpty() ? "" : " " + String.join("|", subs)));
            setDescription("mod command (real Brigadier CommandRegistrationCallback): "
                    + node.getName());
            setPermission(null);
        }

        @Override
        public boolean execute(final CommandSender sender, final String commandLabel,
                               final String[] args) {
            final String line = commandLabel + (args.length == 0 ? "" : " " + joinArgs(args, 0));
            double x = 0.0D;
            double y = 0.0D;
            double z = 0.0D;
            if (sender instanceof Player) {
                try {
                    final Location loc = ((Player) sender).getLocation();
                    if (loc != null) {
                        x = loc.getX();
                        y = loc.getY();
                        z = loc.getZ();
                    }
                } catch (Throwable ignored) {
                    // sender without location: console-like origin
                }
            }
            final Object source = RealShadowRuntime.newCommandSourceStack(sender, x, y, z);
            try {
                dispatcher.execute(line, source);
                return true;
            } catch (CommandSyntaxException e) {
                final String msg = e.getMessage();
                RealShadowRuntime.commandSendText(sender,
                        (msg == null || msg.isEmpty() ? "Invalid command syntax" : msg)
                                + " [line=" + line + "]");
                return false;
            } catch (Throwable t) {
                if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                    t.printStackTrace(System.out);
                    if (t.getCause() != null) t.getCause().printStackTrace(System.out);
                }
                final String msg = describe(t);
                RealShadowRuntime.commandSendText(sender, "Command failed: " + msg);
                return false;
            }
        }

        private static String describe(final Throwable t) {
            final StringBuilder sb = new StringBuilder();
            Throwable cur = t;
            int depth = 0;
            while (cur != null && depth < 3) {
                if (sb.length() > 0) {
                    sb.append(" <- ");
                }
                sb.append(cur.getClass().getSimpleName());
                if (cur.getMessage() != null && !cur.getMessage().isEmpty()) {
                    sb.append(": ").append(cur.getMessage());
                }
                cur = cur.getCause();
                depth++;
            }
            return sb.toString();
        }

        @Override
        public List<String> tabComplete(final CommandSender sender, final String alias,
                                        final String[] args) {
            final List<String> out = new ArrayList<String>();
            CommandNode<Object> cur = node;
            for (int i = 0; i < args.length - 1; i++) {
                final CommandNode<Object> next = cur.getChild(args[i].toLowerCase(Locale.ROOT));
                if (next == null) {
                    return out;
                }
                cur = next;
            }
            final String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
            for (CommandNode<Object> child : cur.getChildren()) {
                if (child.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(child.getName());
                }
            }
            return out;
        }
    }

    // ------------------------------------------------------------------ /mod-content

    /**
     * {@code /mod-content [kind]}：真实列举 Java 注册表里的模组内容（{@code Registry.register}
     * 的内存注册表数据）与每条的世界层边界。只读、不伪造世界可用性。
     */
    static final class ModContentCommand extends Command {
        ModContentCommand() {
            super("mod-content");
            setUsage("/mod-content [kind]");
            setDescription("List mod content registered in the Java registry (with world-layer boundaries)");
            setPermission(null);
        }

        @Override
        public boolean execute(final CommandSender sender, final String commandLabel,
                               final String[] args) {
            final String kind = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : null;
            final List<String> lines = RealShadowRuntime.contentReportLines(kind);
            for (String line : lines) {
                RealShadowRuntime.commandSendText(sender, line);
            }
            return true;
        }

        @Override
        public List<String> tabComplete(final CommandSender sender, final String alias,
                                        final String[] args) {
            if (args.length <= 1) {
                final String prefix = args.length == 0 ? ""
                        : args[0].toLowerCase(Locale.ROOT);
                final List<String> out = new ArrayList<String>();
                final Set<String> kinds = new LinkedHashSet<String>();
                for (RealShadowRuntime.ContentEntry e : RealShadowRuntime.contentEntries()) {
                    kinds.add(e.kind);
                }
                for (String k : kinds) {
                    if (k.startsWith(prefix)) {
                        out.add(k);
                    }
                }
                return out;
            }
            return new ArrayList<String>();
        }
    }
}
