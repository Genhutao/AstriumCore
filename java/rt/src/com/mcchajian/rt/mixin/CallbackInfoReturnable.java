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

    // 第 77 轮：与真实 Sponge CallbackInfoReturnable 对齐的类型化 getter。target-merged 直接
    // 复制会把 handler 的 Sponge CIR 参数改写为自研 CIR，handler 若调用 getReturnValueZ/I/...，
    // 改指后必须在这里存在同名方法，否则目标类链接/运行期 NoSuchMethodError。
    public boolean getReturnValueZ() {
        final Object v = returnValue;
        return v instanceof Boolean ? ((Boolean) v).booleanValue() : false;
    }

    public byte getReturnValueB() {
        final Object v = returnValue;
        return v instanceof Number ? ((Number) v).byteValue() : 0;
    }

    public char getReturnValueC() {
        final Object v = returnValue;
        if (v instanceof Character) {
            return ((Character) v).charValue();
        }
        return v instanceof Number ? (char) ((Number) v).intValue() : (char) 0;
    }

    public short getReturnValueS() {
        final Object v = returnValue;
        return v instanceof Number ? ((Number) v).shortValue() : 0;
    }

    public int getReturnValueI() {
        final Object v = returnValue;
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    public long getReturnValueJ() {
        final Object v = returnValue;
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    public float getReturnValueF() {
        final Object v = returnValue;
        return v instanceof Number ? ((Number) v).floatValue() : 0.0F;
    }

    public double getReturnValueD() {
        final Object v = returnValue;
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0D;
    }

    /** handler 是否调用过 {@link #setReturnValue}（或 RETURN 注入点初始化）。 */
    public boolean isReturned() {
        return returned;
    }
}
