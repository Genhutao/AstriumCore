package org.bukkit.command;

import java.util.List;
import java.util.Map;

import org.bukkit.Location;

/**
 * task-124：命令表接口（手写真实实现，替代 codegen 生成壳）。
 *
 * <p>签名对齐 Paper 1.21 {@code org.bukkit.command.CommandMap}（{@code javap} 校验），
 * 仅增不改；唯一实现是 {@link SimpleCommandMap}。
 */
public interface CommandMap {

    /**
     * 用同一个 fallback 前缀批量注册命令。
     *
     * @param fallbackPrefix 归属前缀（通常是插件名）
     * @param commands 命令列表
     */
    void registerAll(String fallbackPrefix, List<Command> commands);

    /**
     * 注册命令（以命令自身的 name 作为主标签）。
     *
     * @param fallbackPrefix 归属前缀（冲突时用作 {@code prefix:label} 键）
     * @param command 命令
     * @return true = 主标签（裸名）注册成功
     */
    boolean register(String fallbackPrefix, Command command);

    /**
     * 注册命令（显式 label）。
     *
     * @param label 主标签
     * @param fallbackPrefix 归属前缀
     * @param command 命令
     * @return true = 主标签（裸名）注册成功
     */
    boolean register(String label, String fallbackPrefix, Command command);

    /**
     * 分发一条命令（可带前导 {@code /}）。
     *
     * @param sender 发送者
     * @param commandLine 原始命令行，例如 {@code "/demo-gradle a b"}
     * @return true = 命令已处理（含权限拒绝——Bukkit 语义）；false = 未知命令或用法错误
     * @throws CommandException 命令执行抛异常（未实现 UOE 原样上抛，见实现注释）
     */
    boolean dispatch(CommandSender sender, String commandLine) throws CommandException;

    /** 清空全部命令（主标签 + 前缀键）。 */
    void clearCommands();

    /** 按名字查找命令（大小写不敏感；支持 {@code prefix:label}）。 */
    Command getCommand(String name);

    /**
     * Tab 补全整条命令行。
     *
     * <p>Bukkit 语义：命令名阶段返回匹配的命令名（含别名，去重排序）；参数阶段
     * 委托命令自己的补全器。未知命令 = <b>null</b>（无法补全）；已知命令没有建议
     * = <b>空列表</b>（两者语义不同，调用方需区分）。
     *
     * @param sender 发送者
     * @param cmdLine 命令行（可带前导 {@code /}）
     * @return 候选列表；未知命令为 {@code null}
     */
    List<String> tabComplete(CommandSender sender, String cmdLine) throws IllegalArgumentException;

    /** 带位置的 Tab 补全（语义同上；{@code location} 透传给命令的补全器）。 */
    List<String> tabComplete(CommandSender sender, String cmdLine, Location location)
            throws IllegalArgumentException;

    /** 已注册的全部命令（去重，只读）。 */
    Map<String, Command> getKnownCommands();
}
