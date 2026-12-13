package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.command.CommandSender;

/**
 * P1-13：内置（vanilla / Bukkit）命令的<b>执行器</b>接口。
 *
 * <p>与补全层（{@link com.mcchajian.rt.command.BuiltinCommands}）的分工：
 * 补全层只回答"服务器知道这个命令名/参数"；本接口回答"命令怎么真的执行"。
 * 两者共用同一份真实权限表（{@code minecraft.command.*} / {@code bukkit.command.*}，
 * 168 条权限 → 86 个命令名），因此补全出现过的命令一定有注册项，不会执行时报
 * Unknown command（没有执行器的命令由 {@link UnimplementedCommand} 明确报错）。
 *
 * <p><b>约定</b>：
 * <ul>
 *   <li>{@link #permission()} 是命令权限名（vanilla 用 {@code minecraft.command.<cmd>}，
 *       Bukkit 专属命令用 {@code bukkit.command.<cmd>}），由
 *       {@link BuiltinCommandAdapter} 统一检查；</li>
 *   <li>{@link #execute} 返回 {@code true}=已处理（含权限拒绝，语义同 Bukkit
 *       {@code Command#execute}），{@code false}=参数/用法错误（已发送 usage）；</li>
 *   <li>{@link #tabComplete} 的 {@code args} 与 Bukkit 约定一致：最后一个元素是正在
 *       补全的前缀；返回<b>当前位置</b>的全部候选（前缀过滤由调用方统一做）。</li>
 * </ul>
 *
 * <p>手写真实实现（命令执行子系统 P1-13）。
 */
public interface BuiltinCommand {

    /** 命令名（小写，不带 {@code /}）。 */
    String name();

    /** 命令权限名（例如 {@code minecraft.command.gamemode}）。 */
    String permission();

    /** 别名（小写；可为空列表）。 */
    List<String> aliases();

    /**
     * 执行命令。
     *
     * @param sender 发送者（控制台 / 玩家）
     * @param label 实际输入的标签（可能是别名，保留原始大小写）
     * @param args 已切分的参数（不含标签；可能是空数组）
     * @return {@code true}=已处理；{@code false}=用法/参数错误
     */
    boolean execute(CommandSender sender, String label, String[] args);

    /**
     * Tab 补全当前参数位。
     *
     * @param sender 发送者（决定可见的目标/权限视角）
     * @param args 已输入参数（至少 1 个；最后一个元素是正在补全的前缀）
     * @return 当前参数位的候选（不可变；可能为空）
     */
    default List<String> tabComplete(CommandSender sender, String[] args) {
        return List.of();
    }

    /** 用法串（{@code /gamemode <mode> [player]}；不含 "Usage: " 前缀）。 */
    default String usage() {
        return "/" + name();
    }

    /** 一句话描述（{@code /help <command>} 用；可为空串）。 */
    default String description() {
        return "";
    }
}
