package org.bukkit.command;

import java.util.List;

/**
 * task-124：Tab 补全器接口（手写真实实现，替代 codegen 生成壳）。
 *
 * <p>Bukkit 契约：{@link PluginCommand} 把补全委托给它持有的 {@link TabCompleter}；
 * 插件通常让 {@code JavaPlugin} 自己实现（{@code Plugin} 已继承 {@code TabExecutor}）。
 */
public interface TabCompleter {

    /**
     * 给出 Tab 补全候选。
     *
     * @param sender 命令发送者
     * @param command 被补全的命令对象
     * @param alias 实际输入的命令标签（可能是别名，已小写）
     * @param args 已输入参数（最后一个元素是正在补全的前缀）
     * @return 候选列表（可能为空；调用方按前缀过滤）
     */
    List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args);
}
