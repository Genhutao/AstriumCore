package org.bukkit.command;

/**
 * task-124：命令执行器接口（手写真实实现，替代 codegen 生成壳）。
 *
 * <p>Bukkit 契约：{@link PluginCommand} 把执行委托给它持有的 {@code CommandExecutor}；
 * 插件通常让 {@code JavaPlugin} 自己（{@code Plugin} 已继承 {@code TabExecutor}）
 * 或任意独立对象实现本接口。
 *
 * <p>返回值语义（与 Bukkit 一致）：{@code true} = 命令已被识别/处理；
 * {@code false} = 用法错误，由调用方展示 usage。
 */
public interface CommandExecutor {

    /**
     * 执行一条命令。
     *
     * @param sender  命令发送者
     * @param command 被执行的命令对象
     * @param label   实际输入的命令标签（可能是别名，已小写）
     * @param args    参数（不含命令标签本身；可能为空数组）
     * @return true = 已处理；false = 用法错误
     */
    boolean onCommand(CommandSender sender, Command command, String label, String[] args);
}
