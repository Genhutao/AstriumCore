package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.bukkit.World;
import org.bukkit.command.CommandSender;

/**
 * {@code /gamerule [rule] [value]} —— 读取或修改世界游戏规则。
 *
 * <p><b>查询（所有规则）</b>：<b>真实数据源</b> —— 运行期覆盖（仅已实现写规则）→
 * {@code level.dat} 的 {@code game_rules}（{@link World#getGameRuleValue(String)}，
 * 含 1.21.11 重命名别名）；未知规则明确报 {@code Unknown game rule}。
 *
 * <p><b>写入（仅真实行为生效的规则）</b>：
 * <ul>
 *   <li>{@code advance_time} / {@code doDaylightCycle}：写入宿主 {@code mc_worldtime}
 *       状态机（{@link World#setGameRuleValue}，真实推进/停止昼夜，停服时由宿主写回
 *       level.dat）；</li>
 *   <li>{@code doWeatherCycle}：写入宿主 {@code mc_worldtime} 状态机的天气周期门控，
 *       真实冻结/恢复雨、雷、晴倒计时与自然切换（{@link World#setGameRuleValue}）；
 *       运行期生效，不写 level.dat（重启恢复存档/默认 true —— 诚实边界）；</li>
 *   <li>{@code doMobSpawning}：写入宿主 {@code mc_mobs} 自然刷怪门控，{@code false} 时
 *       {@code mc_mobs_tick} 不进入自然刷怪分支、{@code true} 恢复（不影响 {@code /summon}
 *       与已有 mob 的 AI/近战）；运行期生效，不写 level.dat（诚实边界）；</li>
 *   <li>{@code doMobLoot}：写入宿主 {@code mc_mobs} 击杀掉落门控，{@code false} 时玩家
 *       击杀 mob 不生成掉落物、{@code true} 恢复（击杀/伤害/移除/击退不变）；运行期生效，
 *       不写 level.dat（诚实边界）；</li>
 *   <li>{@code doFireTick}：写入宿主 {@code worldplay} 火方块刻门控，{@code false} 时
 *       已排程/新排程的火方块刻均不执行（火不老化/不蔓延/不烧尽，已有火保留），
 *       {@code true} 恢复；水/重力/随机刻不受影响；运行期生效，不写 level.dat；</li>
 *   <li>{@code randomTickSpeed}：写入宿主 {@code worldplay} 随机刻采样数（整数
 *       0..4096，默认 3）；{@code 0} 完全停随机刻（草蔓延/树叶腐烂/作物/树苗等），
 *       {@code N>0} 每段每 tick 采样 N 次；水/重力/火方块刻不受影响；运行期生效，
 *       不写 level.dat；</li>
 *   <li>{@code pvp}：写入宿主 combat 玩家互攻门控，{@code false} 时玩家→玩家
 *       {@code Use Entity ATTACK} 被拒绝（不扣血/无伤害事件/无击退/无音效/无死亡），
 *       {@code true} 恢复；mob→玩家、{@code /damage} 与环境伤害不受影响；运行期生效，
 *       不写 level.dat；</li>
 *   <li>{@code doTileDrops}（1.21.11 别名 {@code block_drops}）：写入宿主玩家破坏方块
 *       掉落门控，{@code false} 时生存玩家破坏方块仍正常破坏/掉耐久，但方块本体
 *       （战利品表/默认掉落）不生成掉落物；容器内容物走独立路径仍照常掉落（与 vanilla
 *       “containers still drop their contents, but not themselves”一致）；{@code true}
 *       恢复。运行期生效，不写 level.dat；/setblock destroy、/fill destroy 等命令/环境
 *       破坏路径不由此门控（诚实边界）；</li>
 *   <li>{@code keepInventory}（1.21.11 别名 {@code keep_inventory}）：写入 Java 玩家死亡
 *       处理运行期标志；{@code false}（默认）时玩家死亡把背包各非空堆叠在死亡位置以真实
 *       掉落物实体掉落、清空背包、XP 归零；{@code true} 时背包与 XP 全部保留；两种模式均
 *       清除药水效果；重生由既有流程重置生命/饥饿/位置。运行期生效，不写 level.dat；
 *       不派发 PlayerDeathEvent、XP 不生成经验球（诚实边界，详见 PlayerDeathHandler）；</li>
 *   <li>{@code doImmediateRespawn}（1.21.11 别名 {@code immediate_respawn}）：写入 Java 玩家
 *       死亡处理运行期标志；{@code false}（默认）时死亡后等客户端点重生/发 0x0B；{@code true}
 *       时在死亡处理（掉落/清背包/清 XP/清效果）完成后由连接线程自动发送重生帧
 *       （0x50 → 0x46 → 0x66 → 0x65 → 0x3E；0x42 死亡事件先写出），无需客户端 0x0B，
 *       客户端收到 0x50 即关闭死亡屏；与 keepInventory 独立组合。round 145 起关停写回
 *       level.dat 的 {@code minecraft:immediate_respawn}，重启恢复；纯 JVM/无存档默认 false；</li>
 *   <li>{@code max_block_modifications} / {@code commandModificationBlockLimit}：
 *       写入 {@code McWorld} 的运行期覆盖并镜像 native，{@code /fill} 立即按新上限校验
 *       （整数 ≥ 1）；round 146 起关停写回 level.dat 的
 *       {@code minecraft:max_block_modifications}，重启后由存档值恢复；</li>
 *   <li>其余已知规则：本运行时没有对应行为落地（如 keepInventory 无死亡掉落模型、
 *       pvp 无战斗开关），<b>写入</b>保持明确的
 *       {@code No live executor for game rule <rule>}，不伪造成功。</li>
 * </ul>
 *
 * <p>权限：{@code minecraft.command.gamerule}（默认 OP）。
 */
public final class GameRuleCommand implements BuiltinCommand {

    private static final String ADVANCE_TIME = "minecraft:advance_time";
    private static final String MAX_BLOCK_MODIFICATIONS = "max_block_modifications";
    private static final String COMMAND_MODIFICATION_LIMIT = "commandModificationBlockLimit";

    @Override public String name() { return "gamerule"; }
    @Override public String permission() { return "minecraft.command.gamerule"; }
    @Override public List<String> aliases() { return List.of(); }
    @Override public String usage() { return "/gamerule <rule> [value]"; }
    @Override public String description() { return "读取或修改世界游戏规则（仅写入有真实行为的规则）"; }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1 || args.length > 2) {
            return CommandSupport.usage(sender, this);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final String rule = args[0];
        final String normalized = normalize(rule);
        if (args.length == 1) {
            return query(sender, world, rule, normalized);
        }
        return set(sender, world, rule, normalized, args[1]);
    }

    private static boolean query(final CommandSender sender, final World world,
                                 final String rule, final String normalized) {
        if (isAdvanceTime(normalized) || isBlockLimit(normalized) || isWeatherCycle(normalized)
                || isMobSpawning(normalized) || isMobLoot(normalized)
                || isFireTick(normalized) || isRandomTickSpeed(normalized)
                || isPvp(normalized) || isTileDrops(normalized)
                || isKeepInventory(normalized) || isImmediateRespawn(normalized)) {
            try {
                final String value = world.getGameRuleValue(rule);
                if (value == null) {
                    return CommandSupport.error(sender, "Unknown game rule: " + rule);
                }
                CommandSupport.send(sender, "Gamerule " + rule + " is currently set to: " + value);
                return true;
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
        }
        final boolean known;
        try {
            known = world.isGameRule(rule);
        } catch (UnsupportedOperationException ex) {
            return CommandSupport.error(sender, "Game rule data source unavailable: "
                    + ex.getMessage());
        }
        if (!known) {
            return CommandSupport.error(sender, "Unknown game rule: " + rule);
        }
        final String value;
        try {
            value = world.getGameRuleValue(rule);
        } catch (UnsupportedOperationException ex) {
            return CommandSupport.error(sender, "Game rule data source unavailable: "
                    + ex.getMessage());
        }
        if (value == null) {
            return CommandSupport.error(sender, "Unknown game rule: " + rule);
        }
        CommandSupport.send(sender, "Gamerule " + rule + " is currently set to: " + value);
        return true;
    }

    private static boolean set(final CommandSender sender, final World world, final String rule,
                               final String normalized, final String value) {
        if (isAdvanceTime(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isWeatherCycle(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isMobSpawning(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isMobLoot(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isFireTick(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isRandomTickSpeed(normalized)) {
            final int parsed;
            try {
                parsed = Integer.parseInt(value);
            } catch (NumberFormatException ex) {
                return CommandSupport.error(sender, "Invalid value for gamerule " + rule + ": "
                        + value + " (expected an integer between 0 and 4096)");
            }
            if (parsed < 0 || parsed > 4096) {
                return CommandSupport.error(sender, "Invalid value for gamerule " + rule + ": "
                        + value + " (expected an integer between 0 and 4096)");
            }
            try {
                if (!world.setGameRuleValue(rule, Integer.toString(parsed))) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + parsed);
            return true;
        }
        if (isPvp(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isTileDrops(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isKeepInventory(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isImmediateRespawn(normalized)) {
            if (!"true".equals(value) && !"false".equals(value)) {
                return CommandSupport.error(sender, "Expected true or false");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        if (isBlockLimit(normalized)) {
            final int parsed;
            try {
                parsed = Integer.parseInt(value);
            } catch (NumberFormatException ex) {
                return CommandSupport.error(sender, "Invalid value for gamerule " + rule + ": "
                        + value + " (expected an integer >= 1)");
            }
            if (parsed < 1) {
                return CommandSupport.error(sender, "Invalid value for gamerule " + rule + ": "
                        + value + " (expected an integer >= 1)");
            }
            try {
                if (!world.setGameRuleValue(rule, value)) {
                    return CommandSupport.error(sender, "Gamerule " + rule + " could not be changed");
                }
            } catch (UnsupportedOperationException ex) {
                return CommandSupport.error(sender, "No live executor for game rule " + rule
                        + " (" + ex.getMessage() + ")");
            }
            CommandSupport.send(sender, "Gamerule " + rule + " is now set to: " + value);
            return true;
        }
        // 写操作：只对上面有真实行为的规则生效；其余（含 level.dat 可读规则）明确报无执行器。
        boolean known = true;
        try {
            known = world.isGameRule(rule);
        } catch (UnsupportedOperationException ignored) {
            // 查询数据源缺失也不影响"写入无真实行为"的明确报错
        }
        if (!known) {
            return CommandSupport.error(sender, "Unknown game rule: " + rule);
        }
        return CommandSupport.error(sender, "No live executor for game rule " + rule
                + " (readable from level.dat, but this runtime has no live behavior to change it; "
                + "not faking success)");
    }

    private static String normalize(final String rule) {
        String lower = (rule == null) ? "" : rule.toLowerCase(Locale.ENGLISH);
        if (lower.startsWith("minecraft:")) {
            lower = lower.substring("minecraft:".length());
        }
        return lower;
    }

    private static boolean isAdvanceTime(final String normalized) {
        return "advance_time".equals(normalized) || "dodaylightcycle".equals(normalized);
    }

    private static boolean isWeatherCycle(final String normalized) {
        return "doweathercycle".equals(normalized) || "minecraft:doweathercycle".equals(normalized);
    }

    private static boolean isMobSpawning(final String normalized) {
        return "domobspawning".equals(normalized) || "minecraft:domobspawning".equals(normalized);
    }

    private static boolean isMobLoot(final String normalized) {
        return "domobloot".equals(normalized) || "minecraft:domobloot".equals(normalized);
    }

    private static boolean isFireTick(final String normalized) {
        return "dofiretick".equals(normalized) || "minecraft:dofiretick".equals(normalized);
    }

    private static boolean isRandomTickSpeed(final String normalized) {
        return "randomtickspeed".equals(normalized)
                || "minecraft:randomtickspeed".equals(normalized);
    }

    private static boolean isPvp(final String normalized) {
        return "pvp".equals(normalized) || "minecraft:pvp".equals(normalized);
    }

    private static boolean isTileDrops(final String normalized) {
        return "dotiledrops".equals(normalized) || "minecraft:dotiledrops".equals(normalized)
                || "block_drops".equals(normalized) || "minecraft:block_drops".equals(normalized);
    }

    private static boolean isKeepInventory(final String normalized) {
        return "keepinventory".equals(normalized) || "minecraft:keepinventory".equals(normalized)
                || "keep_inventory".equals(normalized)
                || "minecraft:keep_inventory".equals(normalized);
    }

    private static boolean isImmediateRespawn(final String normalized) {
        return "doimmediaterespawn".equals(normalized)
                || "minecraft:doimmediaterespawn".equals(normalized)
                || "immediate_respawn".equals(normalized)
                || "minecraft:immediate_respawn".equals(normalized)
                || "immediaterespawn".equals(normalized)
                || "minecraft:immediaterespawn".equals(normalized);
    }

    private static boolean isBlockLimit(final String normalized) {
        return "max_block_modifications".equals(normalized)
                || "commandmodificationblocklimit".equals(normalized);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            final Set<String> names = new LinkedHashSet<>();
            names.add("advance_time");
            names.add(ADVANCE_TIME);
            names.add("doDaylightCycle");
            names.add("doWeatherCycle");
            names.add("doFireTick");
            names.add("doMobLoot");
            names.add("doMobSpawning");
            names.add("randomTickSpeed");
            names.add("pvp");
            names.add("doTileDrops");
            names.add("block_drops");
            names.add("keepInventory");
            names.add("keep_inventory");
            names.add("doImmediateRespawn");
            names.add("immediate_respawn");
            names.add(MAX_BLOCK_MODIFICATIONS);
            names.add(COMMAND_MODIFICATION_LIMIT);
            final World world = CommandSupport.world(sender);
            if (world != null) {
                try {
                    final String[] known = world.getGameRules();
                    if (known != null) {
                        for (final String name : known) {
                            if (name != null && !name.isEmpty()) {
                                names.add(name);
                            }
                        }
                    }
                } catch (RuntimeException ignored) {
                    // 无 level.dat（纯 JVM）：仍给出已实现规则候选
                }
            }
            final List<String> out = new ArrayList<>(names);
            out.sort(String::compareTo);
            return out;
        }
        if (args.length == 2) {
            final String normalized = normalize(args[0]);
            if (isAdvanceTime(normalized) || isWeatherCycle(normalized)
                    || isMobSpawning(normalized) || isMobLoot(normalized)
                    || isFireTick(normalized) || isPvp(normalized)
                    || isTileDrops(normalized) || isKeepInventory(normalized)
                    || isImmediateRespawn(normalized)) {
                return List.of("true", "false");
            }
        }
        return List.of();
    }
}
