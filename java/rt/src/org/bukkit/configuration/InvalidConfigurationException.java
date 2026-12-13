package org.bukkit.configuration;

/**
 * 配置文件内容非法（YAML 语法错误 / 根节点不是 map / 出现无法表示的类型）。
 *
 * <p>真实实现：与 Bukkit 一致，带 message 与 cause，解析失败时异常消息包含
 * SnakeYAML 给出的行号/列号，绝不静默返回空配置。
 */
public class InvalidConfigurationException extends Exception {

    private static final long serialVersionUID = 1L;

    public InvalidConfigurationException() {
        super();
    }

    public InvalidConfigurationException(final String message) {
        super(message);
    }

    public InvalidConfigurationException(final Throwable cause) {
        super(cause);
    }

    public InvalidConfigurationException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
