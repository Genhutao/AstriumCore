package com.mcchajian.rt.command;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.WeakHashMap;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;

import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.command.builtin.AdvancementCommand;
import com.mcchajian.rt.command.builtin.BuiltinCommandAdapter;
import com.mcchajian.rt.command.builtin.CommandSupport;
import com.mcchajian.rt.permission.PermissionService;
import com.mcchajian.rt.player.PlayerRegistry;

/**
 * Java 侧「客户端命令树」数据源 + JNI 接线点（P0：真实客户端打 <b>/</b> 后没有任何命令可用）。
 *
 * <p><b>为什么需要这个类</b>：774（MC 1.21.11）的真实客户端在本地保存一份
 * {@code CommandDispatcher}，它<b>只</b>来自服务端的 {@code Clientbound Commands}
 * （{@code declare_commands}，id {@code 0x10}）包。服务端不发这个包 → 客户端自己
 * 不认为任何命令存在 → {@code /help}、{@code /gamemode}、Tab 补全在<b>客户端侧</b>就
 * 失效（比"服务端不执行"更根本）。本类把<b>真实命令表</b>导出成 774 命令树的
 * 节点表文本，由 native 编码成线缆字节（native 只做编码，不维护第二份命令名表）。
 *
 * <p><b>数据源（不是硬编码的名单表）</b>：{@link CommandRegistry#commandMap()} 的
 * {@link SimpleCommandMap#getKnownCommands()} —— 与执行/补全<b>同一张表</b>：
 * <ul>
 *   <li>内置 86 个命令名（{@code BuiltinCommandRegistry} 注册的
 *       {@code BuiltinCommandAdapter}/{@code UnimplementedCommand}）；</li>
 *   <li>插件 {@code plugin.yml} 的 {@code commands:} 段注册的 {@code PluginCommand}
 *       （含别名；别名与主名一样是真实的可按 label）；</li>
 *   <li>键去重：{@code minecraft:<label>} / {@code <plugin>:<label>} 这类命名空间键
 *       <b>不</b>单独成为树节点（真实客户端只按裸 label 匹配），裸 label 才是节点。</li>
 * </ul>
 *
 * <p><b>参数结构</b>：带真实执行器的 12 个命令按实现里的 {@code usage()} 建参数节点
 * （{@code /gamemode <mode> [player]}、{@code /time <set|add|query> <value>}、
 * {@code /give <player> <item> [count]} …）；未实现/插件命令是"字面量 + 贪婪字符串
 * 参数"，保证客户端不会因为"参数不在树里"而拒发（真实执行仍在
 * {@link CommandBridge#executeFromNetwork} 的服务端分发，未实现命令照旧明确报缺数据源）。
 *
 * <p><b>parser 选择</b>：只用<b>不依赖客户端注册表上下文</b>的 parser
 * （{@code brigadier:string/integer}、{@code minecraft:entity/block_pos/vec3/gamemode/time}）。
 * 特别地 {@code /give} 的 item 用 {@code brigadier:string}（本运行时的 {@code GiveCommand}
 * 本来就用 {@code Material.matchMaterial(String)} 解析文本），不用
 * {@code minecraft:item_stack}（那个 parser 会把客户端 {@code Registries.ITEM} 塞进
 * Brigadier 建议上下文，超出本运行时"命令表 = 数据源"的范围）。
 *
 * <p><b>文本格式（natives 侧 {@code append_play_declare_commands} 的输入）</b>：
 * <pre>
 * MCCT1
 * index \t kind \t flags \t children \t parserId \t props \t name
 * </pre>
 * kind = {@code R}(root) / {@code L}(literal) / {@code A}(argument)；children 是逗号分隔的
 * 子节点下标（{@code -}=无）；parserId 见 774 {@code COMMAND_ARGUMENT_TYPE} 注册表
 * （{@code build/tmp/client_state/java/arg_ids.txt} 实测）；
 * props 语法（与 {@code protocol.json} 的 parser properties 逐字段一致）：
 * {@code i:min:max} / {@code f:} / {@code d:} / {@code l:} / {@code s:0|1|2} /
 * {@code e:bits} / {@code t:min} / {@code r:registryId} / {@code -}（void）。
 * Argument flag 16 adds the {@code minecraft:ask_server} suggestion provider after the parser properties.
 * node 顺序即线缆顺序：index 0 = root，子节点下标必须 < 节点数且从 root 可达
 * （native 侧会再校验一遍，客户端 decode 的 {@code validateEntries} 是固定点可达性检查）。
 *
 * <p><b>权限裁剪（安全问题修复：OP 命令名不得泄露给非 OP）</b>：774 的真实客户端把
 * {@code declare_commands} 的每个节点<b>都</b>当成"我能用"的命令，因此树必须与执行层
 * <b>同源同权限</b>。权威是 Paper 的
 * {@code Commands.sendAsync → fillUsableCommands → CommandNode.canUse(source)}
 * （{@code build/tmp/r6-chat/_commands.javap.txt}）：<b>能用的节点进树，不能用的节点
 * 直接剔除</b>（不是发下去再在执行层拒绝——那样客户端 Tab/`/` 会列出 OP 命令名）。
 * 本运行时的等价权限源是命令表里每个 {@link Command} 的
 * {@link Command#testPermissionSilent(CommandSender)}（{@code SimpleCommandMap#dispatch}
 * 执行前用的正是这个方法）：{@code minecraft.command.<cmd>} / {@code bukkit.command.<cmd>}
 * 的默认值（{@link com.mcchajian.rt.permission.BuiltinPermissions}）与插件
 * {@code plugin.yml} 的 {@code permission:} 是同一张表。因此树节点 = 该 sender 实际
 * 执行时不会被权限拒绝的命令。
 *
 * <p><b>线程安全 / 生命周期</b>：{@link #networkTree(int)} 被 native 连接线程在 PLAY
 * 首屏调用一次（带该连接的玩家 entity_id）；内部只读命令表快照
 * （{@code getKnownCommands()} 返回不可变视图，注册走 {@code synchronized} 方法），
 * 无状态、不缓存 → 插件在进服前注册的命令一定在树里。
 * <b>已知限制</b>：玩家已进服后新增的插件命令不会自动补发（需要重新发
 * {@code declare_commands}；本轮未做命令树变更检测/重发）。
 */
public final class NetworkCommandTree {

    /** 文本格式版本头（native 侧 {@code append_play_declare_commands} 严格校验）。 */
    public static final String HEADER = "MCCT1";

    /** 774 flags 位（native 侧 {@code play_state.h} 同一份常量）。 */
    static final int FLAG_EXECUTABLE = 4;
    static final int FLAG_ASK_SERVER = 16;
    static final int TYPE_ROOT = 0;
    static final int TYPE_LITERAL = 1;
    static final int TYPE_ARGUMENT = 2;

    /** 774 COMMAND_ARGUMENT_TYPE 注册表 id（arg_ids.txt 实测）。 */
    static final int PARSER_INTEGER = 3;
    static final int PARSER_STRING = 5;
    static final int PARSER_ENTITY = 6;
    static final int PARSER_BLOCK_POS = 8;
    static final int PARSER_VEC3 = 10;
    static final int PARSER_ROTATION = 29; // minecraft:rotation, 1.21.11 ArgumentTypeInfos
    static final int PARSER_GAMEMODE = 42;
    static final int PARSER_TIME = 43;
    static final int PARSER_RESOURCE_KEY = 47;

    /** 节点数上限（与 native {@code kPlayCommandTreeMaxNodes} 一致）。 */
    static final int MAX_NODES = 1024;

    private NetworkCommandTree() {
    }

    /**
     * JNI 入口（native 连接线程在 PLAY 首屏调用一次）：<b>该玩家能用的</b>命令树文本。
     *
     * <p>权限裁剪与执行层同源：每个命令节点的 {@link Command#testPermissionSilent}
     * 就是 {@code SimpleCommandMap#dispatch} 执行前的同一判定，因此"树里有" ⇔
     * "执行不会被权限拒绝"。
     *
     * @param entityId 该连接的玩家实体 id（{@code PlaySession.entity_id}；&gt;0）
     * @return {@link #HEADER} 开头的文本；命令表尚未就绪 / 该 entityId 还没注册成
     *         真实 {@link McPlayer} 时返回 {@code null}（native 会记日志并在后续 tick
     *         重试：<b>绝不按"未知发送者 = 全量"泄露 OP 命令名</b>）
     */
    public static String networkTree(final int entityId) {
        try {
            final McPlayer player = PlayerRegistry.get(entityId);
            if (player == null) {
                return null;
            }
            return networkTreeText(player);
        } catch (final Throwable failure) {
            // 进服路径不能被 Java 异常打断：明确记录并返回 null（native 侧重试）。
            System.err.println("[command] declare_commands tree export failed for entityId="
                    + entityId + ": " + failure);
            return null;
        }
    }

    /** Client-side permission level hint for the connection's own player. Unknown identities return -1. */
    public static int networkPermissionLevel(final int entityId) {
        final McPlayer player = PlayerRegistry.get(entityId);
        if (player == null) {
            return -1;
        }
        final var operator = PermissionService.ops().find(player.getName(), player.getUniqueId());
        final int configuredLevel = operator == null ? 0 : operator.getLevel();
        return CommandSupport.canUseSelectors(player) ? Math.max(configuredLevel, 2) : Math.min(configuredLevel, 1);
    }

    /**
     * 全量命令树（<b>仅供控制台/诊断</b>；控制台的 {@code hasPermission} 恒 true）。
     *
     * <p><b>不要</b>用本方法给某个玩家发 {@code declare_commands}：它不做权限裁剪，
     * 会把 OP 命令名泄露给非 OP。网络路径必须用 {@link #networkTree(int)}。
     *
     * @return {@link #HEADER} 开头的文本；命令表尚未就绪返回 {@code null}
     */
    public static String networkTree() {
        try {
            return networkTreeText(CommandRegistry.consoleSender());
        } catch (final Throwable failure) {
            System.err.println("[command] declare_commands tree export failed: " + failure);
            return null;
        }
    }

    /**
     * 命令树文本（自检/诊断可直接调用；等价于控制台视角 = 全量）。
     *
     * @return 文本；命令表为空（JVM 刚起、Server 尚未建好）返回 {@code null}
     */
    public static String networkTreeText() {
        return networkTreeText(CommandRegistry.consoleSender());
    }

    /**
     * 命令树文本内核（按 sender 权限裁剪）。
     *
     * @param sender 权限视角；{@code null} = 没有权限的发送者（只保留无权限要求的命令，
     *               绝不回退成全量）
     * @return 文本；命令表为空返回 {@code null}
     */
    static String networkTreeText(final CommandSender sender) {
        final SimpleCommandMap map = CommandRegistry.commandMap();
        final Map<String, Command> known = map.getKnownCommands();
        if (known == null || known.isEmpty()) {
            return null;
        }
        // 与 Tab 补全共用同一份「按 sender 权限裁剪」的视图（见 usableView）：
        // 树节点 = 补全候选 = 该 sender 实际执行时不会被权限拒绝的命令。
        final UsableView view = usableView(sender, map);
        if (view.labels.isEmpty()) {
            return null;
        }
        final Tree tree = new Tree();
        final int root = tree.add(TYPE_ROOT, 0, "-", "-", "");
        for (final String label : view.labels) {
            if (!isValidLabel(label)) {
                continue; // 不可达（表里的键已由注册路径规范化）；防御非法/超长
            }
            final Command command = view.byLabel.get(label);
            if (command == null || (isAdvancement(command) && !usableBy(command, sender))) {
                continue;
            }
            final int literal = tree.add(TYPE_LITERAL, 0, "-", "-", label);
            tree.child(root, literal);
            if (isAdvancement(command)) {
                advancementSchema(tree, literal);
            } else {
                schemaFor(tree, label, literal);
            }
        }
        if (tree.size() > MAX_NODES) {
            // 不可达（本运行时 86 + 插件命令 + 参数节点）；明确拒绝而不是发一棵被截断的树。
            throw new IllegalStateException("command tree too large: " + tree.size() + " nodes");
        }
        return tree.render();
    }

    /**
     * 一个命令节点对该 sender 是否可用（与执行层同一判定）。
     *
     * <p>{@link Command#testPermissionSilent(CommandSender)} 的语义与
     * {@code SimpleCommandMap#dispatch} 执行前的 {@link Command#testPermission} 完全一致：
     * 无权限字段 / 空串 → 所有人可用；否则 sender 必须被授予该权限（{@code ';'} 列表任一）。
     *
     * @param command 命令（null → 不可用）
     * @param sender 权限视角（null = 无发送者，只放行不需要权限的命令）
     * @return true = 进树
     */
    static boolean usableBy(final Command command, final CommandSender sender) {
        if (command == null) {
            return false;
        }
        if (sender == null) {
            final String permission = command.getPermission();
            return permission == null || permission.isEmpty();
        }
        return command.testPermissionSilent(sender);
    }

    /**
     * 内置命令名对 sender 是否可用（权限表反推名没有 {@link Command} 对象时的等价判定）。
     *
     * <p>与 {@link #usableBy} 同一张权限表（{@code minecraft.command.<name>} /
     * {@code bukkit.command.<name>}，见 {@code BuiltinPermissions}）：两者任一命中即可用。
     *
     * @param sender 权限视角（null → false）
     * @param name 命令名（小写；null/空 → false）
     * @return true = 该 sender 可用
     */
    static boolean permittedBuiltin(final CommandSender sender, final String name) {
        if (sender == null || name == null || name.isEmpty()) {
            return false;
        }
        return sender.hasPermission(BuiltinCommands.MINECRAFT_PERMISSION_PREFIX + name)
                || sender.hasPermission(BuiltinCommands.BUKKIT_PERMISSION_PREFIX + name);
    }

    // ==================================================================
    //  按 sender 的权限裁剪视图（命令树 + Tab 补全共用；热路径缓存）
    //
    //  P0 安全（tab_complete 泄露 OP 命令名）：命令名阶段的补全必须和树一样按
    //  canUse 裁剪。权威语义 = Paper Commands.sendAsync → fillUsableCommands →
    //  CommandNode.canUse(source)；本运行时等价判定 = Command#testPermissionSilent
    //  （SimpleCommandMap#dispatch 执行前的同一判定）。
    //
    //  性能约束：Tab 补全每次按键都调用，绝不能每次遍历 getKnownCommands() 全表
    //  再做 176 次权限检查（实测旧路径 ~90µs/次）。因此裁剪结果按 sender 缓存：
    //    · 命令表代次（CommandRegistry#commandGeneration）+ 表大小变化 → 立即失效；
    //    · OP 状态逐次校验（op/deop 立即生效）；
    //    · 玩家权限版本逐次校验。只依赖插件自定义状态的条件仍由 TTL 兜底。
    //  构建一次后，按键热路径只做前缀过滤；空前缀（"/"+Tab，最常见）直接返回缓存列表。
    // ==================================================================

    /** 视图缓存：按 sender 身份（WeakHashMap：玩家离线后不阻止 GC）。 */
    private static final Map<CommandSender, UsableView> VIEW_CACHE =
            Collections.synchronizedMap(new WeakHashMap<CommandSender, UsableView>());

    /** 对无法提供代次的插件自定义权限判定保留有效窗口。 */
    private static final long VIEW_TTL_NANOS = 1_000_000_000L;

    /**
     * 一个 sender 的「可用命令」裁剪视图（不可变快照）。
     *
     * <p>{@link #names} 是命令名阶段补全的完整候选（裸名 + {@code prefix:label}，
     * 与旧实现同序：先小写字典序、再原文），{@link #labels}/{@link #byLabel} 是树节点
     * 数据源。两者来自同一次权限过滤 —— 树与补全不会各算一套。
     */
    static final class UsableView {
        /** 构建时的命令表代次（用于失效判断）。 */
        final long generation;
        private final WeakReference<CommandSender> owner;
        private final WeakReference<SimpleCommandMap> commandMap;
        private final long commandRevision;
        private final long permissionRevision;
        private final List<String> prefixNames;
        private final String[] folded;
        final boolean containsAdvancement;
        /** 构建时的命令表大小（兜底识别外部直接 register 的变化）。 */
        final int mapSize;
        /** 构建时的 sender OP 状态（op/deop 后立即重建）。 */
        final boolean op;
        /** 构建时间（System.nanoTime，用于 TTL）。 */
        final long builtNanos;
        /** 可用命令键（有序、去重、不可变）。 */
        final List<String> names;
        /** 可用裸 label（有序、不可变；树节点 = 这些 label）。 */
        final List<String> labels;
        /** 裸 label → 命令（只含可用项；不可变）。 */
        final Map<String, Command> byLabel;

        private UsableView(final CommandSender sender, final SimpleCommandMap map,
                           final long commandRevision, final long permissionRevision,
                           final long generation, final int mapSize, final boolean op,
                           final long builtNanos, final List<String> names,
                           final List<String> labels, final Map<String, Command> byLabel) {
            this.owner = new WeakReference<>(sender);
            this.commandMap = new WeakReference<>(map);
            this.commandRevision = commandRevision;
            this.permissionRevision = permissionRevision;
            this.generation = generation;
            this.mapSize = mapSize;
            this.op = op;
            this.builtNanos = builtNanos;
            this.names = names;
            this.containsAdvancement = names.contains("advancement") || names.contains("minecraft:advancement");
            this.labels = labels;
            this.byLabel = byLabel;

            // NAME_ORDER groups case variants. Preserve the first spelling, as in distinct().
            final var keys = new String[names.size()];
            int size = 0;
            ArrayList<String> unique = null;
            for (String name : names) {
                String key = name.toLowerCase(Locale.ENGLISH);
                if (size != 0 && keys[size - 1].equals(key)) {
                    if (unique == null) unique = new ArrayList<>(names.subList(0, size));
                    continue;
                }
                if (unique != null) unique.add(name);
                keys[size++] = key;
            }
            prefixNames = unique == null ? names : List.copyOf(unique);
            folded = size == keys.length ? keys : java.util.Arrays.copyOf(keys, size);
        }

        /** Names sharing a prefix occupy one contiguous range. Both bounds are logarithmic. */
        List<String> matching(String text) {
            String prefix = text.toLowerCase(Locale.ENGLISH);
            int left = 0, right = folded.length;
            while (left < right) {
                int mid = (left + right) >>> 1;
                if (folded[mid].compareTo(prefix) < 0) left = mid + 1;
                else right = mid;
            }
            if (left == folded.length || !folded[left].startsWith(prefix)) return List.of();
            int first = left++;
            right = folded.length;
            while (left < right) {
                int mid = (left + right) >>> 1;
                if (folded[mid].startsWith(prefix)) left = mid + 1;
                else right = mid;
            }
            return prefixNames.subList(first, left);
        }
    }

    /**
     * 取（必要时构建）该 sender 的裁剪视图（树 + Tab 补全同源，见类注释）。
     *
     * @param sender 权限视角（null = 无发送者：只保留不需要权限的命令，不缓存）
     * @param map 命令表（null = 只有内置命令名；不缓存）
     * @return 视图（永不为 null）
     */
    static UsableView usableView(final CommandSender sender, final SimpleCommandMap map) {
        if (sender == null || map == null) {
            return buildView(sender, map);
        }
        final UsableView cached = VIEW_CACHE.get(sender);
        if (cached != null && cached.owner.refersTo(sender) && cached.commandMap.refersTo(map)
                && cached.generation == CommandRegistry.commandGeneration()
                && cached.commandRevision == map.commandRevision()
                && cached.mapSize == map.getKnownCommands().size() && cached.op == sender.isOp()
                && cached.permissionRevision == permissionRevision(sender)
                && System.nanoTime() - cached.builtNanos < VIEW_TTL_NANOS) {
            return cached;
        }
        // Never call plugin permission hooks under the cache monitor.
        final UsableView built = buildView(sender, map);
        VIEW_CACHE.put(sender, built);
        return built;
    }

    private static long permissionRevision(CommandSender sender) {
        return sender instanceof PermissionService.Revisioned permissions
                ? permissions.commandPermissionRevision() : 0L;
    }

    private static UsableView buildView(final CommandSender sender, final SimpleCommandMap map) {
        final long generation = CommandRegistry.commandGeneration();
        final long commands = map == null ? 0L : map.commandRevision();
        final long permissions = permissionRevision(sender);
        final Map<String, Command> known = (map != null) ? map.getKnownCommands() : null;
        final int mapSize = (known != null) ? known.size() : 0;
        final boolean op = (sender != null) && sender.isOp();
        final long builtNanos = System.nanoTime();
        final TreeSet<String> names = new TreeSet<>(TabCompletion.NAME_ORDER);
        final Map<String, Command> byLabel = new TreeMap<>();
        if (known != null) {
            for (final Map.Entry<String, Command> entry : known.entrySet()) {
                final String key = entry.getKey();
                final Command command = entry.getValue();
                if (key == null || key.isEmpty() || command == null) {
                    continue;
                }
                // P0 权限过滤：不能用 → 不进树、也不进补全（同一判定）。
                if (!usableBy(command, sender)) {
                    continue;
                }
                names.add(key);
                if (key.indexOf(':') >= 0) {
                    continue; // 命名空间键只参与补全；树节点只认裸 label
                }
                final String label = key.toLowerCase(Locale.ENGLISH);
                if (isValidLabel(label)) {
                    byLabel.putIfAbsent(label, command);
                }
            }
        }
        // 内置命令名（真实权限表反推）兜底：命令表里暂缺该名时补全仍知道它，
        // 但同样必须过权限 —— 「权限表里有名字」不等于「这个 sender 能用」。
        for (final String name : BuiltinCommands.nameView(serverOf(map))) {
            // A registered command always wins dispatch, even when its permission denies access.
            if ((known == null || !known.containsKey(name)) && permittedBuiltin(sender, name)) {
                names.add(name);
            }
        }
        return new UsableView(sender, map, commands, permissions, generation, mapSize, op, builtNanos,
                Collections.unmodifiableList(new ArrayList<>(names)),
                Collections.unmodifiableList(new ArrayList<>(byLabel.keySet())),
                Collections.unmodifiableMap(byLabel));
    }

    /** 命令表所属服务器（null → Bukkit 当前服务器）。 */
    private static org.bukkit.Server serverOf(final SimpleCommandMap map) {
        final org.bukkit.Server server = (map != null) ? map.server() : null;
        return (server != null) ? server : org.bukkit.Bukkit.getServer();
    }


    /** 命令树节点数（诊断用；未就绪返回 -1）。 */
    public static int nodeCount() {
        final String text = networkTreeText();
        if (text == null) {
            return -1;
        }
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count - 1; // 去掉 header 行
    }

    private static boolean isValidLabel(final String label) {
        if (label.isEmpty() || label.length() > 64) {
            return false;
        }
        for (int i = 0; i < label.length(); i++) {
            final char c = label.charAt(i);
            // 裸 label 只可能是 ASCII 小写/数字/'-'/'_'/'.'（注册路径已小写化）。
            final boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    // ==================================================================
    //  参数结构（每个命令的 schema）
    //
    //  依据 = 各 BuiltinCommand 的 usage() / execute() 真实参数语义：
    //    help [command] / list / seed / say <message...> / gamemode <mode> [player]
    //    time <set|add|query> <value> / tp|teleport <x y z>|<target>|<target x y z>
    //    kill [player] / give <player> <item> [count] / clear [player]
    //    spawnpoint [player] [x y z] / defaultgamemode <mode>
    //  未实现/插件命令：字面量可执行 + 贪婪字符串参数（任意参数都通过客户端树校验）。
    // ==================================================================
    static boolean isAdvancement(final Command command) {
        return command instanceof BuiltinCommandAdapter adapter
                && adapter.builtin() instanceof AdvancementCommand;
    }

    private static void advancementSchema(final Tree tree, final int root) {
        for (final String action : List.of("grant", "revoke")) {
            final int verb = tree.literal(action);
            final int targets = tree.argument("targets", PARSER_ENTITY, "e:2");
            tree.child(root, verb);
            tree.child(verb, targets);
            for (final String mode : List.of("only", "from", "until", "through")) {
                final int branch = tree.literal(mode);
                tree.child(targets, branch);
                // The advancement registry is server-side, so ResourceKeyArgument asks the server.
                final int advancement = tree.argument("advancement", PARSER_RESOURCE_KEY, "r:minecraft:advancement");
                tree.executable(advancement);
                tree.child(branch, advancement);
                if ("only".equals(mode)) {
                    final int criterion = tree.add(TYPE_ARGUMENT, FLAG_EXECUTABLE | FLAG_ASK_SERVER,
                            Integer.toString(PARSER_STRING), "s:2", "criterion");
                    tree.child(advancement, criterion);
                }
            }
            final int everything = tree.literal("everything");
            tree.executable(everything);
            tree.child(targets, everything);
        }
    }

    private static void schemaFor(final Tree tree, final String label, final int literal) {
        switch (label) {
            case "help": {
                tree.executable(literal);
                final int command = tree.argument("command", PARSER_STRING, "s:2");
                tree.executable(command);
                tree.child(literal, command);
                break;
            }
            case "list":
            case "seed":
                tree.executable(literal);
                break;
            case "msg":
            case "tell":
            case "w": {
                // /msg <targets> <message...>：targets 用实体选择器，message 为贪婪字符串
                // （客户端把整行原文发给服务端，参数切分仍在服务端，见 MsgCommand）。
                final int targets = tree.argument("targets", PARSER_ENTITY, "e:3");
                tree.child(literal, targets);
                final int message = tree.argument("message", PARSER_STRING, "s:2");
                tree.executable(message);
                tree.child(targets, message);
                break;
            }
            case "say": {
                final int message = tree.argument("message", PARSER_STRING, "s:2");
                tree.executable(message);
                tree.child(literal, message);
                break;
            }
            case "gamemode": {
                final int mode = tree.argument("gamemode", PARSER_GAMEMODE, "-");
                tree.executable(mode);
                tree.child(literal, mode);
                final int target = tree.argument("target", PARSER_ENTITY, "e:3");
                tree.executable(target);
                tree.child(mode, target);
                break;
            }
            case "defaultgamemode": {
                final int mode = tree.argument("gamemode", PARSER_GAMEMODE, "-");
                tree.executable(mode);
                tree.child(literal, mode);
                break;
            }
            case "time": {
                // vanilla TimeCommand 的真实结构（paper jar javap 实测）：
                //   time set day|noon|night|midnight  ← 字面量（可执行）
                //   time set <time:minecraft:time>    ← 数值/单位参数
                //   time add <time>
                //   time query day|daytime|gametime
                final int set = tree.add(TYPE_LITERAL, 0, "-", "-", "set");
                final int add = tree.add(TYPE_LITERAL, 0, "-", "-", "add");
                final int query = tree.add(TYPE_LITERAL, 0, "-", "-", "query");
                tree.child(literal, set);
                tree.child(literal, add);
                tree.child(literal, query);
                for (final String value : new String[] {"day", "noon", "night", "midnight"}) {
                    tree.child(set, tree.add(TYPE_LITERAL, FLAG_EXECUTABLE, "-", "-", value));
                }
                final int setValue = tree.argument("time", PARSER_TIME, "t:0");
                tree.executable(setValue);
                tree.child(set, setValue);
                final int addValue = tree.argument("time", PARSER_TIME, "t:0");
                tree.executable(addValue);
                tree.child(add, addValue);
                for (final String value : new String[] {"daytime", "gametime", "day"}) {
                    tree.child(query, tree.add(TYPE_LITERAL, FLAG_EXECUTABLE, "-", "-", value));
                }
                break;
            }
            case "tp":
            case "teleport": {
                // 三种形态：<x y z> / <target> / <target x y z>。
                final int location = tree.argument("location", PARSER_VEC3, "-");
                tree.executable(location);
                tree.child(literal, location);
                final int targets = tree.argument("targets", PARSER_ENTITY, "e:3");
                tree.executable(targets);
                tree.child(literal, targets);
                final int targetLocation = tree.argument("location", PARSER_VEC3, "-");
                tree.executable(targetLocation);
                tree.child(targets, targetLocation);
                break;
            }
            case "kill": {
                tree.executable(literal);
                final int targets = tree.argument("targets", PARSER_ENTITY, "e:0");
                tree.executable(targets);
                tree.child(literal, targets);
                break;
            }
            case "give": {
                // /give <player> <item> [count]；item 用 brigadier:string（见类注释）。
                final int targets = tree.argument("targets", PARSER_ENTITY, "e:3");
                tree.child(literal, targets);
                final int item = tree.argument("item", PARSER_STRING, "s:0");
                tree.executable(item);
                tree.child(targets, item);
                final int count = tree.argument("count", PARSER_INTEGER, "i:1:6400");
                tree.executable(count);
                tree.child(item, count);
                break;
            }
            case "clear": {
                tree.executable(literal);
                final int targets = tree.argument("targets", PARSER_ENTITY, "e:3");
                tree.executable(targets);
                tree.child(literal, targets);
                break;
            }
            case "setworldspawn": {
                tree.executable(literal);
                final int pos = tree.argument("pos", PARSER_BLOCK_POS, "-");
                tree.executable(pos);
                tree.child(literal, pos);
                final int rotation = tree.argument("rotation", PARSER_ROTATION, "-");
                tree.executable(rotation);
                tree.child(pos, rotation);
                break;
            }
            case "spawnpoint": {
                tree.executable(literal);
                final int targets = tree.argument("targets", PARSER_ENTITY, "e:3");
                tree.executable(targets);
                tree.child(literal, targets);
                final int pos = tree.argument("pos", PARSER_BLOCK_POS, "-");
                tree.executable(pos);
                tree.child(targets, pos);
                break;
            }
            default: {
                // 未实现的内置命令 / 插件命令：字面量可执行 + 贪婪字符串参数。
                // 目的：客户端不会因为"参数不在命令树里"而拒发；真实执行仍在服务端。
                tree.executable(literal);
                final int args = tree.argument("args", PARSER_STRING, "s:2");
                tree.executable(args);
                tree.child(literal, args);
                break;
            }
        }
    }

    // ==================================================================
    //  节点表 / 文本渲染
    // ==================================================================
    /** 一个命令树节点（渲染成 native 的 7 列文本）。 */
    static final class Node {
        final int kind;
        int flags;   // 可执行位在 schema 里补齐（flags 含低 2 位 type 位）
        final String parser;
        final String props;
        final String name;
        final List<Integer> children = new ArrayList<>();

        Node(final int kind, final int flags, final String parser, final String props,
             final String name) {
            this.kind = kind;
            this.flags = flags;
            this.parser = parser;
            this.props = props;
            this.name = name;
        }
    }

    /** 节点表构建器（下标 = 创建顺序 = 线缆顺序）。 */
    static final class Tree {
        private final List<Node> nodes = new ArrayList<>();
        private final Map<String, Integer> childNames = new LinkedHashMap<>();

        int size() {
            return nodes.size();
        }

        int add(final int kind, final int flags, final String parser, final String props,
                final String name) {
            final Node node = new Node(kind, flags | kind, parser, props, name);
            nodes.add(node);
            return nodes.size() - 1;
        }

        int literal(final String name) {
            return add(TYPE_LITERAL, 0, "-", "-", name);
        }

        int argument(final String name, final int parser, final String props) {
            return add(TYPE_ARGUMENT, 0, Integer.toString(parser), props, name);
        }

        void executable(final int index) {
            nodes.get(index).flags |= FLAG_EXECUTABLE;
        }

        void child(final int parent, final int childIndex) {
            // Brigadier 的同父重名会在客户端 addChild 时抛 IllegalArgumentException
            // （"Duplicate child"）→ 在构建期就明确失败，而不是等真实客户端断开。
            final String key = Integer.toString(parent) + '/' + nodes.get(childIndex).name;
            final Integer previous = childNames.put(key, childIndex);
            if (previous != null) {
                throw new IllegalStateException("duplicate child node: " + key);
            }
            nodes.get(parent).children.add(childIndex);
        }

        String render() {
            final StringBuilder out = new StringBuilder(nodes.size() * 48 + 16);
            out.append(HEADER).append('\n');
            for (int index = 0; index < nodes.size(); index++) {
                final Node node = nodes.get(index);
                out.append(index).append('\t')
                        .append(node.kind == TYPE_ROOT ? 'R' : (node.kind == TYPE_LITERAL ? 'L' : 'A'))
                        .append('\t').append(node.flags).append('\t');
                if (node.children.isEmpty()) {
                    out.append('-');
                } else {
                    for (int i = 0; i < node.children.size(); i++) {
                        if (i > 0) {
                            out.append(',');
                        }
                        out.append(node.children.get(i));
                    }
                }
                out.append('\t')
                        .append(node.parser).append('\t')
                        .append(node.props).append('\t')
                        .append(node.name.isEmpty() ? "-" : node.name)
                        .append('\n');
            }
            return out.toString();
        }
    }

    // ==================================================================
    //  自检（纯 JVM，不需要宿主；打印 MUST 前缀行，默认宿主输出零影响）
    // ==================================================================
    /**
     * 命令树文本自检：解析自身产物并断言节点/子节点/参数编码的结构不变量。
     *
     * @return 通过的项数；任何失败抛 {@link IllegalStateException}
     */
    public static int selfTest() {
        final String text = networkTreeText();
        if (text == null) {
            throw new IllegalStateException("command map empty: NetworkCommandTree needs a Server");
        }
        final String[] lines = text.split("\n");
        if (lines.length < 2 || !HEADER.equals(lines[0])) {
            throw new IllegalStateException("bad header: " + (lines.length > 0 ? lines[0] : ""));
        }
        final int count = lines.length - 1;
        int rootCount = 0;
        final List<List<Integer>> children = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            final String[] f = lines[i].split("\t", -1);
            if (f.length != 7) {
                throw new IllegalStateException("line " + i + " has " + f.length + " fields");
            }
            if (Integer.parseInt(f[0]) != i - 1) {
                throw new IllegalStateException("index out of order at line " + i);
            }
            if ("R".equals(f[1])) {
                rootCount++;
                if (i - 1 != 0) {
                    throw new IllegalStateException("root not at index 0");
                }
            }
            final List<Integer> kids = new ArrayList<>();
            if (!"-".equals(f[3])) {
                for (final String token : f[3].split(",")) {
                    final int kid = Integer.parseInt(token);
                    if (kid < 0 || kid >= count) {
                        throw new IllegalStateException("child out of range: " + kid);
                    }
                    kids.add(kid);
                }
            }
            children.add(kids);
        }
        if (rootCount != 1) {
            throw new IllegalStateException("root count = " + rootCount);
        }
        // 从 root 可达（客户端 validateEntries 的固定点条件）
        final boolean[] reachable = new boolean[count];
        final List<Integer> stack = new ArrayList<>();
        stack.add(0);
        reachable[0] = true;
        while (!stack.isEmpty()) {
            final int current = stack.remove(stack.size() - 1);
            for (final int kid : children.get(current)) {
                if (!reachable[kid]) {
                    reachable[kid] = true;
                    stack.add(kid);
                }
            }
        }
        for (int i = 0; i < count; i++) {
            if (!reachable[i]) {
                throw new IllegalStateException("unreachable node " + i);
            }
        }
        return count;
    }
}
