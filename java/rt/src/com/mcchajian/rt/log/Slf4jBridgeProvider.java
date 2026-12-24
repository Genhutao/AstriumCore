package com.mcchajian.rt.log;

import org.slf4j.ILoggerFactory;
import org.slf4j.IMarkerFactory;
import org.slf4j.helpers.BasicMarkerFactory;
import org.slf4j.helpers.NOPMDCAdapter;
import org.slf4j.spi.MDCAdapter;
import org.slf4j.spi.SLF4JServiceProvider;

/**
 * 第 132 轮：真实 SLF4J 2.x 运行时绑定（替代缺失 backend 的 NOP logger）。
 *
 * <p>重型模组（graveyard、roguelike、farmers-delight 等）通过
 * {@code LoggerFactory.getLogger(...)} 输出错误：此前 classpath 只有 slf4j-api、无 provider，
 * SLF4J 退化为 NOPLogger —— 模组在命令/事件内 {@code catch (Exception)} 后写日志的异常被
 * 静默吞掉，无法定位真实缺口。本 provider 经 {@code META-INF/services} 被发现，
 * 把 {@code error/warn/info}（以及设置 {@code MCCHAJIAN_SLF4J_DEBUG=1} 时的 debug/trace）
 * 格式化到宿主 stdout（即 host.log），不伪造日志内容、不改变模组行为。
 */
public final class Slf4jBridgeProvider implements SLF4JServiceProvider {

    /** 与 classpath 中 slf4j-api 2.0.x 兼容的请求版本。 */
    private static final String API_VERSION = "2.0.16";

    private final ILoggerFactory loggerFactory = new Slf4jBridgeFactory();
    private final IMarkerFactory markerFactory = new BasicMarkerFactory();
    private final MDCAdapter mdcAdapter = new NOPMDCAdapter();

    @Override
    public ILoggerFactory getLoggerFactory() {
        return loggerFactory;
    }

    @Override
    public IMarkerFactory getMarkerFactory() {
        return markerFactory;
    }

    @Override
    public MDCAdapter getMDCAdapter() {
        return mdcAdapter;
    }

    @Override
    public String getRequestedApiVersion() {
        return API_VERSION;
    }

    @Override
    public void initialize() {
        // 无状态初始化：输出目标始终是宿主 stdout/stderr（随宿主重定向进 host.log）。
    }
}
