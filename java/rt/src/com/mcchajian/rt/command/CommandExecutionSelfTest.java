package com.mcchajian.rt.command;

import com.mcchajian.rt.bukkit.AttributeInstanceImpl;
import com.mcchajian.rt.command.builtin.BiomeTags;
import com.mcchajian.rt.command.builtin.FillBiomeCommand;
import com.mcchajian.rt.command.builtin.PlaceCommand;
import com.mcchajian.rt.recipe.RecipeBook;
import com.mcchajian.rt.recipe.RecipeBookDisplays;
import com.mcchajian.rt.recipe.RecipeRegistry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import net.kyori.adventure.text.Component;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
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
import com.mcchajian.rt.permission.OpsJsonSource;
import com.mcchajian.rt.permission.PermissionService;
import com.mcchajian.rt.inventory.Nbt;
import com.mcchajian.rt.playerdata.PlayerBans;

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
 *   <li>执行器注册：真实权限表 86 个内置命令名都有命令表条目（83 个真实执行器 +
 *       其余"明确报错"占位），别名 {@code ?}/{@code who}/{@code tell}/{@code w}/{@code xp}
 *       可分发给同一命令；</li>
 *   <li>权限：无权限 sender 执行 → 精确的 "I'm sorry, but you do not have permission..."
 *       且命令体<b>未被调用</b>；有权限 sender 正常进入；</li>
 *   <li>参数错误 3 类：未知模式（{@code Unknown gamemode}）、未知 action/value、
 *       目标玩家不存在（{@code Player not found}）、缺参数回 usage；</li>
 *   <li>验证 {@code /setworldspawn} 注册、权限及参数错误，未实现的 {@code /datapack} 仍明确报错；</li>
 *   <li>第三批真实执行器（纯 JVM 可验证部分）：setblock/fill 参数与"无世界"路径、
 *       gamerule 无世界路径、kick/ban/ban-ip/pardon/pardon-ip/banlist/whitelist 的
 *       数据源未绑定报错与参数错误、op/deop 用临时 ops.json 的真实写回/幂等/权限拒绝、
 *       plugins/version/reload/stop/save-all/effect/experience/xp/enchant/tellraw 的
 *       参数错误与纯 JVM 明确失败路径；</li>
 *   <li>{@code /help} 从真实命令表按权限生成列表/usage；{@code /list} 读真实在线玩家表；</li>
 *   <li>世界时间可写（{@code McWorld.setTime/setFullTime} 的真实覆盖值语义，
 *       未写入时读真实 level.dat；fixture 存在时校验 seed=2357701890557313181）；</li>
 *   <li>Tab 补全与执行共用同一条命令查找路径（gamemode/time/help/新命令固定枚举）；</li>
 *   <li>分发热路径性能：{@code CommandRegistry.dispatch} 的 ns/op 与查表下限。</li>
 * </ol>
 *
 * <p>输出格式：{@code [command] selftest NN PASS|FAIL name (detail)}，末行
 * {@code [command] selftest RESULT: PASS (n/n)}；失败时 exit code = 1。
 */
public final class CommandExecutionSelfTest {

    /**
     * 期望有真实执行器的命令数：第一批 18 + 第二批 20 + 第三批 10 + 第四批 10
     * （bossbar/scoreboard/team/damage/clone/execute/random/locate/spreadplayers/item）
     * + 第五批 2（playsound 真实 0x73 音效包 / ride 真实 0x69 乘客侧车）
     * + 第六批 2（stopsound 真实 0x75 停止音效包 / particle 真实 0x2E 粒子包）
     * + 第七批 3（/jfr 真实 JFR 录制 / /perf 性能会话 / /timings tick 墙钟统计）
     * + 第八批 3（/function 数据包函数执行 / /return 返回值 / /schedule 定时函数）
     * + 第九批 1（/tick 世界 tick 冻结/单步/冲刺/速率/查询）
     * + 第十批 1（/datapack 世界数据包运行期启停，真实影响函数/标签查找）
     * + 第十一批 1（/loot 战利品表真实求值 + give/spawn）
     * + 第十二批 1（/transfer 跨服转移：真实 Transfer 0x7F 包 + 断开）
     * + 13 旁观（/spectate 真实 Set Camera 0x5B）
     * + 14 属性（/attribute 真实属性模型 + UpdateAttributes 0x81 + max_health 效果）
     * + 15 空闲踢出（/setidletimeout native 空闲计时 + Disconnect 0x20）
     * + 16 调试/发布（/debug 真实 tick 分析器；/publish 专用服已托管端口语义）
     * + 17 群系填充（/fillbiome 量化 cell 覆盖 + 区块重发 + biomes.dat 持久化）
     * + 18 NBT 数据（/data：命令存储全量 + 玩家实体 NBT 只读子集）
     * + 19 配方书（/recipe：Paper 抓包 display 元数据，1470 配方 / 1458 显示）
     * + 20 结构模板放置（/place template：数据包 + 模组 jar 模板真实写入世界；最后一个占位命令清零）。
     * 加上 setworldspawn：原生世界更新、广播及持久化由 worldspawn_probe.py 验证。
     */
    private static final int EXPECTED_IMPLEMENTED = 83;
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

    private static final class StorageSandbox implements AutoCloseable {
        private static final String PROPERTY = "mcchajian.storage.dir";
        private final String previous = System.getProperty(PROPERTY);
        private final Path directory;

        StorageSandbox() {
            try {
                directory = Files.createTempDirectory("mcchajian-data-selftest");
            } catch (final java.io.IOException ex) {
                throw new IllegalStateException("cannot create data selftest temp dir", ex);
            }
            System.setProperty(PROPERTY, directory.toString());
            CommandStorage.resetForTest();
        }

        @Override
        public void close() {
            if (previous == null) System.clearProperty(PROPERTY);
            else System.setProperty(PROPERTY, previous);
            CommandStorage.resetForTest();
            try (var walk = Files.walk(directory)) {
                for (final Path file : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(file);
                }
            } catch (final java.io.IOException ex) {
                System.err.println("[command] cannot remove temporary data directory: " + ex);
            }
        }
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
        // 第 162 轮（round 117）：显式枚举 86 个已知名，断言全部落到真实执行器
        // （无 UnimplementedCommand 占位；旧“48 占位”口径的机器可验证收尾）。
        int realExecutors = 0;
        for (final String name : BuiltinCommands.knownNames(server)) {
            final Command command = map.getCommand(name);
            if (command instanceof com.mcchajian.rt.command.builtin.BuiltinCommandAdapter adapter
                    && !(adapter.builtin() instanceof UnimplementedCommand)) {
                realExecutors++;
            }
        }
        check("registry.86 names all real executors (none Unimplemented)",
                realExecutors == EXPECTED_KNOWN_NAMES,
                "real=" + realExecutors);
        check("registry.gamemode adapter",
                map.getCommand("gamemode")
                        instanceof com.mcchajian.rt.command.builtin.BuiltinCommandAdapter,
                String.valueOf(map.getCommand("gamemode")));
        check("registry.stopsound real executor (not Unimplemented)",
                map.getCommand("stopsound")
                        instanceof com.mcchajian.rt.command.builtin.BuiltinCommandAdapter
                        && !(((com.mcchajian.rt.command.builtin.BuiltinCommandAdapter)
                        map.getCommand("stopsound")).builtin() instanceof UnimplementedCommand),
                String.valueOf(map.getCommand("stopsound")));
        check("registry.particle real executor (not Unimplemented)",
                map.getCommand("particle")
                        instanceof com.mcchajian.rt.command.builtin.BuiltinCommandAdapter
                        && !(((com.mcchajian.rt.command.builtin.BuiltinCommandAdapter)
                        map.getCommand("particle")).builtin() instanceof UnimplementedCommand),
                String.valueOf(map.getCommand("particle")));
        check("registry.setworldspawn real executor and permission",
                map.getCommand("setworldspawn") instanceof com.mcchajian.rt.command.builtin.BuiltinCommandAdapter adapter
                        && adapter.builtin() instanceof com.mcchajian.rt.command.builtin.SetWorldSpawnCommand
                        && "minecraft.command.setworldspawn".equals(adapter.getPermission()),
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

        // ---------------- 7 世界出生点：权限、1.21.11 双角度语法、无世界时不伪造成功 ----------------
        expectContains(denied, "setworldspawn.permission", "/setworldspawn 1 2 3", "do not have permission");
        expectContains(allowed, "setworldspawn.incomplete pos", "/setworldspawn 1 2", "Usage: /setworldspawn");
        expectContains(allowed, "setworldspawn.incomplete rotation", "/setworldspawn 1 2 3 90",
                "Usage: /setworldspawn");
        expectContains(allowed, "setworldspawn.no world", "/setworldspawn", "No world is available.");
        expectContains(allowed, "setworldspawn.no world with rotation", "/setworldspawn 1 2 3 90 0",
                "No world is available.");
        // 最后一个显式占位（place）已于第 34 轮实现：86 个已知命令名不再有占位命令。

        // ---------------- 7a 第三批命令：已实现（真实执行器，不再是 Unimplemented） ----------------
        clear(allowed);
        dispatch(allowed, "/title Nobody title hello");
        check("title.missing player explicit",
                "Player not found: Nobody".equals(allowed.last()), String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/title @a title hello");
        check("title.selector empty explicit",
                allowed.last() != null && allowed.last().contains("No player was found matching @a"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "title.unknown action", "/title Nobody explode hi",
                "Unknown title action: explode");
        expectContains(allowed, "teammsg.console player-only", "/teammsg hi",
                "You must be a player");
        expectContains(allowed, "tag.missing player", "/tag Nobody list",
                "Player not found: Nobody");
        expectContains(allowed, "tag.unknown action", "/tag Nobody explode x",
                "Unknown tag action: explode");
        clear(allowed);
        dispatch(allowed, "/defaultgamemode xyz");
        check("defaultgamemode.unknown mode",
                allowed.last() != null && allowed.last().startsWith("Unknown gamemode: xyz"),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/defaultgamemode creative");
        check("defaultgamemode sets runtime default",
                server.getDefaultGameMode() == GameMode.CREATIVE
                        && allowed.last() != null
                        && allowed.last().contains("Set the default game mode to Creative mode"),
                "mode=" + server.getDefaultGameMode() + " got=" + allowed.last());
        clear(allowed);
        dispatch(allowed, "/save-off");
        check("save-off records state off",
                !com.mcchajian.rt.command.builtin.AutoSaveState.isEnabled()
                        && allowed.last() != null
                        && allowed.containsMatching("Automatic saving is now turned off"),
                "enabled=" + com.mcchajian.rt.command.builtin.AutoSaveState.isEnabled()
                        + " got=" + allowed.last());
        clear(allowed);
        dispatch(allowed, "/save-on");
        check("save-on records state on",
                com.mcchajian.rt.command.builtin.AutoSaveState.isEnabled()
                        && allowed.containsMatching("Automatic saving is now turned on"),
                "enabled=" + com.mcchajian.rt.command.builtin.AutoSaveState.isEnabled()
                        + " got=" + allowed.last());
        clear(allowed);
        dispatch(allowed, "/tps");
        check("tps real sample or explicit unbound (never fake 20.0)",
                allowed.last() != null && (allowed.last().contains("TPS sampling started at tick")
                        || allowed.last().contains("TPS data source unavailable")),
                String.valueOf(allowed.last()));
        expectContains(allowed, "trigger.console player-only", "/trigger foo",
                "Only players can use /trigger");
        expectContains(allowed, "summon.unknown type", "/summon notatype",
                "Unknown entity type: notatype");
        expectContains(allowed, "summon.console requires coordinates", "/summon pig",
                "You must specify coordinates");

        // ---------------- 7a-2 第四批（bossbar/scoreboard/team/damage/clone/execute/random/locate/spreadplayers/item） ----------------
        clear(allowed);
        dispatch(allowed, "/bossbar add testbar Test Bossbar");
        check("bossbar.add creates keyed bar",
                allowed.containsMatching("Created bossbar 'minecraft:testbar'"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "bossbar.set color", "/bossbar set testbar color red",
                "Set color of bossbar 'minecraft:testbar' to red");
        expectContains(allowed, "bossbar.set style", "/bossbar set testbar style segmented_6",
                "Set style of bossbar 'minecraft:testbar' to segmented_6");
        expectContains(allowed, "bossbar.set max", "/bossbar set testbar max 200",
                "Set max of bossbar 'minecraft:testbar' to 200");
        expectContains(allowed, "bossbar.set value", "/bossbar set testbar value 50",
                "Set value of bossbar 'minecraft:testbar' to 50");
        expectContains(allowed, "bossbar.get value", "/bossbar get testbar value",
                "Bossbar 'minecraft:testbar' value = 50");
        expectContains(allowed, "bossbar.get max", "/bossbar get testbar max",
                "Bossbar 'minecraft:testbar' max = 200");
        expectContains(allowed, "bossbar.list", "/bossbar list", "minecraft:testbar");
        expectContains(allowed, "bossbar.remove", "/bossbar remove testbar",
                "Removed bossbar 'minecraft:testbar'");
        expectContains(allowed, "bossbar.get missing", "/bossbar get testbar value",
                "No bossbar exists with id 'minecraft:testbar'");

        expectContains(allowed, "scoreboard.objectives add", "/scoreboard objectives add sbprobe dummy",
                "Added objective 'sbprobe' with criteria 'dummy'");
        expectContains(allowed, "scoreboard.players set", "/scoreboard players set FakePlayer sbprobe 5",
                "Set FakePlayer's score on 'sbprobe' to 5");
        expectContains(allowed, "scoreboard.players add", "/scoreboard players add FakePlayer sbprobe 3",
                "now 8");
        expectContains(allowed, "scoreboard.players get", "/scoreboard players get FakePlayer sbprobe",
                "Score for FakePlayer on 'sbprobe' is 8");
        expectContains(allowed, "scoreboard.players remove", "/scoreboard players remove FakePlayer sbprobe 2",
                "now 6");
        expectContains(allowed, "scoreboard.players list entry", "/scoreboard players list FakePlayer",
                "sbprobe=6");
        expectContains(allowed, "scoreboard.players reset", "/scoreboard players reset FakePlayer sbprobe",
                "Reset score for FakePlayer on 'sbprobe'");
        expectContains(allowed, "scoreboard.operation.source", "/scoreboard players set Right sbprobe 3",
                "to 3");
        for (var row : new String[][] {{"=", "3"}, {"+=", "-4"}, {"-=", "-10"}, {"*=", "-21"},
                {"/=", "-3"}, {"%=", "2"}, {"<", "-7"}, {">", "3"}, {"><", "3"}}) {
            dispatch(allowed, "/scoreboard players set Left sbprobe -7");
            expectContains(allowed, "scoreboard.operation " + row[0],
                    "/scoreboard players operation Left sbprobe " + row[0] + " Right sbprobe", "to " + row[1]);
            check("scoreboard.operation.result " + row[0], CommandResults.lastSuccess()
                    && CommandResults.lastOrDefault(false) == Integer.parseInt(row[1]),
                    String.valueOf(CommandResults.last()));
        }
        expectContains(allowed, "scoreboard.operation.swap.source", "/scoreboard players get Right sbprobe",
                "is -7");
        expectContains(allowed, "scoreboard.operation.alias", "/scoreboard players operation Left sbprobe += Left sbprobe",
                "to 6");
        expectContains(allowed, "scoreboard.operation.zero", "/scoreboard players operation Left sbprobe /= Absent sbprobe",
                "Cannot divide by zero");
        check("scoreboard.operation.zero failed", !CommandResults.lastSuccess(), String.valueOf(CommandResults.last()));
        expectContains(allowed, "scoreboard.operation.zero.unchanged", "/scoreboard players get Left sbprobe", "is 6");
        expectContains(allowed, "scoreboard.operation.zero.no source", "/scoreboard players get Absent sbprobe", "not set");
        expectContains(allowed, "scoreboard.operation.reject", "/scoreboard players operation Left sbprobe ^= Right sbprobe",
                "Invalid operation");
        expectContains(allowed, "scoreboard.enable.reject", "/scoreboard players enable Right sbprobe",
                "not a trigger objective");
        dispatch(allowed, "/scoreboard players set Right sbprobe 1");
        dispatch(allowed, "/scoreboard players set Left sbprobe 2147483647");
        expectContains(allowed, "scoreboard.operation.wrap", "/scoreboard players operation Left sbprobe += Right sbprobe",
                "to -2147483648");
        expectContains(allowed, "scoreboard.operation.wildcard reset", "/scoreboard players reset * sbprobe", "Reset score");
        expectContains(allowed, "scoreboard.objectives setdisplay",
                "/scoreboard objectives setdisplay sidebar sbprobe",
                "Set display slot sidebar to objective 'sbprobe'");
        expectContains(allowed, "scoreboard.objectives clear display",
                "/scoreboard objectives setdisplay sidebar", "Cleared display slot sidebar");
        expectContains(allowed, "scoreboard.objectives list", "/scoreboard objectives list", "sbprobe(dummy)");
        expectContains(allowed, "scoreboard.objectives remove", "/scoreboard objectives remove sbprobe",
                "Removed objective 'sbprobe'");

        expectContains(allowed, "team.add", "/team add red [R]", "Added team 'red' with display name '[R]'");
        expectContains(allowed, "team.prefix", "/team prefix red [R]", "Set prefix of team 'red' to '[R]'");
        expectContains(allowed, "team.color", "/team color red red", "Set color of team 'red' to red");
        expectContains(allowed, "team.friendlyfire", "/team friendlyfire red false",
                "Set friendlyfire of team 'red' to false");
        expectContains(allowed, "team.option", "/team option red nametagvisibility never",
                "Set option nametagvisibility of team 'red' to never");
        expectContains(allowed, "team.list names", "/team list", "red(0)");
        expectContains(allowed, "team.list detail", "/team list red", "Team 'red':");
        checkTeamModifiers(allowed);
        expectContains(allowed, "team.remove", "/team remove red", "Removed team 'red'");

        expectContains(allowed, "damage.unknown cause", "/damage Nobody 4 bogus",
                "Unknown damage cause: bogus");
        expectContains(allowed, "damage.invalid amount", "/damage Nobody -1",
                "Invalid damage amount: -1");
        expectContains(allowed, "damage.missing player", "/damage Nobody 4",
                "Player not found: Nobody");

        expectContains(allowed, "clone.usage", "/clone 0 0 0 1 1 1 2 2", "Usage: /clone");
        expectContains(allowed, "clone.unknown mode", "/clone 0 0 0 0 0 0 1 1 1 bogus",
                "Unknown clone mode: bogus");
        expectContains(allowed, "clone.invalid coord", "/clone 0 0 0 0 0 0 x 1 1",
                "Invalid coordinate: x");

        clear(allowed);
        dispatch(allowed, "/execute run tps");
        check("execute.run dispatches inner command",
                allowed.last() != null && allowed.last().contains("TPS"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "execute.as missing player", "/execute as Nobody run tps",
                "No player was found matching Nobody");
        expectContains(allowed, "execute.unsupported subcommand", "/execute bogus",
                "Unsupported execute subcommand: bogus");
        expectContains(allowed, "execute.positioned console", "/execute positioned 1 2 3 run tps",
                "TPS");
        expectContains(allowed, "execute.positioned console relative without source",
                "/execute positioned ~ 2 3 run tps", "without a source position");
        expectContains(allowed, "execute.positioned no fabricated player",
                "/execute positioned 1 2 3 run tp ~ ~ ~", "You must specify a player");
        expectContains(allowed, "execute.positioned missing target",
                "/execute positioned as Nobody run tps", "No player was found matching Nobody");
        expectContains(allowed, "execute.at missing target", "/execute at Nobody run tps",
                "No player was found matching Nobody");
        expectContains(allowed, "execute.positioned inherited end dimension",
                "/execute in the_end positioned 0 256 0 run execute run data get block ~ ~ ~",
                "That position is out of this world!");
        expectContains(allowed, "execute.positioned scaled nether boundary",
                "/execute in the_nether positioned 3750000 20 12 run execute in overworld run data get block ~ ~ ~",
                "That position is out of this world!");
        expectContains(allowed, "execute.positioned scale no double application",
                "/execute in the_nether positioned 3749999 20 12 run execute in overworld run data get block ~ ~ ~",
                "Block-entity NBT data source unavailable");
        expectContains(allowed, "execute.positioned nested local coordinates",
                "/execute in the_nether positioned 3 254.9 1 align y rotated 0 -90 run execute run data get block ^ ^ ^2",
                "That position is out of this world!");
        expectContains(allowed, "execute.positioned nested fillbiome",
                "/execute positioned 1 4 3 rotated 90 0 run fillbiome ^ ^ ^ ~ ~ ~ minecraft:desert",
                "Biome registry is unavailable");
        expectContains(allowed, "execute.positioned no leaked position",
                "/execute in the_nether run data get block ~ ~ ~", "require a position source");
        expectContains(allowed, "execute.dimension nested unsupported",
                "/execute in the_nether run execute run weather clear", "supports only");

        expectContains(allowed, "random.value single", "/random value 5",
                "The random value is 5 (range 5..5)");
        clear(allowed);
        dispatch(allowed, "/random roll 3 7");
        check("random.roll in range",
                allowed.last() != null && allowed.last().startsWith("Random value is ")
                        && allowed.last().contains("range 3..7"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "random.invalid range", "/random roll 6..1",
                "Invalid range: minimum (6) is greater than maximum (1)");
        expectContains(allowed, "random.unknown action", "/random bogus 1..2",
                "Unknown random action: bogus");

        expectContains(allowed, "locate.unknown biome", "/locate biome notabiome",
                "Unknown biome: notabiome");
        expectContains(allowed, "locate.structure unknown", "/locate structure village",
                "Unknown structure: village");
        expectContains(allowed, "locate.structure known unindexed",
                "/locate structure minecraft:mineshaft_mesa",
                "Structure minecraft:mineshaft_mesa is known but not indexed");
        expectContains(allowed, "locate.structure unknown tag",
                "/locate structure #unknown_tag", "Unknown structure tag");
        expectContains(allowed, "locate.structure known unindexed tag",
                "/locate structure #on_taiga_village_maps", "known but not indexed");
        for (String key : java.util.List.of("mineshaft", "stronghold", "trial_chambers",
                "ancient_city", "fortress", "bastion_remnant", "nether_fossil", "end_city",
                "nether_fortress", "jungle_temple", "woodland_mansion", "ocean_monument")) {
            expectContains(allowed, "locate.structure no world " + key,
                    "/locate structure minecraft:" + key, "No world is available.");
        }
        for (String tag : java.util.List.of("village", "dolphin_located", "eye_of_ender_located",
                "on_ocean_explorer_maps", "mineshaft", "ruined_portal", "on_trial_chambers_maps")) {
            expectContains(allowed, "locate.structure tag no world " + tag,
                    "/locate structure #minecraft:" + tag, "No world is available.");
        }
        expectContains(allowed, "locate.usage", "/locate", "Usage: /locate");

        expectContains(allowed, "spreadplayers.invalid respectTeams",
                "/spreadplayers 0 0 1 5 maybe Nobody", "Invalid respectTeams value: maybe");
        expectContains(allowed, "spreadplayers.spread > range",
                "/spreadplayers 0 0 5 1 true Nobody",
                "Spread distance (5.0) must not be greater than max range (1.0)");
        expectContains(allowed, "spreadplayers.under missing targets",
                "/spreadplayers 0 0 1 5 under 30 true", "Usage: /spreadplayers");
        expectContains(allowed, "spreadplayers.under invalid height",
                "/spreadplayers 0 0 1 5 under 3.5 true Nobody", "Invalid maximum height: 3.5");
        expectContains(allowed, "spreadplayers.under below build floor",
                "/spreadplayers 0 0 1 5 under -64 true Nobody", "Invalid maximum height: -64");
        expectContains(allowed, "spreadplayers.under valid height",
                "/spreadplayers 0 0 1 5 under -63 true Nobody", "Player not found: Nobody");
        expectContains(allowed, "spreadplayers.under invalid respectTeams",
                "/spreadplayers 0 0 1 5 under 120 maybe Nobody", "Invalid respectTeams value: maybe");
        expectContains(allowed, "spreadplayers.non-finite range",
                "/spreadplayers 0 0 1 Infinity false Nobody", "Invalid max range: Infinity");
        expectContains(allowed, "spreadplayers.non-finite center",
                "/spreadplayers 0 NaN 1 20 false Nobody", "Invalid center coordinate: NaN");
        expectContains(allowed, "spreadplayers.center at border",
                "/spreadplayers 30000000 0 1 20 false Nobody", "Invalid center coordinate: 30000000");
        expectContains(allowed, "spreadplayers.relative center needs an origin",
                "/spreadplayers ~ ~ 1 20 false Nobody", "Invalid center coordinate: ~");
        final var spread = new com.mcchajian.rt.command.builtin.SpreadPlayersCommand();
        check("spreadplayers.under completion",
                spread.tabComplete(allowed, new String[]{"0", "0", "1", "5", ""}).contains("under"),
                "missing under");
        check("spreadplayers.under team completion", spread.tabComplete(allowed,
                new String[]{"0", "0", "1", "5", "under", "120", ""}).equals(List.of("true", "false")),
                "missing team options");
        expectContains(allowed, "spreadplayers.missing player",
                "/spreadplayers 0 0 1 5 true Nobody", "Player not found: Nobody");

        checkSoundRegistry(server);
        checkPlayerSelectors(server);
        expectContains(allowed, "item.unknown action", "/item bogus", "Unknown item action: bogus");
        expectContains(allowed, "item.give missing player", "/item give Nobody stone",
                "Player not found: Nobody");
        expectContains(allowed, "item.replace missing player",
                "/item replace entity Nobody mainhand with stone", "Player not found: Nobody");
        expectContains(allowed, "item.clear missing player", "/item clear Nobody",
                "Player not found: Nobody");
        expectContains(allowed, "item.replace block no world",
                "/item replace block 1 2 3 container.0 with apple 4", "No world is available.");
        expectContains(allowed, "item.replace block invalid position",
                "/item replace block 1 invalid 3 container.0 with stone", "Invalid coordinate: invalid");
        expectContains(allowed, "item.replace block relative without context",
                "/item replace block ~ ~ ~ container.2 with stone", "Block coordinates require a position source");
        expectContains(allowed, "item.replace block invalid slot",
                "/item replace block 1 2 3 weapon.mainhand with stone", "Unknown container slot");
        expectContains(allowed, "item.replace block negative slot",
                "/item replace block 1 2 3 container.-1 with stone", "Unknown container slot");
        expectContains(allowed, "item.replace block partial position",
                "/item replace block 1 2 container.0 with stone", "Usage: /item");
        expectContains(allowed, "item.replace block missing material",
                "/item replace block 1 2 3 container.2 with", "Usage: /item");
        expectContains(allowed, "item.replace unbound self",
                "/item replace entity @s mainhand from block 1 2 3 container.0",
                "No player was found matching @s");
        final var itemTab = new com.mcchajian.rt.command.builtin.ItemCommand();
        check("item.target completion", itemTab.tabComplete(allowed, new String[]{"replace", ""})
                .containsAll(List.of("entity", "block")), "entity/block");
        check("item.block slot completion", itemTab.tabComplete(allowed,
                new String[]{"replace", "block", "~", "~", "~", ""})
                .containsAll(List.of("container.0", "container.26")), "container.0..26");
        check("item.source completion", itemTab.tabComplete(allowed,
                new String[]{"replace", "entity", "@s", "mainhand", "from", ""})
                .containsAll(List.of("entity", "block")), "entity/block");
        check("item.source entity completion", itemTab.tabComplete(allowed,
                new String[]{"replace", "block", "~", "~", "~", "container.0", "from", "entity", "@s", ""})
                .containsAll(List.of("weapon.mainhand", "armor.head")), "equipment");

        // ---------------- 7a-3 第五批（execute 条件/朝向扩展 + playsound + ride） ----------------
        expectContains(allowed, "execute.if entity false -> condition failed",
                "/execute if entity Nobody run tps", "Condition failed: if entity Nobody");
        clear(allowed);
        dispatch(allowed, "/execute unless entity Nobody run tps");
        check("execute.unless entity true -> inner runs",
                allowed.last() != null && allowed.last().contains("TPS"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "execute.if dimension overworld",
                "/execute if dimension minecraft:overworld run tps", "TPS");
        expectContains(allowed, "execute.if dimension nether false",
                "/execute if dimension minecraft:the_nether run tps",
                "Condition failed: if dimension minecraft:the_nether");
        expectContains(allowed, "execute.unknown condition", "/execute if bogus run tps",
                "Unsupported execute condition: bogus");
        expectContains(allowed, "execute.rotated needs player", "/execute rotated 90 0 run tps",
                "requires a player executor");
        expectContains(allowed, "execute.anchored needs player", "/execute anchored eyes run tps",
                "requires a player executor");
        expectContains(allowed, "execute.if block needs position", "/execute if block 0 100 0 stone run tps",
                "requires a position source");
        expectContains(allowed, "execute.if data block needs position",
                "/execute if data block 0 100 0 id run tps", "requires a position source");
        expectContains(allowed, "execute.if data block usage",
                "/execute if data block 0 100", "Usage: if|unless data block <x> <y> <z> <path>");
        expectContains(allowed, "execute.if data usage", "/execute if data",
                "Usage: if|unless data <block|entity|storage> ...");
        expectContains(allowed, "execute.if data unknown source",
                "/execute if data bogus x run tps",
                "Unsupported execute data source: bogus");
        expectContains(allowed, "execute.if data entity not found",
                "/execute if data entity Nobody Health run tps",
                "No entity was found: Nobody");
        {
            final var inventory = new com.mcchajian.rt.inventory.PlayerInventoryImpl(null);
            final var stack = new org.bukkit.inventory.ItemStack(org.bukkit.Material.STONE, 7);
            inventory.replaceCommandSlots(2, 2, List.of(stack));
            stack.setAmount(1);
            inventory.setHeldItemSlot(2);
            check("execute.items.command snapshot retains independent ownership",
                    inventory.commandItem(-1).count() == 7 && inventory.commandItem(3) == null
                            && inventory.isContainerItemReliable(2), String.valueOf(inventory.commandItem(2)));
            inventory.copyForCommand(-1).setAmount(3);
            check("item.command copy does not mutate slot",
                    inventory.commandItem(2).count() == 7 && inventory.isContainerItemReliable(2),
                    String.valueOf(inventory.commandItem(2)));
            boolean rejected = false;
            try {
                inventory.replaceCommandSlots(2, 2, List.of(stack,
                        new org.bukkit.inventory.ItemStack(org.bukkit.Material.STONE, 65)));
            } catch (final IllegalArgumentException expected) {
                rejected = true;
            }
            check("loot.replace.entity invalid tail leaves all slots untouched",
                    rejected && inventory.commandItem(2).count() == 7 && inventory.commandItem(3) == null,
                    String.valueOf(inventory.commandItem(2)));
            inventory.setLoadedOpaqueItem(4, "missing:preserved", null, 5);
            check("execute.items.opaque disk identity",
                    inventory.commandItem(4).id().equals("missing:preserved")
                            && inventory.commandItem(4).count() == 5, String.valueOf(inventory.commandItem(4)));
            rejected = false;
            try {
                inventory.copyForCommand(4);
            } catch (final IllegalArgumentException expected) {
                rejected = true;
            }
            check("item.command rejects lossy opaque copies", rejected, String.valueOf(inventory.commandItem(4)));
            inventory.getItem(2);
            check("item.command keeps Bukkit exposure contract", !inventory.isContainerItemReliable(2), "");
            final boolean handled = CommandRegistry.dispatch(denied, "/data get storage no:permission");
            check("execute.results.denied handled but unsuccessful",
                    handled && !CommandResults.lastSuccess() && CommandResults.lastOrDefault(true) == 0,
                    String.valueOf(CommandResults.last()));
        }
        // All command-storage tests must be detached from any live world, even without -D flags.
        try (final StorageSandbox storage = new StorageSandbox()) {
            expectContains(allowed, "execute.if data storage setup",
                    "/data merge storage exec:cond {a:1,b:[1,2]}", "Modified storage exec:cond");
            clear(allowed);
            dispatch(allowed, "/execute if data storage exec:cond a run tps");
            check("execute.if data storage hit -> inner runs",
                    allowed.last() != null && allowed.last().contains("TPS"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "execute.if data storage missing -> condition failed",
                    "/execute if data storage exec:cond nope run tps",
                    "Condition failed: if data storage exec:cond nope");
            expectContains(allowed, "execute.if data storage multi-match runs",
                    "/execute if data storage exec:cond b[] run tps", "TPS");
            expectContains(allowed, "execute.if data storage multi-match terminal count",
                    "/execute if data storage exec:cond b[]", "Test passed, count: 2");
            expectContains(allowed, "execute.unless no target terminal",
                    "/execute unless entity Nobody", "Test passed, count: 1");
            expectContains(allowed, "execute.if loaded terminal parses",
                    "/execute if loaded 0 60 0", "requires a position source");
            expectContains(allowed, "execute.in locate reaches dimension command",
                    "/execute in the_nether run locate", "Usage: /locate");
            expectContains(allowed, "execute.in fillbiome reaches dimension command",
                    "/execute in the_end run fillbiome", "Usage: /fillbiome");
            expectContains(allowed, "execute.if biome known tag needs origin",
                    "/execute if biome 0 0 0 #minecraft:is_forest", "requires a position source");
            expectContains(allowed, "execute.if biome unknown tag",
                    "/execute if biome 0 0 0 #minecraft:bogus", "Unknown biome: #minecraft:bogus");
            expectContains(allowed, "execute.in block requires position",
                    "/execute in the_end if block 0 0 0 stone", "requires a position source");
            expectContains(allowed, "execute.in blocks requires position",
                    "/execute in the_nether if blocks 0 0 0 1 1 1 10 0 0 masked", "requires a position source");
            expectContains(allowed, "execute.in container requires position",
                    "/execute in the_end if items block 0 80 0 container.0 *", "requires a position source");
            expectContains(allowed, "execute.in setblock usage",
                    "/execute in the_nether run setblock", "Usage: /setblock");
            expectContains(allowed, "execute.in fill usage",
                    "/execute in the_end run fill", "Usage: /fill");
            expectContains(allowed, "execute.in clone usage",
                    "/execute in the_nether run clone", "Usage: /clone");
            expectContains(allowed, "execute.in clone filtered missing",
                    "/execute in the_nether run clone 0 0 0 1 1 1 2 2 2 filtered", "Usage: /clone");
            expectContains(allowed, "execute.in clone unknown behavior",
                    "/execute in the_nether run clone 0 0 0 1 1 1 2 2 2 masked bad", "Unknown clone behavior: bad");
            expectContains(allowed, "execute.in setblock no relative origin",
                    "/execute in the_end run setblock ~ ~ ~ glass", "Relative coordinates require a position source");
            expectContains(allowed, "execute.in fill no relative origin",
                    "/execute in the_end run fill 0 0 0 ^ ^ ^ glass", "Relative coordinates require a position source");
            expectContains(allowed, "execute.in data source dimension upper bound",
                    "/execute in the_nether run data get block 0 256 0", "That position is out of this world!");
            expectContains(allowed, "execute.in data source dimension lower bound",
                    "/execute in the_end run data get block 0 -1 0", "That position is out of this world!");
            expectContains(allowed, "execute.in data no host",
                    "/execute in the_end run data get block 0 255 0", "Block-entity NBT data source unavailable");
            expectContains(allowed, "execute.in item command explicit",
                    "/execute in the_nether run item replace block 0 -1 0 container.0 with stone",
                    "That position is out of this world!");
            expectContains(allowed, "execute.in loot command explicit",
                    "/execute in the_end run loot insert 0 256 0 missing", "That position is out of this world!");
            expectContains(allowed, "execute.if dimension rejects invalid id",
                    "/execute unless dimension nowhere", "Unknown dimension: nowhere");
            expectContains(allowed, "execute.in dimension terminal",
                    "/execute in the_end if dimension minecraft:the_end", "Test passed, count: 1");
            expectContains(allowed, "execute.if data storage invalid path",
                    "/execute if data storage exec:cond bad[ run tps", "Invalid NBT path:");
            expectContains(allowed, "execute.if biome unknown", "/execute if biome 0 0 0 notabiome run tps",
                    "Unknown biome: notabiome");
            expectContains(allowed, "execute.if score unknown objective",
                    "/execute if score Fake missingobj matches 1 run tps",
                    "Unknown scoreboard objective: missingobj");
            expectContains(allowed, "scoreboard setup for execute.if score",
                    "/scoreboard objectives add exscores dummy", "Added objective 'exscores'");
            expectContains(allowed, "scoreboard set Fake exscores 7",
                    "/scoreboard players set Fake exscores 7", "Set Fake's score on 'exscores' to 7");
            clear(allowed);
            dispatch(allowed, "/execute if score Fake exscores matches 5..9 run tps");
            check("execute.if score matches range true",
                    allowed.last() != null && allowed.last().contains("TPS"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "execute.if score >= 8 false",
                    "/execute if score Fake exscores >= 8 run tps",
                    "Condition failed: if score Fake exscores >= 8");
            clear(allowed);
            dispatch(allowed, "/execute unless score Fake exscores < 5 run tps");
            check("execute.unless score < 5 true -> inner runs",
                    allowed.last() != null && allowed.last().contains("TPS"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "execute.if score = 7 true",
                    "/execute if score Fake exscores = 7 run tps", "TPS");
            expectContains(allowed, "execute.score upper range",
                    "/execute if score Fake exscores matches ..7", "Test passed, count: 1");
            expectContains(allowed, "execute.score lower range",
                    "/execute if score Fake exscores matches 7..", "Test passed, count: 1");
            expectContains(allowed, "execute.score empty range",
                    "/execute if score Fake exscores matches ..", "Invalid score range");
            expectContains(allowed, "execute.score reversed range",
                    "/execute if score Fake exscores matches 9..7", "Invalid score range");
            expectContains(allowed, "execute.score unset distinct from zero",
                    "/execute if score Unknown exscores matches 0", "Condition failed");
            expectContains(allowed, "execute.score rhs real score",
                    "/execute if score Fake exscores = Fake exscores", "Test passed, count: 1");
            expectContains(allowed, "execute.score rhs unset",
                    "/execute if score Fake exscores > Unknown exscores", "Condition failed");
            expectContains(allowed, "scoreboard cleanup exscores",
                    "/scoreboard objectives remove exscores", "Removed objective 'exscores'");

            // ---------------- round 141: /execute align + store ----------------
            expectContains(allowed, "execute.align invalid axes", "/execute align xx run tps",
                    "Invalid axes: xx (expected a non-repeating combination of x, y, z)");
            expectContains(allowed, "execute.align invalid axis char", "/execute align q run tps",
                    "Invalid axes: q");
            expectContains(allowed, "execute.align missing axes", "/execute align",
                    "align requires <axes>");
            expectContains(allowed, "execute.align needs player", "/execute align xyz run tps",
                    "execute align requires a player executor");
            expectContains(allowed, "execute.store unknown mode",
                    "/execute store bogus score Fake exstore run random value 1",
                    "Unknown store mode: bogus");
            expectContains(allowed, "execute.store unknown target",
                    "/execute store result bogus x run random value 1",
                    "Unknown store target: bogus");
            expectContains(allowed, "execute.store invalid type",
                    "/execute store result storage r141:store a bogus 1 run random value 1",
                    "Invalid store type: bogus");
            expectContains(allowed, "execute.store invalid scale",
                    "/execute store result storage r141:store a int abc run random value 1",
                    "Invalid scale: abc");
            expectContains(allowed, "execute.store block disallows unrelated fields",
                    "/execute store result block 0 100 0 X int 1 run random value 1",
                    "store block requires Items[index].count or Items[index].Slot");
            expectContains(allowed, "execute.store block no host",
                    "/execute store result block 0 100 0 Items[0].count int 1 if dimension overworld",
                    "Block-entity NBT data source unavailable");
            expectContains(allowed, "execute.store block requires integral type",
                    "/execute store result block 0 100 0 Items[0].Slot double 1 if dimension overworld",
                    "store block Items requires an integral type");
            expectContains(allowed, "execute.store block cannot alias overworld",
                    "/execute in the_end store result block 0 100 0 Items[0].count int 1 if dimension the_end",
                    "Block-entity NBT data source unavailable");
            expectContains(allowed, "execute.store block height validated when bound",
                    "/execute in the_nether store result block 0 -1 0 Items[0].count int 1 in overworld if dimension overworld",
                    "That position is out of this world!");
            expectContains(allowed, "execute.store entity unsupported",
                    "/execute store result entity Fake Pos int 1 run random value 1",
                    "No entity was found: Fake");
            expectContains(allowed, "execute.store storage setup",
                    "/data merge storage r141:store {a:1,b:2,c:3,ok:0,nested:{x:1}}",
                    "Modified storage r141:store");
            expectContains(allowed, "execute.store without run",
                    "/execute store result score Fake exstore",
                    "execute store requires a final run <command> or if/unless <condition>");
            expectContains(allowed, "execute.store score setup",
                    "/scoreboard objectives add exstore dummy", "Added objective 'exstore'");
            expectContains(allowed, "execute.store result score random 7",
                    "/execute store result score Fake exstore run random value 7",
                    "The random value is 7 (range 7..7)");
            expectContains(allowed, "execute.store score readback 7",
                    "/scoreboard players get Fake exstore", "Score for Fake on 'exstore' is 7");
            expectContains(allowed, "execute.store success score random",
                    "/execute store success score Fake exstore run random value 7",
                    "The random value is 7 (range 7..7)");
            expectContains(allowed, "execute.store score readback 1",
                    "/scoreboard players get Fake exstore", "Score for Fake on 'exstore' is 1");
            expectContains(allowed, "execute.store result fail command",
                    "/execute store result score Fake exstore run random value",
                    "Usage: /random");
            expectContains(allowed, "execute.store score readback 0 (failed result)",
                    "/scoreboard players get Fake exstore", "Score for Fake on 'exstore' is 0");
            expectContains(allowed, "execute.store success fail command",
                    "/execute store success score Fake exstore run random value",
                    "Usage: /random");
            expectContains(allowed, "execute.store score readback 0 (failed success)",
                    "/scoreboard players get Fake exstore", "Score for Fake on 'exstore' is 0");
            expectContains(allowed, "execute.store terminal chained conditions",
                    "/execute store result score Fake exstore store success score Flag exstore"
                            + " if dimension overworld if data storage exec:cond b[]", "Test passed, count: 2");
            expectContains(allowed, "execute.store terminal count",
                    "/scoreboard players get Fake exstore", "is 2");
            expectContains(allowed, "execute.store terminal success",
                    "/scoreboard players get Flag exstore", "is 1");
            expectContains(allowed, "execute.store terminal failed invalid path",
                    "/execute store result score Fake exstore if data storage exec:cond b[", "Invalid NBT path");
            expectContains(allowed, "execute.store invalid condition preserved score",
                    "/scoreboard players get Fake exstore", "is 2");
            expectContains(allowed, "execute.store terminal negated failure",
                    "/execute store result score Fake exstore store success score Flag exstore"
                            + " unless data storage exec:cond b[]", "Condition failed");
            expectContains(allowed, "execute.store terminal failure count",
                    "/scoreboard players get Fake exstore", "is 0");
            expectContains(allowed, "execute.store terminal failure flag",
                    "/scoreboard players get Flag exstore", "is 0");
            expectContains(allowed, "execute.store setup signed and path results",
                    "/data modify storage exec:cond results set value {neg:-0.2d,min:-2147483648,"
                            + "zero:0,text:hello,seq:[1,2,3],obj:{a:1,b:2},ints:[I;5,6,7,8]}",
                    "Modified storage exec:cond");
            for (final String[] sample : new String[][] {
                    {"neg", "-1"}, {"min", "-2147483648"}, {"zero", "0"}, {"text", "5"},
                    {"seq", "3"}, {"obj", "2"}, {"ints", "4"}, {"neg 6", "-2"}}) {
                dispatch(allowed, "/execute store result score Fake exstore store success score Flag exstore"
                        + " run execute run data get storage exec:cond results." + sample[0]);
                check("execute.store signed result " + sample[0], CommandResults.lastSuccess()
                        && CommandResults.lastOrDefault(false) == Integer.parseInt(sample[1]),
                        "reported=" + CommandResults.last() + " got=" + allowed.last());
                expectEquals(allowed, "execute.store scoreboard result " + sample[0],
                        "/scoreboard players get Fake exstore", "Score for Fake on 'exstore' is " + sample[1]);
                expectEquals(allowed, "execute.store scoreboard success " + sample[0],
                        "/scoreboard players get Flag exstore", "Score for Flag on 'exstore' is 1");
            }
            expectContains(allowed, "execute.store score cleanup",
                    "/scoreboard objectives remove exstore", "Removed objective 'exstore'");
            expectContains(allowed, "execute.store storage int scale",
                    "/execute store result storage r141:store a int 3 run random value 4",
                    "The random value is 4 (range 4..4)");
            expectContains(allowed, "execute.store storage readback a",
                    "/data get storage r141:store a",
                    "Storage r141:store has the following contents: 12");
            expectContains(allowed, "execute.store storage double scale",
                    "/execute store result storage r141:store b double 0.5 run random value 6",
                    "The random value is 6 (range 6..6)");
            expectContains(allowed, "execute.store storage readback b",
                    "/data get storage r141:store b",
                    "Storage r141:store has the following contents: 3.0d");
            expectContains(allowed, "execute.store success storage byte",
                    "/execute store success storage r141:store ok byte 1 run random value 1",
                    "The random value is 1 (range 1..1)");
            expectContains(allowed, "execute.store storage readback ok",
                    "/data get storage r141:store ok",
                    "Storage r141:store has the following contents: 1b");
            expectContains(allowed, "execute.store storage nested long",
                    "/execute store result storage r141:store nested.x long 2 run random value 3",
                    "The random value is 3 (range 3..3)");
            expectContains(allowed, "execute.store storage readback nested",
                    "/data get storage r141:store nested",
                    "Storage r141:store has the following contents: {x:6L}");
            expectContains(allowed, "execute.store storage byte range",
                    "/execute store result storage r141:store a byte 100 run random value 2",
                    "Scaled value 200.0 is out of range for type byte (-128..127)");
            expectContains(allowed, "execute.store float overflow",
                    "/execute store result storage r141:store a float 1e40 if dimension overworld",
                    "out of range for type float");
            expectContains(allowed, "execute.store long overflow",
                    "/execute store result storage r141:store a long 1e20 if dimension overworld",
                    "out of range for type long");
            expectContains(allowed, "execute.store double overflow",
                    "/execute store result storage r141:store a double 1e308 if data storage exec:cond b[]",
                    "out of range for type double");
            expectContains(allowed, "execute.store rollback invalid ancestor creation",
                    "/execute store result storage r141:store missing[0] int 1 if dimension overworld",
                    "missing[0]");
            expectContains(allowed, "execute.store no partial parent",
                    "/data get storage r141:store missing", "tag doesn't exist");
            expectContains(allowed, "execute.store unchanged after overflow",
                    "/data get storage r141:store a", "contents: 12");
            expectContains(allowed, "execute.store storage invalid path",
                    "/execute store result storage r141:store a[ int 1 run random value 1",
                    "Invalid NBT path:");
        }

        expectContains(allowed, "playsound.usage", "/playsound", "Usage: /playsound");
        expectContains(allowed, "playsound.implicit target requires player", "/playsound block.chest.open",
                "An implicit sound target requires a player");
        expectContains(allowed, "playsound.implicit source and custom sound", "/playsound pack:fx/menu record",
                "An implicit sound target requires a player");
        expectContains(allowed, "playsound.default namespace inline key", "/playsound custom_sfx block Nobody",
                "Player not found: Nobody");
        expectContains(allowed, "playsound.resource pack namespace", "/playsound pack:fx/menu block Nobody",
                "Player not found: Nobody");
        expectContains(allowed, "playsound.invalid identifier", "/playsound BadName block ProbeA",
                "Invalid sound identifier: BadName");
        expectContains(allowed, "playsound.empty path", "/playsound minecraft: master ProbeA",
                "Invalid sound identifier: minecraft:");
        expectContains(allowed, "playsound.repeated namespace", "/playsound demo:x:y master ProbeA",
                "Invalid sound identifier: demo:x:y");
        expectContains(allowed, "playsound.unknown source",
                "/playsound block.chest.open bogus ProbeA", "Unknown sound source: bogus");
        expectContains(allowed, "playsound.missing player",
                "/playsound block.chest.open block Nobody", "Player not found: Nobody");
        expectContains(allowed, "playsound.empty @a", "/playsound block.chest.open block @a",
                "No player was found matching @a");
        expectContains(allowed, "playsound.overflow", "/playsound block.chest.open block @a 0 0 0 1e50",
                "Invalid volume: 1e50");
        expectContains(allowed, "playsound.pitch", "/playsound block.chest.open block @a 0 0 0 1 2.01",
                "Invalid pitch: 2.01");
        expectContains(allowed, "playsound.minimum", "/playsound block.chest.open block @a 0 0 0 1 1 1.001",
                "Invalid minVolume: 1.001");
        expectContains(allowed, "playsound.positioned local",
                "/execute positioned 1 2 3 rotated 90 30 run playsound block.chest.open block @a ^1 ^ ^",
                "No player was found matching @a");
        expectContains(allowed, "playsound.invalid volume",
                "/playsound block.chest.open block ProbeA 0 0 0 -1",
                "Invalid volume: -1");

        // ---------------- 7a-4 第六批（真实 0x75 stop_sound / 0x2E level_particles） ----------------
        final TestSender noStopPerm = new TestSender("NoStopPerm", false, server);
        dispatch(noStopPerm, "/stopsound ProbeA");
        check("stopsound.permission denied (exact message, body not reached)",
                noStopPerm.last() != null && noStopPerm.last().startsWith(
                        "I'm sorry, but you do not have permission to perform this command.")
                        && noStopPerm.messages.size() == 1,
                String.valueOf(noStopPerm.messages));
        final TestSender noParticlePerm = new TestSender("NoParticlePerm", false, server);
        dispatch(noParticlePerm, "/particle flame");
        check("particle.permission denied (exact message, body not reached)",
                noParticlePerm.last() != null && noParticlePerm.last().startsWith(
                        "I'm sorry, but you do not have permission to perform this command.")
                        && noParticlePerm.messages.size() == 1,
                String.valueOf(noParticlePerm.messages));

        expectContains(allowed, "stopsound.usage", "/stopsound",
                "Usage: /stopsound <targets> [<source>] [<sound>] | /stopsound <targets> * <sound>");
        expectContains(allowed, "stopsound.too many args", "/stopsound ProbeA block sound extra",
                "Usage: /stopsound");
        expectContains(allowed, "stopsound.star without sound", "/stopsound ProbeA *",
                "Missing sound after '*': usage /stopsound <targets> * <sound>");
        expectContains(allowed, "stopsound.unknown source", "/stopsound ProbeA bogus",
                "Unknown sound source: bogus");
        expectContains(allowed, "stopsound.source alias not accepted (vanilla literal only)",
                "/stopsound ProbeA blocks", "Unknown sound source: blocks");
        expectContains(allowed, "stopsound.invalid identifier (uppercase)", "/stopsound ProbeA * BadSound",
                "Invalid sound identifier: BadSound");
        expectContains(allowed, "stopsound.invalid identifier (empty path)", "/stopsound ProbeA * minecraft:",
                "Invalid sound identifier: minecraft:");
        expectContains(allowed, "stopsound.missing named player", "/stopsound Nobody",
                "Player not found: Nobody");
        expectContains(allowed, "stopsound.empty @a", "/stopsound @a",
                "No player was found matching @a");
        // 有效 source / sound 标识符（含 * 无 source 与显式命名空间）通过校验后才解析目标：
        // 纯 JVM 无在线玩家 → 明确 Player not found（不伪造送达/成功）。
        expectContains(allowed, "stopsound.valid 'source only' reaches target lookup",
                "/stopsound ProbeA block", "Player not found: ProbeA");
        expectContains(allowed, "stopsound.valid '* + sound' reaches target lookup",
                "/stopsound ProbeA * block.chest.open", "Player not found: ProbeA");
        expectContains(allowed, "stopsound.valid 'source + namespaced sound' reaches target lookup",
                "/stopsound ProbeA block minecraft:block.chest.open", "Player not found: ProbeA");

        expectContains(allowed, "particle.usage", "/particle", "Usage: /particle <name>");
        checkParticleOptions(allowed);
        checkBlockPresentation();
        expectContains(allowed, "particle.partial pos -> usage", "/particle flame 0 100",
                "Usage: /particle");
        expectContains(allowed, "particle.unknown name", "/particle not_a_particle",
                "Unknown particle: not_a_particle");
        expectContains(allowed, "particle.missing dust options rejected", "/particle dust",
                "Particle 'dust' requires options");
        expectContains(allowed, "particle.console requires position", "/particle flame",
                "You must specify a position when running /particle from the console.");
        expectContains(allowed, "particle.invalid coordinate", "/particle flame abc 100 0",
                "Invalid coordinate: abc");
        expectContains(allowed, "particle.console local requires position", "/particle flame ^ ^ ^",
                "Relative coordinates require a position source.");
        expectContains(allowed, "particle.console relative rejected", "/particle flame ~ ~ ~",
                "Relative coordinates require a position source.");
        expectContains(allowed, "particle.positioned local",
                "/execute positioned 1 2 3 rotated 90 30 run particle flame ^ ^1 ^2",
                "The particle was not visible for anybody (no online players)");
        expectContains(allowed, "particle.mixed axes",
                "/execute positioned 1 2 3 run particle flame ^ ^ ~",
                "Local coordinates (^) must be used for all three axes");
        expectContains(allowed, "particle.offset overflow",
                "/particle flame 0 1 2 0 1e50 0 1 1", "Particle offset is outside the float range");
        expectContains(allowed, "particle.invalid speed", "/particle flame 0 100 0 0 0 0 -1 1",
                "Invalid speed: -1");
        expectContains(allowed, "particle.invalid count", "/particle flame 0 100 0 0 0 0 0 -1",
                "Invalid count: -1");
        expectContains(allowed, "particle.invalid mode", "/particle flame 0 100 0 0 0 0 0 1 maybe",
                "Invalid particle mode: maybe");
        expectContains(allowed, "particle.missing named viewer",
                "/particle flame 0 100 0 0 0 0 0 1 normal Nobody", "Player not found: Nobody");
        expectContains(allowed, "particle.empty @a viewers",
                "/particle flame 0 100 0 0 0 0 0 1 force @a", "No player was found matching @a");
        expectContains(allowed, "particle.default viewers no online players (explicit, not fake success)",
                "/particle flame 0 100 0 0 0 0 0 1",
                "The particle was not visible for anybody (no online players).");

        expectContains(allowed, "ride.usage", "/ride", "Usage: /ride");
        expectContains(allowed, "ride.unknown action", "/ride ProbeA explode",
                "Unknown ride action: explode");
        expectContains(allowed, "ride.target missing", "/ride Nobody mount ProbeA",
                "Player not found: Nobody");
        expectContains(allowed, "ride.dismount target missing", "/ride Nobody dismount",
                "Player not found: Nobody");

        // ---------------- 7b 第三批真实执行器：已实现但纯 JVM 无数据源的明确报错 ----------------
        dispatch(allowed, "/whitelist list");
        check("whitelist.list native-unbound explicit (not placeholder, not fake empty)",
                allowed.last() != null && allowed.last().contains("Whitelist data source unavailable")
                        && allowed.last().contains("not faking success"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "whitelist.unknown action", "/whitelist bogus",
                "Unknown whitelist action: bogus");
        expectContains(allowed, "whitelist.on extra arg -> usage", "/whitelist on extra", "Usage: ");
        expectContains(allowed, "whitelist.on native-unbound", "/whitelist on",
                "Whitelist data source unavailable");
        expectContains(allowed, "whitelist.reload native-unbound", "/whitelist reload",
                "Whitelist data source unavailable");
        expectContains(allowed, "whitelist.add native-unbound", "/whitelist add Someone",
                "Whitelist data source unavailable");

        expectContains(allowed, "ban.native-unbound explicit", "/ban Nobody",
                "Ban data source unavailable");
        expectContains(allowed, "ban.missing args -> usage", "/ban", "Usage: /ban <player> [reason]");
        expectContains(allowed, "ban-ip.invalid ip", "/ban-ip not-an-ip",
                "Invalid IP address or unknown player");
        expectContains(allowed, "ban-ip.invalid octet", "/ban-ip 999.1.1.1",
                "Invalid IP address or unknown player");
        expectContains(allowed, "ban-ip.native-unbound", "/ban-ip 203.0.113.7 some reason",
                "Ban data source unavailable");
        expectContains(allowed, "pardon.native-unbound", "/pardon Nobody",
                "Ban data source unavailable");
        expectContains(allowed, "pardon-ip.invalid ip", "/pardon-ip not-an-ip",
                "Invalid IP address");
        expectContains(allowed, "pardon-ip.native-unbound", "/pardon-ip 203.0.113.7",
                "Ban data source unavailable");
        expectContains(allowed, "banlist.unknown type", "/banlist bogus",
                "Unknown banlist type: bogus");
        expectContains(allowed, "banlist.extra arg -> usage", "/banlist ips players", "Usage: ");
        expectContains(allowed, "banlist.native-unbound", "/banlist",
                "Ban data source unavailable");
        expectContains(allowed, "kick.player not found", "/kick Nobody", "Player not found: Nobody");
        expectContains(allowed, "kick.missing target -> usage", "/kick", "Usage: /kick <player> [reason]");
        expectContains(allowed, "kick.ban default reason const", "/kick Nobody",
                "Player not found: Nobody");

        // ---------------- 7c 世界编辑（setblock / fill）：参数错误与无世界路径 ----------------
        expectContains(allowed, "setblock.missing args -> usage", "/setblock",
                "Usage: /setblock <x> <y> <z> <block>[state]");
        expectContains(allowed, "setblock.invalid coord", "/setblock x 0 0 stone",
                "Invalid coordinate: x");
        expectContains(allowed, "setblock.unknown mode", "/setblock 0 0 0 stone explode",
                "Unknown setblock mode: explode");
        expectContains(allowed, "setblock.no world", "/setblock 0 0 0 stone",
                "No world is available.");
        expectContains(allowed, "fill.missing args -> usage", "/fill",
                "Usage: /fill <x1> <y1> <z1> <x2> <y2> <z2>");
        expectContains(allowed, "fill.invalid coord", "/fill 0 0 z 1 1 1 stone",
                "Invalid coordinate: z");
        expectContains(allowed, "fill.unknown mode", "/fill 0 0 0 1 1 1 stone explode",
                "Unknown fill mode: explode");
        expectContains(allowed, "fill.filter only with replace",
                "/fill 0 0 0 1 1 1 stone destroy stone",
                "Filter is only supported with replace mode");
        expectContains(allowed, "fill.no world", "/fill 0 0 0 1 1 1 stone",
                "No world is available.");
        expectContains(allowed, "fill.replace no world", "/fill 0 0 0 1 1 1 stone replace",
                "No world is available.");
        expectContains(allowed, "gamerule.missing rule -> usage", "/gamerule",
                "Usage: /gamerule <rule> [value]");
        expectContains(allowed, "gamerule.no world", "/gamerule keepInventory true",
                "No world is available.");
        expectContains(allowed, "gamerule.doWeatherCycle query no world",
                "/gamerule doWeatherCycle", "No world is available.");
        expectContains(allowed, "gamerule.doWeatherCycle set no world",
                "/gamerule doWeatherCycle false", "No world is available.");
        expectContains(allowed, "gamerule.doMobSpawning query no world",
                "/gamerule doMobSpawning", "No world is available.");
        expectContains(allowed, "gamerule.doMobSpawning set no world",
                "/gamerule doMobSpawning false", "No world is available.");
        expectContains(allowed, "gamerule.doMobLoot query no world",
                "/gamerule doMobLoot", "No world is available.");
        expectContains(allowed, "gamerule.doMobLoot set no world",
                "/gamerule doMobLoot false", "No world is available.");
        expectContains(allowed, "gamerule.doFireTick query no world",
                "/gamerule doFireTick", "No world is available.");
        expectContains(allowed, "gamerule.doFireTick set no world",
                "/gamerule doFireTick false", "No world is available.");
        expectContains(allowed, "gamerule.randomTickSpeed query no world",
                "/gamerule randomTickSpeed", "No world is available.");
        expectContains(allowed, "gamerule.randomTickSpeed set no world",
                "/gamerule randomTickSpeed 64", "No world is available.");
        expectContains(allowed, "gamerule.pvp query no world",
                "/gamerule pvp", "No world is available.");
        expectContains(allowed, "gamerule.pvp set no world",
                "/gamerule pvp false", "No world is available.");
        expectContains(allowed, "gamerule.doTileDrops query no world",
                "/gamerule doTileDrops", "No world is available.");
        expectContains(allowed, "gamerule.doTileDrops set no world",
                "/gamerule doTileDrops false", "No world is available.");
        expectContains(allowed, "gamerule.keepInventory query no world",
                "/gamerule keepInventory", "No world is available.");
        expectContains(allowed, "gamerule.keepInventory set no world",
                "/gamerule keepInventory true", "No world is available.");
        check("death.keepInventory default false (pure JVM)",
                !com.mcchajian.rt.player.PlayerDeathHandler.keepInventory(), "default");
        com.mcchajian.rt.player.PlayerDeathHandler.setKeepInventory(true);
        check("death.keepInventory setter roundtrip true",
                com.mcchajian.rt.player.PlayerDeathHandler.keepInventory(), "true");
        com.mcchajian.rt.player.PlayerDeathHandler.setKeepInventory(false);
        check("death.keepInventory setter roundtrip false",
                !com.mcchajian.rt.player.PlayerDeathHandler.keepInventory(), "false");
        expectContains(allowed, "gamerule.doImmediateRespawn query no world",
                "/gamerule doImmediateRespawn", "No world is available.");
        expectContains(allowed, "gamerule.doImmediateRespawn set no world",
                "/gamerule doImmediateRespawn true", "No world is available.");
        // round 145：level.dat game_rules 启动加载（仓库 fixture: keep_inventory=0 /
        // immediate_respawn=0 -> 保持/恢复 false；纯 JVM 无 level.dat 时同样默认 false）。
        com.mcchajian.rt.bukkit.McWorld.initRuntimeGamerulesFromLevelDat();
        check("gamerules.init keepInventory from level.dat fixture (0 -> false)",
                !com.mcchajian.rt.player.PlayerDeathHandler.keepInventory(), "false");
        check("gamerules.init immediateRespawn from level.dat fixture (0 -> false)",
                !com.mcchajian.rt.player.PlayerDeathHandler.immediateRespawn(), "false");
        // round 146：max_block_modifications 运行期覆盖 + 纯 JVM 下 native 镜像异常被吞。
        // 用独立 McWorld 实例（不依赖 _testserver fixture）：覆盖值优先于 level.dat 缺失。
        final McWorld grWorld = new McWorld();
        final boolean maxSet = grWorld.setGameRuleValue("max_block_modifications", "8");
        check("gamerules.max_block_modifications live override 8",
                maxSet && grWorld.maxBlockModifications() == 8,
                "set=" + maxSet + " max=" + grWorld.maxBlockModifications());
        grWorld.setGameRuleValue("max_block_modifications", "32768");
        check("gamerules.max_block_modifications restore 32768",
                grWorld.maxBlockModifications() == 32768,
                "max=" + grWorld.maxBlockModifications());
        check("death.doImmediateRespawn default false (pure JVM)",
                !com.mcchajian.rt.player.PlayerDeathHandler.immediateRespawn(), "default");
        com.mcchajian.rt.player.PlayerDeathHandler.setImmediateRespawn(true);
        check("death.doImmediateRespawn setter roundtrip true",
                com.mcchajian.rt.player.PlayerDeathHandler.immediateRespawn(), "true");
        com.mcchajian.rt.player.PlayerDeathHandler.setImmediateRespawn(false);
        check("death.doImmediateRespawn setter roundtrip false",
                !com.mcchajian.rt.player.PlayerDeathHandler.immediateRespawn(), "false");
        // round 143：/tp 主动推送在纯 JVM 下走 Java 待采纳回退（native 未接线不报错）。
        final double[] tpOut = new double[5];
        com.mcchajian.rt.Bootstrap.noteServerTeleport(4242, 1.5, 2.5, 3.5, 10.0f, 20.0f);
        check("serverTeleport pending stored (pure JVM fallback)",
                com.mcchajian.rt.Bootstrap.takeServerTeleport(4242, tpOut)
                        && tpOut[0] == 1.5 && tpOut[1] == 2.5 && tpOut[2] == 3.5
                        && tpOut[3] == 10.0 && tpOut[4] == 20.0,
                java.util.Arrays.toString(tpOut));
        check("serverTeleport pending consumed once",
                !com.mcchajian.rt.Bootstrap.takeServerTeleport(4242, tpOut), "second pull false");

        // ---------------- 7d 管理命令：纯 JVM 无 native 的明确报错 / 真实写回 ----------------
        expectContains(allowed, "save-all.bad arg", "/save-all bogus",
                "Unknown save-all argument: bogus");
        expectContains(allowed, "save-all.no world", "/save-all", "No world is available.");
        expectContains(allowed, "stop.native-unbound", "/stop",
                "Unable to stop the server: native requestShutdown is not bound");
        expectContains(allowed, "stop.extra arg -> usage", "/stop now", "Usage: /stop");
        expectContains(allowed, "plugins.extra arg -> usage", "/plugins x", "Usage: /plugins");
        expectEquals(allowed, "plugins.empty list real", "/plugins", "Server Plugins (0):");
        expectContains(allowed, "version.native-env-missing", "/version",
                "Server version unavailable");
        expectContains(allowed, "version.extra arg -> usage", "/version x", "Usage: /version");
        expectContains(allowed, "reload.extra arg -> usage", "/reload x", "Usage: /reload");
        clear(allowed);
        dispatch(allowed, "/reload");
        check("reload.real plugin/config reload path (no plugins)",
                allowed.containsMatching("Reloading!")
                        && allowed.containsMatching("Reload complete."),
                String.valueOf(allowed.messages));

        // op / deop：用临时 ops.json 真实原子写回（不触碰仓库工作目录）
        OpsJsonSource previousOps = PermissionService.ops();
        Path opsTempDir = null;
        try {
          try {
            opsTempDir = Files.createTempDirectory("astrium-cmd-selftest");
            final Path opsFile = opsTempDir.resolve("ops.json");
            PermissionService.install(OpsJsonSource.load(opsFile, "command-selftest"));
            expectContains(allowed, "op.missing args -> usage", "/op", "Usage: /op <player>");
            expectContains(allowed, "deop.missing args -> usage", "/deop", "Usage: /deop <player>");
            // 权限拒绝：命令体不得执行（不得写 ops.json）
            final TestSender deniedOp = new TestSender("DeniedOp", false, server);
            dispatch(deniedOp, "/op SelftestOp");
            check("op.permission denied (exact message, not applied)",
                    deniedOp.last() != null && deniedOp.last().startsWith(
                            "I'm sorry, but you do not have permission to perform this command.")
                            && !PermissionService.isOp("SelftestOp", PlayerBans.offlineUuid("SelftestOp")),
                    String.valueOf(deniedOp.last()));
            expectEquals(allowed, "op.success writes ops.json", "/op SelftestOp",
                    "Made SelftestOp a server operator");
            check("op.persisted (PermissionService + real ops.json on disk)",
                    PermissionService.isOp("SelftestOp", PlayerBans.offlineUuid("SelftestOp"))
                            && Files.isRegularFile(opsFile)
                            && new String(Files.readAllBytes(opsFile), java.nio.charset.StandardCharsets.UTF_8)
                                    .contains("SelftestOp"),
                    "configured=" + PermissionService.isConfigured() + " file=" + opsFile);
            expectEquals(allowed, "op.already op -> nothing changed", "/op SelftestOp",
                    "Nothing changed. The player already is an operator");
            check("op.tab lists op names",
                    CommandRegistry.tabComplete(allowed, "/deop Self", null) != null
                            && CommandRegistry.tabComplete(allowed, "/deop Self", null)
                                    .equals(list("SelftestOp")),
                    String.valueOf(CommandRegistry.tabComplete(allowed, "/deop Self", null)));
            expectEquals(allowed, "deop.success removes from ops.json", "/deop SelftestOp",
                    "Made SelftestOp no longer a server operator");
            check("deop.persisted removal",
                    !PermissionService.isOp("SelftestOp", PlayerBans.offlineUuid("SelftestOp")),
                    "isOp still true");
            expectEquals(allowed, "deop.not op -> nothing changed", "/deop SelftestOp",
                    "Nothing changed. The player isn't an operator");
          } catch (java.io.IOException ioEx) {
            check("ops.temp io", false, ioEx.toString());
          }
        } finally {
            PermissionService.install(previousOps);
            if (opsTempDir != null) {
                try {
                    Files.deleteIfExists(opsTempDir.resolve("ops.json"));
                    Files.deleteIfExists(opsTempDir);
                } catch (java.io.IOException ignored) {
                    // 临时目录清理失败不影响断言
                }
            }
        }

        // ---------------- 7e 玩法命令（effect / experience / xp / enchant / tellraw） ----------------
        expectContains(allowed, "effect.missing action -> usage", "/effect", "Usage: /effect ");
        expectContains(allowed, "effect.unknown action", "/effect explode",
                "Unknown effect action: explode");
        expectContains(allowed, "effect.give missing args -> usage", "/effect give",
                "Usage: /effect ");
        expectContains(allowed, "effect.unknown effect", "/effect give Nobody notaneffect",
                "Unknown effect: notaneffect");
        expectContains(allowed, "effect.instant resolves target",
                "/effect give Nobody instant_health",
                "Player not found: Nobody");
        expectContains(allowed, "effect.invalid duration", "/effect give Nobody speed 0",
                "Invalid duration: 0");
        expectContains(allowed, "effect.invalid amplifier", "/effect give Nobody speed 10 300",
                "Invalid amplifier: 300");
        expectContains(allowed, "effect.invalid hideParticles",
                "/effect give Nobody speed 10 1 maybe",
                "Expected true or false for hideParticles: maybe");
        expectContains(allowed, "effect.player not found", "/effect give Nobody speed",
                "Player not found: Nobody");
        expectContains(allowed, "effect.clear console needs target", "/effect clear",
                "You must specify a player when running /effect clear from the console.");
        expectContains(allowed, "effect.clear player not found", "/effect clear Nobody",
                "Player not found: Nobody");

        expectContains(allowed, "experience.missing action -> usage", "/experience",
                "Usage: /experience ");
        expectContains(allowed, "experience.unknown action", "/experience explode ProbeA",
                "Unknown experience action: explode");
        expectContains(allowed, "experience.missing amount -> usage", "/experience add ProbeA",
                "Usage: /experience ");
        expectContains(allowed, "experience.invalid amount", "/experience add ProbeA abc",
                "Invalid amount: abc");
        expectContains(allowed, "experience.unknown type", "/experience add ProbeA 10 bogus",
                "Unknown experience type: bogus");
        expectContains(allowed, "experience.set negative amount", "/experience set ProbeA -5",
                "Invalid amount: -5 (expected >= 0)");
        expectContains(allowed, "experience.player not found", "/experience add ProbeA 10",
                "Player not found: ProbeA");
        expectContains(allowed, "xp.alias dispatched (query missing type -> usage)",
                "/xp query ProbeA", "Usage: /experience ");
        expectContains(allowed, "xp.alias query unknown type", "/xp query ProbeA bogus",
                "Unknown experience type: bogus");
        expectContains(allowed, "xp.alias player not found", "/xp query ProbeA points",
                "Player not found: ProbeA");

        expectContains(allowed, "enchant.missing args -> usage", "/enchant",
                "Usage: /enchant <player> <enchantment> [level]");
        expectContains(allowed, "enchant.unknown enchantment", "/enchant Nobody notanenchant",
                "Unknown enchantment: notanenchant");
        expectContains(allowed, "enchant.level above max (real registry max 5)",
                "/enchant Nobody sharpness 6",
                "6 is higher than the maximum level of 5 supported by that enchantment");
        expectContains(allowed, "enchant.level below 1", "/enchant Nobody sharpness 0",
                "Invalid enchantment level: 0 (expected 1..5)");
        expectContains(allowed, "enchant.player not found", "/enchant Nobody sharpness 2",
                "Player not found: Nobody");

        expectContains(allowed, "tellraw.missing args -> usage", "/tellraw",
                "Usage: /tellraw <player> <json text component>");
        expectContains(allowed, "tellraw.no player found", "/tellraw Nobody {\"text\":\"hi\"}",
                "No player was found");

        // 参数补全（命令表查找 → 执行器 tabComplete；与 /help 同源）
        check("tab.gamerule rules [advance_time, advance_weather]",
                list("advance_time", "advance_weather").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule adv", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamerule adv", null)));
        check("tab.gamerule advance_time value [true]",
                list("true").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule advance_time t", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed,
                        "/gamerule advance_time t", null)));
        check("tab.gamerule rule [doWeatherCycle]",
                list("doWeatherCycle").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule doW", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamerule doW", null)));
        check("tab.gamerule doWeatherCycle value [true]",
                list("true").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule doWeatherCycle t", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed,
                        "/gamerule doWeatherCycle t", null)));
        check("tab.gamerule rules [doMobLoot, doMobSpawning]",
                list("doMobLoot", "doMobSpawning").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule doM", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamerule doM", null)));
        check("tab.gamerule doMobLoot value [true]",
                list("true").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule doMobLoot t", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed,
                        "/gamerule doMobLoot t", null)));
        check("tab.gamerule rule [doFireTick]",
                list("doFireTick").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule doF", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamerule doF", null)));
        check("tab.gamerule doFireTick value [true]",
                list("true").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule doFireTick t", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed,
                        "/gamerule doFireTick t", null)));
        check("tab.gamerule rules [random_tick_speed, randomTickSpeed]",
                list("random_tick_speed", "randomTickSpeed").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule rand", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamerule rand", null)));
        check("tab.gamerule namespaced fire radius",
                list("minecraft:fire_spread_radius_around_player").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule minecraft:fire_s", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamerule minecraft:fire_s", null)));
        check("tab.gamerule fire radius has no boolean options",
                CommandRegistry.tabComplete(allowed, "/gamerule fire_spread_radius_around_player ", null).isEmpty(),
                String.valueOf(CommandRegistry.tabComplete(allowed,
                        "/gamerule fire_spread_radius_around_player ", null)));
        check("tab.gamerule rules [players_nether_portal_*, players_sleeping_percentage, pvp]",
                list("players_nether_portal_creative_delay", "players_nether_portal_default_delay",
                        "players_sleeping_percentage", "pvp").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule p", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamerule p", null)));
        check("tab.gamerule pvp value [true]",
                list("true").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule pvp t", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed,
                        "/gamerule pvp t", null)));
        check("tab.gamerule doMobSpawning value [true]",
                list("true").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule doMobSpawning t", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed,
                        "/gamerule doMobSpawning t", null)));
        check("tab.experience action [add]",
                list("add").equals(
                        CommandRegistry.tabComplete(allowed, "/experience a", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/experience a", null)));
        check("tab.xp action [query]",
                list("query").equals(CommandRegistry.tabComplete(allowed, "/xp q", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/xp q", null)));
        check("tab.experience type [points]",
                list("points").equals(CommandRegistry.tabComplete(
                        allowed, "/experience query ProbeA p", null)),
                String.valueOf(CommandRegistry.tabComplete(
                        allowed, "/experience query ProbeA p", null)));
        check("tab.banlist [ips]",
                list("ips").equals(CommandRegistry.tabComplete(allowed, "/banlist i", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/banlist i", null)));
        check("tab.whitelist [reload, remove]",
                list("reload", "remove").equals(
                        CommandRegistry.tabComplete(allowed, "/whitelist re", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/whitelist re", null)));
        check("tab.save-all [flush]",
                list("flush").equals(CommandRegistry.tabComplete(allowed, "/save-all f", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/save-all f", null)));
        check("tab.effect action [give]",
                list("give").equals(CommandRegistry.tabComplete(allowed, "/effect g", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/effect g", null)));
        check("tab.effect name [speed]",
                list("speed").equals(CommandRegistry.tabComplete(
                        allowed, "/effect give Nobody sp", null)),
                String.valueOf(CommandRegistry.tabComplete(
                        allowed, "/effect give Nobody sp", null)));
        check("tab.enchant name [sharpness]",
                list("sharpness").equals(CommandRegistry.tabComplete(
                        allowed, "/enchant Nobody sha", null)),
                String.valueOf(CommandRegistry.tabComplete(
                        allowed, "/enchant Nobody sha", null)));
        check("tab.stopsound source [block]",
                list("block").equals(CommandRegistry.tabComplete(
                        allowed, "/stopsound ProbeA b", null)),
                String.valueOf(CommandRegistry.tabComplete(
                        allowed, "/stopsound ProbeA b", null)));
        check("tab.stopsound star [*]",
                list("*").equals(CommandRegistry.tabComplete(
                        allowed, "/stopsound ProbeA *", null)),
                String.valueOf(CommandRegistry.tabComplete(
                        allowed, "/stopsound ProbeA *", null)));
        check("tab.stopsound sound [block.chest.close, block.chest.locked, block.chest.open]",
                list("block.chest.close", "block.chest.locked", "block.chest.open").equals(
                        CommandRegistry.tabComplete(allowed, "/stopsound ProbeA block block.chest", null)),
                String.valueOf(CommandRegistry.tabComplete(
                        allowed, "/stopsound ProbeA block block.chest", null)));
        check("tab.playsound qualified name",
                list("minecraft:block.chest.open").equals(CommandRegistry.tabComplete(allowed, "/playsound minecraft:block.chest.op", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/playsound minecraft:block.chest.op", null)));
        check("tab.particle qualified prefix",
                list("minecraft:flame", "minecraft:flash").equals(CommandRegistry.tabComplete(allowed, "/particle minecraft:fla", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/particle minecraft:fla", null)));
        check("tab.particle all options",
                CommandRegistry.tabComplete(allowed, "/particle ", null).size() == 115,
                String.valueOf(CommandRegistry.tabComplete(allowed, "/particle ", null).size()));
        check("tab.particle name [flame, flash]",
                list("flame", "flash").equals(CommandRegistry.tabComplete(allowed, "/particle fla", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/particle fla", null)));
        check("tab.particle mode [force]",
                list("force").equals(CommandRegistry.tabComplete(
                        allowed, "/particle flame 0 100 0 0 0 0 0 1 f", null)),
                String.valueOf(CommandRegistry.tabComplete(
                        allowed, "/particle flame 0 100 0 0 0 0 0 1 f", null)));
        clear(allowed);
        dispatch(allowed, "/help setblock");
        check("help.topic setblock usage",
                allowed.containsMatching("Usage: /setblock <x> <y> <z> <block>[state] [replace|destroy|keep]"),
                String.valueOf(allowed.messages));
        clear(allowed);
        dispatch(allowed, "/help fill");
        check("help.topic fill usage",
                allowed.containsMatching("Usage: /fill <x1> <y1> <z1> <x2> <y2> <z2>"),
                String.valueOf(allowed.messages));
        clear(allowed);
        dispatch(allowed, "/help banlist");
        check("help.topic banlist usage",
                allowed.containsMatching("Usage: /banlist [ips|players]"),
                String.valueOf(allowed.messages));

        // 新命令权限拒绝（统一由 BuiltinCommandAdapter 检查；命令体不得执行）
        final TestSender deniedNew = new TestSender("DeniedNew", false, server);
        for (final String[] probe : new String[][] {
                {"/setblock 0 0 0 stone", "setblock"},
                {"/fill 0 0 0 1 1 1 stone", "fill"},
                {"/kick Nobody", "kick"},
                {"/ban Nobody", "ban"},
                {"/ban-ip 203.0.113.7", "ban-ip"},
                {"/pardon Nobody", "pardon"},
                {"/pardon-ip 203.0.113.7", "pardon-ip"},
                {"/banlist", "banlist"},
                {"/whitelist list", "whitelist"},
                {"/op Nobody", "op"},
                {"/deop Nobody", "deop"},
                {"/save-all", "save-all"},
                {"/stop", "stop"},
                {"/plugins", "plugins"},
                {"/version", "version"},
                {"/reload", "reload"},
                {"/effect give Nobody speed", "effect"},
                {"/experience add Nobody 1", "experience"},
                {"/enchant Nobody sharpness", "enchant"},
                {"/tellraw Nobody {\"text\":\"x\"}", "tellraw"}}) {
            clear(deniedNew);
            dispatch(deniedNew, probe[0]);
            check("perm.deny " + probe[1] + " (exact message, body not executed)",
                    deniedNew.last() != null && deniedNew.last().startsWith(
                            "I'm sorry, but you do not have permission to perform this command."),
                    String.valueOf(deniedNew.last()));
        }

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

        // ---------------- 13b 服务器诊断/性能：/timings /perf /jfr（真实执行器） ----------------
        final Path diagDir;
        try {
            diagDir = Files.createTempDirectory("mcchajian-diag-selftest");
        } catch (final java.io.IOException ex) {
            throw new IllegalStateException("cannot create selftest temp dir", ex);
        }
        final String oldDebugDir = System.getProperty("mcchajian.debug.dir");
        System.setProperty("mcchajian.debug.dir", diagDir.toString());
        try {
          try {
            // /timings：空样本明确说明；人工样本算出真实 TPS / 分位（2 个 50ms 间隔 -> 20.00 TPS）。
            TickTimings.reset();
            clear(allowed);
            dispatch(allowed, "/timings");
            check("timings.no samples explicit",
                    allowed.last() != null && allowed.last().contains("No tick timing samples"),
                    String.valueOf(allowed.last()));
            TickTimings.reset();
            TickTimings.record(100L, 1_000_000_000L);
            TickTimings.record(101L, 1_050_000_000L);
            TickTimings.record(102L, 1_100_000_000L);
            clear(allowed);
            dispatch(allowed, "/timings");
            final String timingsText = String.join(" | ", allowed.messages);
            check("timings.report computed from real samples (2x50ms -> TPS 20.00, avg/p50=50.00)",
                    timingsText.contains("Timings report")
                            && timingsText.contains("TPS: 20.00")
                            && timingsText.contains("avg=50.00")
                            && timingsText.contains("p50=50.00")
                            && timingsText.contains("max=50.00")
                            && timingsText.contains("samples=2"),
                    timingsText);
            clear(allowed);
            dispatch(allowed, "/timings reset");
            check("timings.reset acknowledged",
                    allowed.last() != null && allowed.last().contains("Tick timing samples reset"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/timings report");
            check("timings.empty after reset",
                    allowed.last() != null && allowed.last().contains("No tick timing samples"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/timings explode");
            check("timings.unknown action explicit",
                    allowed.last() != null && allowed.last().contains("Unknown timings action"),
                    String.valueOf(allowed.last()));

            // /jfr：真实 JFR 录制 start/stop/dump/list + 文件魔数 FLR\0。
            clear(allowed);
            dispatch(allowed, "/jfr");
            check("jfr.usage", allowed.last() != null && allowed.last().contains("Usage: /jfr"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/jfr start selftest selftest.jfr");
            check("jfr.start acknowledged",
                    allowed.last() != null && allowed.last().contains("Started JFR recording 'selftest'"),
                    String.valueOf(allowed.last()));
            try {
                Thread.sleep(80L);
            } catch (final InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            clear(allowed);
            dispatch(allowed, "/jfr stop selftest");
            final Path jfrFile = diagDir.resolve("debug").resolve("selftest.jfr");
            final boolean jfrExists = Files.isRegularFile(jfrFile) && Files.size(jfrFile) > 0L;
            final byte[] jfrHead = jfrExists ? Files.readAllBytes(jfrFile) : new byte[0];
            final boolean jfrMagic = jfrHead.length >= 4
                    && jfrHead[0] == 0x46 && jfrHead[1] == 0x4C && jfrHead[2] == 0x52
                    && jfrHead[3] == 0x00;
            check("jfr.stop writes real .jfr (FLR magic, non-empty)",
                    jfrExists && jfrMagic && allowed.last() != null
                            && allowed.last().contains("Stopped JFR recording 'selftest'")
                            && allowed.last().contains("saved"),
                    "path=" + jfrFile + " exists=" + jfrExists
                            + " size=" + (jfrExists ? Files.size(jfrFile) : -1L)
                            + " magic=" + jfrMagic + " reply=" + allowed.last());
            clear(allowed);
            dispatch(allowed, "/jfr stop selftest");
            check("jfr.stop not running explicit",
                    allowed.last() != null
                            && allowed.last().contains("No JFR recording named 'selftest' is running"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/jfr start selftest2");
            try {
                Thread.sleep(60L);
            } catch (final InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            clear(allowed);
            dispatch(allowed, "/jfr dump selftest2 dumped.jfr");
            final Path dumped = diagDir.resolve("debug").resolve("dumped.jfr");
            final boolean dumpedOk = Files.isRegularFile(dumped) && Files.size(dumped) > 0L
                    && allowed.last() != null
                    && allowed.last().contains("Dumped JFR recording 'selftest2'");
            check("jfr.dump writes real file while recording keeps running", dumpedOk,
                    "path=" + dumped + " reply=" + allowed.last());
            clear(allowed);
            dispatch(allowed, "/jfr stop selftest2");
            check("jfr.stop without file discards honestly",
                    allowed.last() != null && allowed.last().contains("no file configured"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/jfr start selftest3 selftest3.jfr");
            clear(allowed);
            dispatch(allowed, "/jfr start selftest3");
            check("jfr.start duplicate explicit",
                    allowed.last() != null && allowed.last().contains("already running"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/jfr stop selftest3");
            clear(allowed);
            dispatch(allowed, "/jfr list");
            check("jfr.list empty after stop",
                    allowed.last() != null && allowed.last().contains("Active JFR recordings (0)"),
                    String.valueOf(allowed.last()));

            // /perf：会话 start/stop 写真实 .txt 报告 + .jfr；停止后再次 stop 明确报错。
            clear(allowed);
            dispatch(allowed, "/perf");
            check("perf.usage", allowed.last() != null && allowed.last().contains("Usage: /perf"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/perf stop");
            check("perf.stop not running explicit",
                    allowed.last() != null && allowed.last().contains("No profiling session is running"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/perf start");
            check("perf.start acknowledged",
                    allowed.last() != null && allowed.last().contains("Profiling started"),
                    String.valueOf(allowed.last()));
            TickTimings.record(200L, 2_000_000_000L);
            TickTimings.record(201L, 2_050_000_000L);
            clear(allowed);
            dispatch(allowed, "/perf stop");
            final Path debugDir = diagDir.resolve("debug");
            Path perfTxt = null;
            Path perfJfr = null;
            try (java.util.stream.Stream<Path> files = Files.list(debugDir)) {
                for (final Path file : (Iterable<Path>) files::iterator) {
                    final String name = file.getFileName().toString();
                    if (name.startsWith("perf-") && name.endsWith(".txt")) {
                        perfTxt = file;
                    } else if (name.startsWith("perf-") && name.endsWith(".jfr")) {
                        perfJfr = file;
                    }
                }
            }
            final String perfReport = perfTxt != null ? Files.readString(perfTxt) : "";
            final boolean perfJfrOk = perfJfr != null && Files.size(perfJfr) > 0L;
            check("perf.stop writes real .txt report + .jfr (TPS 20.00 from samples)",
                    perfTxt != null && perfJfrOk && perfReport.contains("AstriumCore perf report")
                            && perfReport.contains("TPS 20.00") && perfReport.contains("avg=50.00")
                            && allowed.last() != null
                            && allowed.last().contains("Profiling stopped")
                            && allowed.last().contains("perf-"),
                    "txt=" + perfTxt + " jfr=" + perfJfr + " reply=" + allowed.last()
                            + " report=" + perfReport.replace('\n', '/'));
            clear(allowed);
            dispatch(allowed, "/perf stop");
            check("perf.stop second call explicit",
                    allowed.last() != null && allowed.last().contains("No profiling session is running"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/perf status");
            check("perf.status idle", allowed.last() != null
                    && allowed.last().contains("Profiling is not running"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/perf start");
            clear(allowed);
            dispatch(allowed, "/perf start");
            check("perf.start duplicate explicit",
                    allowed.last() != null && allowed.last().contains("Profiling is already running"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/perf status");
            check("perf.status running", allowed.last() != null
                    && allowed.last().contains("Profiling is running"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/perf stop");

            // /debug：真实 tick 分析器（start/stop + debug/profile-results-*.txt）。
            clear(allowed);
            dispatch(allowed, "/debug");
            check("debug.usage", allowed.last() != null
                            && allowed.last().contains("Usage: /debug"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "debug.stop not running explicit", "/debug stop",
                    "The tick profiler hasn't started");
            clear(allowed);
            dispatch(allowed, "/debug start");
            check("debug.start acknowledged", allowed.last() != null
                            && allowed.last().contains("Started tick profiling"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/debug start");
            check("debug.start duplicate explicit", allowed.last() != null
                            && allowed.last().contains("The tick profiler is already started"),
                    String.valueOf(allowed.last()));
            // 独立 JVM 无宿主 tick 循环：直接向分析器注入 2 个真实采样（间隔 60ms）。
            DebugProfiler.onTick(100L);
            try {
                Thread.sleep(60L);
            } catch (final InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            DebugProfiler.onTick(101L);
            clear(allowed);
            dispatch(allowed, "/debug stop");
            final String dbgReply = String.join(" | ", allowed.messages);
            Path dbgFile = null;
            try (java.util.stream.Stream<Path> files = Files.list(debugDir)) {
                for (final Path file : (Iterable<Path>) files::iterator) {
                    final String name = file.getFileName().toString();
                    if (name.startsWith("profile-results-") && name.endsWith(".txt")) {
                        dbgFile = file;
                    }
                }
            }
            final String dbgReport = dbgFile != null ? Files.readString(dbgFile) : "";
            check("debug.stop reports real profiling (2 ticks, seconds/tps, file written)",
                    dbgReply.contains("Stopped tick profiling after ")
                            && dbgReply.contains("2 tick(s)")
                            && dbgReply.contains("tick(s) per second")
                            && dbgFile != null
                            && dbgReport.contains("ticks=2")
                            && dbgReport.contains("# tick interval_ms")
                            && dbgReport.contains("started_tick=100 ended_tick=101"),
                    "reply=" + dbgReply + " file=" + dbgFile + " report="
                            + dbgReport.replace('\n', '/'));
            clear(allowed);
            dispatch(allowed, "/debug stop");
            check("debug.stop second call explicit", allowed.last() != null
                            && allowed.last().contains("The tick profiler hasn't started"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "debug.function explicit unsupported",
                    "/debug function r19test:hello", "Debug function tracing is not implemented");
            expectContains(allowed, "debug.unknown action explicit", "/debug bogus",
                    "Unknown debug action: bogus");

            // /publish：专用服 isPublished()==true；独立 JVM 无监听端口 → 原版 publishServer()==false 文案。
            expectContains(allowed, "publish.no bound port fallback explicit", "/publish",
                    "Unable to host local game");
            expectContains(allowed, "publish.invalid bool explicit",
                    "/publish allowCommands maybe", "Invalid allowCommands: maybe");
            expectContains(allowed, "publish.invalid gamemode explicit",
                    "/publish allowCommands true gamemode nope", "Invalid gamemode: nope");
            expectContains(allowed, "publish.invalid port explicit",
                    "/publish allowCommands true gamemode survival port 70000",
                    "Invalid port: 70000");
            expectContains(allowed, "publish.bad arg chain explicit", "/publish port 25565",
                    "Usage: /publish");
          } catch (final java.io.IOException ioEx) {
            check("diag.io-exception", false, String.valueOf(ioEx));
          }
        } finally {
            if (oldDebugDir == null) {
                System.clearProperty("mcchajian.debug.dir");
            } else {
                System.setProperty("mcchajian.debug.dir", oldDebugDir);
            }
            // 清理临时目录（含 JFR 文件）。
            try (java.util.stream.Stream<Path> walk = Files.walk(diagDir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (final java.io.IOException ignored) {
                        // 测试清理尽力而为。
                    }
                });
            } catch (final java.io.IOException ignored) {
                // 同上。
            }
        }

        // ---------------- 13c 数据包函数：/function /return /schedule + load/tick 标签 ----------------
        final Path fnRoot;
        try {
            fnRoot = Files.createTempDirectory("mcchajian-fn-selftest");
        } catch (final java.io.IOException ex) {
            throw new IllegalStateException("cannot create function selftest temp dir", ex);
        }
        final String oldDatapacks = System.getProperty("mcchajian.datapacks.dir");
        System.setProperty("mcchajian.datapacks.dir", fnRoot.toString());
        CommandFunctions.resetForTest();
        try (final StorageSandbox functionStorage = new StorageSandbox()) {
          try {
            final Path pack = fnRoot.resolve("pack");
            checkItemModifiers(pack);
            writeText(pack.resolve("data/r19test/worldgen/configured_feature/test/nested.json"),
                    "{\"type\":\"minecraft:simple_block\",\"config\":{\"to_place\":"
                    + "{\"type\":\"minecraft:simple_state_provider\",\"state\":{\"Name\":\"minecraft:stone\"}}}}");
            final PlaceCommand featureCommand = new PlaceCommand();
            final String[] featureArgs = {"feature", "r19test:"};
            check("place.feature enabled pack completion", featureCommand.tabComplete(allowed, featureArgs)
                    .contains("r19test:test/nested"), "r19test:test/nested");
            writeText(pack.resolve("data/r19test/function/hello.mcfunction"),
                    "say r19test-hello\nsetblock 15 100 12 stone\n");
            writeText(pack.resolve("data/r19test/function/returner.mcfunction"),
                    "say r19test-before-return\nreturn 7\nsay r19test-after-return\n");
            writeText(pack.resolve("data/r19test/function/nested.mcfunction"),
                    "say r19test-nested-outer\nfunction r19test:hello\nsay r19test-nested-after\n");
            writeText(pack.resolve("data/r19test/function/failer.mcfunction"), "return fail\n");
            writeText(pack.resolve("data/r19test/function/chainer.mcfunction"),
                    "return run function r19test:returner\n");
            writeText(pack.resolve("data/r19test/function/context.mcfunction"),
                    "return run execute if dimension the_nether run function r19test:context_child\n");
            writeText(pack.resolve("data/r19test/function/context_child.mcfunction"),
                    "return run execute in the_end if dimension the_end run random value -13\n");
            writeText(pack.resolve("data/r19test/function/context_store.mcfunction"),
                    "execute if dimension the_nether run random value 44\n"
                    + "return run scoreboard players get Out fnresults\n");
            writeText(pack.resolve("data/r19test/function/context_reject.mcfunction"),
                    "return run weather clear\n");
            writeText(pack.resolve("data/r19test/function/context_pos.mcfunction"),
                    "return run execute positioned ~ ~1 ~ run data get block ~ ~ ~\n");
            writeText(pack.resolve("data/r19test/function/cond_ok.mcfunction"), "return 0\n");
            writeText(pack.resolve("data/r19test/function/signed.mcfunction"),
                    "return run scoreboard players get Signed fnresults\nreturn 99\n");
            writeText(pack.resolve("data/r19test/function/failed_run.mcfunction"),
                    "return run execute if entity Nobody\nreturn 99\n");
            writeText(pack.resolve("data/r19test/function/cond_fail.mcfunction"), "return fail\n");
            writeText(pack.resolve("data/r19test/function/cond_none.mcfunction"),
                    "say r19test-if-func-none\n");
            writeText(pack.resolve("data/r19test/function/macro.mcfunction"),
                    "$say unsupported\n");
            writeText(pack.resolve("data/r19test/function/scheduled.mcfunction"),
                    "say r19test-scheduled-ran\n");
            writeText(pack.resolve("data/r19test/function/on_load.mcfunction"),
                    "say r19test-load-ran\n");
            writeText(pack.resolve("data/r19test/function/on_tick.mcfunction"),
                    "say r19test-tick-ran\n");
            writeText(pack.resolve("data/minecraft/tags/function/load.json"),
                    "{\"values\":[\"r19test:on_load\"]}\n");
            writeText(pack.resolve("data/minecraft/tags/function/tick.json"),
                    "{\"values\":[\"r19test:on_tick\"]}\n");
            writeText(pack.resolve("pack.mcmeta"),
                    "{\"pack\":{\"pack_format\":71,\"description\":\"selftest datapack\"}}\n");
            writeLootNumberFixtures(pack.resolve("data/r19test/loot_table"));
            writeText(pack.resolve("data/r19test/loot_table/test.json"),
                    "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:alternatives\","
                            + "\"children\":[{\"type\":\"minecraft:item\",\"name\":"
                            + "\"minecraft:stick\",\"functions\":[{\"function\":"
                            + "\"minecraft:set_count\",\"count\":3}]},{\"type\":"
                            + "\"minecraft:item\",\"name\":\"minecraft:apple\"}]}]}]}\n");
            writeText(pack.resolve("data/r19test/loot_table/roll2.json"),
                    "{\"pools\":[{\"rolls\":2,\"entries\":[{\"type\":\"minecraft:item\","
                            + "\"name\":\"minecraft:diamond\",\"functions\":[{\"function\":"
                            + "\"minecraft:set_count\",\"count\":{\"min\":2,\"max\":2}}]}]}]}\n");
            writeText(pack.resolve("data/r19test/loot_table/group.json"),
                    "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:group\","
                            + "\"children\":[{\"type\":\"minecraft:item\",\"name\":"
                            + "\"minecraft:emerald\"},{\"type\":\"minecraft:item\","
                            + "\"name\":\"minecraft:gold_ingot\",\"functions\":[{\"function\":"
                            + "\"minecraft:set_count\",\"count\":{\"type\":\"constant\","
                            + "\"value\":2}}]}]}]}]}\n");
            writeText(pack.resolve("data/r19test/loot_table/zerochance.json"),
                    "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\","
                            + "\"name\":\"minecraft:stick\",\"conditions\":[{\"condition\":"
                            + "\"minecraft:random_chance\",\"chance\":0.0}]}]}]}\n");
            writeText(pack.resolve("data/r19test/loot_table/badfun.json"),
                    "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\","
                            + "\"name\":\"minecraft:stick\",\"functions\":[{\"function\":"
                            + "\"minecraft:set_nbt\",\"tag\":\"{}\"}]}]}]}\n");
            writeText(pack.resolve("data/r19test/loot_table/badentry.json"),
                    "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:loot_table\","
                            + "\"value\":\"r19test:nope\"}]}]}\n");
            writeText(pack.resolve("data/r19test/loot_table/baditem.json"),
                    "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\","
                            + "\"name\":\"minecraft:not_an_item\"}]}]}\n");
            // Entity loot table (round 33): type_specific (fish trophy/treasured defaults),
            // components (variant -> no context), fishofthieves:fish_variant_loot_config
            // (config/fishofthieves.json missing -> false), flags.is_on_fire + direct_attacker
            // mainhand smelts_loot context, and entity count functions.
            writeText(pack.resolve("data/r19test/loot_table/entities/fishmob.json"),
                    "{\"type\":\"minecraft:entity\",\"pools\":["
                            + "{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\","
                            + "\"name\":\"minecraft:cod\",\"functions\":["
                            + "{\"function\":\"minecraft:set_count\",\"count\":3,"
                            + "\"add\":false,\"conditions\":[{\"condition\":"
                            + "\"minecraft:entity_properties\",\"entity\":\"this\","
                            + "\"predicate\":{\"type_specific\":{\"type\":"
                            + "\"fishofthieves:treasured\",\"treasured\":false}}}]},"
                            + "{\"function\":\"minecraft:set_count\",\"count\":9,"
                            + "\"add\":false,\"conditions\":[{\"condition\":"
                            + "\"minecraft:entity_properties\",\"entity\":\"this\","
                            + "\"predicate\":{\"type_specific\":{\"type\":"
                            + "\"fishofthieves:trophy\",\"trophy\":true}}}]},"
                            + "{\"function\":\"minecraft:set_count\",\"count\":7,"
                            + "\"add\":false,\"conditions\":[{\"condition\":"
                            + "\"minecraft:entity_properties\",\"entity\":\"this\","
                            + "\"predicate\":{\"type\":\"r19test:fishmob\","
                            + "\"components\":{\"fishofthieves:pondie/variant\":"
                            + "\"fishofthieves:charcoal\"}}}]}]}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"fishofthieves:fish_variant_loot_config\"}],\"entries\":["
                            + "{\"type\":\"minecraft:item\",\"name\":\"minecraft:salmon\"}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"minecraft:inverted\",\"term\":{\"condition\":"
                            + "\"fishofthieves:fish_variant_loot_config\"}}],\"entries\":["
                            + "{\"type\":\"minecraft:item\",\"name\":\"minecraft:bone\"}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"minecraft:entity_properties\",\"entity\":\"direct_attacker\","
                            + "\"predicate\":{\"equipment\":{\"mainhand\":{\"predicates\":{"
                            + "\"minecraft:enchantments\":[{\"enchantments\":"
                            + "\"#minecraft:smelts_loot\",\"levels\":{\"min\":1}}]}}}}}],"
                            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":"
                            + "\"minecraft:arrow\"}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"minecraft:entity_properties\",\"entity\":\"this\","
                            + "\"predicate\":{\"flags\":{\"is_on_fire\":true}}}],"
                            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":"
                            + "\"minecraft:coal\"}]}]}\n");
            // Entity loot table (round 31): killed_by_player / random_chance_with_enchanted_bonus
            // / entity_properties(type) / entity_properties(flags -> no context) conditions.
            writeText(pack.resolve("data/r19test/loot_table/entities/lootmob.json"),
                    "{\"type\":\"minecraft:entity\",\"pools\":["
                            + "{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\","
                            + "\"name\":\"minecraft:rotten_flesh\",\"functions\":["
                            + "{\"function\":\"minecraft:set_count\",\"count\":{"
                            + "\"type\":\"minecraft:uniform\",\"min\":1,\"max\":1}},"
                            + "{\"function\":\"minecraft:enchanted_count_increase\","
                            + "\"count\":{\"type\":\"minecraft:uniform\",\"min\":0,"
                            + "\"max\":1},\"enchantment\":\"minecraft:looting\"}]}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"minecraft:killed_by_player\"},{\"condition\":"
                            + "\"minecraft:random_chance_with_enchanted_bonus\","
                            + "\"unenchanted_chance\":1.0,\"enchanted_chance\":{"
                            + "\"type\":\"minecraft:linear\",\"base\":1.0,"
                            + "\"per_level_above_first\":0.0},\"enchantment\":"
                            + "\"minecraft:looting\"}],\"entries\":[{\"type\":"
                            + "\"minecraft:item\",\"name\":\"minecraft:bone\"}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"minecraft:random_chance_with_enchanted_bonus\","
                            + "\"unenchanted_chance\":0.0,\"enchanted_chance\":{"
                            + "\"type\":\"minecraft:linear\",\"base\":1.0,"
                            + "\"per_level_above_first\":0.0},\"enchantment\":"
                            + "\"minecraft:looting\"}],\"entries\":[{\"type\":"
                            + "\"minecraft:item\",\"name\":\"minecraft:arrow\"}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"minecraft:entity_properties\",\"entity\":\"this\","
                            + "\"predicate\":{\"type\":\"r19test:lootmob\"}}],"
                            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":"
                            + "\"minecraft:emerald\"}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"minecraft:entity_properties\",\"entity\":\"this\","
                            + "\"predicate\":{\"flags\":{\"is_on_fire\":true}}}],"
                            + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":"
                            + "\"minecraft:coal\"}]},"
                            + "{\"rolls\":1,\"conditions\":[{\"condition\":"
                            + "\"minecraft:random_chance_with_enchanted_bonus\","
                            + "\"unenchanted_chance\":0.0,\"enchanted_chance\":{"
                            + "\"type\":\"minecraft:linear\",\"base\":0.0,"
                            + "\"per_level_above_first\":0.0},\"enchantment\":"
                            + "\"minecraft:looting\"}],\"entries\":[{\"type\":"
                            + "\"minecraft:item\",\"name\":\"minecraft:diamond\"}]}]}\n");

            // /function：真实读取数据包并逐行分发；命令计数含嵌套子树。
            clear(allowed);
            dispatch(allowed, "/function r19test:hello");
            check("function.hello executed (2 commands, 0 nested)",
                    allowed.last() != null && allowed.last().equals(
                            "Executed function r19test:hello (2 commands, 0 nested function calls)"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/function r19test:returner");
            check("function.return stops after return 7 (2 commands, returned 7)",
                    allowed.last() != null && allowed.last().equals(
                            "Function r19test:returner returned 7 (2 commands, 0 nested function calls)"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/function r19test:nested");
            check("function.nested counts child subtree (5 commands, 1 nested call)",
                    allowed.last() != null && allowed.last().equals(
                            "Executed function r19test:nested (5 commands, 1 nested function calls)"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/function r19test:failer");
            check("function.return fail reported (1 command, returned fail)",
                    allowed.last() != null && allowed.last().equals(
                            "Function r19test:failer returned fail (1 commands, 0 nested function calls)"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/function r19test:chainer");
            check("function.return run function passes child value through (3 commands, 1 nested)",
                    allowed.last() != null && allowed.last().equals(
                            "Function r19test:chainer returned 7 (3 commands, 1 nested function calls)"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            {
                final ClassLoader loader = CommandExecutionSelfTest.class.getClassLoader();
                final var limitedWorld = (org.bukkit.World) java.lang.reflect.Proxy.newProxyInstance(loader,
                        new Class<?>[]{org.bukkit.World.class}, (proxy, method, args0) -> switch (method.getName()) {
                            case "getGameRuleValue" -> "1";
                            default -> throw new UnsupportedOperationException(method.getName());
                        });
                final var bystander = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(loader,
                        new Class<?>[]{org.bukkit.entity.Player.class}, (proxy, method, args0) -> {
                            throw new AssertionError("Unexpected player access: " + method.getName());
                        });
                final var limitedServer = (Server) java.lang.reflect.Proxy.newProxyInstance(loader,
                        new Class<?>[]{Server.class}, (proxy, method, args0) -> switch (method.getName()) {
                            case "getWorlds" -> List.of(limitedWorld);
                            case "getOnlinePlayers" -> List.of(bystander, bystander);
                            default -> throw new UnsupportedOperationException(method.getName());
                        });
                final TestSender limited = new TestSender("Limited", true, limitedServer);
                expectContains(limited, "execute.fork budget preflight",
                        "/execute as @a run say should_not_run", "Command fork limit (1) exceeded");
                expectContains(limited, "function.shared sequence budget",
                        "/function r19test:chainer", "Command chain limit (1) exceeded");
                expectContains(limited, "function.new chain has fresh budget",
                        "/function r19test:cond_ok", "returned 0 (1 commands");
            }
            expectContains(allowed, "execute.function result setup",
                    "/scoreboard objectives add fnresults dummy", "Added objective 'fnresults'");
            expectContains(allowed, "execute.function signed setup",
                    "/scoreboard players set Signed fnresults -1", "to -1");
            for (final String[] expected : new String[][] {
                    {"signed", "-1", "1"}, {"cond_ok", "0", "1"}, {"failed_run", "0", "0"},
                    {"failer", "0", "0"}, {"chainer", "7", "1"}}) {
                dispatch(allowed, "/execute store result score Out fnresults store success score Flag"
                        + " fnresults run function r19test:" + expected[0]);
                expectEquals(allowed, "execute.function result " + expected[0],
                        "/scoreboard players get Out fnresults", "Score for Out on 'fnresults' is " + expected[1]);
                expectEquals(allowed, "execute.function success " + expected[0],
                        "/scoreboard players get Flag fnresults", "Score for Flag on 'fnresults' is " + expected[2]);
            }
            expectContains(allowed, "execute.function nested dimensions",
                    "/execute in the_nether run function r19test:context", "returned -13");
            expectContains(allowed, "execute.function nested dimension failure",
                    "/execute in the_end run function r19test:context", "returned fail");
            expectContains(allowed, "execute.function nested condition",
                    "/execute in the_nether if function r19test:context", "Test passed, count: 1");
            expectContains(allowed, "execute.function reversed nested condition",
                    "/execute in the_end unless function r19test:context", "Test passed");
            expectContains(allowed, "execute.function dimension switch inside return",
                    "/execute in the_nether run function r19test:context_child", "returned -13");
            expectContains(allowed, "execute.function unsupported command rejected in return",
                    "/execute in the_nether run function r19test:context_reject", "returned fail");
            check("execute.function unsupported command did not bypass admission",
                    allowed.containsMatching("supports only"), String.valueOf(allowed.messages));
            expectContains(allowed, "execute.function positioned context",
                    "/execute positioned 2 255 7 in the_end run function r19test:context_pos", "returned fail");
            check("execute.function console relative source reached coordinate check",
                    allowed.containsMatching("out of this world"), String.valueOf(allowed.messages));
            dispatch(allowed, "/execute in the_nether store result score Out fnresults"
                    + " store success score Flag fnresults run function r19test:context");
            expectEquals(allowed, "execute.function nether result",
                    "/scoreboard players get Out fnresults", "Score for Out on 'fnresults' is -13");
            expectEquals(allowed, "execute.function nether success",
                    "/scoreboard players get Flag fnresults", "Score for Flag on 'fnresults' is 1");
            dispatch(allowed, "/execute in the_nether store result score Out fnresults"
                    + " run function r19test:context_store");
            expectEquals(allowed, "execute.function inner score sees original value",
                    "/scoreboard players get Out fnresults", "Score for Out on 'fnresults' is -13");
            final TestSender noRandom = new TestSender("Restricted", true, server) {
                @Override public boolean hasPermission(String permission) {
                    return !"minecraft.command.random".equals(permission);
                }
            };
            expectContains(noRandom, "execute.function preserves command permission",
                    "/execute in the_nether run function r19test:context", "returned fail");
            check("execute.function permission denied",
                    noRandom.containsMatching("do not have permission"), String.valueOf(noRandom.messages));
            expectContains(allowed, "execute.function result cleanup",
                    "/scoreboard objectives remove fnresults", "Removed objective 'fnresults'");
            clear(allowed);
            dispatch(allowed, "/execute if function r19test:cond_ok run tps");
            check("execute.if function return 0 -> inner runs",
                    allowed.last() != null && allowed.last().contains("TPS"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/execute if function r19test:returner run tps");
            check("execute.if function returner (return 7) -> inner runs",
                    allowed.last() != null && allowed.last().contains("TPS"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/execute if function r19test:chainer run tps");
            check("execute.if function chainer (return run function) -> inner runs",
                    allowed.last() != null && allowed.last().contains("TPS"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "execute.if function fail -> condition failed",
                    "/execute if function r19test:cond_fail run tps",
                    "Condition failed: if function r19test:cond_fail");
            clear(allowed);
            dispatch(allowed, "/execute unless function r19test:cond_fail run tps");
            check("execute.unless function fail -> inner runs",
                    allowed.last() != null && allowed.last().contains("TPS"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "execute.if function no-return -> condition failed",
                    "/execute if function r19test:cond_none run tps",
                    "Condition failed: if function r19test:cond_none");
            expectContains(allowed, "execute.if function unknown explicit",
                    "/execute if function r19test:nope run tps",
                    "Unknown function: r19test:nope");
            expectContains(allowed, "execute.if function usage",
                    "/execute if function", "Usage: if|unless function <name>");
            expectContains(allowed, "execute.if loaded needs position",
                    "/execute if loaded 0 100 0 run tps", "requires a position source");
            expectContains(allowed, "execute.if loaded usage",
                    "/execute if loaded 0 100", "Usage: if|unless loaded <x> <y> <z>");
            expectContains(allowed, "execute.if items entity empty target -> condition failed",
                    "/execute if items entity Nobody weapon.mainhand minecraft:stone run tps",
                    "Condition failed: if items entity Nobody weapon.mainhand minecraft:stone");
            expectContains(allowed, "execute.if items entity usage",
                    "/execute if items entity Nobody",
                    "Usage: if|unless items entity <targets> <slot> <item_predicate>");
            expectContains(allowed, "execute.if items entity unknown slot",
                    "/execute if items entity Nobody bogus minecraft:stone run tps",
                    "Unknown item slot: bogus (expected mainhand/offhand/head/chest/legs/feet");
            expectContains(allowed, "execute.if items entity unknown item",
                    "/execute if items entity Nobody weapon.mainhand notaitem run tps",
                    "Unknown item: notaitem");
            expectContains(allowed, "execute.if items count still requires a target",
                    "/execute if items entity Nobody weapon.mainhand minecraft:stone[count=1]"
                            + " run tps",
                    "Condition failed: if items entity Nobody");
            expectContains(allowed, "execute.if items block needs position",
                    "/execute if items block 0 100 0 container.0 minecraft:stone run tps",
                    "requires a position source");
            expectContains(allowed, "execute.if items block usage",
                    "/execute if items block 0 100 0",
                    "Usage: if|unless items block <x> <y> <z> <slot> <item_predicate>");
            expectContains(allowed, "execute.if items unknown source",
                    "/execute if items bogus x run tps",
                    "Unsupported execute items source: bogus (supported: block, entity)");
            expectContains(allowed, "function.unknown explicit",
                    "/function r19test:nope", "Unknown function: r19test:nope");
            expectContains(allowed, "function.invalid macro line rejected",
                    "/function r19test:macro", "Missing macro placeholder");
            expectContains(allowed, "function.args rejected explicitly",
                    "/function r19test:hello extra", "Expected function arguments as a compound tag");
            checkFunctionMacros(allowed, pack);
            expectContains(allowed, "return.outside function explicit",
                    "/return 5", "You can only use /return inside a function.");
            clear(allowed);
            dispatch(allowed, "/return");
            check("return.usage outside function",
                    allowed.last() != null && allowed.last().contains("Usage: /return"),
                    String.valueOf(allowed.last()));

            // #minecraft:load（首个 tick 一次）与 #minecraft:tick（每 tick）。
            CommandFunctions.resetForTest();
            CommandFunctions.onTick(0L);
            check("function.load tag ran once at first tick",
                    CommandFunctions.loadTagRunCount() == 1,
                    "load=" + CommandFunctions.loadTagRunCount());
            check("function.tick tag ran at tick 0",
                    CommandFunctions.tickTagRunCount() == 1,
                    "tick=" + CommandFunctions.tickTagRunCount());
            CommandFunctions.onTick(1L);
            check("function.load tag not rerun; tick tag ran again",
                    CommandFunctions.loadTagRunCount() == 1
                            && CommandFunctions.tickTagRunCount() == 2,
                    "load=" + CommandFunctions.loadTagRunCount()
                            + " tick=" + CommandFunctions.tickTagRunCount());

            // /schedule：真实登记 + onTick 到期执行 + clear。
            CommandFunctions.resetForTest();
            clear(allowed);
            dispatch(allowed, "/schedule function r19test:scheduled 5t");
            check("schedule.function acknowledged (5t at tick 5)",
                    allowed.last() != null && allowed.last().contains(
                            "Scheduled function r19test:scheduled to run in 5 ticks (replace; at tick 5)"),
                    String.valueOf(allowed.last()));
            check("schedule.pending==1", CommandFunctions.pendingCount() == 1,
                    "pending=" + CommandFunctions.pendingCount());
            CommandFunctions.onTick(4L);
            check("schedule.not due at tick 4",
                    CommandFunctions.pendingCount() == 1
                            && CommandFunctions.lastScheduledRuns() == 0,
                    "pending=" + CommandFunctions.pendingCount()
                            + " runs=" + CommandFunctions.lastScheduledRuns());
            CommandFunctions.onTick(5L);
            check("schedule.fired at tick 5 (pending 0, runs 1)",
                    CommandFunctions.pendingCount() == 0
                            && CommandFunctions.lastScheduledRuns() == 1,
                    "pending=" + CommandFunctions.pendingCount()
                            + " runs=" + CommandFunctions.lastScheduledRuns());
            expectContains(allowed, "schedule.unknown function explicit",
                    "/schedule function r19test:nope 5t", "Unknown function: r19test:nope");
            expectContains(allowed, "schedule.invalid time explicit",
                    "/schedule function r19test:scheduled soon", "Invalid time: soon");
            expectContains(allowed, "schedule.invalid mode explicit",
                    "/schedule function r19test:scheduled 5t merge",
                    "Invalid schedule mode: merge");
            clear(allowed);
            dispatch(allowed, "/schedule clear r19test:scheduled");
            check("schedule.clear when none explicit",
                    allowed.last() != null && allowed.last().contains(
                            "No scheduled function for r19test:scheduled"),
                    String.valueOf(allowed.last()));

            // /datapack：真实启停世界数据包并立即影响函数查找（内存态，不写 level.dat）。
            clear(allowed);
            dispatch(allowed, "/datapack list enabled");
            check("datapack.list enabled shows pack + description",
                    allowed.last() != null
                            && allowed.last().contains("Enabled data packs (1): pack (\"selftest datapack\")"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/datapack list available");
            check("datapack.list available empty when all enabled",
                    allowed.last() != null && allowed.last().contains("No disabled data packs"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/datapack disable pack");
            check("place.feature disabled pack hidden", !featureCommand.tabComplete(allowed, featureArgs)
                    .contains("r19test:test/nested"), "r19test:test/nested");
            check("datapack.disable acknowledged",
                    allowed.last() != null && allowed.last().contains("Disabled data pack pack"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "datapack.function blocked after disable",
                    "/function r19test:hello", "Unknown function: r19test:hello");
            clear(allowed);
            dispatch(allowed, "/datapack list enabled");
            check("datapack.list enabled empty after disable",
                    allowed.last() != null && allowed.last().contains("No data packs are enabled"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/datapack list available");
            check("datapack.list available shows disabled pack",
                    allowed.last() != null && allowed.last().contains("Available (disabled) data packs (1): pack"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/datapack enable pack first");
            check("place.feature re-enabled pack completion", featureCommand.tabComplete(allowed, featureArgs)
                    .contains("r19test:test/nested"), "r19test:test/nested");
            check("datapack.enable first acknowledged",
                    allowed.last() != null && allowed.last().contains("Enabled data pack pack")
                            && allowed.last().contains("position: first"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/function r19test:hello");
            check("datapack.function restored after enable",
                    allowed.last() != null && allowed.last().equals(
                            "Executed function r19test:hello (2 commands, 0 nested function calls)"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "datapack.enable already enabled explicit",
                    "/datapack enable pack", "Data pack pack is already enabled.");
            expectContains(allowed, "datapack.disable unknown explicit",
                    "/datapack disable nope", "Unknown data pack: nope");
            clear(allowed);
            dispatch(allowed, "/datapack disable pack");
            expectContains(allowed, "datapack.enable unknown anchor explicit",
                    "/datapack enable pack after nope", "Unknown data pack anchor: nope");
            expectContains(allowed, "datapack.enable invalid position explicit",
                    "/datapack enable pack middle", "Invalid datapack position: middle");
            clear(allowed);
            dispatch(allowed, "/datapack enable pack");
            check("datapack.enable default last acknowledged",
                    allowed.last() != null && allowed.last().contains("Enabled data pack pack")
                            && allowed.last().contains("position: last"),
                    String.valueOf(allowed.last()));
            clear(allowed);
            dispatch(allowed, "/datapack");
            check("datapack.default list == enabled",
                    allowed.last() != null
                            && allowed.last().contains("Enabled data packs (1): pack (\"selftest datapack\")"),
                    String.valueOf(allowed.last()));

            // /loot：战利品表真实求值（数据包 loot_table JSON）+ give/spawn 错误路径。
            check("loot.exists true for datapack table", LootTables.exists("r19test:test"),
                    "exists=" + LootTables.exists("r19test:test"));
            check("loot.exists false for missing table", !LootTables.exists("r19test:nope"),
                    "exists=" + LootTables.exists("r19test:nope"));
            check("loot.listIds includes datapack tables",
                    LootTables.listIds().contains("r19test:test")
                            && LootTables.listIds().contains("r19test:roll2"),
                    "ids=" + LootTables.listIds().subList(0,
                            Math.min(6, LootTables.listIds().size())));
            final java.util.List<org.bukkit.inventory.ItemStack> lootA =
                    LootTables.evaluate("r19test:test");
            check("loot.evaluate alternatives + set_count (1 stack of 3 sticks)",
                    lootA.size() == 1 && lootA.get(0).getType() == org.bukkit.Material.STICK
                            && lootA.get(0).getAmount() == 3,
                    "n=" + lootA.size() + " first=" + LootTables.describe(
                            lootA.isEmpty() ? null : lootA.get(0)));
            final java.util.List<org.bukkit.inventory.ItemStack> lootB =
                    LootTables.evaluate("r19test:roll2");
            check("loot.evaluate rolls=2 + uniform count (2 stacks x 2 diamonds)",
                    lootB.size() == 2 && lootB.get(0).getType() == org.bukkit.Material.DIAMOND
                            && lootB.get(0).getAmount() == 2
                            && lootB.get(1).getType() == org.bukkit.Material.DIAMOND
                            && lootB.get(1).getAmount() == 2,
                    "n=" + lootB.size());
            final java.util.List<org.bukkit.inventory.ItemStack> lootC =
                    LootTables.evaluate("r19test:group");
            check("loot.evaluate group (emerald 1 + gold_ingot 2)",
                    lootC.size() == 2
                            && lootC.get(0).getType() == org.bukkit.Material.EMERALD
                            && lootC.get(0).getAmount() == 1
                            && lootC.get(1).getType() == org.bukkit.Material.GOLD_INGOT
                            && lootC.get(1).getAmount() == 2,
                    "n=" + lootC.size());
            final java.util.List<org.bukkit.inventory.ItemStack> lootD =
                    LootTables.evaluate("r19test:zerochance");
            check("loot.evaluate random_chance=0 yields nothing", lootD.isEmpty(),
                    "n=" + lootD.size());
            checkLootNumbers();
            checkLootSmelting();
            checkLootResources(pack.resolve("data/r19test/loot_table"));
            // Entity loot table (round 31). Round 48 bundles vanilla loot tables
            // (java/rt/resources/vanilla-data.zip): unknown ids still return null, while
            // minecraft:zombie now resolves to the real vanilla entity table.
            check("loot.entity unknown type -> null", LootTables.evaluateEntity(
                    "r19test:nope", true, 0) == null,
                    "missing tables return null");
            check("loot.entity bundled vanilla zombie table",
                    LootTables.evaluateEntity("minecraft:zombie", true, 0) != null,
                    "vanilla-data.zip entity tables");
            final java.util.List<org.bukkit.inventory.ItemStack> entKill =
                    LootTables.evaluateEntity("r19test:lootmob", true, 0);
            final java.util.Set<org.bukkit.Material> entKillTypes =
                    new java.util.HashSet<org.bukkit.Material>();
            for (final org.bukkit.inventory.ItemStack s : entKill) {
                entKillTypes.add(s.getType());
            }
            check("loot.entity killed_by_player + type match + unchanted chance",
                    entKill != null && entKillTypes.contains(org.bukkit.Material.ROTTEN_FLESH)
                            && entKillTypes.contains(org.bukkit.Material.BONE)
                            && entKillTypes.contains(org.bukkit.Material.EMERALD)
                            && !entKillTypes.contains(org.bukkit.Material.ARROW)
                            && !entKillTypes.contains(org.bukkit.Material.COAL)
                            && !entKillTypes.contains(org.bukkit.Material.DIAMOND),
                    "types=" + entKillTypes);
            final java.util.List<org.bukkit.inventory.ItemStack> entPassive =
                    LootTables.evaluateEntity("r19test:lootmob", false, 0);
            final java.util.Set<org.bukkit.Material> entPassiveTypes =
                    new java.util.HashSet<org.bukkit.Material>();
            for (final org.bukkit.inventory.ItemStack s : entPassive) {
                entPassiveTypes.add(s.getType());
            }
            check("loot.entity killed_by_player=false skips bone pool",
                    entPassiveTypes.contains(org.bukkit.Material.ROTTEN_FLESH)
                            && entPassiveTypes.contains(org.bukkit.Material.EMERALD)
                            && !entPassiveTypes.contains(org.bukkit.Material.BONE)
                            && !entPassiveTypes.contains(org.bukkit.Material.ARROW),
                    "types=" + entPassiveTypes);
            final java.util.List<org.bukkit.inventory.ItemStack> entLoot =
                    LootTables.evaluateEntity("r19test:lootmob", true, 1);
            final java.util.Set<org.bukkit.Material> entLootTypes =
                    new java.util.HashSet<org.bukkit.Material>();
            int fleshAmount = 0;
            for (final org.bukkit.inventory.ItemStack s : entLoot) {
                entLootTypes.add(s.getType());
                if (s.getType() == org.bukkit.Material.ROTTEN_FLESH) {
                    fleshAmount = s.getAmount();
                }
            }
            check("loot.entity looting=1 enables enchanted_chance arrow + count increase",
                    entLootTypes.contains(org.bukkit.Material.ARROW)
                            && entLootTypes.contains(org.bukkit.Material.BONE)
                            && fleshAmount >= 1 && fleshAmount <= 2,
                    "types=" + entLootTypes + " flesh=" + fleshAmount);
            // Round 33: type_specific / components / fish config / fire + smelts_loot.
            final java.util.List<org.bukkit.inventory.ItemStack> fmPlain =
                    LootTables.evaluateEntity("r19test:fishmob", true, 0);
            int codAmount = 0;
            boolean fmSalmon = false, fmBone = false, fmArrow = false, fmCoal = false;
            for (final org.bukkit.inventory.ItemStack s : fmPlain) {
                if (s.getType() == org.bukkit.Material.COD) {
                    codAmount = s.getAmount();
                } else if (s.getType() == org.bukkit.Material.SALMON) {
                    fmSalmon = true;
                } else if (s.getType() == org.bukkit.Material.BONE) {
                    fmBone = true;
                } else if (s.getType() == org.bukkit.Material.ARROW) {
                    fmArrow = true;
                } else if (s.getType() == org.bukkit.Material.COAL) {
                    fmCoal = true;
                }
            }
            check("loot.entity type_specific/treasured default + fish config false + "
                    + "components no-match (cod x3 + bone; no salmon/arrow/coal)",
                    codAmount == 3 && fmBone && !fmSalmon && !fmArrow && !fmCoal,
                    "cod=" + codAmount + " bone=" + fmBone + " salmon=" + fmSalmon
                            + " arrow=" + fmArrow + " coal=" + fmCoal);
            final java.util.List<org.bukkit.inventory.ItemStack> fmHot =
                    LootTables.evaluateEntity("r19test:fishmob", true, 0, true, true);
            int codHot = 0;
            boolean hotSalmon = false, hotBone = false, hotArrow = false, hotCoal = false;
            for (final org.bukkit.inventory.ItemStack s : fmHot) {
                if (s.getType() == org.bukkit.Material.COD) {
                    codHot = s.getAmount();
                } else if (s.getType() == org.bukkit.Material.SALMON) {
                    hotSalmon = true;
                } else if (s.getType() == org.bukkit.Material.BONE) {
                    hotBone = true;
                } else if (s.getType() == org.bukkit.Material.ARROW) {
                    hotArrow = true;
                } else if (s.getType() == org.bukkit.Material.COAL) {
                    hotCoal = true;
                }
            }
            check("loot.entity fire + direct_attacker smelts_loot enable coal/arrow pools",
                    codHot == 3 && hotBone && hotArrow && hotCoal && !hotSalmon,
                    "cod=" + codHot + " bone=" + hotBone + " arrow=" + hotArrow
                            + " coal=" + hotCoal + " salmon=" + hotSalmon);
            try {
                LootTables.evaluate("r19test:badfun");
                check("loot.unsupported function explicit", false, "no error thrown");
            } catch (final IllegalArgumentException ex) {
                check("loot.unsupported function explicit",
                        ex.getMessage() != null && ex.getMessage().contains("minecraft:set_nbt")
                                && ex.getMessage().contains("not supported"),
                        ex.getMessage());
            }
            try {
                LootTables.evaluate("r19test:badentry");
                check("loot.nested unknown table explicit", false, "no error thrown");
            } catch (final IllegalArgumentException ex) {
                check("loot.nested unknown table explicit",
                        ex.getMessage() != null
                                && ex.getMessage().contains("Unknown loot table: r19test:nope"),
                        ex.getMessage());
            }
            try {
                LootTables.evaluate("r19test:baditem");
                check("loot.unknown item explicit", false, "no error thrown");
            } catch (final IllegalArgumentException ex) {
                check("loot.unknown item explicit",
                        ex.getMessage() != null
                                && ex.getMessage().contains("unknown item minecraft:not_an_item"),
                        ex.getMessage());
            }
            expectContains(allowed, "loot.usage", "/loot", "Usage: /loot");
            expectContains(allowed, "loot.kill syntax", "/loot give Nobody kill", "Usage: /loot");
            expectContains(allowed, "loot.kill extra", "/loot give Nobody kill ProbeB extra", "Usage: /loot");
            expectContains(allowed, "loot.kill missing", "/loot give Nobody kill Nobody", "No entity was found");
            expectContains(allowed, "loot.kill invalid type", "/loot give Nobody kill @n[type=unknown_entity]",
                    "Unknown entity type");
            expectContains(allowed, "execute.entity repeated type",
                    "/execute if entity @e[type=cow,type=player]", "duplicate type");
            expectContains(allowed, "execute.entity invalid range",
                    "/execute if entity @e[type=cow,distance=4..1]", "invalid distance range");
            expectContains(allowed, "loot.mine missing coordinates",
                    "/loot give Nobody mine 1 2", "Usage: /loot");
            expectContains(allowed, "loot.mine hand requires player",
                    "/loot give Nobody mine 1 2 3 mainhand", "A player is required");
            expectContains(allowed, "loot.mine multiple hands",
                    "/loot give Nobody mine 1 2 3 offhand mainhand", "Only one mining tool");
            expectContains(allowed, "loot.mine amount rejected",
                    "/loot insert 0 0 0 mine 1 2 3 shears 2", "Expected one mining tool");
            expectContains(allowed, "loot.mine unknown tool",
                    "/loot replace entity Nobody weapon.mainhand mine 1 2 3 not_an_item", "Unknown item");
            final var miningHands = CommandRegistry.tabComplete(allowed,
                    "/loot replace block 1 2 3 container.0 2 mine ~ ~ ~ off", null);
            check("loot.mine hand completion", List.of("offhand").equals(miningHands), String.valueOf(miningHands));
            final var miningTool = LootTables.ToolInfo.of(new org.bukkit.inventory.ItemStack(
                    org.bukkit.Material.SHEARS));
            check("loot.mine tool snapshot", miningTool != null && miningTool.shears
                    && "shears".equals(miningTool.vanillaName) && miningTool.fortune == 0
                    && miningTool.silkTouch == 0 && LootTables.ToolInfo.of(null) == null,
                    String.valueOf(miningTool));
            expectContains(allowed, "loot.unknown action explicit", "/loot frob",
                    "Unknown loot action: frob");
            expectContains(allowed, "loot.give unknown player explicit",
                    "/loot give Nobody r19test:test", "Player not found: Nobody");
            expectContains(allowed, "loot.give unknown table explicit",
                    "/loot give Nobody r19test:nope", "Unknown loot table: r19test:nope");
            expectContains(allowed, "loot.spawn unknown table explicit",
                    "/loot spawn 0 0 0 r19test:nope", "Unknown loot table: r19test:nope");
            expectContains(allowed, "loot.spawn invalid coords explicit",
                    "/loot spawn x 0 0 r19test:test",
                    "Invalid coordinates: expected numeric x y z.");
            expectContains(allowed, "loot.spawn decimal coordinates",
                    "/loot spawn 4.25 0.75 -3.5 r19test:test", "No world is available.");
            expectContains(allowed, "loot.spawn non-finite",
                    "/loot spawn 0.25 NaN 0 r19test:test", "Invalid coordinates: expected numeric x y z.");
            expectContains(allowed, "loot.spawn bounds",
                    "/loot spawn 30000000.01 20.0 6 r19test:test", "That position is out of this world!");
            expectContains(allowed, "loot.spawn no world explicit",
                    "/loot spawn 0 0 0 r19test:test", "No world is available.");
            expectContains(allowed, "loot.insert no world explicit",
                    "/loot insert 0 0 0 r19test:test", "No world is available.");
            expectContains(allowed, "loot.insert invalid coords explicit",
                    "/loot insert x 0 0 r19test:test",
                    "Invalid coordinates: expected integer x y z.");
            expectContains(allowed, "loot.insert unknown table explicit",
                    "/loot insert 0 0 0 r19test:nope", "Unknown loot table: r19test:nope");
            expectContains(allowed, "loot.replace block range invalid count",
                    "/loot replace block 0 0 0 container.1 0 loot r19test:test", "Invalid slot count");
            expectContains(allowed, "loot.replace block no world",
                    "/loot replace block 0 0 0 container.1 loot r19test:test", "No world is available.");
            expectContains(allowed, "loot.replace ender invalid 27",
                    "/loot replace entity Nobody enderchest.27 loot r19test:test", "Unknown item slot");
            expectContains(allowed, "loot.replace ender invalid negative",
                    "/loot replace entity Nobody enderchest.-1 loot r19test:test", "Unknown item slot");
            expectContains(allowed, "loot.replace ender valid 26",
                    "/loot replace entity Nobody enderchest.26 loot r19test:test", "Player not found");
            final var enderSlots = CommandRegistry.tabComplete(allowed, "/item clear Nobody enderchest.", null);
            check("item.enderchest all slots", enderSlots.size() == 27 && enderSlots.contains("enderchest.0")
                    && enderSlots.contains("enderchest.26"), String.valueOf(enderSlots));
            expectContains(allowed, "loot.replace entity invalid slot",
                    "/loot replace entity Nobody hotbar.99 loot r19test:test", "Unknown item slot");
            expectContains(allowed, "loot.replace entity no player",
                    "/loot replace entity Nobody weapon.offhand 1 loot r19test:test", "Player not found");
            expectContains(allowed, "loot.give canonical syntax unknown table",
                    "/loot give Nobody loot r19test:nope", "Unknown loot table: r19test:nope");
            expectContains(allowed, "loot.insert usage", "/loot insert 0 0 0", "Usage: /loot");
            checkSchedules(allowed, pack);
          } catch (final java.io.IOException ioEx) {
            check("function.io-exception", false, String.valueOf(ioEx));
          }
        } finally {
            CommandFunctions.resetForTest();
            if (oldDatapacks == null) {
                System.clearProperty("mcchajian.datapacks.dir");
            } else {
                System.setProperty("mcchajian.datapacks.dir", oldDatapacks);
            }
            try (java.util.stream.Stream<Path> walk = Files.walk(fnRoot)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (final java.io.IOException ignored) {
                        // 清理尽力而为。
                    }
                });
            } catch (final java.io.IOException ignored) {
                // 同上。
            }
        }

        // ---------------- 13d 世界 tick 控制：/tick（独立 JVM 无 native 时诚实报不可用） ----------------
        clear(allowed);
        dispatch(allowed, "/tick");
        check("tick.usage", allowed.last() != null && allowed.last().contains("Usage: /tick"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "tick.unknown action explicit", "/tick bogus",
                "Unknown tick action: bogus");
        expectContains(allowed, "tick.invalid rate explicit", "/tick rate abc",
                "Invalid tick rate: abc");
        expectContains(allowed, "tick.invalid rate range explicit", "/tick rate 0",
                "Invalid tick rate: 0");
        expectContains(allowed, "tick.invalid step count explicit", "/tick step 0",
                "Invalid step count: 0");
        expectContains(allowed, "tick.invalid sprint time explicit", "/tick sprint soon",
                "Invalid sprint time: soon");
        clear(allowed);
        dispatch(allowed, "/tick query");
        check("tick.query unbound native explicit (not fake state)",
                allowed.last() != null && allowed.last().contains("Tick control is unavailable")
                        && allowed.last().contains("not bound"),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/tick freeze");
        check("tick.freeze unbound native explicit (not fake freeze)",
                allowed.last() != null && allowed.last().contains("Tick control is unavailable"),
                String.valueOf(allowed.last()));

        // ---------------- 13e 跨服转移：/transfer（参数/错误路径；真实发包由 heavy_join_probe） ----------------
        clear(allowed);
        dispatch(allowed, "/transfer");
        check("transfer.usage", allowed.last() != null && allowed.last().contains("Usage: /transfer"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "transfer.invalid port explicit", "/transfer example.com badport 1",
                "Invalid port: badport (expected 1..65535)");
        expectContains(allowed, "transfer.port out of range explicit", "/transfer example.com 70000 1",
                "Invalid port: 70000 (expected 1..65535)");
        expectContains(allowed, "transfer.no players matched (name)", "/transfer example.com Nobody",
                "No players matched: Nobody");
        expectContains(allowed, "transfer.no players matched (port path)",
                "/transfer example.com 25565 Nobody", "No players matched: Nobody");
        expectContains(allowed, "transfer.too many args", "/transfer a 1 b c",
                "Usage: /transfer");
        clear(allowed);
        dispatch(allowed, "/transfer example.com @s");
        check("transfer.@s from non-player source rejected explicitly",
                allowed.last() != null && (allowed.last().contains("No players matched: @s")
                        || allowed.last().contains("do not have permission")),
                String.valueOf(allowed.last()));

        // ---------------- 13f 旁观：/spectate（参数/错误路径；真实 Set Camera 由 heavy_join_probe） ----------------
        clear(allowed);
        dispatch(allowed, "/spectate");
        check("spectate.usage", allowed.last() != null && allowed.last().contains("Usage: /spectate"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "spectate.unknown player explicit", "/spectate Nobody",
                "Player not found: Nobody");
        expectContains(allowed, "spectate.too many args explicit", "/spectate a b c",
                "Usage: /spectate");
        clear(allowed);
        dispatch(allowed, "/spectate @e");
        check("spectate.@e selector explicit (unsupported selector or permission, not fake target)",
                allowed.last() != null && (allowed.last().contains("selector")
                        || allowed.last().contains("permission")),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/spectate @a");
        check("spectate.@a no online players explicit",
                allowed.last() != null && (allowed.last().contains("No players matched: @a")
                        || allowed.last().contains("permission")),
                String.valueOf(allowed.last()));
        clear(allowed);
        dispatch(allowed, "/spectate Nobody HeavyProbe");
        check("spectate.unknown player with explicit spectator target explicit",
                allowed.last() != null && allowed.last().contains("Player not found: Nobody"),
                String.valueOf(allowed.last()));

        // ---------------- 13g 玩家属性：/attribute（真实属性表/公式静态断言 + 命令错误路径） ----------------
        clear(allowed);
        dispatch(allowed, "/attribute");
        check("attribute.usage", allowed.last() != null
                        && allowed.last().contains("Usage: /attribute"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "attribute.unknown player explicit",
                "/attribute Nobody minecraft:max_health get", "Player not found: Nobody");
        expectContains(allowed, "attribute.too few args explicit",
                "/attribute Nobody max_health", "Usage: /attribute");
        clear(allowed);
        dispatch(allowed, "/attribute @e minecraft:max_health get");
        check("attribute.@e selector explicit",
                allowed.last() != null && (allowed.last().contains("selector")
                        || allowed.last().contains("permission")),
                String.valueOf(allowed.last()));
        check("attribute parsing: bare / minecraft: / generic. / player. / unknown",
                AttributeInstanceImpl.parseAttribute("max_health")
                        == org.bukkit.attribute.Attribute.MAX_HEALTH
                        && AttributeInstanceImpl.parseAttribute("minecraft:max_health")
                        == org.bukkit.attribute.Attribute.MAX_HEALTH
                        && AttributeInstanceImpl.parseAttribute("minecraft:generic.movement_speed")
                        == org.bukkit.attribute.Attribute.MOVEMENT_SPEED
                        && AttributeInstanceImpl.parseAttribute("player.block_interaction_range")
                        == org.bukkit.attribute.Attribute.BLOCK_INTERACTION_RANGE
                        && AttributeInstanceImpl.parseAttribute("nope") == null
                        && AttributeInstanceImpl.parseAttribute("othermod:max_health") == null,
                "parse checks");
        check("attribute network ids (6/10/19/22) + defaults",
                AttributeInstanceImpl.networkId(org.bukkit.attribute.Attribute.BLOCK_INTERACTION_RANGE) == 6
                        && AttributeInstanceImpl.networkId(org.bukkit.attribute.Attribute.ENTITY_INTERACTION_RANGE) == 10
                        && AttributeInstanceImpl.networkId(org.bukkit.attribute.Attribute.MAX_HEALTH) == 19
                        && AttributeInstanceImpl.networkId(org.bukkit.attribute.Attribute.MOVEMENT_SPEED) == 22
                        && AttributeInstanceImpl.defaultValue(org.bukkit.attribute.Attribute.MAX_HEALTH) == 20.0
                        && AttributeInstanceImpl.defaultValue(org.bukkit.attribute.Attribute.MOVEMENT_SPEED)
                                == (double) 0.1F
                        && AttributeInstanceImpl.defaultValue(org.bukkit.attribute.Attribute.BLOCK_INTERACTION_RANGE) == 4.5
                        && AttributeInstanceImpl.defaultValue(org.bukkit.attribute.Attribute.ENTITY_INTERACTION_RANGE) == 3.0,
                "ids/defaults");
        final java.util.List<org.bukkit.attribute.AttributeModifier> mods =
                java.util.List.of(
                        new org.bukkit.attribute.AttributeModifier(
                                org.bukkit.NamespacedKey.fromString("minecraft:add"),
                                5.0, org.bukkit.attribute.AttributeModifier.Operation.ADD_NUMBER),
                        new org.bukkit.attribute.AttributeModifier(
                                org.bukkit.NamespacedKey.fromString("minecraft:scalar"),
                                0.5, org.bukkit.attribute.AttributeModifier.Operation.ADD_SCALAR),
                        new org.bukkit.attribute.AttributeModifier(
                                org.bukkit.NamespacedKey.fromString("minecraft:total"),
                                0.2, org.bukkit.attribute.AttributeModifier.Operation.MULTIPLY_SCALAR_1));
        check("attribute vanilla formula (20+5)*(1+0.5)*(1+0.2) = 45.0",
                AttributeInstanceImpl.computeValue(20.0, mods) == 45.0,
                "value=" + AttributeInstanceImpl.computeValue(20.0, mods));
        check("attribute modifier key normalization (namespaced key string)",
                "minecraft:add".equals(AttributeInstanceImpl.modifierKeyString(mods.get(0))),
                AttributeInstanceImpl.modifierKeyString(mods.get(0)));

        // ---------------- 13h 空闲踢出：/setidletimeout（独立 JVM 无 native 时诚实报不可用） ----------------
        clear(allowed);
        dispatch(allowed, "/setidletimeout");
        check("setidletimeout.usage", allowed.last() != null
                        && allowed.last().contains("Usage: /setidletimeout"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "setidletimeout.invalid non-int explicit",
                "/setidletimeout abc", "Invalid minutes: abc");
        expectContains(allowed, "setidletimeout.negative explicit",
                "/setidletimeout -1", "Invalid minutes: -1");
        expectContains(allowed, "setidletimeout.too large explicit",
                "/setidletimeout 100001", "Invalid minutes: 100001");
        clear(allowed);
        dispatch(allowed, "/setidletimeout 5");
        check("setidletimeout.unbound native explicit (not fake state)",
                allowed.last() != null
                        && allowed.last().contains("Idle timeout control is unavailable")
                        && allowed.last().contains("not bound"),
                String.valueOf(allowed.last()));

        // ---------------- 13h-2 群系/结构定位：/locate（round 147：structure 真实命令面） ----------------
        expectContains(allowed, "locate.structure known no world",
                "/locate structure minecraft:village_plains", "No world is available.");
        expectContains(allowed, "locate.structure tag village alias no world",
                "/locate structure #village", "No world is available.");
        expectContains(allowed, "locate.structure legacy bare village unknown",
                "/locate structure village", "Unknown structure: village");
        expectContains(allowed, "locate.structure ocean monument known no world",
                "/locate structure ocean_monument", "No world is available.");
        expectContains(allowed, "locate.unknown biome explicit", "/locate biome notabiome",
                "Unknown biome: notabiome");
        expectContains(allowed, "locate.no world", "/locate biome plains",
                "No world is available.");
        check("tab.locate actions [biome, structure]",
                list("biome", "structure").equals(
                        CommandRegistry.tabComplete(allowed, "/locate ", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/locate ", null)));
        check("tab.locate biome names include plains",
                CommandRegistry.tabComplete(allowed, "/locate biome pla", null).contains("plains"),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/locate biome pla", null)));
        final java.util.List<String> locStructures =
                CommandRegistry.tabComplete(allowed, "/locate structure ", null);
        check("tab.locate structure ids (21 supported, namespaced)",
                locStructures.size() == 21
                        && locStructures.contains("minecraft:village_plains")
                        && locStructures.contains("minecraft:desert_pyramid")
                        && locStructures.contains("minecraft:monument")
                        && locStructures.contains("minecraft:fortress")
                        && locStructures.contains("minecraft:end_city")
                        && locStructures.contains("minecraft:stronghold")
                        && locStructures.contains("minecraft:buried_treasure"),
                String.valueOf(locStructures));
        final java.util.List<String> locTags =
                CommandRegistry.tabComplete(allowed, "/locate structure #", null);
        check("tab.locate indexed tags", locTags.size() == 16
                && locTags.contains("#minecraft:dolphin_located")
                && !locTags.contains("#minecraft:on_taiga_village_maps"), String.valueOf(locTags));
        check("tab.locate structure prefix minecraft:des",
                list("minecraft:desert_pyramid").equals(
                        CommandRegistry.tabComplete(allowed, "/locate structure minecraft:des",
                                null)),
                String.valueOf(CommandRegistry.tabComplete(
                        allowed, "/locate structure minecraft:des", null)));

        // ---------------- 13i 群系填充：/fillbiome（静态量化 + 错误路径；独立 JVM 无 native 明确报不可用） ----------------
        clear(allowed);
        dispatch(allowed, "/fillbiome");
        check("fillbiome.usage", allowed.last() != null
                        && allowed.last().contains("Usage: /fillbiome"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "fillbiome.missing biome usage explicit",
                "/fillbiome 0 0 0 15 15 15", "Usage: /fillbiome");
        expectContains(allowed, "fillbiome.unknown tag explicit",
                "/fillbiome 0 0 0 15 15 15 #minecraft:nope",
                "Unknown biome: #minecraft:nope");
        expectContains(allowed, "fillbiome.tag known resolves then native unavailable",
                "/fillbiome 0 0 0 15 15 15 #minecraft:is_forest",
                "Biome registry is unavailable");
        expectContains(allowed, "fillbiome.tag single-member known resolves then native",
                "/fillbiome 0 0 0 15 15 15 #minecraft:has_structure/desert_pyramid",
                "Biome registry is unavailable");
        check("fillbiome.BiomeTags is_forest members",
                BiomeTags.members("minecraft:is_forest").equals(java.util.List.of(
                        "minecraft:forest", "minecraft:flower_forest",
                        "minecraft:birch_forest", "minecraft:old_growth_birch_forest",
                        "minecraft:dark_forest", "minecraft:pale_garden", "minecraft:grove")),
                String.valueOf(BiomeTags.members("minecraft:is_forest")));
        check("fillbiome.BiomeTags recursive tag #refs resolved",
                BiomeTags.members("minecraft:is_ocean").contains("minecraft:ocean")
                        && BiomeTags.members("minecraft:is_ocean").contains("minecraft:deep_ocean")
                        && BiomeTags.members("minecraft:is_ocean").contains("minecraft:warm_ocean")
                        && BiomeTags.members("minecraft:is_overworld").size() == 54
                        && BiomeTags.members("minecraft:is_overworld").contains("minecraft:deep_dark")
                        && BiomeTags.members("minecraft:is_overworld")
                                .contains("minecraft:mushroom_fields"),
                "is_ocean=" + BiomeTags.members("minecraft:is_ocean")
                        + " is_overworld_size=" + BiomeTags.members("minecraft:is_overworld").size());
        check("fillbiome.BiomeTags single-member + unknown + size",
                BiomeTags.members("minecraft:has_structure/desert_pyramid").equals(
                        java.util.List.of("minecraft:desert"))
                        && BiomeTags.members("minecraft:is_nether").size() == 5
                        && BiomeTags.members("minecraft:is_beach").size() == 2
                        && BiomeTags.members("minecraft:nope").isEmpty()
                        && BiomeTags.size() == 68,
                "size=" + BiomeTags.size() + " desert_pyramid="
                        + BiomeTags.members("minecraft:has_structure/desert_pyramid"));
        final java.util.List<String> tagTab = CommandRegistry.tabComplete(allowed,
                "/fillbiome 0 0 0 15 15 15 #minecraft:is_f", null);
        check("tab.fillbiome biome tag #minecraft:is_f -> is_forest",
                tagTab.contains("#minecraft:is_forest")
                        && !tagTab.contains("#minecraft:is_beach")
                        && !tagTab.contains("minecraft:forest"),
                String.valueOf(tagTab));
        expectContains(allowed, "fillbiome.replace filter missing",
                "/fillbiome 0 0 0 15 15 15 desert replace", "Usage: /fillbiome");
        expectContains(allowed, "fillbiome.replace filter invalid",
                "/fillbiome 0 0 0 15 15 15 desert replace #nope", "Unknown biome: #nope");
        expectContains(allowed, "fillbiome.replace filter tag resolves",
                "/fillbiome 0 0 0 15 15 15 #is_nether replace #is_forest", "Biome registry is unavailable");
        final var replaceTab = CommandRegistry.tabComplete(allowed,
                "/fillbiome 0 0 0 15 15 15 desert rep", null);
        final var filterTab = CommandRegistry.tabComplete(allowed,
                "/fillbiome 0 0 0 15 15 15 desert replace #minecraft:is_f", null);
        check("tab.fillbiome replace and tag filter",
                replaceTab.contains("replace") && filterTab.contains("#minecraft:is_forest"),
                replaceTab + " / " + filterTab);
        expectContains(allowed, "fillbiome.replace target missing",
                "/fillbiome 0 0 0 15 15 15 replace minecraft:desert",
                "Biome filter replacement");
        expectContains(allowed, "fillbiome.out of world explicit",
                "/fillbiome 0 -100 0 15 15 15 minecraft:desert",
                "That position is out of this world!");
        expectContains(allowed, "fillbiome.too big explicit",
                "/fillbiome -8000 -64 -8000 8000 319 8000 minecraft:desert",
                "Too many blocks in the specified volume (maximum 32768, but specified ");
        expectContains(allowed, "fillbiome.console relative explicit",
                "/fillbiome ~ ~ ~ ~ ~ ~ minecraft:desert",
                "Relative coordinates (~) require a player sender");
        expectContains(allowed, "fillbiome.invalid coord explicit",
                "/fillbiome abc 0 0 15 15 15 minecraft:desert", "Invalid coordinate: abc");
        clear(allowed);
        dispatch(allowed, "/fillbiome 0 0 0 15 15 15 minecraft:desert");
        check("fillbiome.unbound native explicit (not fake fill)",
                allowed.last() != null
                        && allowed.last().contains("Biome registry is unavailable")
                        && allowed.last().contains("not bound"),
                String.valueOf(allowed.last()));
        check("fillbiome.quantize floors to 4-block cells",
                FillBiomeCommand.quantize(15) == 12
                        && FillBiomeCommand.quantize(-49) == -52
                        && FillBiomeCommand.quantize(-64) == -64
                        && FillBiomeCommand.quantize(16) == 16,
                "q(15)=" + FillBiomeCommand.quantize(15) + " q(-49)="
                        + FillBiomeCommand.quantize(-49));

        // ---------------- 13j NBT 数据：/data（命令存储全量 + 玩家实体只读子集边界） ----------------
        try (final StorageSandbox storage = new StorageSandbox()) {
            final Path storageTmp = storage.directory;
            clear(allowed);
            dispatch(allowed, "/data");
            check("data.usage", allowed.last() != null
                            && allowed.last().contains("Usage: /data"),
                    String.valueOf(allowed.last()));
            expectContains(allowed, "data.unknown action explicit", "/data bogus storage x",
                    "Unknown data action: bogus");
            expectContains(allowed, "data.unknown target explicit", "/data get bogus x",
                    "Unknown data target: bogus");
            expectContains(allowed, "data.get entity not found explicit",
                    "/data get entity Nobody Health", "No entity was found: Nobody");
            expectContains(allowed, "data.block get no-host explicit",
                    "/data get block 0 100 0", "Block-entity NBT data source unavailable");
            expectContains(allowed, "data.block get usage explicit",
                    "/data get block 0 100",
                    "Usage: /data <get|merge|modify|remove> block <x> <y> <z> ...");
            expectContains(allowed, "data.block get invalid coord explicit",
                    "/data get block a 100 0", "Invalid coordinate: a");
            expectContains(allowed, "data.block get invalid path explicit",
                    "/data get block 0 100 0 bad[", "Invalid NBT path:");
            expectContains(allowed, "data.block merge no-host explicit",
                    "/data merge block 0 100 0 {a:1}",
                    "Block-entity NBT data source unavailable");
            expectContains(allowed, "data.block remove no-host explicit",
                    "/data remove block 0 100 0 Items",
                    "Block-entity NBT data source unavailable");
            expectContains(allowed, "data.block modify no-host explicit",
                    "/data modify block 0 100 0 Items set value []",
                    "Block-entity NBT data source unavailable");
            expectContains(allowed, "data.block modify from-block no-host explicit",
                    "/data modify block 0 100 0 Items set from block 0 100 1 Items",
                    "Block-entity NBT data source unavailable");
            expectContains(allowed, "data.block modify invalid path explicit",
                    "/data modify block 0 100 0 bad[ set value []", "Invalid NBT path:");
            expectContains(allowed, "data.storage empty query",
                    "/data get storage probe:test",
                    "Storage probe:test has the following contents: {}");
            expectContains(allowed, "data.storage merge",
                    "/data merge storage probe:test {a:1,b:\"x:y\",c:[1,2,3],d:{x:1.5d}}",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage get all (SNBT)",
                    "/data get storage probe:test",
                    "Storage probe:test has the following contents:"
                            + " {a:1,b:\"x:y\",c:[1,2,3],d:{x:1.5d}}");
            expectContains(allowed, "data.storage get path",
                    "/data get storage probe:test a",
                    "Storage probe:test has the following contents: 1");
            expectContains(allowed, "data.storage get path+scale",
                    "/data get storage probe:test a 10",
                    "a in storage probe:test after scale factor of 10.00 is 10");
            expectContains(allowed, "data.storage get string quoted",
                    "/data get storage probe:test b",
                    "Storage probe:test has the following contents: \"x:y\"");
            expectContains(allowed, "data.storage get missing path",
                    "/data get storage probe:test nope", "Can't get nope; tag doesn't exist");
            expectContains(allowed, "data.storage scale non-numeric",
                    "/data get storage probe:test b 10",
                    "Can't get b; only numeric tags are allowed");
            expectContains(allowed, "data.storage merge unchanged",
                    "/data merge storage probe:test {a:1}",
                    "Nothing changed. The specified properties already have these values");
            expectContains(allowed, "data.storage modify append",
                    "/data modify storage probe:test c append value 4",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage c after append",
                    "/data get storage probe:test c",
                    "Storage probe:test has the following contents: [1,2,3,4]");
            expectContains(allowed, "data.storage modify insert",
                    "/data modify storage probe:test c insert 1 value 99",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage c after insert",
                    "/data get storage probe:test c",
                    "Storage probe:test has the following contents: [1,99,2,3,4]");
            expectContains(allowed, "data.storage modify prepend",
                    "/data modify storage probe:test c prepend value 0",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage c after prepend",
                    "/data get storage probe:test c",
                    "Storage probe:test has the following contents: [0,1,99,2,3,4]");
            expectContains(allowed, "data.storage modify set index",
                    "/data modify storage probe:test c[1] set value 11",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage c after set index",
                    "/data get storage probe:test c",
                    "Storage probe:test has the following contents: [0,11,99,2,3,4]");
            expectContains(allowed, "data.storage modify merge op",
                    "/data modify storage probe:test d merge value {y:2.5d}",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage d after merge op",
                    "/data get storage probe:test d",
                    "Storage probe:test has the following contents: {x:1.5d,y:2.5d}");
            expectContains(allowed, "data.storage modify from storage path",
                    "/data modify storage probe:test e set from storage probe:test a",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage e after from",
                    "/data get storage probe:test e",
                    "Storage probe:test has the following contents: 1");
            expectContains(allowed, "data.storage remove index",
                    "/data remove storage probe:test c[2]", "Modified storage probe:test");
            expectContains(allowed, "data.storage c after remove",
                    "/data get storage probe:test c",
                    "Storage probe:test has the following contents: [0,11,2,3,4]");
            expectContains(allowed, "data.storage remove missing",
                    "/data remove storage probe:test nope", "Can't get nope; tag doesn't exist");
            expectContains(allowed, "data.storage list type mismatch",
                    "/data modify storage probe:test c append value \"str\"",
                    "List element type mismatch");
            expectContains(allowed, "data.storage invalid nbt",
                    "/data merge storage probe:test [1,2]",
                    "Invalid NBT: Expected a compound tag, got list");
            expectContains(allowed, "data.storage string source incomplete",
                    "/data modify storage probe:test a set string abc", "Usage: /data");
            expectContains(allowed, "data.string setup",
                    "/data modify storage probe:test s set value \"planet\"", "Modified storage");
            expectContains(allowed, "data.string substring negative bounds",
                    "/data modify storage probe:test dst set string storage probe:test s 1 -1",
                    "Modified storage");
            expectContains(allowed, "data.string substring read",
                    "/data get storage probe:test dst", "contents: lane");
            expectContains(allowed, "data.string substring negative start",
                    "/data modify storage probe:test dst set string storage probe:test s -3",
                    "Modified storage");
            expectContains(allowed, "data.string invalid range",
                    "/data modify storage probe:test dst set string storage probe:test s 2 1",
                    "Invalid substring range");
            expectContains(allowed, "data.string invalid index",
                    "/data modify storage probe:test dst set string storage probe:test s x",
                    "Invalid substring index");
            expectContains(allowed, "data.string rejects compound",
                    "/data modify storage probe:test dst set string storage probe:test d",
                    "Expected a string or numeric value");
            expectContains(allowed, "data.string unchanged after failure",
                    "/data get storage probe:test dst", "contents: net");
            expectContains(allowed, "data.string numeric",
                    "/data modify storage probe:test dst set string storage probe:test a",
                    "Modified storage");
            expectContains(allowed, "data.string numeric read",
                    "/data get storage probe:test dst", "contents: \"1\"");
            expectContains(allowed, "data.storage negative insert setup",
                    "/data modify storage probe:test ins set value [1,3]", "Modified storage");
            expectContains(allowed, "data.storage negative insert",
                    "/data modify storage probe:test ins insert -2 value 2", "Modified storage");
            expectContains(allowed, "data.storage negative insert read",
                    "/data get storage probe:test ins", "contents: [1,2,3]");
            expectContains(allowed, "data.storage invalid negative insert",
                    "/data modify storage probe:test ins insert -9 value 7", "Invalid list index");
            expectContains(allowed, "data.block.relative.no_origin",
                    "/data get block ~ ~ ~ Items", "require a position source");
            expectContains(allowed, "data.storage modify set scalar",
                    "/data modify storage probe:test a set value 5",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage a=5",
                    "/data get storage probe:test a",
                    "Storage probe:test has the following contents: 5");
            expectContains(allowed, "data.path.setup",
                    "/data modify storage probe:paths rows set value [{Slot:0b,n:2,meta:{tags:[1,2]}},"
                            + "{Slot:9b,n:5,meta:{tags:[2,3]}}]", "Modified storage probe:paths");
            expectContains(allowed, "data.path.filtered",
                    "/data get storage probe:paths rows[{Slot:9b}].n", "contents: 5");
            expectContains(allowed, "data.path.filtered typed",
                    "/data get storage probe:paths rows[{Slot:9}].n", "tag doesn't exist");
            expectContains(allowed, "data.path.filtered nested",
                    "/execute if data storage probe:paths rows[{meta:{tags:[2]}}].n",
                    "Test passed, count: 2");
            expectContains(allowed, "data.path.filtered rejects missing match",
                    "/execute store result storage probe:paths rows[{Slot:1b}].n int 5 if dimension overworld",
                    "tag doesn't exist");
            expectContains(allowed, "data.path.filtered write",
                    "/execute store result storage probe:paths rows[{Slot:9b}].n int 9 if dimension overworld",
                    "Test passed, count: 1");
            expectContains(allowed, "data.path.negative index",
                    "/data get storage probe:paths rows[-1].n", "contents: 9");
            expectContains(allowed, "data.path.negative index out of bounds",
                    "/data get storage probe:paths rows[-3].n", "tag doesn't exist");
            expectContains(allowed, "data.path.negative index lower bound",
                    "/data get storage probe:paths rows[-2147483648].n", "tag doesn't exist");
            expectContains(allowed, "data.path.wildcard assignment",
                    "/data modify storage probe:paths rows[].extra set value {nested:1}",
                    "Modified storage probe:paths");
            check("data.path.wildcard assignment reports both", CommandResults.lastOrDefault(false) == 2,
                    String.valueOf(CommandResults.last()));
            expectContains(allowed, "data.path.wildcard copies",
                    "/data modify storage probe:paths rows[0].extra.nested set value 2",
                    "Modified storage probe:paths");
            expectContains(allowed, "data.path.wildcard no aliases",
                    "/data get storage probe:paths rows[1].extra.nested", "contents: 1");
            expectContains(allowed, "data.path.self parent snapshot",
                    "/data modify storage probe:paths rows[0].meta.copy set from storage probe:paths rows[0].meta",
                    "Modified storage probe:paths");
            expectContains(allowed, "data.path.no cycle",
                    "/data get storage probe:paths rows[0].meta.copy", "contents: {tags:[1,2]}");
            expectContains(allowed, "data.path.quoted key",
                    "/data modify storage probe:paths \"literal.dot\" set value [I;1,2,3]",
                    "Modified storage probe:paths");
            expectContains(allowed, "data.path.quoted key array element",
                    "/data get storage probe:paths \"literal.dot\"[-1]", "contents: 3");
            expectContains(allowed, "data.path.quoted key array count",
                    "/execute if data storage probe:paths \"literal.dot\"[]", "Test passed, count: 3");
            for (final String invalid : List.of(".rows", "rows..n", "rows[0]n", "rows.[0]",
                    "rows[{Slot:0b]", "rows[{Slot:0b}x]", "rows[", "rows.", "\"missing")) {
                expectContains(allowed, "data.path.invalid " + invalid,
                        "/data get storage probe:paths " + invalid, "Invalid NBT path");
            }
            expectContains(allowed, "data.path.filter remove",
                    "/data remove storage probe:paths rows[{Slot:9b}]", "Modified storage probe:paths");
            expectContains(allowed, "data.path.remaining row",
                    "/data get storage probe:paths rows[-1].n", "contents: 2");
            expectContains(allowed, "data.path.remove all",
                    "/data remove storage probe:paths rows[]", "Modified storage probe:paths");
            expectContains(allowed, "data.path.empty",
                    "/data get storage probe:paths rows", "contents: []");
            final Path storeFile = storageTmp.resolve("data").resolve("command_storage_probe.dat");
            final boolean storeOk;
            try {
                storeOk = Files.isRegularFile(storeFile) && Files.size(storeFile) > 0L;
            } catch (final java.io.IOException ioEx) {
                check("data.storage persisted file written", false, String.valueOf(ioEx));
                throw ioEx;
            }
            check("data.storage persisted file written", storeOk, "file=" + storeFile);
            CommandStorage.resetForTest();
            expectContains(allowed, "data.storage reloaded from disk (c list)",
                    "/data get storage probe:test c",
                    "Storage probe:test has the following contents: [0,11,2,3,4]");
        } catch (final java.io.IOException ioEx) {
            check("data.io-exception", false, String.valueOf(ioEx));
        }

        // ---------------- 13k 配方书：/recipe（Paper 抓包 display 元数据 + RecipeBook 状态机） ----------------
        check("recipe.capture 1470 recipes / 1458 displays / 12 specials",
                RecipeBookDisplays.recipeCount() == 1470
                        && RecipeBookDisplays.displayCount() == 1458
                        && RecipeBookDisplays.allIds().size() == 1470
                        && RecipeBookDisplays.isKnownRecipe("minecraft:armor_dye")
                        && !RecipeBookDisplays.isKnownRecipe("minecraft:nope")
                        && RecipeBookDisplays.entry("minecraft:armor_dye").raw == null
                        && RecipeBookDisplays.entry("minecraft:melon").raw != null,
                "recipes=" + RecipeBookDisplays.recipeCount() + " displays="
                        + RecipeBookDisplays.displayCount());
        check("recipe.capture display ids (crafting_table=284, map=769, melon=771,"
                        + " yellow_terracotta=1458; 770 unused)",
                RecipeBookDisplays.entry("minecraft:crafting_table").displayId == 284
                        && RecipeBookDisplays.entry("minecraft:map").displayId == 769
                        && RecipeBookDisplays.entry("minecraft:melon").displayId == 771
                        && RecipeBookDisplays.entry("minecraft:yellow_terracotta").displayId == 1458
                        && "minecraft:melon".equals(RecipeBookDisplays.recipeForDisplay(771))
                        && RecipeBookDisplays.recipeForDisplay(770) == null,
                "ids");
        final RecipeBook book = new RecipeBook();
        final java.util.List<byte[]> rbSent = new ArrayList<byte[]>();
        check("recipe.book initial empty payload is {count=0, replace=1}",
                java.util.Arrays.equals(book.initialPacket(), new byte[] {0, 1}),
                java.util.Arrays.toString(book.initialPacket()));
        final int learnMelon = book.learn(List.of("minecraft:melon"), b -> rbSent.add(b));
        final byte[] melonPayload = rbSent.get(rbSent.size() - 1);
        final int[] melonVals = selftestVarInts(melonPayload);
        check("recipe.learn melon -> 1 display (0x48 count=1, display 771, replace=0, flags=3)",
                learnMelon == 1 && rbSent.size() == 1 && melonVals[0] == 1
                        && melonVals[1] == 771
                        && melonPayload[melonPayload.length - 1] == 0
                        && melonPayload[melonPayload.length - 2] == 3
                        && book.knownIds().contains("minecraft:melon")
                        && book.highlightIds().contains("minecraft:melon"),
                "learn=" + learnMelon + " vals=" + java.util.Arrays.toString(
                        java.util.Arrays.copyOf(melonVals, 2)));
        final int sentAfterMelon = rbSent.size();
        check("recipe.learn duplicate melon -> 0, no packet",
                book.learn(List.of("minecraft:melon"), b -> rbSent.add(b)) == 0
                        && rbSent.size() == sentAfterMelon,
                "sent=" + rbSent.size());
        check("recipe.learn special armor_dye -> 0, no packet",
                book.learn(List.of("minecraft:armor_dye"), b -> rbSent.add(b)) == 0
                        && rbSent.size() == sentAfterMelon,
                "sent=" + rbSent.size());
        final int forgetMelon = book.forget(List.of("minecraft:melon"), b -> rbSent.add(b));
        final int[] forgotVals = selftestVarInts(rbSent.get(rbSent.size() - 1));
        check("recipe.forget melon -> 1 (0x49 count=1, display id 771)",
                forgetMelon == 1 && java.util.Arrays.equals(forgotVals, new int[] {1, 771})
                        && !book.knownIds().contains("minecraft:melon"),
                java.util.Arrays.toString(forgotVals));
        check("recipe.forget duplicate -> 0, no packet",
                book.forget(List.of("minecraft:melon"), b -> rbSent.add(b)) == 0,
                "sent=" + rbSent.size());
        check("recipe.discover crafting_table -> highlight-only (known+highlight)",
                book.discover(List.of("minecraft:crafting_table"), b -> rbSent.add(b))
                        && book.knownIds().contains("minecraft:crafting_table")
                        && book.highlightIds().contains("minecraft:crafting_table"),
                "known=" + book.knownIds().size());
        final byte[] initAfter = book.initialPacket();
        final byte[] rawCt = RecipeBookDisplays.rawEntry("minecraft:crafting_table", 2);
        check("recipe.initialPacket replays captured crafting_table entry (replace=1, flags=2)",
                rawCt != null && initAfter.length == 1 + rawCt.length + 1
                        && initAfter[0] == 1
                        && initAfter[initAfter.length - 1] == 1
                        && java.util.Arrays.equals(
                                java.util.Arrays.copyOfRange(initAfter, 1, initAfter.length - 1),
                                rawCt),
                "len=" + initAfter.length + " raw=" + (rawCt == null ? -1 : rawCt.length));
        check("recipe.markSeen clears highlight for display 284",
                book.markSeen(284) && !book.highlightIds().contains("minecraft:crafting_table"),
                "highlight=" + book.highlightIds());
        final int addAll = book.learn(RecipeBookDisplays.allIds(), b -> rbSent.add(b));
        final byte[] addAllPayload = rbSent.get(rbSent.size() - 1);
        final int[] addAllVals = selftestVarInts(addAllPayload);
        check("recipe.learn * after crafting_table -> 1457 entries in one 0x48",
                addAll == 1457 && addAllVals[0] == 1457 && addAllVals[1] == 0
                        && addAllPayload[addAllPayload.length - 1] == 0
                        && addAllPayload.length > 86000,
                "addAll=" + addAll + " count=" + addAllVals[0] + " len=" + addAllPayload.length);
        final int remAll = book.forget(RecipeBookDisplays.allIds(), b -> rbSent.add(b));
        final byte[] remAllPayload = rbSent.get(rbSent.size() - 1);
        final int[] remAllVals = selftestVarInts(remAllPayload);
        boolean idsOk = remAll == 1458 && remAllVals.length == 1459 && remAllVals[0] == 1458;
        if (idsOk) {
            for (int i = 1; i < remAllVals.length; i++) {
                final int expect = i - 1 < 770 ? i - 1 : i; // ids 0..1458 缺 770
                if (remAllVals[i] != expect) {
                    idsOk = false;
                    break;
                }
            }
        }
        check("recipe.forget * -> 1458 display ids (0..1458 minus 770) in one 0x49",
                idsOk && book.knownIds().isEmpty(), "remAll=" + remAll);
        check("recipe.known + save/load round-trip",
                book.learn(List.of("minecraft:melon"), b -> rbSent.add(b)) == 1
                        && book.savePayload() != null,
                "known=" + book.knownIds());
        final RecipeBook book2 = new RecipeBook();
        book2.loadPayload(book.savePayload());
        check("recipe.loadPayload restores known melon",
                book2.knownIds().contains("minecraft:melon")
                        && book2.initialPacket().length > 90,
                "known=" + book2.knownIds());
        clear(allowed);
        dispatch(allowed, "/recipe");
        check("recipe.usage", allowed.last() != null
                        && allowed.last().contains("Usage: /recipe"),
                String.valueOf(allowed.last()));
        expectContains(allowed, "recipe.unknown action explicit",
                "/recipe bogus @s minecraft:melon", "Unknown recipe action: bogus");
        expectContains(allowed, "recipe.player not found explicit",
                "/recipe give Nobody minecraft:melon", "Player not found: Nobody");
        expectContains(allowed, "recipe.@e selector explicit",
                "/recipe give @e minecraft:melon", "Unsupported player selector @e");

        // ---------------- 13l 结构放置：/place（template + jigsaw + structure + feature） ----------------
        checkBoundedNbt();
        final PlaceCommand placeCmd = new PlaceCommand();
        check("place.usage exact", ("/place <template <id> [pos] [rotation] [mirror]"
                        + " [integrity] [seed] [strict]|jigsaw <pool> <target> <max_depth>"
                        + " [pos]|structure <id> [pos]|feature <id> [pos]>")
                        .equals(placeCmd.usage()), placeCmd.usage());
        check("place.name/permission", "place".equals(placeCmd.name())
                        && "minecraft.command.place".equals(placeCmd.permission()),
                placeCmd.name() + "/" + placeCmd.permission());
        clear(allowed);
        dispatch(allowed, "/place");
        check("place.no args usage", allowed.last() != null
                        && allowed.last().contains("Usage: /place"), String.valueOf(allowed.last()));
        expectContains(allowed, "place.unknown action explicit", "/place bogus",
                "Unknown place action: bogus");
        expectContains(allowed, "place.feature no world",
                "/place feature minecraft:oak", "No world is available.");
        expectContains(allowed, "place.feature explicit position no world",
                "/place feature birch 1 2 3", "No world is available.");
        expectContains(allowed, "place.feature missing id", "/place feature", "Usage: /place");
        expectContains(allowed, "place.feature partial position", "/place feature oak 1 2", "Usage: /place");
        expectContains(allowed, "place.feature extra argument", "/place feature oak 1 2 3 4", "Usage: /place");
        expectContains(allowed, "place.feature invalid position", "/place feature oak 1 nope 3",
                "Invalid position: 1 nope 3");
        for (String bad : List.of("foo:../bad", "foo:x//y", "foo:./x", "..:escape", "foo:/abs", "zz:hi:bad")) {
            expectContains(allowed, "place.feature rejects " + bad, "/place feature " + bad,
                    "Invalid feature id");
        }
        check("place.feature preset completion", placeCmd.tabComplete(allowed,
                new String[]{"feature", "minecraft:oa"}).contains("minecraft:oak"), "oak");
        check("place.feature unqualified completion", placeCmd.tabComplete(allowed,
                new String[]{"feature", "ore_iro"}).contains("minecraft:ore_iron"), "ore_iron");
        // 第 37 轮：jigsaw/structure 真实实现；独立 JVM 无世界/无模组时先报参数/世界错误。
        expectContains(allowed, "place.jigsaw omitted pos no world",
                "/place jigsaw a b 1", "No world is available.");
        expectContains(allowed, "place.jigsaw explicit pos no world",
                "/place jigsaw r19place:jig_start_pool r19place:start 1 0 0 0",
                "No world is available.");
        expectContains(allowed, "place.jigsaw invalid depth",
                "/place jigsaw a b abc", "Invalid max depth: abc (expected integer 0..8)");
        expectContains(allowed, "place.jigsaw depth out of range",
                "/place jigsaw a b 9 0 0 0", "Invalid max depth: 9 (expected integer 0..8)");
        expectContains(allowed, "place.jigsaw incomplete",
                "/place jigsaw a b", "Usage: /place");
        expectContains(allowed, "place.jigsaw too many args",
                "/place jigsaw a b 1 0 0 0 extra", "Usage: /place");
        expectContains(allowed, "place.jigsaw bad pos",
                "/place jigsaw a b 1 x 0 0", "Invalid position: x 0 0");
        expectContains(allowed, "place.structure unknown",
                "/place structure r19place:nope", "There is no structure with type");
        expectContains(allowed, "place.structure incomplete",
                "/place structure", "Usage: /place");
        expectContains(allowed, "place.structure bad arity",
                "/place structure r19place:x 0 0", "Usage: /place");
        expectContains(allowed, "place.template incomplete", "/place template",
                "Usage: /place");
        expectContains(allowed, "place.template no world",
                "/place template r19place:place_test 2 100 2", "No world is available.");
        expectContains(allowed, "place.template invalid rotation",
                "/place template x 0 0 0 bad", "Invalid rotation: bad");
        expectContains(allowed, "place.template invalid mirror",
                "/place template x 0 0 0 none bad", "Invalid mirror: bad");
        expectContains(allowed, "place.template invalid integrity",
                "/place template x 0 0 0 none none 2.0", "Invalid integrity: 2.0");
        expectContains(allowed, "place.template invalid seed",
                "/place template x 0 0 0 none none 1.0 abc", "Invalid seed: abc");
        expectContains(allowed, "place.template invalid pos",
                "/place template x abc 0 0", "Invalid position: abc 0 0");
        expectContains(allowed, "place.template strict keyword required",
                "/place template x 0 0 0 none none 1.0 1 bogus", "Usage: /place");
        expectContains(allowed, "place.template strict accepted without world",
                "/place template x 0 0 0 none none 1.0 1 strict", "No world is available.");
        expectContains(allowed, "place.template too many args",
                "/place template x 0 0 0 none none 1.0 1 strict extra", "Usage: /place");
        expectContains(allowed, "place.template omitted pos without world",
                "/place template x", "No world is available.");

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

    private static void checkTeamModifiers(TestSender allowed) {
        var command = new com.mcchajian.rt.command.builtin.TeamCommand();
        check("team.modify.complete", command.tabComplete(allowed, new String[]{"modify", "red", ""})
                .containsAll(List.of("friendlyFire", "color", "displayName", "seeFriendlyInvisibles")),
                "missing modern options");
        var options = new com.mcchajian.rt.command.builtin.ScoreboardCommand().tabComplete(allowed,
                new String[]{"teams", "modify", "red", "collisionRule", ""});
        check("team.alias.complete", options.contains("pushOtherTeams")
                && !options.contains("hideForOtherTeams"), options.toString());
        expectContains(allowed, "team.modify.display", "/team modify red displayName Red Raiders",
                "to 'Red Raiders'");
        expectContains(allowed, "team.modify.component",
                "/team modify red prefix {\"text\":\"Captain \",\"color\":\"red\"}", "to 'Captain '");
        expectContains(allowed, "team.modify.suffix", "/team modify red suffix \"!\"", "to '!'");
        expectContains(allowed, "team.modify.component.reject", "/team modify red prefix {bad", "Unable to set prefix");
        expectContains(allowed, "team.modify.badadd", "/team add invalidteam {bad", "Unable to add team");
        expectContains(allowed, "team.modify.no badadd", "/team list invalidteam", "Unknown team: invalidteam");
        expectContains(allowed, "team.modify.invisible", "/team modify red seeFriendlyInvisibles false",
                "seefriendlyinvisibles of team 'red' to false");
        expectContains(allowed, "team.modify.fire", "/team modify red friendlyFire true", "to true");
        expectContains(allowed, "team.modify.invalidBool", "/team modify red friendlyFire yes", "Invalid friendlyfire");
        expectContains(allowed, "team.modify.color", "/team modify red color reset", "to reset");
        expectContains(allowed, "team.modify.collision", "/team modify red collisionRule pushOwnTeam", "to pushownteam");
        expectContains(allowed, "team.modify.name", "/team modify red nametagVisibility hideForOtherTeams",
                "to hideforotherteams");
        expectContains(allowed, "team.modify.death", "/scoreboard teams modify red deathMessageVisibility never",
                "to never");
        expectContains(allowed, "team.modify.badPush", "/team modify red nametagVisibility pushOtherTeams",
                "Unknown team option value");
        expectContains(allowed, "team.modify.badHide", "/team modify red collisionRule hideForOwnTeam",
                "Unknown team option value");
        expectContains(allowed, "team.modify.invalidExtra", "/team modify red color aqua extra",
                "Expected one value");
        var team = allowed.getServer().getScoreboardManager().getMainScoreboard().getTeam("red");
        check("team.modify.postconditions", team.getDisplayName().equals("Red Raiders") && !team.hasColor()
                && !team.canSeeFriendlyInvisibles() && team.allowFriendlyFire()
                && team.prefix().color() == net.kyori.adventure.text.format.NamedTextColor.RED
                && team.getSuffix().equals("!")
                && team.getOption(org.bukkit.scoreboard.Team.Option.COLLISION_RULE)
                        == org.bukkit.scoreboard.Team.OptionStatus.FOR_OWN_TEAM
                && team.getOption(org.bukkit.scoreboard.Team.Option.NAME_TAG_VISIBILITY)
                        == org.bukkit.scoreboard.Team.OptionStatus.FOR_OTHER_TEAMS
                && team.getOption(org.bukkit.scoreboard.Team.Option.DEATH_MESSAGE_VISIBILITY)
                        == org.bukkit.scoreboard.Team.OptionStatus.NEVER, team.getPrefix());
        expectContains(allowed, "team.join.console", "/team join red", "A player or explicit team member is required");
        expectContains(allowed, "team.join missing player", "/team join red Staged @a[name=Nobody]",
                "No entity was found matching @a[name=Nobody]");
        check("team.join.stage", team.getSize() == 0, team.getEntries().toString());
        expectContains(allowed, "team.join.offline", "/team join red Nobody Nobody Other",
                "Added Other to team 'red'");
        check("team.join.deduplicated", team.getEntries().equals(java.util.Set.of("Nobody", "Other"))
                && CommandResults.lastOrDefault(false) == 2,
                team.getEntries().toString());
        expectContains(allowed, "team.transfer.add", "/team add transfer", "Added team 'transfer'");
        expectContains(allowed, "team.transfer", "/team join transfer Nobody", "Added Nobody to team 'transfer'");
        expectContains(allowed, "team.transfer.prior", "/team list red", "members=[Other]");
        check("team.list.amount", CommandResults.lastOrDefault(false) == 1, String.valueOf(CommandResults.last()));
        expectContains(allowed, "team.legacy.leave.refuse", "/team leave red Nobody", "is not in team 'red'");
        expectContains(allowed, "team.leave.target", "/team leave Nobody", "Removed Nobody from team 'transfer'");
        expectContains(allowed, "team.leave.none", "/team leave Nobody", "is not in any team");
        expectContains(allowed, "team.legacy.leave", "/team leave red Other", "Removed Other from team 'red'");
        expectContains(allowed, "team.transfer.remove", "/team remove transfer", "Removed team 'transfer'");
    }

    private static void checkBoundedNbt() {
        final Nbt.ListTag size = new Nbt.ListTag(Nbt.TAG_INT, List.of(
                new Nbt.IntTag(1), new Nbt.IntTag(1), new Nbt.IntTag(1)));
        final Nbt.ListTag pos = new Nbt.ListTag(Nbt.TAG_INT, List.of(
                new Nbt.IntTag(0), new Nbt.IntTag(0), new Nbt.IntTag(0)));
        final Nbt.CompoundTag template = new Nbt.CompoundTag().put("size", size)
                .put("palette", new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of(
                        new Nbt.CompoundTag().putString("Name", "minecraft:stone"))))
                .put("blocks", new Nbt.ListTag(Nbt.TAG_COMPOUND, List.of(
                        new Nbt.CompoundTag().put("pos", pos).putInt("state", 0))));
        final byte[] raw = Nbt.toBytes(template);
        final byte[] named = new byte[raw.length + 2];
        named[0] = raw[0];
        System.arraycopy(raw, 1, named, 3, raw.length - 1);
        check("place.nbt exact budget named template", java.util.Arrays.equals(raw, Nbt.toBytes(
                Nbt.fromBoundedBytes(named, true, named.length, 5, 15))), "length=" + named.length);
        check("place.nbt legacy and bounded unnamed template", java.util.Arrays.equals(
                Nbt.toBytes(Nbt.fromBytes(raw)), Nbt.toBytes(Nbt.fromBoundedBytes(raw, false,
                raw.length, 5, 15))), "length=" + raw.length);
        final Nbt.BoundedReader group = new Nbt.BoundedReader(1024, 5, 15, 30);
        boolean formatRejected = false;
        try {
            group.read(named, false);
        } catch (IllegalArgumentException expected) {
            formatRejected = true;
        }
        check("place.nbt shared quota exact and format fallback", formatRejected
                && group.read(named, true) instanceof Nbt.CompoundTag
                && group.read(raw, false) instanceof Nbt.CompoundTag, "two templates");
        boolean exhausted = false;
        try {
            group.read(new byte[]{10, 0}, false);
        } catch (IllegalArgumentException expected) {
            exhausted = true;
        }
        check("place.nbt shared quota exhausted before a third template", exhausted, "quota=30");
        final Nbt.BoundedReader limited = new Nbt.BoundedReader(1024, 5, 15, 29);
        limited.read(raw, false);
        boolean limitedGroup = false;
        try {
            limited.read(named, true);
        } catch (IllegalArgumentException expected) {
            limitedGroup = true;
        }
        check("place.nbt shared quota restricts next document", limitedGroup, "quota=29");
        rejectNbt("bytes", named, named.length - 1, 5, 15);
        rejectNbt("depth", named, named.length, 4, 15);
        rejectNbt("tags", named, named.length, 5, 14);
        rejectNbt("truncated", java.util.Arrays.copyOf(named, named.length - 1), 1024, 64, 256);
        rejectNbt("trailing bytes", java.util.Arrays.copyOf(named, named.length + 1), 1024, 64, 256);
        for (final byte array : new byte[]{Nbt.TAG_BYTE_ARRAY, Nbt.TAG_INT_ARRAY, Nbt.TAG_LONG_ARRAY}) {
            rejectNbt("array size " + array, new byte[]{10, 0, 0, array, 0, 1, 'a', 127, -1, -1, -1, 0},
                    1024, 64, 256);
        }
        rejectNbt("list size", new byte[]{9, 0, 0, 10, 127, -1, -1, -1}, 1024, 64, 256);
        rejectNbt("negative size", new byte[]{9, 0, 0, 10, -1, -1, -1, -1}, 1024, 64, 256);
        rejectNbt("list of end", new byte[]{9, 0, 0, 0, 0, 0, 0, 1, 0}, 1024, 64, 256);
        rejectNbt("unknown element", new byte[]{9, 0, 0, 13, 0, 0, 0, 0}, 1024, 64, 256);
        rejectNbt("duplicate key", new byte[]{10, 0, 0, 1, 0, 1, 'a', 1, 1, 0, 1, 'a', 2, 0},
                1024, 64, 256);
    }

    private static void rejectNbt(final String label, final byte[] bytes, final int limit,
                                  final int depth, final int tags) {
        boolean rejected = false;
        try {
            Nbt.fromBoundedBytes(bytes, true, limit, depth, tags);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check("place.nbt rejects " + label, rejected, "bytes=" + bytes.length);
    }

    private static void checkBlockPresentation() {
        int live = 0;
        for (var effect : org.bukkit.Effect.values()) {
            if (org.bukkit.Effect.getById(effect.getId()) == effect) ++live;
        }
        check("effect.registry active and historical aliases", org.bukkit.Effect.values().length == 95
                && live == 82 && org.bukkit.Effect.getById(1011) == org.bukkit.Effect.SOUND_STOP_JUKEBOX_SONG
                && org.bukkit.Effect.getById(1005) == null && org.bukkit.Effect.getById(-1) == null,
                "live=" + live);
        check("effect.typed values", org.bukkit.Effect.SMOKE.isApplicable(org.bukkit.block.BlockFace.UP)
                && org.bukkit.Effect.STEP_SOUND.isApplicable(org.bukkit.Material.STONE)
                && org.bukkit.Effect.STEP_SOUND.getData() == org.bukkit.block.data.BlockData.class
                && org.bukkit.Effect.POTION_BREAK.isApplicable(org.bukkit.Color.LIME)
                && !org.bukkit.Effect.ELECTRIC_SPARK.isApplicable(1)
                && org.bukkit.Effect.VAULT_ACTIVATE.isApplicable(Boolean.TRUE), "774 level event data");
        check("effect.disc categories", org.bukkit.Material.MUSIC_DISC_13.isRecord()
                && !org.bukkit.Material.APPLE.isRecord(), "typed record event");
        var empty = net.kyori.adventure.text.Component.empty();
        byte[] blank = com.mcchajian.rt.chat.MessageWire.signTextNbt(
                java.util.List.of(empty, empty, empty, empty), "black", false);
        String sign = java.util.HexFormat.of().formatHex(blank);
        check("preview.sign exact unnamed compound",
                ("0a0a000a66726f6e745f746578740900086d6573736167657308000000040000000000000000"
                    + "080005636f6c6f720005626c61636b0100106861735f676c6f77696e675f74657874000000").equals(sign), sign);
        boolean rejected = false;
        try {
            com.mcchajian.rt.chat.MessageWire.signTextNbt(java.util.List.of(empty), "black", false);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check("preview.sign incomplete lines rejected", rejected, "expected four lines");
        rejected = false;
        try {
            var huge = net.kyori.adventure.text.Component.text("a".repeat(65536),
                    net.kyori.adventure.text.format.NamedTextColor.RED);
            com.mcchajian.rt.chat.MessageWire.signTextNbt(java.util.List.of(empty, empty, empty, huge), "blue", true);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check("preview.sign styled line over NBT u16 rejected", rejected, "bounded text");
    }

    private static void checkParticleOptions(final TestSender allowed) {
        final var names = new java.util.HashSet<Integer>();
        boolean valid = true;
        int simple = 0;
        for (var type : org.bukkit.Particle.values()) {
            final int id = com.mcchajian.rt.command.builtin.ParticleRegistryIds.id(type);
            String key = type.getKey().toString();
            valid &= names.add(id) && id >= 0 && id < 115
                    && com.mcchajian.rt.command.builtin.ParticleRegistryIds.type(key) == type
                    && org.bukkit.Registry.PARTICLE_TYPE.get(type.getKey()) == type;
            if (type.getDataType() == Void.class) simple++;
        }
        check("particle.registry ids and typed keys", valid && names.size() == 115 && simple == 97,
                "ids=" + names.size() + " simple=" + simple);
        var at = new org.bukkit.Location(null, -7, 212, 19);
        var dest = new org.bukkit.Vibration.Destination.BlockDestination(at);
        var vibration = new org.bukkit.Vibration(dest, 135);
        var initial = org.bukkit.Particle.DUST.builder().location(at).color(16, 32, 48);
        var copy = initial.clone().count(7).force(false).color(org.bukkit.Color.RED, 1.25f);
        at.setX(42);
        check("particle.builder defaults and clone", initial.count() == 1 && initial.force()
                && initial.extra() == 1 && !initial.hasReceivers() && copy.count() == 7 && !copy.force()
                && initial.location().getX() == -7 && copy.location().getX() == -7
                && initial.<org.bukkit.Particle.DustOptions>data().getColor().asRGB() == 0x102030
                && copy.<org.bukkit.Particle.DustOptions>data().getSize() == 1.25f, "builder data");
        check("particle.vibration destination snapshot", dest.getLocation().getX() == -7
                && vibration.getArrivalTime() == 135 && vibration.getDestination() == dest, "destination");
        for (String options : List.of("dust{color: [1.0, 0.5, 0.0], scale: 1.25}",
                "dust_color_transition{from_color:123,to_color:456,scale:0.01}",
                "entity_effect{color:[0.0,0.5,1.0,0.25]}", "flash{color:-1}", "tinted_leaves{color:1}",
                "effect", "instant_effect{power:0}", "dragon_breath", "sculk_charge{roll:-1.5}",
                "shriek{delay:130}", "trail{target:[-7.25,212.5,19.75],color:1056816,duration:140}",
                "vibration{destination:{type:block,pos:[-7,212,19]},arrival_in_ticks:135}",
                "item{item:{id:\"minecraft:apple\",count:2}}")) {
            expectContains(allowed, "particle.options " + options, "/particle " + options + " 0 100 0",
                    "The particle was not visible for anybody (no online players)");
        }
        for (String[] bad : new String[][] {
                {"dust{color:1,scale:0.001}", "scale outside"},
                {"dust{color:1,scale:5}", "scale outside"},
                {"dust{color:[1,2],scale:1}", "expected 3 numbers"},
                {"effect{power:-2}", "negative spell power"},
                {"sculk_charge{roll:1e100}", "float overflow"},
                {"shriek{delay:1.25}", "expected integer"},
                {"flame{count:5}", "unknown field"},
                {"trail{target:[1,2,3],color:0,duration:0}", "duration must be positive"},
                {"vibration{destination:{type:block,pos:[1,2]},arrival_in_ticks:5}", "expected 3 numbers"},
                {"item{item:{id:apple,count:0}}", "empty particle item"},
                {"dust{", "unterminated options"}}) {
            expectContains(allowed, "particle.reject " + bad[0], "/particle " + bad[0] + " 0 100 0", bad[1]);
        }
    }

    private static void checkSoundRegistry(final Server server) {
        final var registry = org.bukkit.Registry.SOUND_EVENT;
        final var access = io.papermc.paper.registry.RegistryAccess.registryAccess();
        final var sounds = org.bukkit.Sound.values();
        check("sound.registry shared access", registry != null && registry == org.bukkit.Registry.SOUNDS
                && access.getRegistry(org.bukkit.Sound.class) == registry
                && access.getRegistry(io.papermc.paper.registry.RegistryKey.SOUND_EVENT) == registry
                && server.getRegistry(org.bukkit.Sound.class) == registry, "Bukkit and Paper accessors");
        check("sound.registry all holders", registry.size() == 1838 && sounds.length == registry.size(),
                "sounds=" + sounds.length);
        try {
            int matched = 0;
            for (var sound : sounds) {
                final int id = com.mcchajian.rt.command.builtin.SoundRegistryIds.id(sound.getKey().toString());
                if (id != matched || sound.ordinal() != id || sound.key() != sound.getKey()
                        || registry.get(sound.getKey()) != sound || !sound.getKey().equals(registry.getKey(sound))
                        || org.bukkit.Sound.valueOf(sound.name()) != sound
                        || org.bukkit.Sound.getSound(sound.getKey().getKey()) != sound
                        || org.bukkit.Sound.class.getField(sound.name()).get(null) != sound) break;
                matched++;
            }
            check("sound.registry all field identities and wire ids", matched == sounds.length, "matched=" + matched);
        } catch (ReflectiveOperationException | NullPointerException ex) {
            check("sound.registry all field identities and wire ids", false, ex.toString());
        }
        sounds[0] = null;
        check("sound.registry values cloned", org.bukkit.Sound.values()[0] != null, "values");
        check("sound.registry chest and player death", org.bukkit.Sound.BLOCK_CHEST_OPEN.ordinal() == 329
                && org.bukkit.Sound.getSound("minecraft:block.chest.open") == org.bukkit.Sound.BLOCK_CHEST_OPEN
                && org.bukkit.Sound.ENTITY_PLAYER_DEATH == com.mcchajian.rt.bukkit.DeathSound.forEntity("player")
                && org.bukkit.Sound.ENTITY_GENERIC_DEATH == com.mcchajian.rt.bukkit.DeathSound.forEntity("unknown"),
                "canonical holders");
        boolean rejected = false;
        try {
            org.bukkit.Sound.valueOf("NO_SUCH_SOUND");
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check("sound.registry unknown", rejected && org.bukkit.Sound.getSound("mod:unknown") == null,
                "unknown sound");
    }

    private static void checkPlayerSelectors(final Server server) {
        final ClassLoader loader = CommandExecutionSelfTest.class.getClassLoader();
        final List<org.bukkit.entity.Player> players = new ArrayList<>();
        final List<com.mcchajian.rt.inventory.PlayerInventoryImpl> inventories = new ArrayList<>();
        final var entityIdLookups = new java.util.concurrent.atomic.AtomicInteger();
        final var moves = new java.util.concurrent.atomic.AtomicInteger();
        final List<org.bukkit.Location> positions = new ArrayList<>();
        final var forkLimit = new java.util.concurrent.atomic.AtomicReference<String>();
        final org.bukkit.World mockWorld = (org.bukkit.World) java.lang.reflect.Proxy.newProxyInstance(loader,
                new Class<?>[]{org.bukkit.World.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "selector_world";
                    case "getGameRuleValue" -> forkLimit.get();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        final Server filtered = (Server) java.lang.reflect.Proxy.newProxyInstance(loader,
                new Class<?>[]{Server.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getOnlinePlayers" -> players;
                    case "getWorlds" -> forkLimit.get() == null ? List.of() : List.of(mockWorld);
                    case "getScoreboardManager" -> server.getScoreboardManager();
                    case "getPlayer" -> players.stream().filter(p -> p.getName().equals(args[0])
                            || p.getUniqueId().equals(args[0])).findFirst().orElse(null);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        for (int i = 0; i < 3; ++i) {
            final int index = i;
            final String name = List.of("Alpha", "Beta", "Gamma").get(i);
            final double x = 2 + 4 * i;
            positions.add(new org.bukkit.Location(mockWorld, x, 70, 3, 170 - 160 * index, -20));
            final var inv = new com.mcchajian.rt.inventory.PlayerInventoryImpl(null);
            inventories.add(inv);
            players.add((org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(loader,
                    new Class<?>[]{org.bukkit.entity.Player.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getName" -> name;
                        case "getUniqueId" -> new UUID(1, index + 1);
                        case "getEntityId" -> { entityIdLookups.incrementAndGet(); yield 100 + index; }
                        case "getEyeHeight" -> 1.62d;
                        case "getWorld" -> mockWorld;
                        case "isOnline" -> true;
                        case "getVehicle" -> index == 1 ? null : players.get(1);
                        case "getPassengers" -> index == 1 ? List.of(players.get(0), players.get(2)) : List.of();
                        case "getLocation" -> positions.get(index).clone();
                        case "getYaw" -> positions.get(index).getYaw();
                        case "getPitch" -> positions.get(index).getPitch();
                        case "teleport" -> {
                            positions.set(index, ((org.bukkit.Location) args[0]).clone());
                            moves.incrementAndGet();
                            yield true;
                        }
                        case "getBoundingBox" -> new org.bukkit.util.BoundingBox(x - 0.3, 70, 2.7, x + 0.3, 71.8, 3.3);
                        case "getInventory" -> inv;
                        case "getLevel" -> 2 + index;
                        case "getGameMode" -> index == 2 ? GameMode.SURVIVAL : GameMode.CREATIVE;
                        case "getScoreboardTags" -> index == 1 ? Set.of("sky", "blue")
                                : index == 0 ? Set.of("sky") : Set.of();
                        case "isDead" -> false;
                        case "getServer" -> filtered;
                        case "hasPermission" -> true;
                        default -> throw new UnsupportedOperationException(method.getName());
                    }));
        }
        final var alpha = players.getFirst();
        final var capture = CapturingCommandSender.of(alpha);
        final var wrapped = (org.bukkit.entity.Player) capture.proxy();
        check("network.unwrap only our own proxy", CapturingCommandSender.unwrapPlayer(wrapped) == alpha
                && CapturingCommandSender.unwrapPlayer(alpha) == alpha, "mock player retained");
        dispatch(wrapped, "/execute if dimension overworld");
        check("network.dimension uses network entity id", entityIdLookups.get() > 0
                && capture.reply().contains("Test passed, count: 1"), capture.reply());
        final int beforePositioned = entityIdLookups.get();
        final var nested = CapturingCommandSender.of(wrapped);
        dispatch(nested.proxy(), "/execute positioned 0 72 2 as @s run execute if dimension overworld");
        check("network.positioned @s preserves actor and reply channel", entityIdLookups.get() > beforePositioned
                && nested.reply().contains("Test passed, count: 1") && capture.lines().size() == 1, nested.reply());
        final TestSender op = new TestSender("SelectorTest", true, filtered);
        expectContains(op, "execute.ride vehicle chooses carrier",
                "/execute as Alpha on vehicle if entity @s[name=Beta]", "Test passed, count: 1");
        expectContains(op, "execute.ride passengers fan out",
                "/execute as Beta on passengers if entity @s[name=!Beta]", "Test passed, count: 2");
        expectContains(op, "execute.ride chained relation preserves origin",
                "/execute positioned 6 70 3 as Alpha on vehicle on passengers if entity @s[distance=4]",
                "Test passed, count: 2");
        expectContains(op, "execute.ride skips empty branches",
                "/execute as @a on vehicle if entity @s[name=Beta]", "Test passed, count: 2");
        expectContains(op, "execute.ride no carrier",
                "/execute as Beta on vehicle run random value 1", "No online player for relation vehicle");
        expectContains(op, "execute.ride no actor",
                "/execute on passengers run random value 1", "No online player for relation passengers");
        expectContains(op, "execute.ride unsupported relation",
                "/execute as Beta on controller run random value 1", "Expected on vehicle|passengers");
        expectContains(op, "execute.ride missing relation",
                "/execute as Beta on", "Expected on vehicle|passengers");
        final var relations = new com.mcchajian.rt.command.builtin.ExecuteCommand()
                .tabComplete(op, new String[] {"as", "Beta", "on", ""});
        check("execute.ride completions", relations.equals(List.of("vehicle", "passengers")), relations.toString());
        forkLimit.set("1");
        expectContains(op, "execute.ride fork guard",
                "/execute as Beta on passengers if entity @s", "Command fork limit (1) exceeded");
        forkLimit.set(null);
        expectContains(op, "execute.nested depth guard",
                "/execute in the_end run " + "execute run ".repeat(155) + "random value 1",
                "Command dispatch depth limit (128) exceeded");
        expectContains(op, "execute.positioned console selector uses explicit origin",
                "/execute positioned 6 70 3 run execute if entity @a[distance=..0]", "Test passed, count: 1");
        expectContains(op, "execute.positioned console selector respects dimension",
                "/execute in the_end positioned 6 70 3 run execute unless entity @a[distance=..0]",
                "Test passed, count: 1");
        expectContains(op, "execute.at console nearest and source",
                "/execute at Beta run execute if entity @p[name=Beta,distance=..0]", "Test passed, count: 1");
        forkLimit.set("3");
        final String forked = "/execute at @a run execute at @a run random value 8";
        expectContains(op, "execute.nested fork guard", forked, "Command fork limit (3) exceeded");
        check("execute.nested fork guard stops sibling branches",
                op.messages.size() == 1 && !CommandResults.lastSuccess(), op.messages.toString());
        forkLimit.set("9");
        expectContains(op, "execute.nested fork fresh budget", forked, "The random value is 8");
        check("execute.nested exact fork budget", op.messages.size() == 9 && CommandResults.last() == 72,
                op.messages.toString());
        forkLimit.set(null);
        final String rank = "/execute positioned 6 70 3 as ";
        expectContains(op, "selector.nearest retains earlier tie", rank
                + "@a[sort=nearest,limit=2] if entity @s[name=!Gamma]", "Test passed, count: 2");
        expectContains(op, "selector.furthest retains first and last", rank
                + "@a[sort=furthest,limit=2] if entity @s[name=!Beta]", "Test passed, count: 2");
        expectContains(op, "selector.furthest tie unique", rank
                + "@p[sort=furthest] if entity @s[name=Alpha]", "Test passed, count: 1");
        expectContains(op, "selector.random count", rank
                + "@a[sort=random,limit=2] if entity @s", "Test passed, count: 2");
        expectContains(op, "selector.spaces", rank
                + "@a[ name = ! Alpha , sort = nearest , limit = 2 ] if entity @s[ name = ! Gamma ]",
                "Test passed, count: 1");
        expectContains(op, "selector.spaced scores setup", "/scoreboard objectives add ranks dummy",
                "Added objective 'ranks'");
        expectContains(op, "selector.spaced scores write", "/scoreboard players set @a[ tag = sky ] ranks 5",
                "Set Beta's score");
        expectContains(op, "selector.spaced scores", "/execute if entity @a[ scores = { ranks = 5.. } ]",
                "Test passed, count: 2");
        expectContains(op, "selector.spaced scores cleanup", "/scoreboard objectives remove ranks",
                "Removed objective 'ranks'");
        expectContains(op, "selector.spaced invalid", "/execute if entity @a[ name = Alpha Beta ]",
                "Invalid player selector");
        expectContains(op, "selector.quoted space", "/execute unless entity @a[ name = \"Alpha Beta\" ]",
                "Test passed, count: 1");
        expectContains(op, "selector.type exclusion", "/execute if entity @a[type=!#minecraft:arrows]",
                "Test passed, count: 3");
        expectContains(op, "selector.fireball read", "/execute unless entity @e[type=fireball]",
                "Test passed, count: 1");
        expectContains(op, "selector.crystal read", "/execute unless entity @e[type=minecraft:end_crystal]",
                "Test passed, count: 1");
        expectContains(op, "selector.crystal nbt",
                "/execute unless entity @e[type=end_crystal,nbt={ShowBottom:1b,beam_target:[I;0,128,0],Invulnerable:0b}]",
                "Test passed, count: 1");
        expectContains(op, "selector.fireball nbt",
                "/execute unless entity @e[type=fireball,nbt={ExplosionPower:1b}]", "Test passed, count: 1");
        expectContains(op, "selector.small fireball nbt",
                "/execute unless entity @e[type=small_fireball,nbt={Item:{id:'minecraft:fire_charge'}}]",
                "Test passed, count: 1");
        expectContains(op, "selector.wither skull nbt",
                "/execute unless entity @e[type=wither_skull,nbt={dangerous:1b}]", "Test passed, count: 1");
        expectContains(op, "selector.creeper powers",
                "/execute unless entity @e[type=creeper,nbt={powered:1b,ignited:1b,Fuse:40s,ExplosionRadius:2b}]",
                "Test passed, count: 1");
        expectContains(op, "selector.fireball not player", "/item clear @e[type=fireball] mainhand",
                "Invalid player selector");
        expectContains(op, "selector.no implicit entity mutation", "/item clear @e[type=#arrows] mainhand",
                "Invalid player selector");
        expectContains(op, "selector.unknown tag", "/execute if entity @e[type=#missing:missing]",
                "Unknown entity type tag");
        final String select = "/execute if entity ";
        for (String[] test : new String[][] {
                {"@a[name=!Alpha]", "2"}, {"@a[name=\"Beta\"]", "1"},
                {"@a[nbt={}]", "3"}, {"@e[nbt={id:\"minecraft:player\"}]", "3"},
                {"@a[nbt={Tags:[\"sky\"]}]", "2"}, {"@a[nbt={Tags:[\"blue\",\"sky\"]}]", "1"},
                {"@a[ nbt = ! { Tags: [ \"sky\" ] } ]", "1"},
                {"@a[nbt={Tags:[\"sky\"]}, nbt=!{Tags:[\"blue\"]}]", "1"},
                {"@a[nbt={Tags:[\"sky\"] , XpLevel:3}]", "1"},
                {"@a[nbt={UUID:[I;0,1,0,2]}]", "1"},
                {"@a[nbt={playerGameType:1},nbt=!{XpLevel:2}]", "1"},
                {"@a[nbt=!{playerGameType:1b}]", "3"},
                {"@a[tag=sky,tag=!blue]", "1"}, {"@a[tag=!]", "2"}, {"@a[tag=]", "1"},
                {"@a[gamemode=creative,level=2..]", "2"}, {"@a[gamemode=!survival,level=..2]", "1"},
                {"@e[type=minecraft:player,limit=2]", "2"}, {"@r[tag=sky]", "1"},
                {"@a[x=2,y=70,z=3,distance=4..8]", "2"}, {"@a[x=2,y=70,z=3,distance=..0]", "1"},
                {"@a[x=6,y=71,z=3,dx=-4]", "2"}, {"@a[x=6,y=72,z=3,dy=-2]", "1"},
                {"@a[y_rotation=165..-120,x_rotation=-20]", "2"},
                {"@a[x=1,y=70,z=3,sort=nearest,limit=2]", "2"}}) {
            expectContains(op, "selector.filtered " + test[0], select + test[0], "Test passed, count: " + test[1]);
        }
        expectContains(op, "selector.no score defaults", "/execute unless entity @a[scores={missing=0}]",
                "Test passed, count: 1");
        expectContains(op, "selector.limit nearest", "/item replace entity @p[x=7,y=70,z=3] mainhand with apple 5",
                "Replaced mainhand of Beta with 5 apple");
        expectContains(op, "selector.limit furthest",
                "/item replace entity @a[x=7,y=70,z=3,sort=furthest,limit=1] mainhand with bread",
                "Replaced mainhand of Alpha with 1 bread");
        expectContains(op, "selector.limit nearest entity",
                "/item replace entity @n[type=player,x=10,y=70,z=3] mainhand with stick",
                "Replaced mainhand of Gamma with 1 stick");
        expectContains(op, "selector.nbt.selection", select + "@a[nbt={SelectedItem:{id:\"minecraft:apple\",count:5}}]",
                "Test passed, count: 1");
        expectContains(op, "selector.nbt.slot", select + "@a[nbt={Inventory:[{Slot:0b,id:\"minecraft:stick\"}]}]",
                "Test passed, count: 1");
        expectContains(op, "selector.nbt.slot type",
                "/execute unless entity @a[nbt={Inventory:[{Slot:0}]}]", "Test passed, count: 1");
        expectContains(op, "selector.nbt.missing before candidates",
                "/item clear @a[name=Nobody,nbt=!{Unknown:2}] mainhand", "Unsupported entity NBT field");
        expectContains(op, "selector.nbt.nesting",
                "/item clear @a[nbt={Tags:" + "[".repeat(32) + "0" + "]".repeat(32) + "}] mainhand",
                "selector nesting limit exceeded");
        boolean exhausted = false;
        try {
            new Snbt.MatchBudget(3).matches(Snbt.parse("{a:[3]}"), Snbt.parse("{a:[1,2,3]}"));
        } catch (IllegalArgumentException limit) {
            exhausted = limit.getMessage().contains("comparison limit");
        }
        check("selector.nbt.list comparison budget", exhausted, "nested list must consume one shared budget");
        for (String bad : List.of("@a[name=X,name=Y]", "@a[tag=sky,]", "@a[distance=-1]",
                "@a[nbt=!]", "@a[nbt={Tags:[\"sky\"}}]", "@a[nbt={SelectedItem:{id:}}]",
                "@a[nbt=!{CustomMissing:1b}]", "@a[nbt=not_a_compound]",
                "@a[level=-1..]", "@a[distance=..]", "@a[distance=NaN]", "@a[limit=0]",
                "@s[limit=1]", "@a[scores={a=1,a=2}]", "@a[scores={a=2..1}]", "@a[gamemode=nope]",
                "@p[sort=reversed]", "@a[bad=option]", "@a[name=\"hi]", "@a[dx=1e60]",
                "@e[limit=1]", "@e[type=zombie]", "@a[distance=5..4]", "@a[x=0,x=1]")) {
            expectContains(op, "selector.reject " + bad, "/item clear " + bad, "Invalid player selector");
        }
        check("selector.invalid commands did not write",
                inventories.get(0).commandItem(0).id().equals("minecraft:bread")
                        && inventories.get(1).commandItem(0).count() == 5
                        && inventories.get(2).commandItem(0).id().equals("minecraft:stick"), "initial items");
        expectContains(op, "selector.multiple clear", "/item clear @a[tag=sky] mainhand", "Cleared mainhand of 2 players");
        expectContains(op, "selector.multiple give",
                "/give @a[tag=sky] apple[custom_name=\"A red apple\", custom_data={v: 2}] 4",
                "Gave 8 apple to 2 players");
        expectContains(op, "selector.nbt.selected components",
                select + "@a[nbt={SelectedItem:{components:{\"minecraft:custom_data\": {v: 2}}}}]",
                "Test passed, count: 2");
        expectContains(op, "selector.nbt.inventory components",
                select + "@a[nbt={Inventory:[{Slot:0b,components:{\"minecraft:custom_name\":{text:\"A red apple\"}}}]}]",
                "Test passed, count: 2");
        expectContains(op, "selector.nbt.untouched",
                select + "@a[nbt=!{Inventory:[{components:{\"minecraft:custom_data\":{v:2}}}]}]",
                "Test passed, count: 1");
        check("selector.shared give detached", inventories.get(0).commandItem(0).count() == 4
                && inventories.get(1).commandItem(0).count() == 4, "4 each");
        expectContains(op, "selector.item give", "/item give @a[gamemode=survival] stick 3", "Gave 3 stick to Gamma");
        expectContains(op, "selector.replace spaced",
                "/item replace entity @a[name=Beta] mainhand with stone[custom_name='Blue Stone'] 7",
                "Replaced mainhand of Beta with 7 stone");
        check("selector.space inside component retained", new String(
                inventories.get(1).getSavedItem(0).payload(), java.nio.charset.StandardCharsets.ISO_8859_1)
                .contains("Blue Stone"), "Blue Stone");
        expectContains(op, "selector.per item give safety cap",
                "/give Alpha diamond_sword 101", "Invalid amount: 101 (expected 1..100)");
        final String items = "/execute if items entity @a container.* ";
        for (String[] test : new String[][] {
                {"apple[count=4]", "4"},
                {"*[count~{min:4,max:6}]", "8"},
                {"*[count=7|count=3]", "7"},
                {"apple[custom_name='A red apple', custom_data={v:2}]", "4"},
                {"apple[minecraft:custom_data~{v:2},!custom_data~{v:2b}]", "4"},
                {"apple[food,item_name,lore=[],enchantments={},!damage]", "4"},
                {"apple[item_name={translate:'item.minecraft.apple'}]", "4"},
                {"stone[item_name={translate:'block.minecraft.stone'}]", "7"},
                {"stone[custom_name={text:'Blue Stone'},max_stack_size=64]", "7"},
                {"stick[!custom_name,!food,!damage]", "4"},
                {"*[count=3|count=7,!custom_data]", "7"}}) {
            expectContains(op, "predicate.match " + test[0], items + test[0], "Test passed, count: " + test[1]);
        }
        for (String test : List.of("apple[!custom_name]", "apple[custom_data={v:2b}]",
                "apple[custom_data={v:2,x:3}]", "apple[custom_name='A RED APPLE']",
                "stone[count=7,!count=7]", "*[count~{min:8}]", "*[damage~{damage:0}]")) {
            expectContains(op, "predicate.reject " + test, items + test, "Condition failed: if items entity");
        }
        expectContains(op, "predicate.prepare",
                "/item replace entity Gamma offhand with diamond_sword[damage=80,repair_cost=7,"
                        + "lore=['Sword line','Second line'],enchantments={sharpness:2,unbreaking:1}]",
                "Replaced offhand of Gamma with 1 diamond_sword");
        final String sword = "/execute if items entity Gamma offhand diamond_sword";
        for (String test : List.of("lore=['Sword line','Second line']", "damage=80,repair_cost=7,max_damage=1561",
                "damage~{damage:{min:80},durability:{min:1481,max:1481}}",
                "enchantments={unbreaking:1,sharpness:2}",
                "enchantments~[{enchantments:['minecraft:smite','sharpness'],levels:{min:2}},"
                        + "{enchantments:'minecraft:unbreaking',levels:1}]")) {
            expectContains(op, "predicate.equipment " + test, sword + "[" + test + "]", "Test passed, count: 1");
        }
        for (String test : List.of("lore=['Second line','Sword line']", "damage~{durability:{min:1482}}",
                "enchantments={sharpness:2}", "enchantments~[{enchantments:'sharpness',levels:1}]")) {
            expectContains(op, "predicate.equipment.reject " + test, sword + "[" + test + "]",
                    "Condition failed: if items entity");
        }
        for (String test : List.of("count=-1", "count~{min:8,max:7}", "count~{unexpected:1}",
                "count=1,", "count=1||count=2", "count=1b", "missing_component", "custom_data~'text'",
                "custom_name=4", "lore=[7]", "damage~{bad:1}", "enchantments~[{levels:-1}]",
                "enchantments~[{enchantments:'no_such_enchantment'}]", "item_name~'name'",
                "count=1,".repeat(64) + "custom_name")) {
            expectContains(op, "predicate.invalid " + test, "/clear @a *[" + test + "]", "Invalid item predicate");
        }
        expectContains(op, "clear.invalid max", "/clear @a apple -1", "Invalid maximum item count");
        expectContains(op, "clear.no matching", "/clear @a *[count=5] 2", "No matching items found on 3 players");
        expectContains(op, "clear.query total with offhand", "/clear @a * 0", "Found 16 matching item(s) on 3 players");
        expectContains(op, "clear.query", "/clear @a apple[custom_data~{v:2}] 0", "Found 4 matching item(s)");
        expectContains(op, "clear.partial", "/clear @a apple[custom_name='A red apple'] 2",
                "Cleared 2 item(s) from 3 players");
        expectContains(op, "clear.preserved", items + "apple[count=2,custom_name='A red apple',custom_data={v:2}]",
                "Test passed, count: 2");
        expectContains(op, "clear.cap per player", "/clear @a * 1", "Cleared 3 item(s) from 3 players");
        expectContains(op, "clear.cap remaining", "/clear @a * 0", "Found 11 matching item(s) on 3 players");
        expectContains(op, "clear.offhand", "/clear @a *[damage~{damage:80}]", "Cleared 1 item(s)");
        expectContains(op, "clear.verified", "/execute unless items entity Gamma offhand *", "Test passed, count: 1");
        final var inv = inventories.get(0);
        inv.setLoadedOpaqueItem(0, "minecraft:stone", org.bukkit.Material.STONE, 13);
        expectContains(op, "selector.storage full and no world", "/give Alpha stone 2304",
                "2240 stored, 0 dropped for owner, 64 undelivered");
        check("selector.opaque and equipment untouched", inv.commandItem(0).count() == 13
                && inv.commandItem(35).count() == 64 && inv.commandItem(36) == null && inv.commandItem(40) == null,
                "35 normal storage slots");
        expectContains(op, "clear.opaque count query", "/clear Alpha stone 0", "Found 2253 matching item(s)");
        expectContains(op, "clear.opaque split rejected", "/clear Alpha stone 4", "Cannot copy opaque item");
        expectContains(op, "clear.opaque metadata rejected", "/clear Alpha stone[!custom_data]", "Cannot copy opaque item");
        expectContains(op, "clear.opaque unchanged", "/clear Alpha stone 0", "Found 2253 matching item(s)");
        expectContains(op, "selector.give cannot silently report success on overflow", "/give Alpha stone",
                "0 stored, 0 dropped for owner, 1 undelivered");
        final var teleport = CapturingCommandSender.of(alpha);
        dispatch(teleport.proxy(), "/execute positioned 10 90 20 rotated 0 30 run tp @a[tag=sky] ^ ^2 ^2 ~120 ~20");
        final var position = positions.get(0);
        check("tp.selector local axes orthogonal at nonzero pitch", moves.get() == 2
                && teleport.reply().contains("Teleported 2 player(s)")
                && Math.abs(position.getY() - (89 + Math.sqrt(3))) < 1e-8
                && Math.abs(position.getZ() - (21 + Math.sqrt(3))) < 1e-8
                && positions.get(1).getZ() == position.getZ()
                && position.getYaw() == 120 && position.getPitch() == 50, teleport.reply());
        dispatch(teleport.proxy(), "/execute positioned 1 72 0 run teleport @s ~1 ~-2 ~3 facing 2 70 8");
        check("tp.relative origin + facing", moves.get() == 3 && positions.get(0).getX() == 2
                && positions.get(0).getY() == 70 && positions.get(0).getZ() == 3
                && positions.get(0).getYaw() == 0 && positions.get(0).getPitch() == 0, teleport.reply());
        dispatch(teleport.proxy(), "/tp @s 2 70 3 facing entity @a[name=Gamma] eyes");
        check("tp.entity eye anchor", moves.get() == 4 && positions.get(0).getYaw() == -90
                && positions.get(0).getPitch() < -10 && positions.get(0).getPitch() > -12, teleport.reply());
        expectContains(op, "tp.target destination", "/tp Alpha @a[name=Gamma]", "Teleported Alpha to Gamma");
        check("tp.destination carries rotation", moves.get() == 5 && positions.get(0).getX() == 10
                && positions.get(0).getYaw() == -150 && positions.get(0).getPitch() == -20, "Gamma");
        for (String[] test : new String[][] {
                {"@a @a", "Only one destination player"}, {"Alpha 1 2 3 facing entity @a", "Only one destination"},
                {"Alpha 1 2 3 facing entity Gamma shoulder", "Unknown anchor"}, {"Alpha ~ ~ ~", "Relative coordinates"},
                {"Alpha 1 2 3 ~1 2", "Relative rotation"}, {"Alpha 30000000 12 0", "Invalid position"},
                {"Alpha 0 400.1 0", "Invalid position"}, {"@a 1 NaN 3", "Invalid coordinate"},
                {"@a 1 2 3 1 infinity", "Invalid rotation"}, {"@a 1 2 3 facing entity Nobody", "Player not found"}}) {
            expectContains(op, "tp.reject " + test[0], "/tp " + test[0], test[1]);
        }
        check("tp.invalid no writes", moves.get() == 5, "moves=" + moves.get());
    }

    private static void checkPredicates(final TestSender sender, final Path pack) throws java.io.IOException {
        final Path root = pack.resolve("data/r19test/predicate");
        final String prefix = "/execute if predicate r19test:";
        writeText(root.resolve("true.json"), """
                {"condition":"minecraft:random_chance","chance":1}
                """);
        writeText(root.resolve("false.json"), """
                {"condition":"minecraft:inverted","term":{"condition":"minecraft:reference","name":"r19test:true"}}
                """);
        writeText(root.resolve("combined.json"), """
                [{"condition":"minecraft:all_of","terms":[{"condition":"reference","name":"r19test:true"},
                  {"condition":"minecraft:value_check","value":4,"range":{"min":4,"max":9}}]},
                 {"condition":"minecraft:any_of","terms":[{"condition":"reference","name":"r19test:false"},
                  {"condition":"minecraft:reference","name":"r19test:true"}]}]
                """);
        writeText(root.resolve("unreachable.json"), """
                {"condition":"any_of","terms":[{"condition":"random_chance","chance":1},{"condition":"bad"}]}
                """);
        writeText(root.resolve("cycle.json"), """
                {"condition":"minecraft:reference","name":"r19test:cycle"}
                """);
        writeText(root.resolve("place.json"), """
                {"condition":"minecraft:location_check","offsetX":2,"offsetZ":-1,"predicate":{
                 "dimension":"minecraft:the_nether","position":{"x":4.5,"y":{"min":80,"max":100},"z":2}}}
                """);
        writeText(root.resolve("unavailable.json"), """
                {"condition":"location_check","predicate":{"position":{"x":0}}}
                """);
        writeText(root.resolve("who.json"), """
                {"condition":"entity_properties","entity":"this","predicate":{"type":"minecraft:player"}}
                """);
        writeText(root.resolve("badfields.json"), """
                {"condition":"weather_check","snowing":true}
                """);
        writeText(root.resolve("time.json"), """
                {"condition":"time_check","period":0,"value":1}
                """);
        writeText(root.resolve("range.json"), """
                {"condition":"value_check","range":{"min":5,"max":4},"value":1}
                """);
        writeText(root.resolve("recursive.json"), "{\"condition\":\"inverted\",\"term\":".repeat(20)
                + "{\"condition\":\"random_chance\",\"chance\":0}" + "}".repeat(20));
        writeText(root.resolve("large.json"), " ".repeat(131073));
        writeText(root.resolve("truncated.json"), "{\"condition\":");
        writeText(pack.resolve("data/r19test/predicates/legacy.json"), """
                {"condition":"minecraft:reference","name":"r19test:combined"}
                """);
        expectContains(sender, "predicate.usage", "/execute if predicate", "Usage: if|unless predicate");
        expectContains(sender, "predicate.composition", prefix + "combined", "Test passed, count: 1");
        expectContains(sender, "predicate.legacy", prefix + "legacy", "Test passed, count: 1");
        expectContains(sender, "predicate.false", prefix + "false", "Condition failed: if predicate r19test:false");
        expectContains(sender, "predicate.invert", "/execute unless predicate r19test:false", "Test passed");
        expectContains(sender, "predicate.no skipped validation", prefix + "unreachable", "Unsupported predicate condition");
        expectContains(sender, "predicate.console is not a player", "/execute unless predicate r19test:who", "Test passed");
        expectContains(sender, "predicate.coordinates", "/execute positioned 20 90 24 in the_nether"
                + " if predicate r19test:place", "Test passed, count: 1");
        expectContains(sender, "predicate.dimension", "/execute positioned 2.5 90 3 unless predicate r19test:place",
                "Test passed, count: 1");
        expectContains(sender, "predicate.coordinates missing", "/execute unless predicate r19test:unavailable",
                "requires a position source");
        for (String[] test : new String[][]{
                {"badfields","unsupported field snowing"}, {"cycle","Cyclic predicate reference"},
                {"recursive","expansion limit exceeded"}, {"large","resource size limit exceeded"},
                {"missing","Unknown predicate"}, {"time","period must be positive"},
                {"range","minimum exceeds maximum"}, {"truncated","Malformed predicate JSON"},
                {"../bad","Invalid predicate id"}}) {
            expectContains(sender, "predicate.invalid." + test[0], prefix + test[0], test[1]);
        }
        final var command = new com.mcchajian.rt.command.builtin.ExecuteCommand();
        check("predicate.tab suggest",
                command.tabComplete(sender, new String[]{"if","predicate","r19test:"}).contains("r19test:combined"),
                "r19test:combined");
        expectContains(sender, "predicate.store rejected result",
                "/execute store success storage mactest:state pred int 1 if predicate r19test:false", "Condition failed");
        expectContains(sender, "predicate.store rejected value", "/data get storage mactest:state pred", "contents: 0");
        checkSelectorPredicates(root);
    }

    private static void checkSelectorPredicates(Path root) throws java.io.IOException {
        writeText(root.resolve("left.json"), """
                {"condition":"location_check","predicate":{"position":{"x":{"max":0}}}}
                """);
        final ClassLoader loader = CommandExecutionSelfTest.class.getClassLoader();
        final List<org.bukkit.entity.Player> actors = new ArrayList<>();
        final var server = (Server) java.lang.reflect.Proxy.newProxyInstance(loader,
                new Class<?>[]{Server.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getOnlinePlayers" -> actors;
                    case "getWorlds" -> List.of();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        for (int x : new int[]{-8, 2, 3}) {
            final var inventory = new com.mcchajian.rt.inventory.PlayerInventoryImpl(null);
            actors.add((org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(loader,
                    new Class<?>[]{org.bukkit.entity.Player.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getName" -> "Actor" + x;
                        case "getWorld" -> null;
                        case "hasPermission" -> true;
                        case "sendMessage" -> null;
                        case "getInventory" -> inventory;
                        case "getLocation" -> new org.bukkit.Location(null, x, 70, 0);
                        case "getEntityId" -> x + 20;
                        case "getServer" -> server;
                        case "isDead" -> false;
                        default -> throw new UnsupportedOperationException(method.getName());
                    }));
        }
        final TestSender op = new TestSender("SelectorPredicateTest", true, server);
        checkEquipmentPredicates(op, root);
        checkForkedSelectors(op, actors, root);
        checkForkedModifiers(op, root.getParent().resolve("item_modifier"));
        final String filter = "/execute positioned 30 70 0 if entity @a[";
        Path entityTags = root.resolveSibling("tags").resolve("entity_type");
        writeText(entityTags.resolve("agents.json"),
                "{\"values\":[\"minecraft:player\",{\"id\":\"minecraft:unavailable\",\"required\":false}]}");
        writeText(entityTags.resolve("group.json"), "{\"values\":[\"#r19test:agents\"]}");
        writeText(entityTags.resolve("recursion.json"), "{\"values\":[\"#r19test:recursion\"]}");
        writeText(entityTags.resolve("unknown.json"), "{\"values\":[\"minecraft:not_registered\"]}");
        CommandFunctions.invalidateTagCache();
        expectContains(op, "selector.tag.nested", "/execute if entity @e[type=#r19test:group]",
                "Test passed, count: 3");
        expectContains(op, "selector.tag.cycle", "/execute if entity @e[type=#r19test:recursion]",
                "Cyclic entity_type tag");
        expectContains(op, "selector.tag.unregistered", "/execute if entity @e[type=#r19test:unknown]",
                "Unknown entity_type member");
        writeText(entityTags.resolve("agents.json"), "{\"values\":[\"#minecraft:arrows\"]}");
        CommandFunctions.invalidateTagCache();
        expectContains(op, "selector.tag.refresh", "/execute unless entity @a[type=#r19test:group]",
                "Test passed, count: 1");
        expectContains(op, "predicate.selector candidates", filter + "predicate=r19test:who]", "Test passed, count: 3");
        expectContains(op, "predicate.selector source", filter + "predicate=r19test:left]", "Test passed, count: 1");
        expectContains(op, "predicate.selector repeated", filter + "predicate=!r19test:left,predicate=r19test:who]",
                "Test passed, count: 2");
        expectContains(op, "predicate.selector negation", filter + "predicate=!r19test:true]", "Condition failed");
        expectContains(op, "predicate.selector unknown even when empty", filter + "name=Nobody,predicate=!r19test:nope]",
                "Unknown predicate");
        expectContains(op, "predicate.selector cycle", filter + "predicate=r19test:false,predicate=r19test:cycle]",
                "Cyclic predicate reference");
        expectContains(op, "predicate.selector invalid path", filter + "predicate=!r19test:../escape]",
                "Invalid predicate id");
        expectContains(op, "predicate.selector empty", filter + "predicate=!]", "Invalid predicate id");
        expectContains(op, "predicate.selector single budget",
                filter + "predicate=r19test:combined,".repeat(16) + "predicate=r19test:true]",
                "expansion limit exceeded");
    }

    private static void checkForkedSelectors(TestSender op, List<org.bukkit.entity.Player> actors, Path root)
            throws java.io.IOException {
        expectContains(op, "predicate.fork count", "/execute as @a if entity @a[predicate=r19test:who]",
                "Test passed, count: 9");
        dispatch(op, "/execute as @a run execute if entity @a[predicate=r19test:left]");
        check("predicate.nested fork count", CommandResults.lastSuccess() && CommandResults.last() == 3,
                String.valueOf(CommandResults.last()));
        final Path gate = root.resolve("fork.json");
        final String select = "/execute if entity @a[predicate=r19test:fork]";
        final String yes = "{\"condition\":\"random_chance\",\"chance\":1}";
        final String no = "{\"condition\":\"random_chance\",\"chance\":0}";
        writeText(gate, yes);
        CommandResults.begin();
        try {
            check("predicate.unforked no cache", CommandResults.forkLocal(StringBuilder.class, StringBuilder::new) == null,
                    "unforked");
            check("predicate.enter fork", CommandResults.reserveForks(2, 64), "fork");
            expectContains(op, "predicate.fork snapshot", select, "Test passed, count: 3");
            writeText(gate, no);
            var last = actors.removeLast();
            try {
                expectContains(op, "predicate.fork retains plan but reads live players", select, "Test passed, count: 2");
            } finally {
                actors.add(last);
            }
            CommandFunctions.invalidateTagCache();
            expectContains(op, "predicate.fork reload", select, "Condition failed");
            writeText(gate, yes);
        } finally {
            CommandResults.end(true);
        }
        expectContains(op, "predicate.next dispatch reloads manual files", select, "Test passed, count: 3");
        check("predicate.no cache after dispatch", CommandResults.forkLocal(StringBuilder.class, StringBuilder::new) == null,
                "dispatch ended");
    }

    private static void checkForkedModifiers(TestSender op, Path root) throws java.io.IOException {
        final Path modifier = root.resolve("left.json");
        final String run = "/execute as @a run item modify entity @s mainhand r19test:left";
        writeText(modifier, """
                {"function":"sequence","functions":[
                   {"function":"set_count","count":1,"add":true,
                    "conditions":[{"condition":"reference","name":"r19test:left"}]}]}
                """);
        expectContains(op, "modifier.fork setup", "/item replace entity @a mainhand with apple", "Replaced mainhand");
        CommandResults.begin();
        try {
            CommandResults.reserveForks(2, 64);
            expectContains(op, "modifier.predicate same id", "/execute positioned -2 70 0 if predicate r19test:left",
                    "Test passed");
            dispatch(op, run);
            check("modifier.fork binds each actor", CommandResults.lastSuccess() && CommandResults.last() == 1,
                    String.valueOf(CommandResults.last()));
            expectContains(op, "modifier.fork matching player",
                    "/execute if items entity @a[name=Actor-8] mainhand apple[count=2]", "Test passed, count: 2");
            expectContains(op, "modifier.fork other players",
                    "/execute if items entity @a[name=!Actor-8] mainhand apple[count=1]", "Test passed, count: 2");
            writeText(modifier, "{\"function\":\"set_count\",\"count\":6}");
            CommandFunctions.invalidateTagCache();
            dispatch(op, run);
            check("modifier.fork reload", CommandResults.lastSuccess() && CommandResults.last() == 3,
                    String.valueOf(CommandResults.last()));
        } finally {
            CommandResults.end(true);
        }
        expectContains(op, "modifier.fork reloaded totals",
                "/execute if items entity @a mainhand apple[count=6]", "Test passed, count: 18");
        writeText(modifier, "{\"function\":\"bad_modifier\"}");
        expectContains(op, "modifier.fork release", "/item modify entity @a mainhand r19test:left",
                "Unsupported item modifier function");
        expectContains(op, "modifier.fork bad command no write",
                "/execute if items entity @a mainhand apple[count=6]", "Test passed, count: 18");
    }

    private static void checkEquipmentPredicates(TestSender op, Path root) throws java.io.IOException {
        final String prefix = "{\"condition\":\"entity_properties\",\"entity\":\"this\",\"predicate\":{\"equipment\":";
        final String update = "/item replace entity @a[name=Actor-8] ";
        final String query = "/execute if entity @a[predicate=r19test:";
        expectContains(op, "predicate.equipment held", update
                + "mainhand with apple[custom_name='Shared',custom_data={kind:2,extra:7}] 3", "Replaced mainhand");
        expectContains(op, "predicate.equipment book", update + "offhand with enchanted_book[stored_enchantments={mending:2}]",
                "Replaced offhand");
        expectContains(op, "predicate.equipment armor", update + "head with diamond_helmet[damage=13]", "Replaced head");
        writeText(root.resolve("outfit.json"), prefix + """
                {"mainhand":{"items":["stone","minecraft:apple"],"count":{"min":3,"max":4},
                    "components":{"custom_name":"Shared"},"predicates":{"minecraft:custom_data":{"kind":2}}},
                 "offhand":{"items":"enchanted_book","predicates":{"stored_enchantments":[
                    {"enchantments":"minecraft:mending","levels":{"min":2}}]}},
                 "head":{"predicates":{"damage":{"damage":13}}},
                 "feet":{"items":"minecraft:air","count":0}}}}
                """);
        writeText(root.resolve("unarmed.json"), prefix + """
                {"mainhand":{"items":"minecraft:air","count":0}}}}
                """);
        expectContains(op, "predicate.equipment combined", query + "outfit]", "Test passed, count: 1");
        expectContains(op, "predicate.equipment empty", query + "unarmed]", "Test passed, count: 2");
        expectContains(op, "predicate.equipment target", "/item replace entity @a[predicate=r19test:outfit] feet with leather_boots", "Replaced feet of Actor-8");
        expectContains(op, "predicate.equipment live", query + "outfit]", "Condition failed");
        for (String[] invalid : new String[][]{
                {"{\"saddle\":{}}", "unsupported field saddle"},
                {"{\"head\":{\"items\":[]}}", "expected 1..64"},
                {"{\"head\":{\"items\":\"missing_item\"}}", "Unknown item"},
                {"{\"head\":{\"count\":-1}}", "negative item count"},
                {"{\"head\":{\"components\":{\"damage\":3,\"minecraft:damage\":1}}}", "duplicate component"},
                {"{\"head\":{\"predicates\":{\"damage\":{\"bogus\":1}}}}", "damage requires"},
                {"{\"head\":{\"components\":{\"damage\":18446744073709551617}}}", "integer out of range"},
                {"{\"head\":{\"components\":{\"custom_name\":null}}}", "null component value"}}) {
            writeText(root.resolve("invalid_gear.json"), prefix + invalid[0] + "}}");
            expectContains(op, "predicate.invalid gear " + invalid[0], query + "invalid_gear]", invalid[1]);
        }
    }

    private static void checkFunctionMacros(final TestSender sender, final Path pack) throws java.io.IOException {
        checkPredicates(sender, pack);
        final Path root = pack.resolve("data/r19test");
        final Path functions = root.resolve("function");
        writeText(functions.resolve("args.mcfunction"), "$return $(value)\n");
        writeText(functions.resolve("nested_args.mcfunction"),
                "$return run function r19test:args \\\n   {value:$(other)}\n");
        writeText(functions.resolve("capture.mcfunction"),
                "$data modify storage mactest:state result set value {a:$(value),b:$(value),obj:$(nested)}\n"
                + "$return $(value)\n");
        writeText(functions.resolve("side_effect.mcfunction"),
                "data modify storage mactest:state untouched set value 99\nreturn 1\n");
        writeText(functions.resolve("preflight.mcfunction"),
                "data modify storage mactest:state untouched set value 99\n$return $(need)\n");
        writeText(functions.resolve("unclosed.mcfunction"), "$return $(n\n");
        writeText(functions.resolve("invalid_name.mcfunction"), "$return $(invalid-name)\n");
        writeText(functions.resolve("bad_continuation.mcfunction"), "return \\\n");
        writeText(root.resolve("tags/function/args.json"), """
                {"values":["r19test:side_effect","r19test:args"]}
                """);
        final String source = "/function r19test:args with storage mactest:state";
        expectContains(sender, "macro.scalar int", "/function r19test:args {value:-2147483648}", "returned -2147483648");
        expectContains(sender, "macro.scalar long", "/function r19test:args {value:37L}", "returned 37");
        expectContains(sender, "macro.scalar decimal", "/function r19test:args {value:2.0d}", "returned 2");
        expectContains(sender, "macro.scalar string", "/function r19test:args {value:'-6'}", "returned -6");
        expectContains(sender, "macro.forward + dimension",
                "/execute in the_end run function r19test:nested_args {other:-19b}", "returned -19 (2 commands");
        expectContains(sender, "macro.forward + continuation",
                "/function r19test:nested_args {other:19b}", "returned 19 (2 commands, 1 nested");
        expectContains(sender, "macro.same variable",
                "/function r19test:capture {value:4s, nested:{num:3b, label:'two words'}}", "returned 4");
        expectContains(sender, "macro.typed nested copy", "/data get storage mactest:state result",
                "{a:4,b:4,obj:{num:3b,label:\"two words\"}}");
        expectContains(sender, "macro.prepare", "/data merge storage mactest:state "
                + "{value:11,choices:[{value:6},{value:13}],untouched:1,ticks:[]}", "Modified storage");
        expectContains(sender, "macro.root source", source, "returned 11");
        expectContains(sender, "macro.child source", source + " choices[-1]", "returned 13");
        expectContains(sender, "macro.selector source", source + " choices[{value:6}]", "returned 6");
        expectContains(sender, "macro.no source", source + " unset", "tag doesn't exist");
        expectContains(sender, "macro.multi source", source + " choices[]", "accepts a single NBT value");
        expectContains(sender, "macro.numeric source", source + " value", "Expected a compound tag");
        expectContains(sender, "macro.long source", source + " choices[1] extra", "Expected a single NBT path");
        expectContains(sender, "macro.invalid source", "/function r19test:args with something x", "Unknown data target");
        expectContains(sender, "macro.entity absent", "/function r19test:args with entity Nobody", "No entity was found");
        expectContains(sender, "macro.block unavailable", "/function r19test:args with block 0 0 0", "Block-entity NBT data source unavailable");
        expectContains(sender, "macro.missing before side effects", "/function r19test:preflight {value:1}",
                "Missing macro argument 'need'");
        expectContains(sender, "macro.tag missing before side effects", "/function #r19test:args {other:5}",
                "Missing macro argument 'value'");
        expectContains(sender, "macro.preflight unchanged", "/data get storage mactest:state untouched", "contents: 1");
        expectContains(sender, "macro.tag supplied", "/function #r19test:args {value:2}", "returned 3");
        expectContains(sender, "macro.tag executed", "/data get storage mactest:state untouched", "contents: 99");
        expectContains(sender, "macro.newline rejected", "/function r19test:args {value:'5\\nreturn 7'}",
                "invalid control character");
        expectContains(sender, "macro.unclosed", "/function r19test:unclosed {n:5}", "Unclosed macro placeholder");
        expectContains(sender, "macro.invalid name", "/function r19test:invalid_name {}", "Invalid macro parameter name");
        expectContains(sender, "macro.unterminated continuation", "/function r19test:bad_continuation",
                "Unterminated function line continuation");
        expectContains(sender, "macro.schedule missing arguments", "/schedule function r19test:args 1t",
                "Missing macro argument 'value'");
        check("macro.failed schedule no queue entry", CommandFunctions.pendingCount() == 0, "0");
        final FunctionMacros literal = new FunctionMacros(new Nbt.CompoundTag()
                .putString("n", "$(literal)").put("long", new Nbt.LongTag(Long.MAX_VALUE)));
        check("macro.no recursive interpolation", literal.expand("r19test:args", "$say $(n) $(long)")
                .equals("say $(literal) 9223372036854775807"), "literal");
        boolean blocked = false;
        try {
            new FunctionMacros(new Nbt.CompoundTag().putString("large", "x".repeat(16384)))
                    .expand("r19test:args", "$say $(large)$(large)");
        } catch (IllegalArgumentException ex) {
            blocked = ex.getMessage().contains("expansion limit");
        }
        check("macro.length bounded", blocked, "limited");
        blocked = false;
        try {
            Snbt.stringify(new Nbt.IntArrayTag(new int[20000]), 32767);
        } catch (IllegalArgumentException ex) {
            blocked = ex.getMessage().contains("length limit");
        }
        check("macro.NBT serializer bounded", blocked, "limited");

        final Path tick = functions.resolve("on_tick.mcfunction");
        final String original = Files.readString(tick);
        try {
            CommandFunctions.resetForTest();
            final Path child = functions.resolve("nested_tick.mcfunction");
            final Path gate = root.resolve("predicate/gate.json");
            writeText(gate, "{\"condition\":\"random_chance\",\"chance\":1}");
            final String gated = "execute if predicate r19test:gate run data modify storage"
                    + " mactest:state passed append value 1\n";
            expectContains(sender, "tick.predicate setup",
                    "/data modify storage mactest:state passed set value []", "Modified");
            expectContains(sender, "tick.nested setup", "/data merge storage mactest:state {child:[],n:1}", "Modified");
            writeText(tick, "data modify storage mactest:state ticks append value 1\n"
                    + "function r19test:nested_tick with storage mactest:state\n" + gated);
            writeText(child, "$data modify storage mactest:state child append value $(n)\n");
            CommandFunctions.onTick(0);
            writeText(tick, "data modify storage mactest:state ticks append value 2\n"
                    + "function r19test:nested_tick with storage mactest:state\n" + gated);
            writeText(child, "data modify storage mactest:state child append value 42\n");
            writeText(gate, "{\"condition\":\"random_chance\",\"chance\":0}");
            expectContains(sender, "tick.change arguments", "/data modify storage mactest:state n set value 2", "Modified");
            CommandFunctions.onTick(0);
            CommandFunctions.onTick(1);
            expectContains(sender, "tick.automatic predicate cached", "/data get storage mactest:state passed",
                    "contents: [1,1]");
            expectContains(sender, "tick.manual predicate current", "/execute unless predicate r19test:gate",
                    "Test passed");
            expectContains(sender, "tick.cached body + freeze", "/data get storage mactest:state ticks",
                    "contents: [1,1]");
            expectContains(sender, "tick.cached template reads fresh args", "/data get storage mactest:state child",
                    "contents: [1,2]");
            expectContains(sender, "tick.manual invocation reads current source", "/function r19test:nested_tick",
                    "Executed function r19test:nested_tick");
            CommandFunctions.invalidateTagCache();
            CommandFunctions.onTick(2);
            expectContains(sender, "tick.reload predicate current", "/data get storage mactest:state passed",
                    "contents: [1,1]");
            expectContains(sender, "tick.nested reread after invalidation", "/data get storage mactest:state child",
                    "contents: [1,2,42,42]");
            expectContains(sender, "tick.reread after invalidation", "/data get storage mactest:state ticks",
                    "contents: [1,1,2]");
            CommandFunctions.disableDatapack("pack");
            expectContains(sender, "tick.disabled predicates absent",
                    "/execute if predicate r19test:gate", "Unknown predicate");
            CommandFunctions.onTick(3);
            CommandFunctions.enableDatapack("pack", "first");
            CommandFunctions.onTick(4);
            expectContains(sender, "tick.disable then reenable", "/data get storage mactest:state ticks",
                    "contents: [1,1,2,2]");
        } finally {
            writeText(tick, original);
            CommandFunctions.resetForTest();
        }
    }

    private static void checkSchedules(final TestSender sender, final Path pack) throws java.io.IOException {
        final Path root = pack.resolve("data/r19test");
        final Path lower = pack.resolveSibling("zz_low").resolve("data/r19test");
        writeText(root.resolve("function/five.mcfunction"), "return 5\nreturn 99\n");
        writeText(root.resolve("function/minus.mcfunction"), "return -2\n");
        writeText(root.resolve("tags/function/child.json"),
                "{\"values\":[\"r19test:five\",{\"id\":\"r19test:nope\",\"required\":false}]}");
        writeText(root.resolve("tags/function/group.json"),
                "{\"values\":[\"#r19test:child\",\"r19test:minus\",\"r19test:five\"]}");
        writeText(lower.resolve("tags/function/group.json"), "{\"values\":[\"r19test:returner\"]}");
        writeText(root.resolve("tags/function/replace.json"),
                "{\"replace\":true,\"values\":[\"r19test:minus\"]}");
        writeText(lower.resolve("tags/function/replace.json"), "{\"values\":[\"r19test:five\"]}");
        writeText(root.resolve("tags/function/loop.json"), "{\"values\":[\"#r19test:loop\"]}");
        writeText(root.resolve("tags/function/missing.json"), "{\"values\":[\"r19test:nope\"]}");
        CommandFunctions.resetForTest();
        expectContains(sender, "function.tag merge, dedup and independent return frames",
                "/function #r19test:group", "Function #r19test:group returned 10 (4 commands");
        expectContains(sender, "function.tag replace discards lower layer",
                "/function #r19test:replace", "Function #r19test:replace returned -2 (1 commands");
        writeText(root.resolve("tags/function/no_success.json"),
                "{\"values\":[\"r19test:failer\",\"r19test:cond_none\"]}");
        expectContains(sender, "function.tag failure with a missing return", "/function #r19test:no_success",
                "returned fail");
        expectContains(sender, "execute.tag no successful return", "/execute if function #r19test:no_success",
                "Condition failed");
        expectContains(sender, "function.tag cycle", "/function #r19test:loop", "Cyclic function tag");
        expectContains(sender, "function.tag unknown", "/function #r19test:none", "Unknown function tag");
        check("function.tag completion", CommandFunctions.listDatapackFunctions("#r19test:g")
                .equals(List.of("#r19test:group")), "#r19test:group");
        expectContains(sender, "schedule.group missing member", "/schedule function #r19test:missing 2",
                "Unknown function: r19test:nope");
        expectContains(sender, "schedule.bad fifth argument",
                "/schedule function r19test:five 3t append extra", "Usage: /schedule");
        expectContains(sender, "schedule.zero", "/schedule function r19test:five 0t",
                "Cannot schedule a function for the same tick");
        expectContains(sender, "schedule.fraction rounds to zero", "/schedule function r19test:five .01s",
                "Cannot schedule a function for the same tick");
        expectContains(sender, "schedule.overflow", "/schedule function r19test:five 999999d", "Invalid time");
        check("schedule.invalid leaves empty", CommandFunctions.pendingCount() == 0, "0");
        CommandFunctions.onTick(100);
        expectContains(sender, "schedule.fraction to nearest tick", "/schedule function #r19test:group .225s",
                "5 ticks (replace; at tick 105)");
        expectContains(sender, "schedule.same deadline dedup", "/schedule function #r19test:group 5 append",
                "5 ticks (append; at tick 105)");
        check("schedule.deduplicated count", CommandFunctions.pendingCount() == 1, "1");
        expectContains(sender, "schedule.second deadline", "/schedule function #r19test:group 9 append",
                "9 ticks (append; at tick 109)");
        check("schedule.name completion unique", CommandFunctions.scheduledNames().equals(List.of("#r19test:group")),
                CommandFunctions.scheduledNames().toString());
        CommandFunctions.shutdown();
        CommandFunctions.onTick(45);
        check("schedule.restart earlier game time", CommandFunctions.pendingCount() == 2
                && CommandFunctions.lastScheduledRuns() == 0, "2 pending");
        CommandFunctions.onTick(104);
        check("schedule.restart waits to deadline", CommandFunctions.lastScheduledRuns() == 0, "0");
        CommandFunctions.onTick(105);
        check("schedule.single due after restart", CommandFunctions.pendingCount() == 1
                && CommandFunctions.lastScheduledRuns() == 1, "1 due");
        CommandFunctions.onTick(50);
        CommandFunctions.onTick(105);
        check("schedule.rewind no replay", CommandFunctions.pendingCount() == 1
                && CommandFunctions.lastScheduledRuns() == 0, "1 pending, 0 due");
        expectContains(sender, "schedule.replace pending", "/schedule function #r19test:group 2d replace",
                "48000 ticks (replace; at tick 48105)");
        check("schedule.replace removed old", CommandFunctions.pendingCount() == 1, "1");
        expectContains(sender, "schedule.append bare ticks", "/schedule function #r19test:group 3 append",
                "3 ticks (append; at tick 108)");
        expectContains(sender, "schedule.clear multiple", "/schedule clear #r19test:group",
                "Cleared 2 scheduled function(s)");
        CommandFunctions.shutdown();
        CommandFunctions.onTick(99999);
        check("schedule.clear persisted", CommandFunctions.pendingCount() == 0
                && CommandFunctions.lastScheduledRuns() == 0, "0");
        CommandFunctions.onTick(Long.MAX_VALUE - 1);
        expectContains(sender, "schedule.deadline overflow", "/schedule function r19test:five 2t",
                "Scheduled game time is out of range");
        CommandFunctions.resetForTest();

        final FunctionSchedule index = new FunctionSchedule(null);
        index.schedule("demo:later", 12, true);
        index.schedule("demo:second", 9, true);
        index.schedule("demo:first", 9, true);
        index.schedule("demo:early", 4, true);
        check("schedule.deadline then insertion order", index.due(10)
                .equals(List.of("demo:early", "demo:second", "demo:first")) && index.size() == 1, "stable");
        final Path storage = CommandStorage.dataDir();
        final Path bulk = storage.resolve("test_bulk.tsv");
        new FunctionSchedule(bulk).schedule("demo:one", 100, false);
        final String original = Files.readString(bulk);
        final int split = original.indexOf('\n') + 1;
        Files.writeString(bulk, original.substring(0, split) + original.substring(split).repeat(1024));
        final FunctionSchedule queue = new FunctionSchedule(bulk);
        queue.schedule("demo:two", 90, true);
        check("schedule.compacted after high churn", Files.readAllLines(bulk).size() == 3
                && new FunctionSchedule(bulk).due(100).equals(List.of("demo:two", "demo:one")), "2 live records");
        final Path damaged = storage.resolve("test_damaged.tsv");
        for (String bad : List.of("unknown header\n", original.substring(0, original.length() - 1),
                original.replace("demo:one", "demo:two"), original + "A\t999\tbroken\n")) {
            Files.writeString(damaged, bad);
            FunctionSchedule invalid = new FunctionSchedule(damaged);
            boolean rejected = false;
            try {
                invalid.schedule("demo:three", 3, false);
            } catch (IllegalStateException expected) {
                rejected = expected.getMessage().contains("scheduling disabled");
            }
            check("schedule.damaged journal not overwritten", rejected && !invalid.hasPending()
                    && Files.readString(damaged).equals(bad), "unchanged");
        }
        Files.writeString(damaged, original);
        final FunctionSchedule running = new FunctionSchedule(damaged);
        Files.writeString(damaged, original + "external edit\n");
        boolean rejected = false;
        try {
            running.clear("demo:one");
        } catch (IllegalStateException expected) {
            rejected = expected.getMessage().contains("scheduling disabled");
        }
        check("schedule.external edit protected", rejected && Files.readString(damaged).equals(original + "external edit\n"),
                "unchanged");
    }

    private static void checkItemModifiers(final Path pack) throws java.io.IOException {
        final Path root = pack.resolve("data/r19test/item_modifier");
        writeText(root.resolve("add.json"), """
                {"function":"minecraft:set_count","count":3,"add":true}
                """);
        writeText(root.resolve("cap.json"), """
                [{"function":"minecraft:reference","name":"r19test:add"},
                 {"function":"minecraft:limit_count","limit":{"min":1,"max":8}}]
                """);
        writeText(root.resolve("book.json"), """
                {"function":"minecraft:set_enchantments","add":true,"enchantments":{"minecraft:mending":1}}
                """);
        writeText(root.resolve("book_clear.json"), """
                {"function":"minecraft:set_enchantments","enchantments":{"mending":0}}
                """);
        writeText(root.resolve("gear.json"), """
                {"function":"minecraft:sequence","functions":[
                    {"function":"minecraft:set_damage","damage":0.5},
                    {"function":"minecraft:set_enchantments","add":true,
                     "enchantments":{"minecraft:sharpness":2,"minecraft:unbreaking":1}},
                    {"function":"minecraft:set_name","name":"Forged"},
                    {"function":"minecraft:set_lore","lore":["First line"],"mode":"replace_all"},
                    {"function":"minecraft:set_lore","lore":["Second line"],"mode":"append"},
                    {"function":"minecraft:set_custom_data","tag":{"key":42,"nested":{"a":1}}},
                    {"function":"minecraft:set_custom_data","tag":"{nested:{b:2}}"},
                    {"function":"minecraft:set_components","components":{"minecraft:repair_cost":7}}
                ]}
                """);
        writeText(root.resolve("rename.json"), """
                {"function":"minecraft:set_name","name":"New name"}
                """);
        writeText(root.resolve("broken.json"), """
                [{"function":"minecraft:set_count","count":1},
                 {"function":"minecraft:set_components","components":{"unknown:not_supported":true}}]
                """);
        writeText(root.resolve("cycle.json"), """
                {"function":"minecraft:reference","name":"r19test:cycle"}
                """);
        writeText(root.resolve("zero.json"), """
                {"function":"minecraft:set_count","count":0}
                """);
        final var inventory = new com.mcchajian.rt.inventory.PlayerInventoryImpl(null);
        final ClassLoader loader = CommandExecutionSelfTest.class.getClassLoader();
        final var player = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(loader,
                new Class<?>[]{org.bukkit.entity.Player.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "ModTest";
                    case "getInventory" -> inventory;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        final var server = (Server) java.lang.reflect.Proxy.newProxyInstance(loader,
                new Class<?>[]{Server.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getPlayer" -> "ModTest".equals(args[0]) ? player : null;
                    case "getOnlinePlayers" -> List.of(player);
                    case "getWorlds" -> List.of();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        final TestSender op = new TestSender("ModifierTester", true, server);
        final var command = new com.mcchajian.rt.command.builtin.ItemCommand();
        check("item.modify tab completion", command.tabComplete(op,
                new String[]{"modify", "entity", "ModTest", "mainhand", ""}).contains("r19test:gear"),
                "r19test:gear");
        expectContains(op, "item.modify empty", "/item modify entity ModTest mainhand r19test:add",
                "No items were modified");
        expectContains(op, "item.modify prepare", "/item replace entity ModTest mainhand with apple 7",
                "Replaced mainhand of ModTest with 7 apple");
        expectContains(op, "item.modify sequence and reference",
                "/item modify entity ModTest mainhand r19test:cap", "Modified 1 item(s)");
        check("item.modify capped", inventory.commandItem(0).count() == 8, "8");
        expectContains(op, "item.modify unchanged", "/item modify entity ModTest mainhand r19test:cap",
                "No items were modified");
        expectContains(op, "item.modify copy",
                "/item replace entity ModTest offhand from entity ModTest mainhand r19test:add",
                "Replaced offhand of ModTest with mainhand of ModTest");
        check("item.modify detached result", inventory.commandItem(0).count() == 8
                && inventory.commandItem(40).count() == 11, "8,11");
        expectContains(op, "item.modify rejects unsupported components",
                "/item modify entity ModTest mainhand r19test:broken", "Invalid or unsupported item components");
        check("item.modify component rollback", inventory.commandItem(0).count() == 8, "8");
        expectContains(op, "item.modify cycle", "/item modify entity ModTest mainhand r19test:cycle",
                "Cyclic item modifier reference");
        expectContains(op, "item.modify path traversal", "/item modify entity ModTest mainhand r19test:../bad",
                "Invalid item modifier id");
        expectContains(op, "item.modify duplicate component",
                "/item replace entity ModTest mainhand with apple[custom_name='a',minecraft:custom_name='b']",
                "Duplicate item component");
        expectContains(op, "item.modify invalid bracket",
                "/item replace entity ModTest mainhand with apple[custom_data={a:1]", "Invalid item components");
        expectContains(op, "item.modify zero", "/item modify entity ModTest offhand r19test:zero",
                "Modified 1 item(s)");
        check("item.modify zero clears", inventory.commandItem(40) == null, "empty");
        final String book = "/item replace entity ModTest mainhand with ";
        final String read = "/execute if items entity ModTest mainhand ";
        final String edit = "/item modify entity ModTest mainhand r19test:book";
        expectContains(op, "item.book plain", book + "book", "Replaced mainhand");
        expectContains(op, "item.book convert", edit, "Modified 1 item(s)");
        expectContains(op, "item.book stored", read + "enchanted_book[stored_enchantments={mending:1}]",
                "Test passed, count: 1");
        expectContains(op, "item.book has component", read + "*[stored_enchantments]", "Test passed");
        expectContains(op, "item.book inactive", read + "*[enchantments~[{enchantments:mending}]]",
                "Condition failed");
        expectContains(op, "item.book stored list", read
                + "*[stored_enchantments~[{enchantments:[mending,unbreaking],levels:{min:1,max:1}}]]", "Test passed");
        expectContains(op, "item.book malformed stored predicate", read + "*[stored_enchantments~{mending:1}]",
                "expected a list of enchantment tests");
        expectContains(op, "item.book reject malformed level", read + "*[stored_enchantments={mending:256}]",
                "invalid enchantment level");
        expectContains(op, "item.book stored input", book
                + "enchanted_book[stored_enchantments={\"minecraft:mending\":4},custom_data={page:21}]",
                "Replaced mainhand");
        expectContains(op, "item.book stored add", edit, "Modified 1 item(s)");
        expectContains(op, "item.book stored and custom", read
                + "enchanted_book[stored_enchantments={mending:5},custom_data~{page:21}]", "Test passed");
        expectContains(op, "item.book stored clear", edit + "_clear", "Modified 1 item(s)");
        expectContains(op, "item.book stored removed", read + "*[stored_enchantments~[{enchantments:mending}]]",
                "Condition failed");
        expectContains(op, "item.book legacy input", book
                + "enchanted_book[enchantments={\"minecraft:mending\":1}]", "Replaced mainhand");
        expectContains(op, "item.book legacy read", read + "*[stored_enchantments={mending:1}]", "Test passed");
        expectContains(op, "item.book legacy add", edit, "Modified 1 item(s)");
        expectContains(op, "item.book migrated", read
                + "enchanted_book[stored_enchantments={mending:2},!enchantments~[{enchantments:mending}]]",
                "Test passed");
        expectContains(op, "item.book dual input", book
                + "enchanted_book[enchantments={\"minecraft:mending\":3},stored_enchantments={\"minecraft:mending\":6}]",
                "Replaced mainhand");
        expectContains(op, "item.book dual add", edit, "Modified 1 item(s)");
        expectContains(op, "item.book active and stored distinct", read
                + "enchanted_book[stored_enchantments={mending:7},enchantments={mending:3}]", "Test passed");
        expectContains(op, "item.book stack prepare", book + "book 2", "Replaced mainhand");
        expectContains(op, "item.book no truncation", edit, "requires a single book");
        expectContains(op, "item.book stack intact", read + "book[count=2]", "Test passed, count: 2");
        expectContains(op, "item.components inline sword", "/item replace entity ModTest mainhand"
                + " with diamond_sword[enchantments={\"minecraft:sharpness\":1},damage=10]",
                "Replaced mainhand of ModTest with 1 diamond_sword");
        expectContains(op, "item.modify metadata", "/item modify entity ModTest mainhand r19test:gear",
                "Modified 1 item(s)");
        final var item = inventory.copyForCommand(0);
        final var encoded = com.mcchajian.rt.inventory.ContainerStackCodec.encodeDiskStack(item);
        final var tree = (Nbt.CompoundTag) Nbt.fromNamedBytes(encoded);
        final var components = (Nbt.CompoundTag) tree.get("components");
        final var enchantments = (Nbt.CompoundTag) components.get("minecraft:enchantments");
        check("item.modify enchants", enchantments != null
                && enchantments.get("minecraft:sharpness") instanceof Nbt.IntTag sharpness && sharpness.value() == 3
                && enchantments.get("minecraft:unbreaking") instanceof Nbt.IntTag unbreaking && unbreaking.value() == 1,
                Snbt.stringify(components));
        check("item.modify damage", components.get("minecraft:damage") instanceof Nbt.IntTag damage
                && damage.value() == 780, Snbt.stringify(components));
        check("item.modify name/lore", components.get("minecraft:custom_name") != null
                && components.get("minecraft:lore") instanceof Nbt.ListTag lore && lore.values().size() == 2,
                Snbt.stringify(components));
        check("item.modify custom data merge", components.get("minecraft:custom_data") instanceof Nbt.CompoundTag custom
                && custom.get("nested") instanceof Nbt.CompoundTag nested && nested.entries().size() == 2
                && components.get("minecraft:repair_cost") instanceof Nbt.IntTag repair && repair.value() == 7,
                Snbt.stringify(components));
        expectContains(op, "item.modify copy metadata",
                "/item replace entity ModTest offhand from entity ModTest mainhand r19test:rename",
                "Replaced offhand of ModTest");
        check("item.modify metadata independent", !inventory.copyForCommand(0).isSimilar(inventory.copyForCommand(40)),
                "separate source and copy");
    }

    private static void writeLootNumberFixtures(Path path) throws java.io.IOException {
        writeText(path.resolve("smelt.json"), """
                {"pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:bedrock","functions":[
                  {"function":"minecraft:set_count","count":4},
                  {"function":"minecraft:furnace_smelt"}]}]}]}
                """);
        writeText(path.resolve("counts.json"), """
                {"pools":[{"rolls":{"type":"minecraft:binomial","n":2,"p":1},
                  "entries":[{"type":"minecraft:item","name":"minecraft:stick","functions":[
                    {"function":"minecraft:set_count","count":{"type":"minecraft:binomial","n":6,"p":1}},
                    {"function":"minecraft:limit_count","limit":{"min":2,"max":9}}]}],
                  "functions":[{"function":"minecraft:set_count","count":3,"add":true}]}],
                 "functions":[{"function":"minecraft:limit_count","limit":{"max":8}}]}
                """);
        writeText(path.resolve("wrap.json"), """
                {"pools":[{"rolls":1,"entries":[{"type":"minecraft:loot_table","value":"r19test:counts",
                  "functions":[{"function":"minecraft:set_count","count":-2,"add":true}]}],
                  "functions":[{"function":"minecraft:limit_count","limit":{"min":7}}]}]}
                """);
        writeText(path.resolve("inline.json"), """
                {"pools":[{"entries":[{"type":"minecraft:loot_table","value":{"pools":[{"entries":[
                  {"type":"minecraft:item","name":"minecraft:stone","functions":[
                    {"function":"minecraft:set_count","count":70}]}]}]},
                  "functions":[{"function":"minecraft:limit_count","limit":{"max":32}}]}]}]}
                """);
        writeText(path.resolve("fortune.json"), """
                {"pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:carrot","functions":[
                  {"function":"minecraft:apply_bonus","formula":"minecraft:binomial_with_bonus_count",
                   "enchantment":"minecraft:fortune","parameters":{"extra":2,"probability":1}}]}]}]}
                """);
        writeText(path.resolve("entities/looting.json"), """
                {"pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:leather","functions":[
                  {"function":"minecraft:enchanted_count_increase","enchantment":"minecraft:looting",
                   "count":{"type":"minecraft:uniform","min":1.5,"max":1.5},"limit":5}]}]}]}
                """);
        writeText(path.resolve("overflow.json"), """
                {"pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:stone","functions":[
                  {"function":"minecraft:set_count","count":2147483647,"add":true}]}]}]}
                """);
        writeText(path.resolve("flood.json"), """
                {"pools":[{"rolls":{"type":"minecraft:binomial","n":2147483647,"p":0.5},
                  "entries":[{"type":"minecraft:empty"}]}]}
                """);
        writeText(path.resolve("inverted.json"), """
                {"pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:stone","functions":[
                  {"function":"minecraft:limit_count","limit":{"min":44,"max":1}}]}]}]}
                """);
    }

    private static int registeredRecipes() {
        int count = 0;
        var all = RecipeRegistry.iterator();
        while (all.hasNext()) {
            all.next();
            ++count;
        }
        return count;
    }

    private static void checkLootSmelting() {
        String id = "r19test:smelting_override";
        var raw = new org.bukkit.inventory.ItemStack(org.bukkit.Material.BEDROCK);
        var tagged = raw.clone();
        tagged.addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.SILK_TOUCH, 1);
        var first = new org.bukkit.inventory.FurnaceRecipe(id,
                new org.bukkit.inventory.ItemStack(org.bukkit.Material.EMERALD, 2), raw.getType());
        var second = new org.bukkit.inventory.FurnaceRecipe(id,
                new org.bukkit.inventory.ItemStack(org.bukkit.Material.IRON_INGOT),
                new org.bukkit.inventory.RecipeChoice.ExactChoice(tagged));
        int initial = registeredRecipes();
        boolean added = RecipeRegistry.addRecipe(first, false);
        check("loot.smelting recipe registered", added && registeredRecipes() == initial + 1, id);
        if (!added) return;
        try {
            var smelted = LootTables.evaluate("r19test:smelt");
            check("loot.smelting preserves original count", smelted.size() == 1
                    && smelted.getFirst().getType() == org.bukkit.Material.EMERALD
                    && smelted.getFirst().getAmount() == 4, "stacks=" + smelted);
            var copy = RecipeRegistry.smeltingResult(raw);
            if (copy != null) copy.setAmount(12);
            var fresh = RecipeRegistry.smeltingResult(raw);
            check("loot.smelting returns independent results", fresh != null && fresh.getAmount() == 2
                    && first.getResult().getAmount() == 2, "fresh=" + fresh);
            check("loot.smelting duplicate key denied", !RecipeRegistry.addRecipe(second, false)
                    && RecipeRegistry.getRecipeById(id) == first, id);
            check("loot.smelting override replaces all indexes", RecipeRegistry.addRecipe(second, true)
                    && registeredRecipes() == initial + 1 && RecipeRegistry.getRecipeById(id) == second
                    && !RecipeRegistry.getRecipesFor(first.getResult()).contains(first)
                    && RecipeRegistry.getRecipesFor(second.getResult()).contains(second), id);
            var matched = RecipeRegistry.smeltingResult(tagged);
            check("loot.smelting exact choice tests components", matched != null
                    && matched.getType() == org.bukkit.Material.IRON_INGOT
                    && RecipeRegistry.smeltingResult(raw) == null, "matched=" + matched);
            var unprocessed = LootTables.evaluate("r19test:smelt");
            check("loot.smelting unmatched preserves input", unprocessed.size() == 1
                    && unprocessed.getFirst().getType() == raw.getType()
                    && unprocessed.getFirst().getAmount() == 4, "stacks=" + unprocessed);
        } finally {
            RecipeRegistry.removeRecipeById(id);
        }
        check("loot.smelting removal invalidates cache", registeredRecipes() == initial
                && RecipeRegistry.smeltingResult(tagged) == null, id);
    }

    private static void checkLootResources(Path root) throws java.io.IOException {
        int shared = 0, absent = 0;
        var silk = new LootTables.ToolInfo("diamond_pickaxe", null, 0, 1);
        for (var mat : org.bukkit.Material.values()) {
            String name = mat.name().toLowerCase(java.util.Locale.ROOT);
            String id = "minecraft:" + name;
            String key = BlockLootKeys.get(id);
            if (key == null) {
                ++absent;
                check("loot.no table " + name, LootTables.evaluateBlock(id).isEmpty(), id);
            } else if (!key.equals("minecraft:blocks/" + name)) {
                ++shared;
                String item = name.replace("wall_", "");
                var stacks = LootTables.evaluateBlock(id, java.util.Map.of(), silk);
                check("loot.shared " + name, key.equals("minecraft:blocks/" + item)
                        && stacks != null && stacks.size() == 1 && stacks.getFirst().getAmount() == 1
                        && stacks.getFirst().getType().name().equalsIgnoreCase(item), id + " -> " + stacks);
                if (name.endsWith("_coral_wall_fan")) {
                    check("loot.coral requires silk " + name, LootTables.evaluateBlock(id).isEmpty(), id);
                }
            }
        }
        check("loot.release keys", absent == 22 && shared == 61, absent + " " + shared);
        check("loot.mod wall key", LootTables.blockTableId("r19test:wall_torch")
                .equals("r19test:blocks/wall_torch"), "custom namespace");
        check("loot.empty dragon entity", LootTables.evaluateEntity("minecraft:ender_dragon", true, 0)
                .isEmpty(), "empty dragon table suppresses fallback");
        check("loot.empty block", LootTables.evaluateBlock("minecraft:cake").isEmpty(),
                "empty cake table suppresses fallback");
        for (String invalid : java.util.List.of("null", "{}", "1")) {
            writeText(root.resolve("bad_pools.json"), "{\"pools\":" + invalid + "}");
            CommandFunctions.invalidateTagCache();
            String problem = "";
            try {
                LootTables.evaluate("r19test:bad_pools");
            } catch (IllegalArgumentException expected) {
                problem = expected.getMessage();
            }
            check("loot.empty rejects explicit invalid pools " + invalid,
                    problem.contains("pools must be an array"), problem);
        }
        Path block = root.resolve("blocks/cachecheck.json");
        String source = """
                {"pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:diamond",
                  "conditions":[{"condition":"minecraft:block_state_property","block":"r19test:cachecheck",
                    "properties":{"facing":"west"}}]}]}]}
                """;
        String changed = source.replace("minecraft:diamond", "minecraft:emerald");
        String key = "r19test:cachecheck";
        var west = java.util.Map.of("facing", "west");
        var east = java.util.Map.of("facing", "east");
        CommandFunctions.invalidateTagCache();
        check("loot.cache missing root", LootTables.evaluateBlock(key, west, null) == null, key);
        writeText(block, source);
        check("loot.cache manual sees newly written table", LootTables.commandRoll(null, ignored -> false,
                () -> LootTables.evaluateBlock(key, west, null)).getFirst().getType() == org.bukkit.Material.DIAMOND, key);
        CommandFunctions.invalidateTagCache();
        var first = LootTables.evaluateBlock(key, west, null);
        first.getFirst().setAmount(15);
        check("loot.cache fresh output per evaluation", LootTables.evaluateBlock(key, west, null)
                .getFirst().getAmount() == 1, key);
        check("loot.cache reads new block properties", LootTables.evaluateBlock(key, east, null).isEmpty(), key);
        writeText(block, changed);
        check("loot.cache world snapshot", LootTables.evaluateBlock(key, west, null).getFirst().getType()
                == org.bukkit.Material.DIAMOND, key);
        CommandFunctions.invalidateTagCache();
        check("loot.cache reload refreshes world", LootTables.evaluateBlock(key, west, null).getFirst().getType()
                == org.bukkit.Material.EMERALD, key);
        Files.delete(block);
        CommandFunctions.invalidateTagCache();
        check("loot.cache reload forgets deleted file", LootTables.evaluateBlock(key, west, null) == null, key);

        Path path = root.resolve("multicast.json");
        String id = "r19test:multicast";
        String old = """
                {"pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:stick"}]}]}
                """;
        String replacement = old.replace("stick", "torch");
        writeText(path, old);
        CommandResults.begin();
        try {
            check("loot.cache enter fork", CommandResults.reserveForks(2, 64), id);
            var prepared = LootTables.prepare(id);
            prepared.get().getFirst().setAmount(8);
            writeText(path, replacement);
            check("loot.cache recipients do not share stacks", prepared.get().getFirst().getAmount() == 1, id);
            check("loot.cache same root retains fork plan", LootTables.evaluate(id).getFirst().getType()
                    == org.bukkit.Material.STICK, id);
            CommandFunctions.invalidateTagCache();
            check("loot.cache reload within fork", LootTables.evaluate(id).getFirst().getType()
                    == org.bukkit.Material.TORCH, id);
            writeText(path, old);
        } finally {
            CommandResults.end(true);
        }
        check("loot.cache next manual command rereads", LootTables.evaluate(id).getFirst().getType()
                == org.bukkit.Material.STICK, id);
        writeText(root.resolve("entity/fallback.json"), old);
        check("loot.cache legacy entity path", LootTables.evaluateEntity("r19test:fallback", true, 0)
                .getFirst().getType() == org.bukkit.Material.STICK, id);
        writeText(root.resolve("entities/fallback.json"), replacement);
        CommandFunctions.invalidateTagCache();
        check("loot.cache preferred entity path", LootTables.evaluateEntity("r19test:fallback", false, 0)
                .getFirst().getType() == org.bukkit.Material.TORCH, id);
        writeText(root.resolve("blocks/loop.json"), """
                {"pools":[{"entries":[{"type":"minecraft:loot_table","value":"r19test:blocks/loop"}]}]}
                """);
        for (int i = 0; i < 2; ++i) {
            String issue = "";
            try {
                LootTables.evaluateBlock("r19test:loop");
            } catch (IllegalArgumentException expected) {
                issue = expected.getMessage();
            }
            check("loot.cache rejects repeated cyclic graph " + i, issue.contains("cycle detected"), issue);
        }
        writeText(root.resolve("large.json"), " ".repeat(1024 * 1024 + 1));
        String issue = "";
        try {
            LootTables.evaluate("r19test:large");
        } catch (IllegalArgumentException expected) {
            issue = expected.getMessage();
        }
        check("loot.cache rejects oversized source", issue.contains("input limit"), issue);
        Files.delete(root.resolve("large.json"));
        for (var bad : new String[][]{
                {"{pools:[]}", "Malformed loot table JSON"},
                {"{} true", "Malformed loot table JSON"},
                {"[".repeat(65) + "]".repeat(65), "JSON nesting limit"},
                {"[" + "0,".repeat(65_535) + "0]", "JSON work limit"}}) {
            writeText(root.resolve("bounded.json"), bad[0]);
            issue = "";
            try {
                LootTables.evaluate("r19test:bounded");
            } catch (IllegalArgumentException expected) {
                issue = expected.getMessage();
            }
            check("loot.cache rejects invalid definition " + bad[1], issue.contains(bad[1]), issue);
        }
        String special = new com.google.gson.Gson().toJson("[,{}\\\"".repeat(100));
        writeText(root.resolve("bounded.json"), "{\"comment\":" + special + ",\"pools\":[]}");
        check("loot.cache accepts repaired source with quoted delimiters", LootTables.evaluate("r19test:bounded").isEmpty(), special);
    }

    private static void checkLootNumbers() {
        var counts = LootTables.evaluate("r19test:counts");
        check("loot.binomial pool + clamp + root order", counts.size() == 2
                && counts.stream().allMatch(stack -> stack.getAmount() == 8), "stacks=" + counts);
        var outer = LootTables.evaluate("r19test:wrap");
        check("loot.nested applies each parent function once", outer.size() == 2
                && outer.stream().allMatch(stack -> stack.getAmount() == 7), "stacks=" + outer);
        var inline = LootTables.evaluate("r19test:inline");
        check("loot.inline functions precede final split", inline.size() == 1
                && inline.getFirst().getAmount() == 32, "stacks=" + inline);
        for (int level : new int[] {0, 1, 3}) {
            var tool = new LootTables.ToolInfo("diamond_hoe", null, level, 0);
            var crop = LootTables.commandRoll(tool, ignored -> false, () -> LootTables.evaluate("r19test:fortune"));
            check("loot.binomial bonus at fortune " + level, crop.size() == 1
                    && crop.getFirst().getAmount() == level + 3, "stacks=" + crop);
            var leather = LootTables.evaluateEntity("r19test:looting", true, level);
            check("loot.looting continuous count at " + level, leather.size() == 1
                    && leather.getFirst().getAmount() == (level == 0 ? 1 : level == 1 ? 3 : 5), "stacks=" + leather);
        }
        for (String[] bad : new String[][] {{"overflow", "count out of range"},
                {"flood", "work limit"}, {"inverted", "max < min"}}) {
            String error = "";
            try {
                LootTables.commandRoll(new LootTables.ToolInfo("diamond_hoe", null, 3, 0),
                        ignored -> true, () -> LootTables.evaluate("r19test:" + bad[0]));
            } catch (IllegalArgumentException expected) {
                error = expected.getMessage();
            }
            check("loot.reject " + bad[0], error.contains(bad[1]), "result=" + error);
        }
        var bare = LootTables.evaluate("r19test:fortune");
        check("loot.exception clears command tool", bare.size() == 1 && bare.getFirst().getAmount() == 1,
                "stacks=" + bare);
    }

    private static void writeText(final Path file, final String content) throws java.io.IOException {
        final Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, content, java.nio.charset.StandardCharsets.UTF_8);
    }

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

    /** 分发一条命令并断言最后一条消息包含给定片段（便于覆盖大量参数错误路径）。 */
    private static void expectContains(final TestSender sender, final String name,
                                       final String command, final String fragment) {
        clear(sender);
        dispatch(sender, command);
        check(name, sender.last() != null && sender.last().contains(fragment),
                "cmd=" + command + " got=" + sender.last());
    }

    /** 分发一条命令并断言最后一条消息精确等于给定文本。 */
    private static void expectEquals(final TestSender sender, final String name,
                                     final String command, final String expected) {
        clear(sender);
        dispatch(sender, command);
        check(name, expected.equals(sender.last()),
                "cmd=" + command + " got=" + sender.last());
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
    /** 逐字节读 VarInt 序列（/recipe 测试用；/recipe payload 前若干 VarInt 为 count/display id）。 */
    private static int[] selftestVarInts(final byte[] payload) {
        final java.util.List<Integer> values = new ArrayList<Integer>();
        int pos = 0;
        while (pos < payload.length) {
            int v = 0;
            int shift = 0;
            while (pos < payload.length) {
                final int c = payload[pos++] & 0xFF;
                v |= (c & 0x7F) << shift;
                if ((c & 0x80) == 0) {
                    break;
                }
                shift += 7;
            }
            values.add(Integer.valueOf(v));
        }
        final int[] out = new int[values.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = values.get(i).intValue();
        }
        return out;
    }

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
