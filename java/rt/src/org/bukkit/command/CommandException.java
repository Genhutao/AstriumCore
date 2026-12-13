package org.bukkit.command;

/**
 * task-124：命令执行期异常（手写真实实现，替代 codegen 生成壳）。
 *
 * <p>Bukkit 契约：{@link SimpleCommandMap#dispatch(CommandSender, String)} 在命令执行
 * 抛异常时包装成本异常上抛（{@link UnsupportedOperationException} 例外，见 dispatch
 * 的注释：未实现必须原样可见）。插件也可自行抛出本异常表示命令执行失败。
 */
public class CommandException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public CommandException() {
        super();
    }

    public CommandException(final String message) {
        super(message);
    }

    public CommandException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
