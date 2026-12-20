package com.mcchajian.rt.mixin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Runtime dispatcher for transformed shadow classes.
 *
 * <p>Injected bytecode never names the mixin class directly. It stores a numeric handler
 * id at transformation time and calls:</p>
 * <pre>
 *   MixinDispatch.invoke(int handlerId, CallbackInfo ci)          // @Inject
 *   Object MixinDispatch.modify(int handlerId, Object value)      // @ModifyVariable
 * </pre>
 * <p>Handler instances and {@link Method} objects live here, registered once by
 * {@link MixinRegistry#registerJar}. This keeps transformed bytecode independent of the
 * mod jar's class loader (only this class and {@link CallbackInfo} must be reachable from
 * the shadow class loader's parent).</p>
 *
 * <p>Handler shape is validated at registration time (see {@link MixinRegistry}), so the
 * calls below are allocation-light and do not do reflection lookups.</p>
 */
public final class MixinDispatch {

    private static final Object[] NO_ARGS = new Object[0];

    private static final class Handler {
        final String mixinFqn;
        final String handlerName;
        final String handlerDesc;
        final Object instance;
        final Method method;

        Handler(String mixinFqn, String handlerName, String handlerDesc, Object instance, Method method) {
            this.mixinFqn = mixinFqn;
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.instance = instance;
            this.method = method;
        }
    }

    private static final List<Handler> HANDLERS = new ArrayList<Handler>();

    /**
     * 第 81 轮：mixin 绑定/内置注册表种子阶段。此时部分影子类会在 finishHandlers 注册
     * MixinDispatch handler 之前被初始化；构造器 TAIL/RETURN 的 @Inject 钩子可能已存在并
     * 触发。bootstrap 期间仅对「尚未注册的 @Inject（void）钩子」安全 no-op，并记录延后 id；
     * 结束后一切未注册 id 恢复严格报错，绝不掩盖真实 handler 注册失败。
     */
    private static boolean bootstrapPhase = false;
    private static final java.util.Set<Integer> BOOTSTRAP_DEFERRED =
            new java.util.LinkedHashSet<Integer>();

    public static synchronized void beginBootstrap() {
        bootstrapPhase = true;
        BOOTSTRAP_DEFERRED.clear();
    }

    public static synchronized void endBootstrap() {
        bootstrapPhase = false;
        if (!BOOTSTRAP_DEFERRED.isEmpty()) {
            System.out.println("[mixin] bootstrap deferred " + BOOTSTRAP_DEFERRED.size()
                    + " constructor hook id(s) until handler registration completes: "
                    + BOOTSTRAP_DEFERRED);
        }
    }

    private static boolean deferDuringBootstrap(final int id) {
        if (!bootstrapPhase) {
            return false;
        }
        synchronized (MixinDispatch.class) {
            if (id >= 0 && id < HANDLERS.size() && HANDLERS.get(id) != null) {
                return false;
            }
            BOOTSTRAP_DEFERRED.add(Integer.valueOf(id));
            return true;
        }
    }

    private MixinDispatch() {
    }

    /**
     * Registers the handler for {@code id}; ids are allocated sequentially by the registry.
     */
    public static synchronized void register(int id, String mixinFqn, String handlerName,
                                             String handlerDesc, Object instance, Method method) {
        if (id < 0) {
            throw new MixinException("negative mixin dispatch id " + id + " (" + mixinFqn + "#"
                    + handlerName + handlerDesc + ")");
        }
        if (id < HANDLERS.size() && HANDLERS.get(id) != null) {
            throw new MixinException("duplicate mixin dispatch id " + id + " (" + mixinFqn + "#"
                    + handlerName + handlerDesc + "); existing=" + HANDLERS.get(id).mixinFqn
                    + "#" + HANDLERS.get(id).handlerName);
        }
        try {
            method.setAccessible(true);
        } catch (RuntimeException e) {
            throw new MixinException("cannot access mixin handler " + mixinFqn + "#"
                    + handlerName + handlerDesc + ": " + e, e);
        }
        // 第 59 轮：允许空洞（某 mixin 的 handler 组解析失败时其 id 留空，后续 id 仍可注册，
        // 不再级联 out-of-order；调用到空洞时 handler(id) 给出明确 MixinException）。
        while (HANDLERS.size() <= id) {
            HANDLERS.add(null);
        }
        HANDLERS.set(id, new Handler(mixinFqn, handlerName, handlerDesc, instance, method));
    }

    /** Removes all registrations (test isolation / reload support). */
    public static synchronized void clear() {
        HANDLERS.clear();
        bootstrapPhase = false;
        BOOTSTRAP_DEFERRED.clear();
    }

    /** Number of registered handlers (null placeholder slots from failed mixins excluded). */
    public static synchronized int registeredCount() {
        int n = 0;
        for (Handler h : HANDLERS) {
            if (h != null) {
                ++n;
            }
        }
        return n;
    }

    /** Total allocated dispatch slots, including placeholders for unregistered handler ids. */
    public static synchronized int slotCount() {
        return HANDLERS.size();
    }

    /** Human readable dump of all handlers, for logs. */
    public static synchronized String describe() {
        StringBuilder sb = new StringBuilder("MixinDispatch[");
        boolean first = true;
        for (int i = 0; i < HANDLERS.size(); i++) {
            Handler h = HANDLERS.get(i);
            if (h == null) {
                continue;
            }
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append(i).append(':').append(h.mixinFqn).append('#').append(h.handlerName);
        }
        return sb.append(']').toString();
    }

    /** Invokes an {@code @Inject} handler with its {@link CallbackInfo}. */
    public static void invoke(int id, CallbackInfo callbackInfo) {
        if (deferDuringBootstrap(id)) {
            return;
        }
        Handler handler = handler(id);
        Object[] args = NO_ARGS;
        if (handler.method.getParameterCount() > 0) {
            Class<?> paramType = handler.method.getParameterTypes()[0];
            Object argument = callbackInfo;
            if (!paramType.isInstance(callbackInfo)) {
                // 真实 Sponge 注解 handler 的 CallbackInfo 参数：用 SpongeApiClassLoader 生成的
                // 适配器包装自研 CallbackInfo（cancel()/isCancelled() 委托回同一个状态对象）。
                try {
                    java.lang.reflect.Constructor<?> ctor =
                            paramType.getConstructor(CallbackInfo.class);
                    ctor.setAccessible(true);
                    argument = ctor.newInstance(callbackInfo);
                } catch (ReflectiveOperationException e) {
                    throw new MixinException("cannot adapt CallbackInfo for mixin handler "
                            + handler.mixinFqn + "#" + handler.handlerName + " (param "
                            + paramType.getName() + "): " + e, e);
                }
            }
            args = new Object[] {argument};
        }
        try {
            handler.method.invoke(handler.instance, args);
        } catch (InvocationTargetException e) {
            throw rethrow(e.getCause());
        } catch (IllegalAccessException e) {
            throw new MixinException("cannot invoke mixin handler " + handler.mixinFqn + "#"
                    + handler.handlerName + ": " + e, e);
        }
    }

    /**
     * 第 57 轮：带目标方法实参前缀的 {@code @Inject} handler 派发。
     * {@code args} 按 handler 形参顺序排列：目标实参（已装箱/引用）+ 自研 CallbackInfo；
     * 若 handler 的 CallbackInfo 形参是 Sponge 类型则就地适配包装后调用。
     */
    public static void invokeArgs(int id, Object[] args) {
        if (deferDuringBootstrap(id)) {
            return;
        }
        Handler handler = handler(id);
        Object[] call = args == null ? NO_ARGS : args;
        final Class<?>[] paramTypes = handler.method.getParameterTypes();
        for (int i = 0; i < paramTypes.length && i < call.length; i++) {
            final Object value = call[i];
            if (value instanceof CallbackInfo && !paramTypes[i].isInstance(value)) {
                if (call == args) {
                    call = args.clone();
                }
                try {
                    final java.lang.reflect.Constructor<?> ctor =
                            paramTypes[i].getConstructor(CallbackInfo.class);
                    ctor.setAccessible(true);
                    call[i] = ctor.newInstance(value);
                } catch (ReflectiveOperationException e) {
                    throw new MixinException("cannot adapt CallbackInfo for mixin handler "
                            + handler.mixinFqn + "#" + handler.handlerName + " (param "
                            + paramTypes[i].getName() + "): " + e, e);
                }
            }
        }
        try {
            handler.method.invoke(handler.instance, call);
        } catch (InvocationTargetException e) {
            throw rethrow(e.getCause());
        } catch (IllegalAccessException e) {
            throw new MixinException("cannot invoke mixin handler " + handler.mixinFqn + "#"
                    + handler.handlerName + ": " + e, e);
        } catch (IllegalArgumentException e) {
            throw new MixinException("mixin handler argument mismatch " + handler.mixinFqn + "#"
                    + handler.handlerName + " " + handler.handlerDesc + ": " + e, e);
        }
    }

    /**
     * 第 63 轮：{@code @ModifyArg} handler 派发。{@code args} 为 handler 形参顺序
     * （被替换实参值 [+ 可选 CallbackInfo]）；返回 handler 计算出的替换值（基本类型已装箱）。
     * Sponge CallbackInfo 形参就地适配包装（与 {@link #invokeArgs} 相同）。
     */
    public static Object invokeModifyArg(int id, Object[] args) {
        final Handler handler = handler(id);
        Object[] call = args == null ? NO_ARGS : args;
        final Class<?>[] paramTypes = handler.method.getParameterTypes();
        for (int i = 0; i < paramTypes.length && i < call.length; i++) {
            final Object value = call[i];
            if (value instanceof CallbackInfo && !paramTypes[i].isInstance(value)) {
                if (call == args) {
                    call = args.clone();
                }
                try {
                    final java.lang.reflect.Constructor<?> ctor =
                            paramTypes[i].getConstructor(CallbackInfo.class);
                    ctor.setAccessible(true);
                    call[i] = ctor.newInstance(value);
                } catch (ReflectiveOperationException e) {
                    throw new MixinException("cannot adapt CallbackInfo for mixin handler "
                            + handler.mixinFqn + "#" + handler.handlerName + " (param "
                            + paramTypes[i].getName() + "): " + e, e);
                }
            }
        }
        try {
            return handler.method.invoke(handler.instance, call);
        } catch (InvocationTargetException e) {
            throw rethrow(e.getCause());
        } catch (IllegalAccessException e) {
            throw new MixinException("cannot invoke mixin handler " + handler.mixinFqn + "#"
                    + handler.handlerName + ": " + e, e);
        } catch (IllegalArgumentException e) {
            throw new MixinException("mixin handler argument mismatch " + handler.mixinFqn + "#"
                    + handler.handlerName + " " + handler.handlerDesc + ": " + e, e);
        }
    }

    /**
     * 第 70 轮：MixinExtras {@code @ModifyReturnValue} handler 派发。{@code args} 为 handler
     * 形参顺序：原返回值（装箱）、目标方法实参前缀（装箱）；返回改写后的返回值。
     */
    public static Object invokeReturnValue(int id, Object[] args) {
        return invokeModifyArg(id, args);
    }

    /**
     * 第 66 轮：{@code @ModifyConstant} handler 派发。{@code args} 为 handler 形参顺序：
     * 常量值（装箱）、可选的目标方法实参前缀、可选的 CallbackInfo；返回替换后的常量值。
     */
    public static Object invokeConstant(int id, Object[] args) {
        return invokeModifyArg(id, args);
    }

    /**
     * 第 64 轮：{@code @Redirect} handler 派发。{@code args} 为 handler 形参顺序
     * （被替换调用的 receiver（实例调用时）+ 实参）；返回替代原调用的值（void handler 返回
     * null，由注入字节码 POP）。Sponge CallbackInfo 形参（若声明）就地适配。
     */
    public static Object invokeRedirect(int id, Object[] args) {
        return invokeModifyArg(id, args);
    }

    /**
     * 第 58 轮：带返回值改写（CallbackInfoReturnable）的 {@code @Inject} handler 派发。
     * {@code args} 与 {@link #invokeArgs} 同形，其中回调对象是自研
     * {@link CallbackInfoReturnable}；若 handler 形参是 Sponge 的
     * {@code CallbackInfoReturnable}，就地适配包装，调用后把 {@code hasReturnValue/returnValue}
     * 回写到自研 CIR（HEAD 的 {@code isReturned}、RETURN 的最终值由注入字节码读取）。
     * 对 RETURN 注入点，自研 CIR 预先带当前返回值；包装的 Sponge CIR 也会先 setReturnValue，
     * 使 handler 的 {@code getReturnValue()} 看到当前值。
     */
    public static void invokeReturnable(int id, Object[] args) {
        final Handler handler = handler(id);
        final Object[] original = args == null ? NO_ARGS : args;
        CallbackInfoReturnable cir = null;
        for (final Object value : original) {
            if (value instanceof CallbackInfoReturnable) {
                cir = (CallbackInfoReturnable) value;
                break;
            }
        }
        if (cir == null) {
            throw new MixinException("invokeReturnable without CallbackInfoReturnable for "
                    + handler.mixinFqn + "#" + handler.handlerName);
        }
        Object[] call = original;
        Object wrapper = null;
        final Class<?>[] paramTypes = handler.method.getParameterTypes();
        for (int i = 0; i < paramTypes.length && i < call.length; i++) {
            if (call[i] instanceof CallbackInfoReturnable && !paramTypes[i].isInstance(call[i])) {
                if (call == original) {
                    call = original.clone();
                }
                try {
                    final java.lang.reflect.Constructor<?> ctor =
                            paramTypes[i].getConstructor(CallbackInfo.class);
                    ctor.setAccessible(true);
                    wrapper = ctor.newInstance(cir);
                    call[i] = wrapper;
                } catch (ReflectiveOperationException e) {
                    throw new MixinException("cannot adapt CallbackInfoReturnable for mixin handler "
                            + handler.mixinFqn + "#" + handler.handlerName + " (param "
                            + paramTypes[i].getName() + "): " + e, e);
                }
                break;
            }
        }
        if (wrapper != null && cir.isReturned()) {
            try {
                final java.lang.reflect.Method set = wrapper.getClass().getMethod(
                        "setReturnValue", Object.class);
                set.invoke(wrapper, cir.getReturnValue());
            } catch (ReflectiveOperationException e) {
                throw new MixinException("cannot seed Sponge CallbackInfoReturnable for "
                        + handler.mixinFqn + "#" + handler.handlerName + ": " + e, e);
            }
        }
        try {
            handler.method.invoke(handler.instance, call);
        } catch (InvocationTargetException e) {
            throw rethrow(e.getCause());
        } catch (IllegalAccessException e) {
            throw new MixinException("cannot invoke mixin handler " + handler.mixinFqn + "#"
                    + handler.handlerName + ": " + e, e);
        } catch (IllegalArgumentException e) {
            throw new MixinException("mixin handler argument mismatch " + handler.mixinFqn + "#"
                    + handler.handlerName + " " + handler.handlerDesc + ": " + e, e);
        }
        if (wrapper != null) {
            try {
                final java.lang.reflect.Field has = wrapper.getClass().getDeclaredField(
                        "hasReturnValue");
                final java.lang.reflect.Field value = wrapper.getClass().getDeclaredField(
                        "returnValue");
                has.setAccessible(true);
                value.setAccessible(true);
                if (has.getBoolean(wrapper)) {
                    cir.setReturnValue(value.get(wrapper));
                }
            } catch (ReflectiveOperationException e) {
                throw new MixinException("cannot read Sponge CallbackInfoReturnable result for "
                        + handler.mixinFqn + "#" + handler.handlerName + ": " + e, e);
            }
        }
    }

    /** Invokes a {@code @ModifyVariable} handler and returns its (boxed) replacement value. */
    public static Object modify(int id, Object value) {
        Handler handler = handler(id);
        try {
            return handler.method.invoke(handler.instance, value);
        } catch (InvocationTargetException e) {
            throw rethrow(e.getCause());
        } catch (IllegalAccessException e) {
            throw new MixinException("cannot invoke mixin handler " + handler.mixinFqn + "#"
                    + handler.handlerName + ": " + e, e);
        }
    }

    private static synchronized Handler handler(int id) {
        if (id < 0 || id >= HANDLERS.size() || HANDLERS.get(id) == null) {
            throw new MixinException("mixin dispatch id " + id + " is not registered (slots="
                    + HANDLERS.size() + ", registered=" + registeredCount()
                    + "; the declaring mixin's handler group failed to load)");
        }
        return HANDLERS.get(id);
    }

    private static RuntimeException rethrow(Throwable cause) {
        if (cause instanceof RuntimeException) {
            throw (RuntimeException) cause;
        }
        if (cause instanceof Error) {
            throw (Error) cause;
        }
        throw new MixinException("mixin handler threw a checked exception: " + cause, cause);
    }
}
