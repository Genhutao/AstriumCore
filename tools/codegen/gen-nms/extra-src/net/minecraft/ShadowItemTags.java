package net.minecraft;

/**
 * 第 138 轮（round 100）：ItemStack.is(TagKey) 的 shadow 侧入口。
 *
 * <p>由 curated java_native 规则内联为 {@code return ShadowItemTags.isStack(this, arg0);}。
 * 注意：真实 intermediary 树在加载期会被 {@code RealShadowSemantics.rewriteItemStack}
 * 把 {@code ItemStack#is(TagKey)}（method_31573）改写到 {@code RealShadowRuntime.itemStackIsTag}
 * （同样查真实 item tag 表），因此本类是**非真实树/回退**入口；真实树不走这里。
 * 经 {@code RealShadowRuntime.shadowItemStackInTag(stack, tag)} 以种子 Item 对象的
 * identity 映射得物品 id，再查真实 vanilla item tag 表（JNI itemTagContains → C++
 * item_tags_data：198 tag + 22 个 ItemTags 字段名别名）。任何异常/未映射态/非 item
 * TagKey 返回 false（不伪造成员关系）。
 */
public final class ShadowItemTags {
    private ShadowItemTags() {
    }

    public static boolean isStack(final class_1799 stack, final class_6862 tag) {
        if (stack == null || tag == null) {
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
            final java.lang.reflect.Method m = rt.getMethod("shadowItemStackInTag",
                    Object.class, Object.class);
            final Object r = m.invoke(null, stack, tag);
            return Boolean.TRUE.equals(r);
        } catch (final Throwable t) {
            return false;
        }
    }
}
