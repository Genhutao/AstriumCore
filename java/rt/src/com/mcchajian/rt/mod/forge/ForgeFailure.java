package com.mcchajian.rt.mod.forge;

/**
 * Forge/NeoForge 运行时接线失败（携带"缺什么/失败在哪一步"的人话原因）。
 *
 * <p>{@code ModLoader.describe(Throwable)} 会识别本类并原样输出 message，不再往下剥根因，
 * 因此 message 必须自解释。设计原则与 {@code ModException} 一致：不静默、不伪造。</p>
 */
public final class ForgeFailure extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ForgeFailure(final String message) {
        super(message);
    }

    public ForgeFailure(final String message, final Throwable cause) {
        super(message, cause);
    }
}
