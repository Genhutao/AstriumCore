package com.mcchajian.rt;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;

/**
 * 通过反射获取 {@code sun.misc.Unsafe} 的 {@code theUnsafe} 单例，提供定长的
 * 堆外读写（0 次 JNI 过桥）。
 *
 * <p>这里刻意<b>不</b>在编译期 import {@code sun.misc.Unsafe}：在 {@code javac
 * --release 21} 下引用它会触发“内部专用 API”告警，且绑定到具体 JDK 版本。改用反射
 * 获取实例，再用 {@link MethodHandle#invokeExact} 直连目标方法，既零编译告警，又能在
 * JDK 21 上稳定工作。
 *
 * <p>为什么用 MethodHandle 而不是反射 {@code Method.invoke}：世界块 A 类读要求
 * ≥ 20 M ops/s（≤ 50 ns/op）。{@code Method.invoke} 每次约 20–40 ns（含装箱/参数数组），
 * 单次 getState 还要叠两次 volatile 读 + 一次 int 读，必然超标；{@code invokeExact}
 * 直连方法本体，单次约 2–5 ns。
 *
 * <p>实现细节：{@code unreflect} 拿到的句柄接收者类型是 {@code Unsafe}，而编译期不能
 * 出现该类型，因此用 {@link MethodHandle#bindTo} 把 {@code theUnsafe} 实例绑进首参，
 * 余下形状即 {@code (Object,long,...)}；调用时首个 {@code Object} 参数固定传 {@code null}
 * ——底层 Unsafe 在 {@code o == null} 时把 offset 当绝对地址。
 *
 * <p>volatile 变体保证发布/获取语义。若取不到 Unsafe（或缺少所需方法），首次调用时抛
 * {@link IllegalStateException}（不静默降级）。
 */
public final class UnsafeAccess {

    private UnsafeAccess() {
    }

    private static final Object UNSAFE;

    private static final MethodHandle GET_LONG;
    private static final MethodHandle PUT_LONG;
    private static final MethodHandle GET_LONG_VOLATILE;
    private static final MethodHandle PUT_LONG_VOLATILE;
    private static final MethodHandle GET_INT;
    private static final MethodHandle PUT_INT;
    private static final MethodHandle COMPARE_AND_SWAP_INT;
    private static final MethodHandle GET_SHORT;
    private static final MethodHandle PUT_SHORT;

    private static final String INIT_ERROR;

    static {
        Object unsafe = null;
        MethodHandle getLong = null;
        MethodHandle putLong = null;
        MethodHandle getLongVolatile = null;
        MethodHandle putLongVolatile = null;
        MethodHandle getInt = null;
        MethodHandle putInt = null;
        MethodHandle compareAndSwapInt = null;
        MethodHandle getShort = null;
        MethodHandle putShort = null;
        String error = null;
        try {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Field f = uc.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            unsafe = f.get(null);

            final MethodHandles.Lookup lookup = MethodHandles.lookup();
            getLong = lookup.unreflect(uc.getMethod("getLong", Object.class, long.class))
                    .bindTo(unsafe);
            putLong = lookup.unreflect(
                            uc.getMethod("putLong", Object.class, long.class, long.class))
                    .bindTo(unsafe);
            getLongVolatile = lookup.unreflect(
                            uc.getMethod("getLongVolatile", Object.class, long.class))
                    .bindTo(unsafe);
            putLongVolatile = lookup.unreflect(
                            uc.getMethod("putLongVolatile", Object.class, long.class, long.class))
                    .bindTo(unsafe);
            getInt = lookup.unreflect(uc.getMethod("getInt", Object.class, long.class))
                    .bindTo(unsafe);
            putInt = lookup.unreflect(uc.getMethod("putInt", Object.class, long.class, int.class))
                    .bindTo(unsafe);
            compareAndSwapInt = lookup.unreflect(uc.getMethod("compareAndSwapInt",
                    Object.class, long.class, int.class, int.class)).bindTo(unsafe);
            getShort = lookup.unreflect(uc.getMethod("getShort", Object.class, long.class))
                    .bindTo(unsafe);
            putShort = lookup.unreflect(
                            uc.getMethod("putShort", Object.class, long.class, short.class))
                    .bindTo(unsafe);
        } catch (Throwable t) {
            error = t.getClass().getName() + ": " + t.getMessage();
        }
        if (unsafe == null || getLong == null || putLong == null
                || getLongVolatile == null || putLongVolatile == null
                || getInt == null || putInt == null || compareAndSwapInt == null
                || getShort == null || putShort == null) {
            UNSAFE = null;
            GET_LONG = null;
            PUT_LONG = null;
            GET_LONG_VOLATILE = null;
            PUT_LONG_VOLATILE = null;
            GET_INT = null;
            PUT_INT = null;
            COMPARE_AND_SWAP_INT = null;
            GET_SHORT = null;
            PUT_SHORT = null;
            INIT_ERROR = (error != null) ? error : "theUnsafe 或所需方法缺失";
        } else {
            UNSAFE = unsafe;
            GET_LONG = getLong;
            PUT_LONG = putLong;
            GET_LONG_VOLATILE = getLongVolatile;
            PUT_LONG_VOLATILE = putLongVolatile;
            GET_INT = getInt;
            PUT_INT = putInt;
            COMPARE_AND_SWAP_INT = compareAndSwapInt;
            GET_SHORT = getShort;
            PUT_SHORT = putShort;
            INIT_ERROR = null;
        }
    }

    /** 返回 Unsafe 是否可用（已成功取得实例与所需方法）。 */
    static boolean available() {
        return UNSAFE != null;
    }

    private static void ensure() {
        if (UNSAFE == null) {
            throw new IllegalStateException("sun.misc.Unsafe 不可用，无法启用 0-JNI 快路径: " + INIT_ERROR);
        }
    }

    /** Compare and swap one aligned native-order 32-bit word at an absolute address. */
    public static boolean compareAndSwapInt(long address, int expected, int value) {
        ensure();
        try {
            return (boolean) COMPARE_AND_SWAP_INT.invokeExact((Object) null, address, expected, value);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long getLong(long address) {
        ensure();
        try {
            return (long) GET_LONG.invokeExact((Object) null, address);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /**
     * 写 8 字节。
     *
     * <p>P22（combat-sidecar-v1）：<b>可见性由包内提升为 public</b>——
     * {@code com.mcchajian.rt.entity.CombatState}/{@code McEntity} 等子包需要用
     * 0-JNI 直写战斗侧车（速度/无敌帧/攻击请求）。只增不减：方法体与语义未变。
     */
    public static void putLong(long address, long value) {
        ensure();
        try {
            PUT_LONG.invokeExact((Object) null, address, value);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static long getLongVolatile(long address) {
        ensure();
        try {
            return (long) GET_LONG_VOLATILE.invokeExact((Object) null, address);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    static void putLongVolatile(long address, long value) {
        ensure();
        try {
            PUT_LONG_VOLATILE.invokeExact((Object) null, address, value);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /**
     * 读 4 字节（有符号 int；调用方按 u32 语义用 {@code & 0xFFFFFFFFL} 归一）。
     *
     * <p>P22：可见性由包内提升为 public（供 {@code com.mcchajian.rt.entity} 直读战斗侧车）。
     */
    public static int getInt(long address) {
        ensure();
        try {
            return (int) GET_INT.invokeExact((Object) null, address);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /**
     * 读 2 字节（{@code short}，按调用方语义可当 u16 掩码使用）。用于 store 视图镜像的
     * u16 段数据直读，0 次 JNI。
     */
    public static int getShort(long address) {
        ensure();
        try {
            return (short) GET_SHORT.invokeExact((Object) null, address);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /**
     * 写 2 字节（{@code short}，调用方按 u16 语义传入已掩码的低 16 位）。
     *
     * <p>P8a：store 视图镜像的<b>镜像侧写入</b>（{@code StoreView.setState}）用这条路径落 u16
     * 段数据，0 次 JNI，与 {@link #getShort(long)} 同一段内存。
     */
    public static void putShort(long address, short value) {
        ensure();
        try {
            PUT_SHORT.invokeExact((Object) null, address, value);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /**
     * 写 4 字节（调用方按 u32 语义传入已掩码的低 32 位）。
     *
     * <p>P22：可见性由包内提升为 public（供战斗侧车直写：攻击请求 / 无敌帧位等）。
     */
    public static void putInt(long address, int value) {
        ensure();
        try {
            PUT_INT.invokeExact((Object) null, address, value);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /**
     * 读 8 字节并按 IEEE-754 double 重建（0 次 JNI）。
     *
     * <p>P22（combat-sidecar-v1）：战斗侧车的速度/伤害是 {@code f64}；与
     * {@link #getLong(long)} 同一段内存，只是语义化解析（不新增 Unsafe 方法句柄）。
     */
    public static double getDouble(long address) {
        return Double.longBitsToDouble(getLong(address));
    }

    /**
     * 写 {@code f64}（按 IEEE-754 位模式以 {@code putLong} 落盘；0 次 JNI）。
     *
     * <p>P22：战斗侧车的 {@code setVelocity}/{@code setFallDistance} 等写路径使用。
     */
    public static void putDouble(long address, double value) {
        putLong(address, Double.doubleToRawLongBits(value));
    }

    private static RuntimeException rethrow(Throwable t) {
        Throwable cause = (t instanceof InvocationTargetException && t.getCause() != null)
                ? t.getCause() : t;
        if (cause instanceof RuntimeException) {
            return (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        return new IllegalStateException("Unsafe 调用失败: " + cause, cause);
    }
}
