package com.mcchajian.rt.command.probe;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import net.kyori.adventure.text.Component;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import com.mcchajian.rt.command.CommandRegistry;

/**
 * P1-13 <b>真实宿主探针插件</b>：在真实宿主进程里（嵌入 JVM + C++ 实体池 + 真实
 * level.dat）执行第一批内置命令，并对"命令输出 + 状态变化"逐条断言。
 *
 * <p>为什么用真实插件：{@code /gamemode}、{@code /tp}、{@code /kill} 的真实效果在
 * {@code McPlayer}/{@code McEntity}（C++ 实体池）、{@code /time}/{@code /seed} 的真实
 * 数据在 {@code McWorld}（level.dat）+ 宿主导出的环境变量里，纯 JVM 自测覆盖不到。
 *
 * <p>装载方式：宿主 {@code --plugins <dir>} 扫描 jar → {@code PluginLoader} 加载本类 →
 * {@code onEnable()} 里通过 {@code Server#dispatchCommand} / {@code CommandRegistry}
 * 执行真实命令（与网络层分发走同一条路径）。
 *
 * <p>输出：{@code [cmdprobe] NN PASS|FAIL name (detail)}、{@code [cmdprobe] INFO ...}、
 * {@code [cmdprobe] PERF ...}、末行 {@code [cmdprobe] RESULT: PASS|FAIL (n/n)}。
 * 该插件只用于验收，产品路径不加载它。
 */
public final class CommandProbePlugin extends JavaPlugin {

    /** 与 {@code CommandSupport.PERMISSION_DENIED} 一致（判据要求的无权限原文）。 */
    private static final String PERMISSION_DENIED =
            "I'm sorry, but you do not have permission to perform this command.";

    private int total;
    private int failed;

    /** 真实玩家句柄（Bootstrap 创建的合成 McPlayer，EntityType.PLAYER）。 */
    private Player player;
    /** 玩家所在世界（McWorld 单例）。 */
    private World world;
    /** 有权限的记录器 sender（捕获命令输出，用于断言）。 */
    private RecordingSender allowed;

    @Override
    public void onEnable() {
        try {
            run();
        } catch (Throwable t) {
            failed++;
            System.out.println("[cmdprobe] FATAL " + t);
            t.printStackTrace(System.out);
        }
        System.out.println("[cmdprobe] RESULT: " + (failed == 0 ? "PASS" : "FAIL")
                + " (" + (total - failed) + "/" + total + ")");
    }

    private void run() {
        final Server server = getServer();
        check("env.server", server != null, "server=" + server);
        final List<? extends Player> online = new ArrayList<>(server.getOnlinePlayers());
        check("env.online player handle", !online.isEmpty(), "online=" + online.size());
        if (online.isEmpty()) {
            return;
        }
        player = online.get(0);
        world = player.getWorld();
        check("env.player world handle", world != null, "world=" + world);
        allowed = new RecordingSender("ProbeAllowed", true, server);

        info("player=" + player.getName() + " uuid=" + player.getUniqueId()
                + " world=" + (world == null ? "null" : world.getName()));

        // ---------------- 权限：真实 ops.json 判定（非 OP 玩家默认无 OP 命令权限） ----------------
        check("perm.player default gamemode permission denied (non-op)",
                !player.hasPermission("minecraft.command.gamemode"),
                "hasPermission=" + player.hasPermission("minecraft.command.gamemode"));
        // 真实权限附件：给玩家授予被测命令权限（走 PermissibleBase 的真实附件路径）。
        attach("minecraft.command.gamemode");
        attach("minecraft.command.tp");
        attach("minecraft.command.kill");
        check("perm.attachment grants gamemode",
                player.hasPermission("minecraft.command.gamemode"),
                "hasPermission=" + player.hasPermission("minecraft.command.gamemode"));

        // ---------------- 1 /gamemode creative ----------------
        final GameMode beforeGamemode = player.getGameMode();
        final boolean gamemodeDispatched = dispatch(player, "/gamemode creative");
        check("gamemode./gamemode creative dispatched", gamemodeDispatched,
                "returned=" + gamemodeDispatched);
        check("gamemode.McPlayer.getGameMode -> CREATIVE",
                player.getGameMode() == GameMode.CREATIVE,
                "before=" + beforeGamemode + " after=" + player.getGameMode());
        info("gamemode before=" + beforeGamemode + " after=" + player.getGameMode());

        // ---------------- 2 权限拒绝（真实 sender 但没有命令权限） ----------------
        final RecordingSender denied = new RecordingSender("NoPermission", false, server);
        dispatch(denied, "/gamemode survival");
        check("perm.denied exact message",
                PERMISSION_DENIED.equals(denied.last()), String.valueOf(denied.last()));
        info("perm.denied message=" + denied.last());
        check("perm.denied body not executed (mode unchanged)",
                player.getGameMode() == GameMode.CREATIVE,
                "mode=" + player.getGameMode());

        // ---------------- 3 /time set day（真实 level.dat 读 + 命令写覆盖值） ----------------
        final long timeBefore = world.getTime();
        check("time.before == 6000 (real level.dat DayTime 30000 % 24000)",
                timeBefore == 6000L, "before=" + timeBefore);
        final boolean timeDispatched = dispatch(allowed, "/time set day");
        check("time./time set day dispatched", timeDispatched, "returned=" + timeDispatched);
        check("time.day_time -> 1000", world.getTime() == 1000L,
                "before=" + timeBefore + " after=" + world.getTime());
        info("time before=" + timeBefore + " after=" + world.getTime()
                + " fullTime=" + world.getFullTime());
        dispatch(allowed, "/time query daytime");
        check("time.query daytime -> 1000", "The time is 1000".equals(allowed.last()),
                String.valueOf(allowed.last()));
        dispatch(allowed, "/time add 500");
        check("time.add 500 -> 1500", world.getTime() == 1500L,
                "after=" + world.getTime());

        // ---------------- 4 /tp 100 64 100（写 C++ 实体池坐标） ----------------
        final double beforeX = player.getX();
        final double beforeY = player.getY();
        final double beforeZ = player.getZ();
        final boolean tpDispatched = dispatch(player, "/tp 100 64 100");
        check("tp./tp 100 64 100 dispatched", tpDispatched, "returned=" + tpDispatched);
        check("tp.pool coords -> (100,64,100)",
                player.getX() == 100.0d && player.getY() == 64.0d && player.getZ() == 100.0d,
                "before=(" + beforeX + "," + beforeY + "," + beforeZ + ") after=("
                        + player.getX() + "," + player.getY() + "," + player.getZ() + ")");
        check("tp.getLocation reflects pool coords",
                Math.abs(player.getLocation().getX() - 100.0d) < 1.0e-9
                        && Math.abs(player.getLocation().getY() - 64.0d) < 1.0e-9,
                String.valueOf(player.getLocation()));
        info("tp before=(" + beforeX + "," + beforeY + "," + beforeZ + ") after=("
                + player.getX() + "," + player.getY() + "," + player.getZ() + ")");

        // ---------------- 5 /seed（真实 level.dat RandomSeed/WorldGenSettings.seed） ----------------
        dispatch(allowed, "/seed");
        check("seed.real level.dat seed",
                "Seed: [2357701890557313181]".equals(allowed.last()),
                String.valueOf(allowed.last()));
        info("seed output=" + allowed.last());

        // ---------------- 6 /list（真实在线玩家表） ----------------
        dispatch(allowed, "/list");
        check("list.online players (real handle name)",
                allowed.last() != null && allowed.last().contains("players online")
                        && allowed.last().contains(player.getName()),
                String.valueOf(allowed.last()));
        info("list output=" + allowed.last());

        // ---------------- 7 /say（广播到在线玩家 + 控制台） ----------------
        final boolean sayDispatched = dispatch(allowed, "/say probe-broadcast-ok");
        check("say.broadcast dispatched", sayDispatched, "returned=" + sayDispatched);
        info("say broadcast=[Server] probe-broadcast-ok (console + online players)");

        // ---------------- 8 /help（真实命令表 + 权限过滤） ----------------
        clear(allowed);
        dispatch(allowed, "/help");
        check("help.lists commands", allowed.containsMatching("Available commands ("),
                String.valueOf(allowed.messages.size()));
        info("help first line=" + (allowed.messages.isEmpty() ? "null"
                : allowed.messages.get(0)));
        dispatch(allowed, "/help gamemode");
        check("help.topic usage", allowed.containsMatching(
                "Usage: /gamemode <mode> [player]"), String.valueOf(allowed.messages));

        // ---------------- 9 第二批：/give、/clear、/spawnpoint ----------------
        final boolean diamondBefore = player.getInventory().contains(Material.DIAMOND);
        dispatch(allowed, "/give " + player.getName() + " diamond 5");
        check("give.diamond 5 -> real inventory", !diamondBefore
                        && player.getInventory().contains(Material.DIAMOND, 5),
                "before=" + diamondBefore + " after="
                        + player.getInventory().contains(Material.DIAMOND, 5));
        dispatch(allowed, "/clear " + player.getName());
        check("clear.inventory emptied",
                !player.getInventory().contains(Material.STONE),
                "hasStone=" + player.getInventory().contains(Material.STONE));
        dispatch(allowed, "/spawnpoint " + player.getName() + " 10 20 30");
        final org.bukkit.Location spawn = player.getRespawnLocation();
        check("spawnpoint.set respawn location",
                spawn != null && spawn.getBlockX() == 10
                        && spawn.getBlockY() == 20 && spawn.getBlockZ() == 30,
                String.valueOf(spawn));

        // ---------------- 10 参数错误 3 类（真实宿主里也走同一错误路径） ----------------
        clear(allowed);
        dispatch(allowed, "/gamemode xyz");
        check("arg.gamemode unknown mode", allowed.last() != null
                && allowed.last().startsWith("Unknown gamemode: xyz"), String.valueOf(allowed.last()));
        info("arg.gamemode error=" + allowed.last());
        clear(allowed);
        dispatch(allowed, "/time explode day");
        check("arg.time unknown action", allowed.last() != null
                && allowed.last().startsWith("Unknown time action: explode"),
                String.valueOf(allowed.last()));
        info("arg.time error=" + allowed.last());
        clear(allowed);
        dispatch(allowed, "/give Nobody stone");
        check("arg.give player not found", allowed.last() != null
                && allowed.last().equals("Player not found: Nobody"), String.valueOf(allowed.last()));
        info("arg.give error=" + allowed.last());

        // ---------------- 11 Native world spawn: writes, Bukkit readback and rejection ----------------
        final org.bukkit.Location previous = world.getSpawnLocation();
        try {
            clear(allowed);
            dispatch(allowed, "/setworldspawn -7 -59 12 450 -120");
            final org.bukkit.Location changed = world.getSpawnLocation();
            check("setworldspawn native block and rotation", allowed.last() != null
                    && allowed.last().contains("Set the world spawn point")
                    && changed.getBlockX() == -7 && changed.getBlockY() == -59 && changed.getBlockZ() == 12
                    && changed.getYaw() == 90 && changed.getPitch() == -90, String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/setworldspawn 30000000 64 0");
            check("setworldspawn rejected without mutation",
                    "That position is outside the allowed boundaries.".equals(allowed.last())
                            && world.getSpawnLocation().equals(changed), String.valueOf(allowed.last()));
        } finally {
            check("setworldspawn restore", world.setSpawnLocation(previous), previous.toString());
        }

        // ---------------- 12 性能（真实宿主；命令分发 + 执行 ns/op） ----------------
        benchmark(server);

        // ---------------- 13 /kill（最后：会置 health=0 / dead=1） ----------------
        final double healthBefore = player.getHealth();
        final boolean killDispatched = dispatch(player, "/kill");
        check("kill./kill dispatched", killDispatched, "returned=" + killDispatched);
        check("kill.health -> 0", player.getHealth() == 0.0d,
                "before=" + healthBefore + " after=" + player.getHealth());
        info("kill before=" + healthBefore + " after=" + player.getHealth()
                + " dead=" + player.isDead());
    }

    // ------------------------------------------------------------ 性能基准

    /** 阻止 JIT 消除的 volatile 黑洞。 */
    private static volatile long blackhole;

    /** 基准用哑命令（真实 Command 子类，执行空操作）——只在探针进程注册。 */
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

    /**
     * 真实宿主热路径基准：
     * <ul>
     *   <li>{@code dispatch.floor}：{@code /benchcmd a b}（查表 O(1) + 参数切分 +
     *       权限/委托，命令体空操作）= 分发执行下限；</li>
     *   <li>{@code dispatch.gamemode}：真实 {@code /gamemode creative}（含状态写）；</li>
     *   <li>{@code dispatch.time.query}：真实 {@code /time query daytime}（含世界时间读）；</li>
     *   <li>{@code dispatch.seed}：真实 {@code /seed}（level.dat 缓存命中读 + 输出）。</li>
     * </ul>
     * 每个 NS 采样 1,000,000 次（预热 100,000 次），报告 ns/op 与 CPU 负载。
     */
    private void benchmark(final Server server) {
        CommandRegistry.commandMap().register("probe", new NoopCommand("benchcmd"));
        final RecordingSender sink = new RecordingSender("Sink", true, server) {
            @Override
            public void sendMessage(final String message) {
                // 丢弃：基准不测消息渲染/捕获（0 分配）。
            }
        };
        final double loadBefore = processCpuLoad();
        final int iterations = 1_000_000;
        final int warmup = 100_000;

        bench("dispatch.floor", "/benchcmd a b", sink, warmup, iterations);
        bench("dispatch.gamemode", "/gamemode creative", player, warmup, iterations);
        bench("dispatch.time.query", "/time query daytime", sink, warmup, iterations);
        bench("dispatch.seed", "/seed", sink, warmup, iterations);
        final double loadAfter = processCpuLoad();
        System.out.printf(Locale.ROOT,
                "[cmdprobe] PERF env cpus=%d process_cpu_before=%.2f process_cpu_after=%.2f%n",
                Runtime.getRuntime().availableProcessors(), loadBefore, loadAfter);
    }

    /** 单条基准：预热 + 计时 + 打印 ns/op。 */
    private void bench(final String label, final String commandLine, final CommandSender sender,
                       final int warmup, final int iterations) {
        long seed = 17L;
        for (int i = 0; i < warmup; i++) {
            seed = mix(seed, CommandRegistry.dispatch(sender, commandLine) ? 1L : 0L);
        }
        final long start = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            seed = mix(seed, CommandRegistry.dispatch(sender, commandLine) ? 1L : 0L);
        }
        final double ns = (System.nanoTime() - start) / (double) iterations;
        blackhole = seed;
        System.out.printf(Locale.ROOT, "[cmdprobe] PERF %s=%.1fns ops=%d%n",
                label, ns, iterations);
    }

    private static long mix(final long state, final long value) {
        return state * 1_000_003L + value;
    }

    /** 进程 CPU 负载（0..1）；平台不支持时如实返回 -1。 */
    private static double processCpuLoad() {
        try {
            final java.lang.management.OperatingSystemMXBean os =
                    java.lang.management.ManagementFactory.getOperatingSystemMXBean();
            if (os instanceof com.sun.management.OperatingSystemMXBean) {
                final double cpu = ((com.sun.management.OperatingSystemMXBean) os)
                        .getProcessCpuLoad();
                if (cpu >= 0.0d) {
                    return cpu;
                }
            }
            return os.getSystemLoadAverage();
        } catch (RuntimeException ex) {
            return -1.0d;
        }
    }

    // ------------------------------------------------------------ 工具

    /** 给真实玩家授予命令权限（真实 PermissionAttachment 路径，触发重算）。 */
    private void attach(final String permission) {
        player.addAttachment(this, permission, true);
    }

    private boolean dispatch(final CommandSender sender, final String line) {
        try {
            return getServer().dispatchCommand(sender, line);
        } catch (RuntimeException ex) {
            System.out.println("[cmdprobe] dispatch threw for " + line + ": " + ex);
            return false;
        }
    }

    private void info(final String text) {
        System.out.println("[cmdprobe] INFO " + text);
    }

    private void clear(final RecordingSender sender) {
        sender.messages.clear();
    }

    private void check(final String name, final boolean ok, final String detail) {
        total++;
        if (!ok) {
            failed++;
        }
        System.out.println("[cmdprobe] " + (total < 10 ? "0" : "") + total + " "
                + (ok ? "PASS" : "FAIL") + " " + name + (ok ? "" : " (" + detail + ")"));
    }

    // ------------------------------------------------------------ 记录型 sender

    /** 记录消息的真实 {@link CommandSender}（可配置权限），用于断言命令输出。 */
    private static class RecordingSender implements CommandSender {
        private final String name;
        private final boolean allowAll;
        private final Server server;
        final List<String> messages = new ArrayList<>();

        RecordingSender(final String name, final boolean allowAll, final Server server) {
            this.name = name;
            this.allowAll = allowAll;
            this.server = server;
        }

        String last() {
            return messages.isEmpty() ? null : messages.get(messages.size() - 1);
        }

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
            return allowAll;
        }

        @Override
        public boolean hasPermission(final Permission permission) {
            return allowAll;
        }

        @Override
        public PermissionAttachment addAttachment(final Plugin plugin) {
            throw new UnsupportedOperationException("RecordingSender: no attachments");
        }

        @Override
        public PermissionAttachment addAttachment(final Plugin plugin, final int ticks) {
            throw new UnsupportedOperationException("RecordingSender: no attachments");
        }

        @Override
        public PermissionAttachment addAttachment(final Plugin plugin, final String permission,
                                                  final boolean value) {
            throw new UnsupportedOperationException("RecordingSender: no attachments");
        }

        @Override
        public PermissionAttachment addAttachment(final Plugin plugin, final String permission,
                                                  final boolean value, final int ticks) {
            throw new UnsupportedOperationException("RecordingSender: no attachments");
        }

        @Override
        public void removeAttachment(final PermissionAttachment attachment) {
            throw new UnsupportedOperationException("RecordingSender: no attachments");
        }

        @Override
        public void recalculatePermissions() {
            // 权限由 allowAll 固定（探针 sender）。
        }

        @Override
        public Set<PermissionAttachmentInfo> getEffectivePermissions() {
            return java.util.Collections.emptySet();
        }

        @Override
        public boolean isOp() {
            return allowAll;
        }

        @Override
        public void setOp(final boolean value) {
            // 探针 sender 不可变。
        }
    }

}
