package com.mcchajian.rt.command;

import com.mcchajian.rt.bukkit.AttributeInstanceImpl;
import com.mcchajian.rt.command.builtin.BiomeTags;
import com.mcchajian.rt.command.builtin.FillBiomeCommand;
import com.mcchajian.rt.command.builtin.PlaceCommand;
import com.mcchajian.rt.recipe.RecipeBook;
import com.mcchajian.rt.recipe.RecipeBookDisplays;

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
        expectContains(allowed, "team.join missing player", "/team join red Nobody",
                "No player was found matching Nobody");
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
        expectContains(allowed, "execute.positioned console rejected", "/execute positioned 1 2 3 run tps",
                "requires a player executor");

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
                "/locate structure minecraft:stronghold",
                "Structure minecraft:stronghold is known but not indexed");
        expectContains(allowed, "locate.structure tag unsupported",
                "/locate structure #mineshaft", "Structure tags are not supported");
        expectContains(allowed, "locate.usage", "/locate", "Usage: /locate");

        expectContains(allowed, "spreadplayers.invalid respectTeams",
                "/spreadplayers 0 0 1 5 maybe Nobody", "Invalid respectTeams value: maybe");
        expectContains(allowed, "spreadplayers.spread > range",
                "/spreadplayers 0 0 5 1 true Nobody",
                "Spread distance (5.0) must not be greater than max range (1.0)");
        expectContains(allowed, "spreadplayers.missing player",
                "/spreadplayers 0 0 1 5 true Nobody", "Player not found: Nobody");

        expectContains(allowed, "item.unknown action", "/item bogus", "Unknown item action: bogus");
        expectContains(allowed, "item.give missing player", "/item give Nobody stone",
                "Player not found: Nobody");
        expectContains(allowed, "item.replace missing player",
                "/item replace entity Nobody mainhand with stone", "Player not found: Nobody");
        expectContains(allowed, "item.clear missing player", "/item clear Nobody",
                "Player not found: Nobody");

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
        // 幂等性（round 135 修复）：本段在第 13j 的临时 storage 目录隔离之前运行，
        // 默认持久化存储可能残留上次运行的 exec:cond；先静默清掉 a/b，保证 merge 必为 Modified。
        dispatch(allowed, "/data remove storage exec:cond a");
        dispatch(allowed, "/data remove storage exec:cond b");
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
        expectContains(allowed, "execute.if data storage multi-match -> condition failed",
                "/execute if data storage exec:cond b[] run tps",
                "Condition failed: if data storage exec:cond b[]");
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
        expectContains(allowed, "execute.store block unsupported",
                "/execute store result block 0 100 0 X int 1 run random value 1",
                "execute store block is not supported");
        expectContains(allowed, "execute.store entity unsupported",
                "/execute store result entity Fake Pos int 1 run random value 1",
                "Unable to modify player data");
        expectContains(allowed, "execute.store storage setup",
                "/data merge storage r141:store {a:1,b:2,c:3,ok:0,nested:{x:1}}",
                "Modified storage r141:store");
        expectContains(allowed, "execute.store without run",
                "/execute store result score Fake exstore",
                "execute store requires a final run <command> in this runtime");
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
        expectContains(allowed, "execute.store storage invalid path",
                "/execute store result storage r141:store a[ int 1 run random value 1",
                "Invalid NBT path:");

        expectContains(allowed, "playsound.usage", "/playsound", "Usage: /playsound");
        expectContains(allowed, "playsound.unknown sound", "/playsound not_a_sound block ProbeA",
                "Unknown sound: not_a_sound");
        expectContains(allowed, "playsound.unknown source",
                "/playsound block.chest.open bogus ProbeA", "Unknown sound source: bogus");
        expectContains(allowed, "playsound.missing player",
                "/playsound block.chest.open block Nobody", "Player not found: Nobody");
        expectContains(allowed, "playsound.empty @a", "/playsound block.chest.open block @a",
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
        expectContains(allowed, "particle.partial pos -> usage", "/particle flame 0 100",
                "Usage: /particle");
        expectContains(allowed, "particle.unknown name", "/particle not_a_particle",
                "Unknown particle: not_a_particle");
        expectContains(allowed, "particle.complex type rejected explicitly", "/particle dust",
                "Particle 'dust' requires options; complex particle option encoding is not implemented");
        expectContains(allowed, "particle.console requires position", "/particle flame",
                "You must specify a position when running /particle from the console.");
        expectContains(allowed, "particle.invalid coordinate", "/particle flame abc 100 0",
                "Invalid coordinate: abc");
        expectContains(allowed, "particle.local coordinates rejected", "/particle flame ^ ^ ^",
                "Local coordinates (^) are not supported by /particle: ^");
        expectContains(allowed, "particle.console relative rejected", "/particle flame ~ ~ ~",
                "Cannot resolve relative coordinates (~) without a command source position");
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
        expectContains(allowed, "effect.instant rejected explicitly",
                "/effect give Nobody instant_health",
                "Unable to apply instant effect instant_health: no live instant-effect settlement");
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
        check("tab.gamerule rule [advance_time]",
                list("advance_time").equals(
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
        check("tab.gamerule rule [randomTickSpeed]",
                list("randomTickSpeed").equals(
                        CommandRegistry.tabComplete(allowed, "/gamerule rand", null)),
                String.valueOf(CommandRegistry.tabComplete(allowed, "/gamerule rand", null)));
        check("tab.gamerule rule [pvp]",
                list("pvp").equals(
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
        check("tab.particle name [flame]",
                list("flame").equals(CommandRegistry.tabComplete(allowed, "/particle fla", null)),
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
        try {
          try {
            final Path pack = fnRoot.resolve("pack");
            writeText(pack.resolve("data/r19test/function/hello.mcfunction"),
                    "say r19test-hello\nsetblock 15 100 12 stone\n");
            writeText(pack.resolve("data/r19test/function/returner.mcfunction"),
                    "say r19test-before-return\nreturn 7\nsay r19test-after-return\n");
            writeText(pack.resolve("data/r19test/function/nested.mcfunction"),
                    "say r19test-nested-outer\nfunction r19test:hello\nsay r19test-nested-after\n");
            writeText(pack.resolve("data/r19test/function/failer.mcfunction"), "return fail\n");
            writeText(pack.resolve("data/r19test/function/chainer.mcfunction"),
                    "return run function r19test:returner\n");
            writeText(pack.resolve("data/r19test/function/cond_ok.mcfunction"), "return 0\n");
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
            expectContains(allowed, "execute.if items components unsupported",
                    "/execute if items entity Nobody weapon.mainhand minecraft:stone[count=1]"
                            + " run tps",
                    "item predicate components/count are not supported");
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
            expectContains(allowed, "function.macro rejected explicitly",
                    "/function r19test:macro", "macro arguments are not supported");
            expectContains(allowed, "function.args rejected explicitly",
                    "/function r19test:hello extra", "Function arguments are not supported");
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
                    "Invalid coordinates: expected integer x y z.");
            expectContains(allowed, "loot.spawn no world explicit",
                    "/loot spawn 0 0 0 r19test:test", "No world is available.");
            expectContains(allowed, "loot.insert no world explicit",
                    "/loot insert 0 0 0 r19test:test", "No world is available.");
            expectContains(allowed, "loot.insert invalid coords explicit",
                    "/loot insert x 0 0 r19test:test",
                    "Invalid coordinates: expected integer x y z.");
            expectContains(allowed, "loot.insert unknown table explicit",
                    "/loot insert 0 0 0 r19test:nope", "Unknown loot table: r19test:nope");
            expectContains(allowed, "loot.insert usage", "/loot insert 0 0 0", "Usage: /loot");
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
        check("attribute vanilla formula: (20+5+20*0.5)*(1+0.2) = 42.0",
                AttributeInstanceImpl.computeValue(20.0, mods) == 42.0,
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
        check("tab.locate structure ids (13 supported, namespaced)",
                locStructures.size() == 13
                        && locStructures.contains("minecraft:village_plains")
                        && locStructures.contains("minecraft:desert_pyramid")
                        && locStructures.contains("minecraft:ocean_monument")
                        && locStructures.contains("minecraft:buried_treasure"),
                String.valueOf(locStructures));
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
        expectContains(allowed, "fillbiome.replace filter unsupported explicit",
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
        final Path storageTmp;
        try {
            storageTmp = Files.createTempDirectory("mcchajian-data-selftest");
        } catch (final java.io.IOException ex) {
            throw new IllegalStateException("cannot create data selftest temp dir", ex);
        }
        final String oldStorageDir = System.getProperty("mcchajian.storage.dir");
        System.setProperty("mcchajian.storage.dir", storageTmp.toString());
        CommandStorage.resetForTest();
        try {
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
            expectContains(allowed, "data.storage string source explicit unsupported",
                    "/data modify storage probe:test a set string abc",
                    "The 'string' source of /data modify is not implemented");
            expectContains(allowed, "data.storage modify set scalar",
                    "/data modify storage probe:test a set value 5",
                    "Modified storage probe:test");
            expectContains(allowed, "data.storage a=5",
                    "/data get storage probe:test a",
                    "Storage probe:test has the following contents: 5");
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
        } finally {
            if (oldStorageDir == null) {
                System.clearProperty("mcchajian.storage.dir");
            } else {
                System.setProperty("mcchajian.storage.dir", oldStorageDir);
            }
            CommandStorage.resetForTest();
            try (java.util.stream.Stream<Path> walk = Files.walk(storageTmp)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (final java.io.IOException ignored) {
                        // 清理尽力而为
                    }
                });
            } catch (final java.io.IOException ignored) {
                // 同上
            }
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

        // ---------------- 13l 结构放置：/place（template + jigsaw + structure 真实；feature 明确未实现） ----------------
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
        expectContains(allowed, "place.feature not implemented",
                "/place feature minecraft:oak", "Feature placement is not implemented");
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

    /** 自测辅助：写一个 UTF-8 文本文件（自动建父目录）。 */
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
