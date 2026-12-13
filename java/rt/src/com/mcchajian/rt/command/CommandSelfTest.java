package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.SimplePluginManager;

import com.mcchajian.rt.bukkit.McServer;

/**
 * 命令 Tab 补全的<b>单元自检</b>（纯 JVM，不依赖 native/网络，不进默认宿主输出）。
 *
 * <p>运行方式（构建之后）：
 * <pre>
 *   java -cp "java/rt/build/classes;&lt;deps&gt;" com.mcchajian.rt.command.CommandSelfTest
 * </pre>
 * 宿主构建把生成物（Material/World 等）并入 {@code java/rt/build/classes}，因此
 * classpath 只要 rt classes + {@code tools/codegen/deps-cp.txt} 里的依赖。
 *
 * <p>覆盖判据：
 * <ol>
 *   <li>命令名前缀补全：{@code /dem} → {@code [demo-gradle, demo-plugin]}；</li>
 *   <li>别名补全：{@code /cp} → 匹配 alias（并验证别名可分发）；</li>
 *   <li>参数补全：自定义 {@link TabCompleter} 真的被调到；</li>
 *   <li>大小写不敏感（命令名 + 参数前缀）；</li>
 *   <li>去重 / 排序 / 上限 1000 条（与 Paper 同量级）；</li>
 *   <li>{@code null}（未知命令/无补全）vs 空 list（已知命令明确无建议）的区分；</li>
 *   <li>内置命令名来自<b>真实权限表</b>（168 条权限 → 86 个命令名）+ 静态参数表；</li>
 *   <li>774 网络包：start/length 语义 + payload 与真实 codec golden bytes 逐字节一致
 *       （0 条 / 无 tooltip / 有 tooltip 三种形态）；</li>
 *   <li>JNI 入口 {@link CommandBridge} 的异常兜底（返回合法空建议，不抛）。</li>
 * </ol>
 *
 * <p>输出格式：{@code [command] selftest NN name PASS|FAIL (detail)}，末行
 * {@code [command] selftest RESULT: PASS (n/n)}；失败时 exit code = 1。
 */
public final class CommandSelfTest {

    /** 真实 codec 编码产物（paper-1.21.11.jar，见 build/tmp/tab-complete/suggest_golden.txt）。 */
    private static final String GOLDEN_TWO = "2A 01 03 02 0B 64 65 6D 6F 2D 67 72 61 64 6C "
            + "65 00 0B 64 65 6D 6F 2D 70 6C 75 67 69 6E 00";
    private static final String GOLDEN_EMPTY = "2A 01 04 00";
    private static final String GOLDEN_TOOLTIP = "07 08 01 01 08 73 75 72 76 69 76 61 6C 01 08 "
            + "00 0D 53 75 72 76 69 76 61 6C 20 6D 6F 64 65";

    private static int total;
    private static int failed;

    /** 最近一次自定义补全器收到的 args（验证参数真的传到了插件补全器）。 */
    private static volatile String[] lastCompleterArgs;

    /** 别名分发是否真的执行（executor 被调到）。 */
    private static volatile boolean aliasDispatched;

    private CommandSelfTest() {
    }

    /** 跑一遍自检；失败返回非 0（main 用它作 exit code）。 */
    public static int run() {
        total = 0;
        failed = 0;
        final long started = System.nanoTime();

        // ---------------- 环境：真实 Server/PluginManager/命令表 ----------------
        final SimplePluginManager manager = new SimplePluginManager();
        final McServer server = new McServer(manager, "command-selftest");
        Bukkit.setServer(server);
        Bukkit.setPluginManager(manager);
        final SimpleCommandMap map = CommandRegistry.commandMap();
        CommandRegistry.clear();  // 同一 JVM 内可重复 run：先清空可能残留的旧命令
        final CommandSender console = CommandRegistry.consoleSender();

        // 真实权限表：168 条内置命令权限；由此反推 86 个内置命令名
        check("env.permissions==168", manager.getPermissions().size() == 168,
                "got " + manager.getPermissions().size());
        check("env.builtinNames==86", BuiltinCommands.knownNameCount(server) == 86,
                "got " + BuiltinCommands.knownNameCount(server));

        // 命令名阶段的根候选 = 裸名 89 + 命名空间键 89 = 178（Paper 实测 207：
        // 102 裸名 + 105 命名空间；差额是 Paper/Bukkit 专属命令与 1.21.11 新增
        // vanilla 命令，不在本运行时的权限表里）。旧实现跳过 prefix:label 键 → 89。
        // 2026-12-11：/msg 增补 vanilla 别名 /w（msg/tell/w）→ 每类 +1（176 → 178）。
        final List<String> rootCandidates = CommandRegistry.tabComplete(console, "/", null);
        check("name./ root == 178 (bare 89 + namespace 89; Paper 207)",
                rootCandidates != null && rootCandidates.size() == 178
                        && rootCandidates.contains("gamemode")
                        && rootCandidates.contains("minecraft:gamemode"),
                String.valueOf(rootCandidates == null ? null : rootCandidates.size()));

        // ---------------- 测试命令 ----------------
        register(map, "selftest", new TestCommand("demo-gradle", null));
        register(map, "selftest", new TestCommand("demo-plugin", null));
        final TestCommand aliased = new TestCommand("custcmd", null);
        aliased.setAliases(Collections.singletonList("cp"));
        aliased.executor = (sender, command, label, args) -> {
            aliasDispatched = true;
            return true;
        };
        register(map, "selftest", aliased);

        final TabCompleter modeCompleter = (sender, command, alias, args) -> {
            lastCompleterArgs = args.clone();
            if (args.length == 1) {
                // 故意无序 + 重复：验证去重/排序
                return new ArrayList<>(Arrays.asList("survival", "creative", "spectator",
                        "survival"));
            }
            return Collections.emptyList();
        };
        register(map, "selftest", new TestCommand("mode", modeCompleter));
        register(map, "selftest", new TestCommand("nullable", (sender, command, alias, args) ->
                null));
        for (int i = 1; i <= 130; i++) {
            register(map, "bulk", new TestCommand(String.format("bulk-%03d", i), null));
        }

        // ---------------- 1 命令名前缀补全 ----------------
        check("name./dem via map", list("demo-gradle", "demo-plugin").equals(
                map.tabComplete(console, "/dem")),
                String.valueOf(map.tabComplete(console, "/dem")));
        check("name./dem via registry", list("demo-gradle", "demo-plugin").equals(
                CommandRegistry.tabComplete(console, "/dem", null)),
                String.valueOf(CommandRegistry.tabComplete(console, "/dem", null)));

        // ---------------- 2 别名补全 + 别名分发 ----------------
        final List<String> aliasCandidates = CommandRegistry.tabComplete(console, "/cp", null);
        check("alias./cp -> [cp]", list("cp").equals(aliasCandidates),
                String.valueOf(aliasCandidates));
        check("alias.dispatch /cp reaches executor",
                map.dispatch(console, "/cp") && aliasDispatched, "dispatched=" + aliasDispatched);

        // ---------------- 3 参数补全（自定义 completer） ----------------
        final List<String> rawParam = map.tabComplete(console, "/mode s");
        check("param.map delegates raw (completer called)",
                rawParam != null && rawParam.size() == 4
                        && Arrays.equals(lastCompleterArgs, new String[] {"s"}),
                "raw=" + rawParam + " args=" + Arrays.toString(lastCompleterArgs));
        check("param.registry dedupe+sort+prefix [spectator, survival]",
                list("spectator", "survival").equals(
                        CommandRegistry.tabComplete(console, "/mode s", null)),
                String.valueOf(CommandRegistry.tabComplete(console, "/mode s", null)));
        // 调用方显式给 args（最后一个元素是补全前缀）：必须原样传到 completer
        final List<String> explicit = CommandRegistry.tabComplete(console, "/mode ",
                new String[] {"s"});
        check("param.explicit args reach completer",
                Arrays.equals(lastCompleterArgs, new String[] {"s"})
                        && list("creative", "spectator", "survival").equals(explicit),
                "args=" + Arrays.toString(lastCompleterArgs) + " got=" + explicit);

        // ---------------- 4 大小写不敏感 ----------------
        check("case./DEM name", list("demo-gradle", "demo-plugin").equals(
                        CommandRegistry.tabComplete(console, "/DEM", null)),
                String.valueOf(CommandRegistry.tabComplete(console, "/DEM", null)));
        check("case./MODE S param", list("spectator", "survival").equals(
                        CommandRegistry.tabComplete(console, "/MODE S", null)),
                String.valueOf(CommandRegistry.tabComplete(console, "/MODE S", null)));

        // ---------------- 5 去重 / 排序 / 上限 ----------------
        // /bulk：130 个裸名 + 130 个 prefix:label 命名空间键 = 260（上限 1000 未触发）
        final List<String> bulk = CommandRegistry.tabComplete(console, "/bulk", null);
        check("limit.bulk 260 = 130 bare + 130 namespace (cap 1000)",
                bulk != null && bulk.size() == 260
                        && CommandSuggestions.DEFAULT_LIMIT == 1000,
                "size=" + (bulk == null ? -1 : bulk.size())
                        + " cap=" + CommandSuggestions.DEFAULT_LIMIT);
        check("limit.sorted first/last",
                bulk != null && bulk.size() == 260
                        && "bulk-001".equals(bulk.get(0))
                        && "bulk:bulk-130".equals(bulk.get(259)),
                bulk == null || bulk.isEmpty() ? "empty"
                        : (bulk.get(0) + ".." + bulk.get(bulk.size() - 1)));
        // 真上限：1030 条命令 × 2（裸名 + 命名空间）= 2060 → 截断到 1000
        for (int i = 1; i <= 1030; i++) {
            register(map, "capfill", new TestCommand(String.format("capfill-%04d", i), null));
        }
        final List<String> capped = CommandRegistry.tabComplete(console, "/capfill", null);
        check("limit.cap truncates 2060 -> 1000",
                capped != null && capped.size() == CommandSuggestions.DEFAULT_LIMIT
                        && "capfill-0001".equals(capped.get(0))
                        && "capfill-1000".equals(capped.get(999)),
                capped == null || capped.isEmpty() ? "empty"
                        : (capped.size() + " first=" + capped.get(0)
                                + " last=" + capped.get(capped.size() - 1)));

        // ---------------- 6 null vs 空 list ----------------
        check("null unknown registry", CommandRegistry.tabComplete(console, "/nope x", null) == null,
                String.valueOf(CommandRegistry.tabComplete(console, "/nope x", null)));
        check("null unknown map", map.tabComplete(console, "/nope x") == null,
                String.valueOf(map.tabComplete(console, "/nope x")));
        final List<String> knownEmpty = CommandRegistry.tabComplete(console, "/demo-gradle ", null);
        check("empty known-no-suggestion", knownEmpty != null && knownEmpty.isEmpty(),
                String.valueOf(knownEmpty));
        final List<String> nullable = CommandRegistry.tabComplete(console, "/nullable x", null);
        check("empty when completer returns null", nullable != null && nullable.isEmpty(),
                String.valueOf(nullable));
        final List<String> prefixKeys = CommandRegistry.tabComplete(console, "/selftest", null);
        check("name. namespace keys included (Paper parity)",
                prefixKeys != null && list("selftest:cp", "selftest:custcmd",
                        "selftest:demo-gradle", "selftest:demo-plugin", "selftest:mode",
                        "selftest:nullable").equals(prefixKeys),
                String.valueOf(prefixKeys));

        // ---------------- 7 内置命令名/参数（真实权限表） ----------------
        // 输入前缀 "gamemod" 只匹配裸名（"minecraft:gamemode" 不以 gamemod 开头，
        // 命名空间键只在输入 "minecraft:" 或 "/" 时才出现）——与 Paper 一致。
        check("builtin./gamemod -> [gamemode]", list("gamemode").equals(
                        CommandRegistry.tabComplete(console, "/gamemod", null)),
                String.valueOf(CommandRegistry.tabComplete(console, "/gamemod", null)));
        check("builtin./gamemode s -> [spectator, survival]", list("spectator", "survival").equals(
                        CommandRegistry.tabComplete(console, "/gamemode s", null)),
                String.valueOf(CommandRegistry.tabComplete(console, "/gamemode s", null)));
        check("builtin./time set n -> [night, noon]", list("night", "noon").equals(
                        CommandRegistry.tabComplete(console, "/time set n", null)),
                String.valueOf(CommandRegistry.tabComplete(console, "/time set n", null)));

        // ---------------- 8 start/length（774 语义） ----------------
        final CommandSuggestions dem = CommandRegistry.suggestions(console, "/dem");
        check("range./dem start=1 length=3",
                dem.start() == 1 && dem.length() == 3
                        && list("demo-gradle", "demo-plugin").equals(dem.texts()),
                dem.toString());
        final CommandSuggestions noSlash = CommandRegistry.suggestions(console, "dem");
        check("range.dem start=0 length=3",
                noSlash.start() == 0 && noSlash.length() == 3,
                noSlash.toString());
        final CommandSuggestions gamemode = CommandRegistry.suggestions(console, "/gamemode s");
        check("range./gamemode s start=10 length=1",
                gamemode.start() == 10 && gamemode.length() == 1
                        && list("spectator", "survival").equals(gamemode.texts()),
                gamemode.toString());
        final CommandSuggestions trailing = CommandRegistry.suggestions(console, "/mode ");
        check("range./mode <space> start=6 length=0",
                trailing.start() == 6 && trailing.length() == 0
                        && trailing.texts().size() == 3,
                trailing.toString());
        final CommandSuggestions unknown = CommandRegistry.suggestions(console, "/nope");
        check("range.unknown empty start=1 length=4",
                unknown.start() == 1 && unknown.length() == 4 && unknown.texts().isEmpty(),
                unknown.toString());

        // ---------------- 9 payload 逐字节 vs 真实 codec golden bytes ----------------
        check("wire.0x0F 2 entries no tooltip", GOLDEN_TWO.equals(
                        hex(dem.payload(42))),
                "got=" + hex(dem.payload(42)));
        check("wire.0x0F 0 entries", GOLDEN_EMPTY.equals(
                        hex(unknown.payload(42))),
                "got=" + hex(unknown.payload(42)));
        final CommandSuggestions tooltip = CommandSuggestions.of(8, 1,
                Collections.singletonList(new CommandSuggestions.Suggestion(
                        "survival", "Survival mode")));
        check("wire.0x0F tooltip TAG_String", GOLDEN_TOOLTIP.equals(
                        hex(tooltip.payload(7))),
                "got=" + hex(tooltip.payload(7)));

        // ---------------- 10 JNI 入口 + 异常兜底 ----------------
        check("bridge.payload /dem (id=42)", GOLDEN_TWO.equals(
                        hex(CommandBridge.suggestionsPayload(42, "/dem"))),
                "got=" + hex(CommandBridge.suggestionsPayload(42, "/dem")));
        check("bridge.texts /gamemode s",
                list("spectator", "survival").equals(CommandBridge.suggestionsText("/gamemode s")),
                String.valueOf(CommandBridge.suggestionsText("/gamemode s")));
        register(map, "selftest", new TestCommand("boom", (sender, command, alias, args) -> {
            throw new IllegalStateException("probe: completer boom");
        }));
        check("bridge.boom -> legal empty payload (id=9)",
                "09 06 01 00".equals(hex(CommandBridge.suggestionsPayload(9, "/boom x"))),
                "got=" + hex(CommandBridge.suggestionsPayload(9, "/boom x")));

        // ---------------- 11 参数校验 ----------------
        check("argue.sender null throws", throwsIae(() -> map.tabComplete(null, "/x"))
                        && throwsIae(() -> CommandRegistry.tabComplete(null, "/x", null)),
                "");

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

    private static void register(final SimpleCommandMap map, final String prefix,
                                 final TestCommand command) {
        if (!map.register(prefix, command)) {
            System.out.println("[command] selftest WARN register failed: " + command.getName());
        }
    }

    private static List<String> list(final String... values) {
        return new ArrayList<>(Arrays.asList(values));
    }

    private static void check(final String name, final boolean ok, final String detail) {
        total++;
        if (!ok) {
            failed++;
        }
        System.out.println("[command] selftest " + (total < 10 ? "0" : "") + total + " "
                + (ok ? "PASS" : "FAIL") + " " + name + (ok ? "" : " (" + detail + ")"));
    }

    private static boolean throwsIae(final Runnable action) {
        try {
            action.run();
            return false;
        } catch (final IllegalArgumentException expected) {
            return true;
        }
    }

    private static String hex(final byte[] bytes) {
        final StringBuilder sb = new StringBuilder(bytes.length * 3);
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format("%02X", bytes[i] & 0xFF));
        }
        return sb.toString();
    }

    /** 供自检用的最小命令（真实 {@link Command} 子类，可挂 completer）。 */
    private static final class TestCommand extends Command {
        private final TabCompleter completer;
        private Executor executor;

        TestCommand(final String name, final TabCompleter completer) {
            super(name);
            this.completer = completer;
        }

        @Override
        public boolean execute(final CommandSender sender, final String commandLabel,
                               final String[] args) {
            return (executor != null) && executor.onCommand(sender, this, commandLabel, args);
        }

        @Override
        public List<String> tabComplete(final CommandSender sender, final String alias,
                                        final String[] args) {
            return (completer == null)
                    ? super.tabComplete(sender, alias, args)
                    : completer.onTabComplete(sender, this, alias, args);
        }

        /** 别名分发验证用的执行器（非 Bukkit 类型，避免额外 import）。 */
        private interface Executor {
            boolean onCommand(CommandSender sender, Command command, String label, String[] args);
        }
    }
}
