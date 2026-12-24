package com.mcchajian.rt.log;

import org.slf4j.ILoggerFactory;
import org.slf4j.Logger;

/** 第 132 轮：按名称创建 {@link Slf4jBridgeLogger}（每个模组 logger 独立命名）。 */
public final class Slf4jBridgeFactory implements ILoggerFactory {
    @Override
    public Logger getLogger(final String name) {
        return new Slf4jBridgeLogger(name == null ? "ROOT" : name);
    }
}
