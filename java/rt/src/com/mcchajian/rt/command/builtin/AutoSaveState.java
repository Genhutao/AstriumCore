package com.mcchajian.rt.command.builtin;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 自动保存开关的进程内真实状态（{@code /save-on} / {@code /save-off} 共用）。
 *
 * <p><b>诚实边界</b>：本运行时没有周期自动保存调度器（全仓无 autosave 调度；
 * {@code McWorld.isAutoSave/setAutoSave} 为明确 UOE），因此该开关目前只记录
 * "自动保存期望状态"，不会自行触发落盘。{@code /save-all} 仍走
 * {@code NativeBridge.worldSave()} 真实写回脏区块。调用方必须在文案里说明这一点，
 * 不得伪称"已启用后台自动保存"。
 */
public final class AutoSaveState {

    private static final AtomicBoolean ENABLED = new AtomicBoolean(true);

    private AutoSaveState() {
    }

    /** 当前记录的自动保存开关（默认 on，与 vanilla 默认一致）。 */
    public static boolean isEnabled() {
        return ENABLED.get();
    }

    /**
     * 设置开关。
     *
     * @return 设置前的旧值
     */
    public static boolean setEnabled(final boolean enabled) {
        return ENABLED.getAndSet(enabled);
    }
}
