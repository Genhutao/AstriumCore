package com.mcchajian.rt;

/**
 * Shared sidecar layout constants, generated from {@code layout/sidecar_layout.json}
 * by {@code tools/layout/gen_layout.py}. Do not edit by hand.
 */
public final class Layout {
    private Layout() {
    }

    public static final int ENTITY_POOL_CAPACITY = 4096;
    public static final int ENTITY_POOL_SLOT_BYTES = 48;

    public static final long COMBAT_ABI = 2L;
    public static final int COMBAT_CAPACITY = 4096;
    public static final int COMBAT_SIDECAR_OFFSET = 196608;
    public static final int COMBAT_HEADER_BYTES = 128;
    public static final int COMBAT_SLOT_STRIDE = 80;
    public static final long COMBAT_EXT_ABI = 1L;
    public static final int COMBAT_EXT_SIDECAR_OFFSET = 524416;

    public static final long ITEMDROP_ABI = 4L;
    public static final int ITEMDROP_CAPACITY = 4096;
    public static final int ITEMDROP_HEADER_BYTES = 128;
    public static final int ITEMDROP_CORE_STRIDE = 48;
    public static final int ITEMDROP_EXTRA_STRIDE = 64;
    public static final int ITEMDROP_NBT_STRIDE = 4096;
    public static final int ITEMDROP_ACTIVE_WORDS = 64;
}
