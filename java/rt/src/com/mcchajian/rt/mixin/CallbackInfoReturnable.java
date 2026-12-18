package com.mcchajian.rt.mixin;

/**
 * 第 58 轮：{@code @Inject} 的返回值改写回调（对应 Sponge Mixin
 * {@code CallbackInfoReturnable}）。自研 handler（{@code com.mcchajian.rt.mixin.annotation.*}）
 * 可直接使用本类；真实 Sponge 注解 handler 使用
 * {@code org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable}，由
 * {@link MixinDispatch} 在调用时就地适配并回写返回值。
 *
 * <p>语义：在 {@code HEAD} 注入点，handler 调用 {@code setReturnValue(v)} 后目标方法立即以
 * {@code v} 返回（不执行方法体）；未设置时照常执行方法体。在 {@code RETURN}/{@code TAIL}
 * 注入点，CIR 以当前返回值初始化，handler 可读取 {@code getReturnValue()} 并调用
 * {@code setReturnValue(v)} 改写最终返回值。{@code cancel()} 在未设置返回值时按
 * {@code cancellable=true} 走默认值返回（HEAD）。</p>
 */
public final class CallbackInfoReturnable extends CallbackInfo {

    private Object returnValue;
    private boolean returned;

    public CallbackInfoReturnable(final Object target, final String methodName,
                                  final String methodDesc) {
        super(target, methodName, methodDesc);
    }

    /** 设置返回值（任意引用/装箱类型）；同时标记已返回。 */
    public void setReturnValue(final Object value) {
        this.returnValue = value;
        this.returned = true;
    }

    public void setReturnValue(final boolean value) {
        setReturnValue(Boolean.valueOf(value));
    }

    public void setReturnValue(final byte value) {
        setReturnValue(Byte.valueOf(value));
    }

    public void setReturnValue(final char value) {
        setReturnValue(Character.valueOf(value));
    }

    public void setReturnValue(final short value) {
        setReturnValue(Short.valueOf(value));
    }

    public void setReturnValue(final int value) {
        setReturnValue(Integer.valueOf(value));
    }

    public void setReturnValue(final long value) {
        setReturnValue(Long.valueOf(value));
    }

    public void setReturnValue(final float value) {
        setReturnValue(Float.valueOf(value));
    }

    public void setReturnValue(final double value) {
        setReturnValue(Double.valueOf(value));
    }

    /** 当前返回值（未设置时为 null）；引用类型直接返回，基本类型返回装箱值。 */
    public Object getReturnValue() {
        return returnValue;
    }

    /** handler 是否调用过 {@link #setReturnValue}（或 RETURN 注入点初始化）。 */
    public boolean isReturned() {
        return returned;
    }
}
