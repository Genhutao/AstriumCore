package net.minecraft;

/**
 * 第 137 轮（round 99）：BlockStateBase#is(TagKey) 的 shadow 侧入口。
 *
 * <p>由 curated java_native 规则内联为 {@code return ShadowBlockTags.is(this, arg0);}。
 * 有效 stateId 的 BlockState 经 {@code RealShadowRuntime.shadowBlockStateInTag(stateId, tag)}
 * 查询真实 vanilla block tag 表（JNI blockTagContains → C++ block_tags_data）。任何异常/
 * 未解析态/非 block TagKey 返回 false（不伪造成员关系）。
 */
public final class ShadowBlockTags {
    private ShadowBlockTags() {
    }

    public static boolean is(final class_2688 state, final class_6862 tag) {
        if (state == null || tag == null || !(state instanceof class_2680)) {
            return false;
        }
        final int stateId = ((class_2680) state).shadowStateId();
        if (stateId < 0) {
            return false;
        }
        try {
            Class<?> rt;
            try {
                rt = Class.forName("com.mcchajian.rt.mixin.RealShadowRuntime", true,
                        Thread.currentThread().getContextClassLoader());
            } catch (final Throwable t) {
                rt = Class.forName("com.mcchajian.rt.mixin.RealShadowRuntime");
            }
            final java.lang.reflect.Method m = rt.getMethod("shadowBlockStateInTag",
                    int.class, Object.class);
            final Object r = m.invoke(null, Integer.valueOf(stateId), tag);
            return Boolean.TRUE.equals(r);
        } catch (final Throwable t) {
            return false;
        }
    }
}
