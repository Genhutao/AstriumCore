package com.mcchajian.rt.mod;

/**
 * 模组加载器内部错误（携带"缺什么/哪一步失败"的人话原因）。
 *
 * <p>设计原则与 {@code PluginException} 一致：加载/解析失败绝不静默跳过。本异常在
 * {@link ModLoader} 的逐 mod 边界被捕获，转成 {@code [mod] FAILED ...} 并继续处理其余模组。</p>
 */
final class ModException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    ModException(final String message) {
        super(message);
    }

    ModException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
