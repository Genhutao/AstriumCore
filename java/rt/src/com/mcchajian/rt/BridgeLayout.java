package com.mcchajian.rt;

/**
 * 桥内存布局常量（字节偏移，全部固定，见 docs/contracts/bridge-abi-v1.md §1/§2
 * 与 native/include/mcchajian/bridge/abi.h）。
 *
 * <p>头部 128B 全 uint64；命令记录 32B = op(8) a(8) b(8) seq(8)。
 */
final class BridgeLayout {

    private BridgeLayout() {
    }

    // ---- 头部字段偏移（字节）----
    static final long ABI_VERSION       = 0L;
    static final long TOTAL_BYTES       = 8L;
    static final long TICK_INDEX        = 16L;
    static final long EVENTS_PUSHED     = 24L;
    static final long COMMANDS_PUSHED   = 32L;
    static final long COMMANDS_CONSUMED = 40L;
    static final long EVENT_CAPACITY    = 48L;
    static final long EVENT_OFFSET      = 56L;
    static final long RING_CAPACITY     = 64L;
    static final long RING_OFFSET       = 72L;
    static final long RING_RECORD_SIZE  = 80L;
    static final long HEARTBEAT_US      = 88L;

    // ---- 事件消费水位（复用 reserved 槽位，见 docs/contracts/events-v1.md §2）----
    /** reserved[1]（偏移 104）= events_consumed；Java 写（release 发布），初始化 0。 */
    static final long EVENTS_CONSUMED   = 104L;
    /** reserved[2]（偏移 112）= events_dropped；C++ 写（丢包累计）。 */
    static final long EVENTS_DROPPED    = 112L;

    // ---- 尺寸 / 版本 ----
    static final long HEADER_BYTES = 128L;
    static final long RECORD_BYTES = 32L;
    static final int  ABI_EXPECTED = 1;

    // ---- 记录内字段偏移（相对记录起点）----
    static final long REC_OP  = 0L;
    static final long REC_A   = 8L;
    static final long REC_B   = 16L;
    static final long REC_SEQ = 24L;

    // ---- 命令 op ----
    static final long CMD_LOG = 1L;
}
