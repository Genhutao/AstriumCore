package org.apache.logging.log4j.core;

/**
 * 第 100 轮：log4j-core LoggerContext 类型占位（见 {@link Filter}）。
 *
 * <p>宿主 log4j-api 的 {@code LogManager.getContext(false)} 返回的是非 core 实现；模组用
 * {@code instanceof org.apache.logging.log4j.core.LoggerContext} 判断是否可以挂 JMX/Filter。
 * 该类型仅满足 instanceof/类型解析，不是真实 core LoggerContext，因此 is-instance 为 false，
 * 模组会跳过 core 专属过滤器挂载。</p>
 */
public class LoggerContext {
}
