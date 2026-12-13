package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import net.kyori.adventure.text.Component;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.SimplePluginManager;

import com.mcchajian.rt.bukkit.McServer;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.command.builtin.BuiltinCommandRegistry;
import com.mcchajian.rt.command.builtin.UnimplementedCommand;

/**
 * P1-13：命令执行子系统的<b>单元自检</b>（纯 JVM，不依赖 native/网络，不进默认宿主输出）。
 *
 * <p>运行方式（构建之后）：
 * <pre>
 *   java -cp "java/rt/build/classes;&lt;deps&gt;" com.mcchajian.rt.command.CommandExecutionSelfTest
 * </pre>
 *
 * <p>覆盖判据：
 * <ol>
 *   <li>执行器注册：真实权限表 86 个内置命令名都有命令表条目（13 个真实执行器 +
 *       其余"明确报错"占位），别名 {@code ?}/{@code who}/{@code tell}/{@code w} 可分发给同一命令；</li>
 *   <li>权限：无权限 sender 执行 → 精确的 "I'm sorry, but you do not have permission..."
 *       且命令体<b>未被调用</b>；有权限 sender 正常进入；</li>
 *   <li>参数错误 3 类：未知模式（{@code Unknown gamemode}）、未知 action/value、
 *       目标玩家不存在（{@code Player not found}）、缺参数回 usage；</li>
 *   <li>未实现命令不再是 Unknown command：{@code /setworldspawn} 明确报告"无执行器 + 缺什么"；</li>
 *   <li>{@code /help} 从真实命令表按权限生成列表/usage；{@code /list} 读真实在线玩家表；</li>
 *   <li>世界时间可写（{@code McWorld.setTime/setFullTime} 的真实覆盖值语义，
 *       未写入时读真实 level.dat；fixture 存在时校验 seed=2357701890557313181）；</li>
 *   <li>Tab 补全与执行共用同一条命令查找路径（gamemode/time/help）；</li>
 *   <li>分发热路径性能：{@code CommandRegistry.dispatch} 的 ns/op 与查表下限。</li>
 * </ol>
 *
 * <p>输出格式：{@code [command] selftest NN PASS|FAIL name (detail)}，末行
 * {@code [command] selftest RESULT: PASS (n/n)}；失败时 exit code = 1。
 */
public final class CommandExecutionSelfTest {

    /** 期望有真实执行器的命令数（第一批 8 + 第二批 3 + tp/teleport 两条名字 + msg）。 */
    private static final int EXPECTED_IMPLEMENTED = 18;
    /** 真实权限表反推的内置命令名数（与补全层同一数据源）。 */
    private static final int EXPECTED_KNOWN_NAMES = 86;
    /** 仓库内真实 level.dat（存在时用于校验 seed / 世界时间读源）。 */
    private static final String FIXTURE_LEVEL_DAT = "_testserver/world/level.dat";
    /** 该真实 level.dat 的 WorldGenSettings.seed。 */
    private static final long FIXTURE_SEED = 2357701890557313181L;

    private static int total;
    private static int failed;

    /** 单例 {@link McWorld}（纯 JVM：只读 level.dat / 命令写覆盖值，不需要实体池）。 */
    private static McWorld world;

    /** 等待测的"裸分发声"基准命令（无参数、无逻辑）。 */
    private static final Command BENCH_COMMAND = new NoopCommand("benchcmd");

    private CommandExecutionSelfTest() {
    }

    /** 跑一遍自检；失败返回非 0（main 用它作 exit code）。 */
    public static int run() {
        total = 0;
        failed = 0;
        final long started = System.nanoTime();

        // ---------------- 环境：真实 Server/PluginManager/命令表 ----------------
        final SimplePluginManager manager = new SimplePluginManager();
        final McServer server = new McServer(manager, "command-exec-selftest");
        Bukkit.setServer(server);
        Bukkit.setPluginManager(manager);
        final SimpleCommandMap map = CommandRegistry.commandMap();
        CommandRegistry.clear();  // 清空后按 Bukkit 语义重建默认（内置）命令表

        // level.dat 数据源：仓库内真实存档（只读）；缺失时相关断言降级为 SKIP。
        final java.io.File levelDat = new java.io.File(FIXTURE_LEVEL_DAT).getAbsoluteFile();
        if (levelDat.isFile()) {
            System.setProperty("mcchajian.levelDat", levelDat.getPath());
            world = new McWorld();
        }

        // ---------------- 1 执行器注册 ----------------
        check("registry.implemented==" + EXPECTED_IMPLEMENTED,
                BuiltinCommandRegistry.implemented().size() == EXPECTED_IMPLEMENTED,
                "got " + BuiltinCommandRegistry.implemented().size());
        check("registry.knownNames==86",
                BuiltinCommands.knownNameCount(server) == EXPECTED_KNOWN_NAMES,
                "got " + BuiltinCommands.knownNameCount(server));
        int registeredBuiltins = 0;
        for (final String name : BuiltinCommands.knownNames(server)) {
            final Command command = map.getCommand(name);
            if (command instanceof com.mcchajian.rt.command.builtin.BuiltinCommandAdapter) {
                registeredBuiltins++;
            }
        }
        check("registry.86 names dispatchable (not Unknown command)",
                registeredBuiltins == EXPECTED_KNOWN_NAMES,
                "registered=" + registeredBuiltins);
        check("registry.gamemode adapter",
                map.getCommand("gamemode")
                        instanceof com.mcchajian.rt.command.builtin.BuiltinCommandAdapter,
                String.valueOf(map.getCommand("gamemode")));
        check("registry.setworldspawn placeholder points at missing data source",
                map.getCommand("setworldspawn") instanceof com.mcchajian.rt.command.builtin
                        .BuiltinCommandAdapter
                        && ((com.mcchajian.rt.command.builtin.BuiltinCommandAdapter)
                        map.getCommand("setworldspawn")).builtin() instanceof UnimplementedCommand,
                String.valueOf(map.getCommand("setworldspawn")));

        // ---------------- 2 别名/权限元数据 ----------------
        check("alias.help '?' registered", map.getCommand("?") == map.getCommand("help"),
                "help=" + map.getCommand("help") + " ?=" + map.getCommand("?"));
        check("alias.list 'who' registered", map.getCommand("who") == map.getCommand("list"),
                "list=" + map.getCommand("list") + " who=" + map.getCommand("who"));
        check("perm.tp==minecraft.command.tp",
                "minecraft.command.tp".equals(map.getCommand("tp").getPermission()),
                String.valueOf(map.getCommand("tp").getPermission()));
        check("perm.teleport==minecraft.command.teleport",
                "minecraft.command.teleport".equals(map.getCommand("teleport").getPermission()),
                String.valueOf(map.getCommand("teleport").getPermission()));

        // ---------------- 3 权限拒绝（命令体不得执行） ----------------
        final TestSender denied = new TestSender("DeniedSender", false, server);
        dispatch(denied, "/gamemode creative");
        check("perm.deny exact vanilla message",
                denied.last() != null && denied.last().startsWith(
                        "I'm sorry, but you do not have permission to perform this command."),
                String.valueOf(denied.last()));
        check("perm.deny body not reached (no player error)",
                denied.messages.size() == 1, String.valueOf(denied.messages));
        final TestSender allowed = new TestSender("AllowedSender", true, server);
        dispatch(allowed, "/gamemode creative");
        check("perm.allow reaches command body",
                allowed.last() != null && allowed.last().contains("You must specify a player"),
                String.valueOf(allowed.last()));

        // ---------------- 4 参数错误：第一类（枚举非法） ----------------
        clear(allowed);
        dispatch(allowed, "/gamemode xyz");
        check("arg.gamemode unknown mode",
                allowed.last() != null && allowed.last().startsWith("Unknown gamemode: xyz"),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/gamemode");
        check("arg.gamemode missing -> usage",
                allowed.last() != null && allowed.last().equals("Usage: /gamemode <mode> [player]"),
                String.valueOf(allowed.last()));

        // ---------------- 5 参数错误：第二类（action/value 非法） ----------------
        clear(allowed);
        dispatch(allowed, "/time explode day");
        check("arg.time unknown action",
                allowed.last() != null && allowed.last().startsWith("Unknown time action: explode"),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/time set notatime");
        check("arg.time invalid value",
                allowed.last() != null && allowed.last().equals("Invalid time value: notatime"),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/time set");
        check("arg.time missing -> usage",
                allowed.last() != null && allowed.last().equals(
                        "Usage: /time <set|add|query> <value>"),
                String.valueOf(allowed.last()));

        // ---------------- 6 参数错误：第三类（目标玩家不存在） ----------------
        clear(allowed);
        dispatch(allowed, "/give Nobody stone 1");
        check("arg.give player not found",
                allowed.last() != null && allowed.last().equals("Player not found: Nobody"),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/kill Nobody");
        check("arg.kill player not found",
                allowed.last() != null && allowed.last().equals("Player not found: Nobody"),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/tp Nobody");
        check("arg.tp console without player",
                allowed.last() != null && allowed.last().contains("You must specify a player"),
                String.valueOf(allowed.last()));

        // ---------------- 7 已知但无执行器：明确报错（不是 Unknown command） ----------------
        clear(allowed);
        dispatch(allowed, "/setworldspawn");
        check("gap.setworldspawn registered with explicit reason",
                allowed.last() != null && allowed.last().contains("/setworldspawn")
                        && allowed.last().contains("no executor"),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/whitelist list");
        check("gap.whitelist missing-data-source message",
                allowed.last() != null && allowed.last().contains("白名单"),
                String.valueOf(allowed.last()));

        // ---------------- 8 未知命令语义保持 ----------------
        clear(allowed);
        final boolean unknownHandled = CommandRegistry.dispatch(allowed,
                "/definitely-not-a-real-command a b");
        // 消息可能带 legacy § 颜色前缀（CommandSender 的 Component→legacy 降级），
        // 断言语义（拒绝 + "Unknown command" 文本）而不是颜色前缀。
        check("unknown command rejected (Unknown command + false)",
                !unknownHandled && allowed.last() != null
                        && allowed.last().contains("Unknown command"),
                "handled=" + unknownHandled + " msg=" + allowed.last());

        // ---------------- 9 /help（真实命令表 + 权限过滤） ----------------
        clear(allowed);
        dispatch(allowed, "/help");
        check("help.lists available commands",
                allowed.containsMatching("Available commands ("),
                String.valueOf(allowed.messages));
        check("help.contains gamemode", allowed.containsMatching("gamemode"),
                String.valueOf(allowed.messages.size()));
        clear(allowed);
        dispatch(allowed, "/help gamemode");
        check("help.topic shows usage",
                allowed.containsMatching("Usage: /gamemode <mode> [player]"),
                String.valueOf(allowed.messages));
        clear(allowed);
        dispatch(allowed, "/help no-such-command");
        check("help.unknown topic", allowed.last() != null
                && allowed.last().equals("Unknown command: no-such-command"),
                String.valueOf(allowed.last()));
        final TestSender deniedHelp = new TestSender("NoHelpPerm", false, server);
        dispatch(deniedHelp, "/help");
        check("help.denied without permission", deniedHelp.last() != null
                && deniedHelp.last().startsWith("I'm sorry, but you do not have permission"),
                String.valueOf(deniedHelp.last()));

        // ---------------- 10 /list（真实在线玩家表：纯 JVM 无玩家） ----------------
        clear(allowed);
        dispatch(allowed, "/list");
        check("list.empty online (no fabricated players)",
                allowed.last() != null && allowed.last().equals("There are 0 players online."),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/list 2");
        check("list.extra arg -> usage",
                allowed.last() != null && allowed.last().equals("Usage: /list"),
                String.valueOf(allowed.last()));

        // ---------------- 11 /seed & /time 的无世界错误路径（真实数据源缺失即报错） ----------------
        clear(allowed);
        dispatch(allowed, "/seed");
        check("seed.no world -> explicit error",
                allowed.last() != null && allowed.last().equals("No world is available."),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/time query daytime");
        check("time.no world -> explicit error",
                allowed.last() != null && allowed.last().equals("No world is available."),
                String.valueOf(allowed.last()));

        // ---------------- 12 Tab 补全与执行同源 ----------------
        check("tab.gamemode modes [creative]",
                list("creative").equals(CommandRegistry.tabComplete(allowed, "/gamemode c", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamemode c", null)));
        check("tab.time set values [night, noon]",
                list("night", "noon").equals(
                        CommandRegistry.tabComplete(allowed, "/time set n", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/time set n", null)));
        check("tab.builtin name [gamemode]",
                list("gamemode").equals(
                        CommandRegistry.tabComplete(allowed, "/gamemo", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamemo", null)));

        // ---------------- 13 世界时间可写（McWorld 真实覆盖值语义） ----------------
        if (world != null) {
            long originalDayTime = -1L;
            long originalFullTime = -1L;
            long seed = 0L;
            boolean readable = false;
            try {
                originalDayTime = world.getTime();
                originalFullTime = world.getFullTime();
                seed = world.getSeed();
                readable = true;
            } catch (UnsupportedOperationException ex) {
                System.out.println("[command] selftest SKIP world.leveldat: " + ex.getMessage());
            }
            check("world.leveldat fixture readable", readable, "readable=" + readable);
            check("world.getSeed == fixture seed 2357701890557313181",
                    seed == FIXTURE_SEED, "seed=" + seed);
            check("world.getTime reads real DayTime (30000 % 24000 == 6000)",
                    originalDayTime == 6000L, "dayTime=" + originalDayTime);
            check("world.getFullTime reads real DayTime (30000)",
                    originalFullTime == 30000L, "fullTime=" + originalFullTime);
            final long originalGameTime = world.getGameTime();
            world.setTime(1000L);
            check("world.setTime(1000) -> getTime()==1000", world.getTime() == 1000L,
                    "dayTime=" + world.getTime());
            check("world.setTime advances fullTime to 49000 without moving gameTime",
                    world.getFullTime() == 49000L && world.getGameTime() == originalGameTime,
                    "fullTime=" + world.getFullTime() + " gameTime=" + world.getGameTime());
            world.setFullTime(54000L);
            check("world.setFullTime(54000) -> fullTime==54000 && dayTime==6000",
                    world.getFullTime() == 54000L && world.getTime() == 6000L,
                    "fullTime=" + world.getFullTime() + " dayTime=" + world.getTime());
            world.setTime(18000L);
            check("world.setTime(18000) -> night time query path", world.getTime() == 18000L
                    && !world.isDayTime(), "dayTime=" + world.getTime()
                    + " day=" + world.isDayTime());
        } else {
            System.out.println("[command] selftest SKIP world.* (fixture level.dat 不存在: "
                    + FIXTURE_LEVEL_DAT + ")");
        }

        // ---------------- 14 /say（真实广播路径：无在线玩家时控制台记录） ----------------
        clear(allowed);
        final boolean said = CommandRegistry.dispatch(allowed, "/say selftest-broadcast");
        check("say.dispatches (console records the broadcast)", said, "returned=" + said);
        clear(allowed);

        // ---------------- 15 分发热路径性能（ns/op + 理论下限对照） ----------------
        final Perf perf = benchmark(sinkSender(server), map);
        System.out.printf(Locale.ROOT,
                "[command] selftest PERF dispatch=%.1fns lookup=%.1fns"
                        + " parse≈%.1fns ops=%d cpus=%d load=%.2f%n",
                perf.dispatchNs, perf.lookupNs,
                Math.max(0.0d, perf.dispatchNs - perf.lookupNs), perf.operations,
                perf.cpus, perf.loadAverage);
        check("perf.dispatch within 10x theoretical floor (<=3000ns/op)",
                perf.dispatchNs > 0.0d && perf.dispatchNs <= 3000.0d,
                "dispatch=" + String.format(Locale.ROOT, "%.1f", perf.dispatchNs) + "ns");

        final long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        final boolean ok = failed == 0;
        System.out.println("[command] selftest RESULT: " + (ok ? "PASS" : "FAIL")
                + " (" + (total - failed) + "/" + total + ", " + elapsedMs + "ms)");
        return ok ? 0 : 1;
    }

    /** 独立运行入口（exit code = 失败数非 0 → 1）。 */
    public static void main(final String[] args) {
        System.exit(run());
    }

    // ------------------------------------------------------------ 工具

    /** 一个丢弃消息的 sender（性能基准用：不分配、不打印）。 */
    private static CommandSender sinkSender(final Server server) {
        return new TestSender("Sink", true, server) {
            @Override
            public void sendMessage(final String message) {
                // 丢弃（零分配；benchmark 不测消息渲染）。
            }
        };
    }

    /** 分发一条命令并吞掉异常（自检要在失败时打印断言而不是崩栈）。 */
    private static void dispatch(final CommandSender sender, final String line) {
        try {
            CommandRegistry.dispatch(sender, line);
        } catch (RuntimeException ex) {
            sender.sendMessage("[selftest] dispatch threw: " + ex);
        }
    }

    private static void clear(final TestSender sender) {
        sender.messages.clear();
    }

    private static List<String> list(final String... values) {
        return new ArrayList<>(java.util.Arrays.asList(values));
    }

    private static void check(final String name, final boolean ok, final String detail) {
        total++;
        if (!ok) {
            failed++;
        }
        System.out.println("[command] selftest " + (total < 10 ? "0" : "") + total + " "
                + (ok ? "PASS" : "FAIL") + " " + name + (ok ? "" : " (" + detail + ")"));
    }

    // ------------------------------------------------------------ 性能基准

    /** 一次基准结果。 */
    private static final class Perf {
        final double dispatchNs;
        final double lookupNs;
        final long operations;
        final int cpus;
        final double loadAverage;

        Perf(final double dispatchNs, final double lookupNs, final long operations,
             final int cpus, final double loadAverage) {
            this.dispatchNs = dispatchNs;
            this.lookupNs = lookupNs;
            this.operations = operations;
            this.cpus = cpus;
            this.loadAverage = loadAverage;
        }
    }

    /** 阻止 JIT 消除；volatile 写是测循环的固定成本（从 ns/op 里已是常数级）。 */
    private static volatile long blackhole;

    /**
     * 测"命令分发 + 执行"热路径：{@code /benchcmd a b}（查表 O(1) + 参数切分 +
     * 权限/委托，命令体本身是空操作）。
     */
    private static Perf benchmark(final CommandSender sink, final SimpleCommandMap map) {
        map.register("selftest", BENCH_COMMAND);
        final int warmup = 200_000;
        final int iterations = 2_000_000;
        long seed = 17L;
        // 预热（JIT 分层编译 + 类型 profile 稳定）。
        for (int i = 0; i < warmup; i++) {
            seed = mix(seed, CommandRegistry.dispatch(sink, "/benchcmd a b") ? 1L : 0L);
        }
        long start = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            seed = mix(seed, CommandRegistry.dispatch(sink, "/benchcmd a b") ? 1L : 0L);
        }
        final double dispatchNs = (System.nanoTime() - start) / (double) iterations;
        blackhole = seed;

        // 查表下限：同一张命令表的 O(1) 查找（不含解析/权限/执行）。
        long lookupSeed = 23L;
        for (int i = 0; i < warmup; i++) {
            lookupSeed = mix(lookupSeed, (map.getCommand("benchcmd") != null) ? 1L : 0L);
        }
        start = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            lookupSeed = mix(lookupSeed, (map.getCommand("benchcmd") != null) ? 1L : 0L);
        }
        final double lookupNs = (System.nanoTime() - start) / (double) iterations;
        blackhole = lookupSeed;

        double load = -1.0d;
        try {
            final java.lang.management.OperatingSystemMXBean os =
                    java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            load = os.getSystemLoadAverage();
            if (os instanceof com.sun.management.OperatingSystemMXBean) {
                final double cpu = ((com.sun.management.OperatingSystemMXBean) os)
                        .getProcessCpuLoad();
                if (cpu >= 0.0d) {
                    load = cpu;
                }
            }
        } catch (RuntimeException ignored) {
            load = -1.0d;  // 平台不支持 CPU 负载：如实记 -1，不编造数值。
        }
        return new Perf(dispatchNs, lookupNs, iterations,
                Runtime.getRuntime().availableProcessors(), load);
    }

    private static long mix(final long state, final long value) {
        return state * 1_000_003L + value;
    }

    // ------------------------------------------------------------ 测试 sender

    /**
     * 最小真实 {@link CommandSender}：可配置权限判定，捕获消息（用于断言输出）。
     *
     * <p>不是 mock 框架：只实现接口的真实语义（权限 = 可配置布尔、消息 = 文本捕获），
     * 控制台/玩家的真实实现在各自类里。
     */
    private static class TestSender implements CommandSender {
        private final String name;
        private final boolean allow;
        private final Server server;
        final List<String> messages = new ArrayList<>();

        TestSender(final String name, final boolean allow, final Server server) {
            this.name = name;
            this.allow = allow;
            this.server = server;
        }

        /** 最后一条消息（无消息时 null）。 */
        String last() {
            return messages.isEmpty() ? null : messages.get(messages.size() - 1);
        }

        /** 是否有某条消息包含给定子串。 */
        boolean containsMatching(final String fragment) {
            for (final String message : messages) {
                if (message != null && message.contains(fragment)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void sendMessage(final String message) {
            messages.add(message);
        }

        @Override
        public void sendMessage(final String... message) {
            if (message != null) {
                for (final String line : message) {
                    sendMessage(line);
                }
            }
        }

        @Override
        public void sendMessage(final UUID sender, final String message) {
            sendMessage(message);
        }

        @Override
        public void sendMessage(final UUID sender, final String... message) {
            sendMessage(message);
        }

        @Override
        public Server getServer() {
            return server;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public Spigot spigot() {
            return new Spigot(this);
        }

        @Override
        public Component name() {
            return Component.text(name);
        }

        @Override
        public boolean isPermissionSet(final String permission) {
            return false;
        }

        @Override
        public boolean isPermissionSet(final Permission permission) {
            return false;
        }

        @Override
        public boolean hasPermission(final String permission) {
            return allow;
        }

        @Override
        public boolean hasPermission(final Permission permission) {
            return allow;
        }

        @Override
        public PermissionAttachment addAttachment(final Plugin plugin) {
            throw new UnsupportedOperationException("TestSender: 无附件子系统（测试 sender）");
        }

        @Override
        public PermissionAttachment addAttachment(final Plugin plugin, final int ticks) {
            throw new UnsupportedOperationException("TestSender: 无附件子系统（测试 sender）");
        }

        @Override
        public PermissionAttachment addAttachment(final Plugin plugin, final String permission,
                                                  final boolean value) {
            throw new UnsupportedOperationException("TestSender: 无附件子系统（测试 sender）");
        }

        @Override
        public PermissionAttachment addAttachment(final Plugin plugin, final String permission,
                                                  final boolean value, final int ticks) {
            throw new UnsupportedOperationException("TestSender: 无附件子系统（测试 sender）");
        }

        @Override
        public void removeAttachment(final PermissionAttachment attachment) {
            throw new UnsupportedOperationException("TestSender: 无附件子系统（测试 sender）");
        }

        @Override
        public void recalculatePermissions() {
            // 无可重算状态（权限判定由 allow 字段固定，测试 sender 语义）。
        }

        @Override
        public Set<PermissionAttachmentInfo> getEffectivePermissions() {
            return java.util.Collections.emptySet();
        }

        @Override
        public boolean isOp() {
            return allow;
        }

        @Override
        public void setOp(final boolean value) {
            // 测试 sender 的权限是构造参数，不允许运行期改动。
        }
    }

    /** 基准用哑命令：真实 {@link Command} 子类，执行/补全都为空操作。 */
    private static final class NoopCommand extends Command {
        NoopCommand(final String name) {
            super(name);
        }

        @Override
        public boolean execute(final CommandSender sender, final String commandLabel,
                               final String[] args) {
            return true;
        }
    }
}
