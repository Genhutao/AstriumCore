package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import net.kyori.adventure.text.Component;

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

/**
 * {@code tab_complete} 权限裁剪 + 性能的<b>单元自检</b>（纯 JVM，不依赖 native/网络）。
 *
 * <p>为什么需要（P0 安全）：报告 7.8 实测非 OP 请求 {@code "/" + Tab} 得到 176 条候选，
 * 含 {@code op/deop/ban/stop/whitelist/gamemode/time/tp/seed}，而 {@code declare_commands}
 * 的命令树已经按权限裁到 18 nodes —— 同一张权限表没有用在补全上，任意协议客户端可
 * 通过补全请求枚举 OP 命令名。本自检对同一个真实命令表断言：
 * <ol>
 *   <li><b>非 OP</b> 的 {@code "/"} 候选不含任何 OP 命令名；</li>
 *   <li>非 OP 的候选恰好 = 默认所有人可用的命令（{@code help/list/me/msg/tell/teammsg/tm/trigger}
 *       + 别名 {@code ?}/{@code who}/{@code w}，裸名 + 命名空间键）；</li>
 *   <li>非 OP 对无权限命令的参数补全也不返回候选（{@code /gamemode <tab>} 空）；</li>
 *   <li><b>OP 仍全量</b>：{@code "/"} 候选含全部 OP 命令名，{@code /gamemode <tab>} 四个模式；</li>
 *   <li>性能：缓存后的按键热路径 vs 旧实现"每次全表遍历 + 逐条权限检查"。</li>
 * </ol>
 *
 * <p>运行方式（构建之后）：
 * <pre>
 *   java -cp "java/rt/build/classes;&lt;deps&gt;" com.mcchajian.rt.command.TabTrimSelfTest
 * </pre>
 * 输出格式 {@code [tabtrim] ...}，末行 {@code [tabtrim] RESULT: PASS|FAIL}；
 * 失败时 exit code = 1。
 */
public final class TabTrimSelfTest {

    /** 报告 7.8 实测泄露的 OP 命令名（必须一个都不出现在非 OP 补全里）。 */
    private static final List<String> OP_PROBE_NAMES = List.of(
            "op", "deop", "ban", "ban-ip", "stop", "whitelist", "gamemode", "time",
            "tp", "seed", "difficulty", "give", "kill", "setblock", "summon",
            "weather", "title", "tellraw", "particle", "playsound", "stopsound",
            "execute", "bossbar", "reload", "datapack", "kick", "pardon", "save-all");

    /** 非 OP 应得的候选（Everyone 命令 + 其别名；裸名与 minecraft: 命名空间键各一份）。 */
    private static final List<String> NONOP_EXPECTED = List.of(
            "?", "help", "list", "me", "msg", "tell", "teammsg", "tm", "trigger", "who", "w",
            "minecraft:?", "minecraft:help", "minecraft:list", "minecraft:me", "minecraft:msg",
            "minecraft:tell", "minecraft:teammsg", "minecraft:tm", "minecraft:trigger",
            "minecraft:who", "minecraft:w");

    private static int total;
    private static int failed;

    private TabTrimSelfTest() {
    }

    /** 自检入口：exit code = 0/1。 */
    public static int run() {
        total = 0;
        failed = 0;

        // ---------------- 环境：真实 Server/PluginManager/命令表 ----------------
        final SimplePluginManager manager = new SimplePluginManager();
        final McServer server = new McServer(manager, "tab-trim-selftest");
        org.bukkit.Bukkit.setServer(server);
        org.bukkit.Bukkit.setPluginManager(manager);
        final SimpleCommandMap map = CommandRegistry.commandMap();
        CommandRegistry.clear(); // 同一 JVM 可重复 run：清空后重建内置命令表

        final CommandSender nonOp = new TestSender("NonOp", false, server);
        final CommandSender op = CommandRegistry.consoleSender();
        // ---------------- 1 非 OP：命令名候选不含 OP 命令名 ----------------
        final List<String> nonOpRoot = CommandRegistry.tabComplete(nonOp, "/", null);
        final List<String> leaks = new ArrayList<>();
        for (final String name : OP_PROBE_NAMES) {
            if (nonOpRoot != null && nonOpRoot.contains(name)) {
                leaks.add(name);
            }
        }
        System.out.println("[tabtrim] NONOP / count=" + (nonOpRoot == null ? -1 : nonOpRoot.size())
                + " candidates=" + nonOpRoot);
        check("nonop./ no OP command names leaked", leaks.isEmpty(), "leaks=" + leaks);
        final List<String> expected = new ArrayList<>(NONOP_EXPECTED);
        expected.sort(TabCompletion.NAME_ORDER);
        check("nonop./ candidates == Everyone commands + aliases",
                nonOpRoot != null && nonOpRoot.equals(expected),
                "got=" + nonOpRoot + " expected=" + expected);

        // 每个非 OP 候选都必须"执行时不会被权限拒绝"（同一权限判定）。
        boolean allUsable = nonOpRoot != null;
        if (nonOpRoot != null) {
            for (final String candidate : nonOpRoot) {
                final Command command = map.getCommand(candidate);
                if (command != null) {
                    allUsable &= NetworkCommandTree.usableBy(command, nonOp);
                } else {
                    allUsable &= NetworkCommandTree.permittedBuiltin(nonOp, candidate);
                }
            }
        }
        check("nonop./ every candidate passes the canUse check", allUsable, "");

        // ---------------- 2 非 OP：无权限命令的参数补全也不返回 ----------------
        final List<String> nonOpGm = CommandRegistry.tabComplete(nonOp, "/gamemode ", null);
        check("nonop./gamemode <tab> empty (not in dispatcher)", nonOpGm == null,
                String.valueOf(nonOpGm));

        // ---------------- 3 OP 仍全量（不回归） ----------------
        final List<String> opRoot = CommandRegistry.tabComplete(op, "/", null);
        final List<String> missing = new ArrayList<>();
        for (final String name : OP_PROBE_NAMES) {
            if (opRoot == null || !opRoot.contains(name)) {
                missing.add(name);
            }
        }
        System.out.println("[tabtrim] OP     / count=" + (opRoot == null ? -1 : opRoot.size())
                + " missing_op_names=" + missing);
        check("op./ full list (all OP command names present)", missing.isEmpty(),
                "missing=" + missing);
        final List<String> opGm = CommandRegistry.tabComplete(op, "/gamemode ", null);
        check("op./gamemode <tab> modes",
                opGm != null && opGm.contains("survival") && opGm.contains("creative")
                        && opGm.contains("spectator") && opGm.contains("adventure"),
                String.valueOf(opGm));

        // ---------------- 4 树与补全同源（同一份裁剪结果） ----------------
        final String treeNonOp = NetworkCommandTree.networkTreeText(nonOp);
        final String treeOp = NetworkCommandTree.networkTreeText(op);
        final int nodesNonOp = treeNonOp == null ? -1 : (treeNonOp.split("\\n").length - 1);
        final int nodesOp = treeOp == null ? -1 : (treeOp.split("\\n").length - 1);
        boolean treeNoLeak = true;
        for (final String name : OP_PROBE_NAMES) {
            if (treeNonOp != null && treeNonOp.contains("\tL\t") && containsLiteral(treeNonOp, name)) {
                treeNoLeak = false;
            }
        }
        System.out.println("[tabtrim] tree nodes nonop=" + nodesNonOp + " op=" + nodesOp);
        check("tree nonop has no OP literals", treeNoLeak, "");
        check("tree op full (nodes > nonop)", nodesOp > nodesNonOp,
                "op=" + nodesOp + " nonop=" + nodesNonOp);

        // ---------------- 5 性能：缓存热路径 vs 旧路径（全表遍历 + 权限检查 + 排序） ----------------
        final double warmNs = benchmarkWarm(nonOp, map, "/");
        final double warmPrefixNs = benchmarkWarm(nonOp, map, "/m");
        final double coldBuildNs = benchmarkColdBuild(server);
        final double legacyNs = benchmarkLegacyComplete(nonOp, map);
        System.out.println("[tabtrim] PERF warm_complete(\"/\")=" + fmt(warmNs) + "ns/op warm_prefix(\"/m\")="
                + fmt(warmPrefixNs) + "ns/op cold_view_build=" + fmt(coldBuildNs)
                + "ns legacy_complete_with_perm=" + fmt(legacyNs) + "ns");
        check("perf warm complete < 10% of legacy", warmNs < legacyNs * 0.1d,
                "warm=" + fmt(warmNs) + "ns legacy=" + fmt(legacyNs) + "ns");
        check("perf warm prefix < 10% of legacy", warmPrefixNs < legacyNs * 0.1d,
                "warmPrefix=" + fmt(warmPrefixNs) + "ns legacy=" + fmt(legacyNs) + "ns");
        check("perf warm complete <= 5000ns/op", warmNs <= 5000.0d, fmt(warmNs) + "ns");
        check("perf warm prefix <= 5000ns/op", warmPrefixNs <= 5000.0d, fmt(warmPrefixNs) + "ns");

        verifyPrefixes(op, map, opRoot);
        verifyPrefixes(nonOp, map, nonOpRoot);
        verifyChanges(server, map, nonOp);

        final boolean ok = failed == 0;
        System.out.println("[tabtrim] RESULT: " + (ok ? "PASS" : "FAIL")
                + " (" + (total - failed) + "/" + total + ")");
        return ok ? 0 : 1;
    }

    /** 独立运行入口（exit code = 失败非 0 → 1）。 */
    public static void main(final String[] args) {
        System.exit(run());
    }

    // ------------------------------------------------------------ 基准

    /**
     * 按键热路径：{@code "/" + Tab}（空前缀，最坏候选数）重复 N 次。
     *
     * <p>视图缓存后每次只是读缓存 + 返回不可变列表（不做全表遍历/权限检查）。
     */
    private static double benchmarkWarm(final CommandSender sender, final SimpleCommandMap map,
                                        final String text) {
        // 预热（构建视图、JIT）
        for (int i = 0; i < 20000; i++) {
            TabCompletion.complete(sender, text, null, map);
        }
        final long start = System.nanoTime();
        int sink = 0;
        final int iterations = 1_000_000;
        for (int i = 0; i < iterations; i++) {
            final TabCompletion.Result result = TabCompletion.complete(sender, text, null, map);
            sink += result.candidates.size();
        }
        final long elapsed = System.nanoTime() - start;
        // sink 参与输出（防止 JIT 消除整个循环）
        if (sink < 0) {
            throw new IllegalStateException("sink");
        }
        return (double) elapsed / iterations;
    }

    /** 缓存未命中成本：每次都是新 sender（每个 sender 只补一次 → 每次都要建视图）。 */
    private static double benchmarkColdBuild(final Server server) {
        final int iterations = 2000;
        // 预热（类加载/权限表首次查询）
        for (int i = 0; i < 2000; i++) {
            final CommandSender probe = new TestSender("Cold" + i, false, server);
            NetworkCommandTree.usableView(probe, CommandRegistry.commandMap());
        }
        final long start = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            final CommandSender probe = new TestSender("ColdB" + i, false, server);
            NetworkCommandTree.usableView(probe, CommandRegistry.commandMap());
        }
        return (double) (System.nanoTime() - start) / iterations;
    }

    /** 旧实现避免不了的每次按键成本：全表遍历 + 逐条权限检查 + 去重/前缀过滤/排序。 */
    private static double benchmarkLegacyComplete(final CommandSender sender,
                                                  final SimpleCommandMap map) {
        // 预热
        for (int i = 0; i < 5000; i++) {
            legacyComplete(sender, map);
        }
        final long start = System.nanoTime();
        int sink = 0;
        final int iterations = 20_000;
        for (int i = 0; i < iterations; i++) {
            sink += legacyComplete(sender, map);
        }
        final long elapsed = System.nanoTime() - start;
        if (sink < 0) {
            throw new IllegalStateException("sink");
        }
        return (double) elapsed / iterations;
    }

    /** 旧路径等价实现：{@code "/" + Tab}（空前缀 = 最大候选集，最坏情况）。 */
    private static int legacyComplete(final CommandSender sender, final SimpleCommandMap map) {
        final List<String> candidates = new ArrayList<>();
        for (final java.util.Map.Entry<String, Command> entry : map.getKnownCommands().entrySet()) {
            if (entry.getKey() != null && NetworkCommandTree.usableBy(entry.getValue(), sender)) {
                candidates.add(entry.getKey());
            }
        }
        candidates.addAll(BuiltinCommands.knownNames(map.server()));
        final List<String> distinct = BuiltinCommands.distinct(candidates);
        final List<String> filtered = new ArrayList<>(distinct.size());
        for (final String candidate : distinct) {
            if (!candidate.isEmpty() && candidate.toLowerCase(java.util.Locale.ENGLISH).startsWith("")) {
                filtered.add(candidate);
            }
        }
        filtered.sort(TabCompletion.NAME_ORDER);
        return filtered.size();
    }

    private static void verifyPrefixes(CommandSender sender, SimpleCommandMap map, List<String> names) {
        var prefixes = new java.util.HashSet<>(List.of("does-not-exist", "MiNeCrAfT:", "i", "\uffff"));
        for (String name : names) {
            for (int end = 1; end <= name.length(); ++end) {
                prefixes.add(name.substring(0, end).toUpperCase(java.util.Locale.ENGLISH));
            }
        }
        var all = BuiltinCommands.distinct(names);
        for (String prefix : prefixes) {
            String key = prefix.toLowerCase(java.util.Locale.ENGLISH);
            var expected = all.stream().filter(x -> x.toLowerCase(java.util.Locale.ENGLISH).startsWith(key))
                    .limit(TabCompletion.DEFAULT_LIMIT).toList();
            var result = TabCompletion.complete(sender, "/" + prefix, null, map);
            if (result.start != 1 || result.length != prefix.length() || !expected.equals(result.candidates)) {
                check("prefix filtering", false, prefix + " got " + result.candidates + " expected " + expected);
                return;
            }
        }
        check(sender.getName() + " prefixes agree with a linear scan (" + prefixes.size() + ")", true, "");
    }

    private static Command probeCommand(String name, String permission) {
        var command = new Command(name) {
            @Override public boolean execute(CommandSender sender, String label, String[] args) {
                return testPermissionSilent(sender);
            }
        };
        command.setPermission(permission);
        return command;
    }

    private static final class AttachmentSender extends TestSender
            implements com.mcchajian.rt.permission.PermissionService.Revisioned {
        final org.bukkit.permissions.PermissibleBase base = new org.bukkit.permissions.PermissibleBase(null);

        AttachmentSender(Server server) {
            super("Attachments", false, server);
        }

        @Override public long commandPermissionRevision() { return base.permissionRevision(); }
        @Override public boolean hasPermission(String name) { return base.hasPermission(name); }
    }

    private static void verifyChanges(Server server, SimpleCommandMap map, CommandSender nonOp) {
        String name = "tabsecret", permission = "test.tab.secret";
        var command = probeCommand(name, permission);
        var sender = new AttachmentSender(server);
        var plugin = (Plugin) java.lang.reflect.Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                new Class<?>[] { Plugin.class }, (proxy, method, args) -> switch (method.getName()) {
                    case "isEnabled" -> true;
                    case "getName", "toString" -> "TabTrimProbe";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> args[0] == proxy;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        try {
            map.register("probe", command);
            var visible = (java.util.function.Predicate<Boolean>) allowed ->
                    CommandRegistry.tabComplete(sender, "/TABSEC", null).contains(name) == allowed
                    && CommandRegistry.tabComplete(sender, "/probe:", null).contains("probe:" + name) == allowed
                    && containsLiteral(NetworkCommandTree.networkTreeText(sender), name) == allowed;
            check("no grant", visible.test(false), "");
            var publicFallback = new Permission("minecraft.command." + name,
                    org.bukkit.permissions.PermissionDefault.TRUE);
            var manager = server.getPluginManager();
            var dynamic = new Permission("minecraft.command.tabunbound",
                    org.bukkit.permissions.PermissionDefault.TRUE);
            try {
                manager.addPermission(publicFallback);
                manager.addPermission(dynamic);
                check("fallback names never bypass a registered command's permission", visible.test(false), "");
                check("new permission-only command visible", CommandRegistry.tabComplete(nonOp,
                        "/tabunbound", null).contains("tabunbound"), "");
                dynamic.setDefault(org.bukkit.permissions.PermissionDefault.OP);
                check("default changes evict permission-only suggestions", CommandRegistry.tabComplete(nonOp,
                        "/tabunbound", null).isEmpty(), "");
                dynamic.setDefault(org.bukkit.permissions.PermissionDefault.TRUE);
                check("default re-grant observed", CommandRegistry.tabComplete(nonOp,
                        "/tabunbound", null).contains("tabunbound"), "");
            } finally {
                manager.removePermission(dynamic);
                manager.removePermission(publicFallback);
            }
            check("removed fallback no longer visible", CommandRegistry.tabComplete(nonOp,
                    "/tabunbound", null).isEmpty(), "");
            var grant = sender.base.addAttachment(plugin, permission, true);
            check("grant reflected immediately in tree and suggestions", visible.test(true), "");
            grant.setPermission(permission, false);
            check("revoke reflected immediately in tree and suggestions", visible.test(false), "");
            grant.setPermission(permission, true);
            check("second grant", visible.test(true), "");
            sender.base.removeAttachment(grant);
            check("attachment removal", visible.test(false), "");
            command.setPermission(null);
            check("changed command permission", visible.test(true), "");
            command.setPermission(permission);
            check("restored command permission", visible.test(false), "");

            int count = map.getKnownCommands().size();
            map.register("probe", probeCommand(name, null));
            check("equal-size namespace replacement", count == map.getKnownCommands().size()
                    && CommandRegistry.tabComplete(sender, "/probe:", null).contains("probe:" + name)
                    && CommandRegistry.tabComplete(sender, "/tabsec", null).isEmpty(), "");
        } finally {
            sender.base.clearPermissions();
            CommandRegistry.clear();
        }
        var first = new SimpleCommandMap(server);
        var second = new SimpleCommandMap(server);
        first.register("", probeCommand(name, null));
        second.register("", probeCommand(name, permission));
        check("same sender and size, different command maps",
                TabCompletion.complete(nonOp, "/tabsec", null, first).candidates.contains(name)
                && TabCompletion.complete(nonOp, "/tabsec", null, second).candidates.isEmpty(), "");

        var backing = new java.util.HashMap<String, Command>();
        var large = new SimpleCommandMap(server, backing);
        for (int i = 0; i < TabCompletion.DEFAULT_LIMIT + 4; i++) {
            String label = "testcase" + i;
            backing.put(label, probeCommand(label, null));
        }
        backing.put("TESTCASE0", backing.get("testcase0"));
        backing.put("testcase0" + (char) 0xffff, backing.get("testcase0"));
        var result = TabCompletion.complete(nonOp, "/TESTCASE", null, large).candidates;
        check("limit after case folding and duplicate removal", result.size() == TabCompletion.DEFAULT_LIMIT
                && result.get(0).equals("TESTCASE0") && result.get(1).equals("testcase0" + (char) 0xffff), "");
        check("prefix ending in highest UTF-16 unit",
                TabCompletion.complete(nonOp, "/testcase0" + (char) 0xffff, null, large).candidates.size() == 1, "");
        try {
            result.clear();
            check("immutable result", false, "was mutable");
        } catch (UnsupportedOperationException expected) {
            check("immutable result", true, "");
        }
    }

    private static String fmt(final double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    /** 命令树文本里是否出现某字面量节点（{@code L\t...\tname} 七列格式的第 7 列）。 */
    private static boolean containsLiteral(final String tree, final String name) {
        for (final String line : tree.split("\\n")) {
            final String[] fields = line.split("\\t", -1);
            if (fields.length == 7 && "L".equals(fields[1]) && name.equals(fields[6])) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 断言

    private static void check(final String name, final boolean ok, final String detail) {
        total++;
        if (!ok) {
            failed++;
        }
        System.out.println("[tabtrim] " + (total < 10 ? "0" : "") + total + " "
                + (ok ? "PASS" : "FAIL") + " " + name + (ok ? "" : " (" + detail + ")"));
    }

    // ------------------------------------------------------------ 测试 sender

    /** 最小真实 {@link CommandSender}：权限 = 构造参数（OP/非 OP 两种视角）。 */
    private static class TestSender implements CommandSender {
        private final String name;
        private final boolean allow;
        private final Server server;
        private final org.bukkit.plugin.PluginManager permissions;

        TestSender(final String name, final boolean allow, final Server server) {
            this.name = name;
            this.allow = allow;
            this.server = server;
            this.permissions = (server == null) ? null : server.getPluginManager();
        }

        @Override public void sendMessage(final String message) {
            // 测试替身：补全自检不消费命令输出，无需捕获（不是空实现的占位）。
        }

        @Override public void sendMessage(final String... message) {
            // 测试替身：同上（补全自检不消费输出）。
        }

        @Override public void sendMessage(final UUID sender, final String message) {
            // 测试替身：同上（补全自检不消费输出）。
        }

        @Override public void sendMessage(final UUID sender, final String... message) {
            // 测试替身：同上（补全自检不消费输出）。
        }

        @Override public Server getServer() {
            return server;
        }

        @Override public String getName() {
            return name;
        }

        @Override public Spigot spigot() {
            return new Spigot(this);
        }

        @Override public Component name() {
            return Component.text(name);
        }

        @Override public boolean isPermissionSet(final String permission) {
            return false;
        }

        @Override public boolean isPermissionSet(final Permission permission) {
            return false;
        }

        @Override public boolean hasPermission(final String permission) {
            if (allow) {
                return true;
            }
            // 非 OP：真实权限默认值语义（Everyone 命令 TRUE → 可用；其余 OP → 不可用），
            // 与 PermissibleBase#hasPermission 的默认值路径一致（不是"一律 false"）。
            final Permission registered =
                    (permissions == null) ? null : permissions.getPermission(permission);
            return registered != null && registered.getDefault().getValue(false);
        }

        @Override public boolean hasPermission(final Permission permission) {
            return (permission != null) && hasPermission(permission.getName());
        }

        @Override public PermissionAttachment addAttachment(final Plugin plugin) {
            throw new UnsupportedOperationException("TestSender: no attachment subsystem");
        }

        @Override public PermissionAttachment addAttachment(final Plugin plugin, final int ticks) {
            throw new UnsupportedOperationException("TestSender: no attachment subsystem");
        }

        @Override public PermissionAttachment addAttachment(final Plugin plugin, final String permission,
                                                          final boolean value) {
            throw new UnsupportedOperationException("TestSender: no attachment subsystem");
        }

        @Override public PermissionAttachment addAttachment(final Plugin plugin, final String permission,
                                                          final boolean value, final int ticks) {
            throw new UnsupportedOperationException("TestSender: no attachment subsystem");
        }

        @Override public void removeAttachment(final PermissionAttachment attachment) {
            throw new UnsupportedOperationException("TestSender: no attachment subsystem");
        }

        @Override public void recalculatePermissions() {
            // 权限判定由 allow 字段固定（测试 sender 语义）。
        }

        @Override public Set<PermissionAttachmentInfo> getEffectivePermissions() {
            return java.util.Collections.emptySet();
        }

        @Override public boolean isOp() {
            return allow;
        }

        @Override public void setOp(final boolean value) {
            // 测试 sender 的权限是构造参数，不允许运行期改动。
        }
    }
}
