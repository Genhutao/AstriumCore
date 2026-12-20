package org.apache.logging.log4j.core;

/**
 * 第 100 轮：log4j-core 最小兼容面（宿主只有 log4j-api + slf4j，没有 log4j-core）。
 *
 * <p>部分 Fabric 模组（例如 ComputerCraft 的 ConfigSpec）在服务器启动/配置同步时直接引用
 * log4j-core 的 Filter/MarkerFilter/LoggerContext 来动态挂载 MarkerFilter。真实 MC 服务端
 * 自带 log4j-core；本精简宿主没打包该实现。这里只提供类型/枚举身份，使模组类能够验证并
 * 安全走"LoggerContext 不是 log4j-core 实现 → 跳过过滤器挂载"的分支，不伪造日志过滤行为。
 * 如果宿主 classpath 已经提供真实 log4j-core，本包不应被加入；当前宿主未包含。</p>
 */
public class Filter {
    /** 与 log4j-core Filter.Result 一致的枚举。 */
    public enum Result {
        ACCEPT,
        DENY,
        NEUTRAL
    }
}
