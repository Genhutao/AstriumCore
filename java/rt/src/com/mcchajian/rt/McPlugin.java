package com.mcchajian.rt;

/**
 * P0 插件接口（冻结契约，见 docs/contracts/bridge-abi-v1.md §5）。
 *
 * <p>宿主每 tick 通过 {@link Bootstrap#onTick(long)} 回调 {@link #onTick(long)}。
 */
public interface McPlugin {

    /** 每个 tick 调用一次。tick 为宿主传入的 1-based tick 序号（宿主约定）。 */
    void onTick(long tick);

    /** 插件名字，供启动日志使用。 */
    String name();
}
