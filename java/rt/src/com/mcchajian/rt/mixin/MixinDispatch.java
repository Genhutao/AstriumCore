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

    private MixinDispatch() {
    }

    /**
     * Registers the handler for {@code id}; ids are allocated sequentially by the registry.
     */
    public static synchronized void register(int id, String mixinFqn, String handlerName,
                                             String handlerDesc, Object instance, Method method) {
        if (id != HANDLERS.size()) {
            throw new MixinException("mixin dispatch id out of order: expected " + HANDLERS.size()
                    + ", got " + id + " (" + mixinFqn + "#" + handlerName + handlerDesc + ")");
        }
        try {
            method.setAccessible(true);
        } catch (RuntimeException e) {
            throw new MixinException("cannot access mixin handler " + mixinFqn + "#"
                    + handlerName + handlerDesc + ": " + e, e);
        }
        HANDLERS.add(new Handler(mixinFqn, handlerName, handlerDesc, instance, method));
    }

    /** Removes all registrations (test isolation / reload support). */
    public static synchronized void clear() {
        HANDLERS.clear();
    }

    /** Number of registered handlers. */
    public static synchronized int registeredCount() {
        return HANDLERS.size();
    }

    /** Human readable dump of all handlers, for logs. */
    public static synchronized String describe() {
        StringBuilder sb = new StringBuilder("MixinDispatch[");
        for (int i = 0; i < HANDLERS.size(); i++) {
            Handler h = HANDLERS.get(i);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(i).append(':').append(h.mixinFqn).append('#').append(h.handlerName);
        }
        return sb.append(']').toString();
    }

    /** Invokes an {@code @Inject} handler with its {@link CallbackInfo}. */
    public static void invoke(int id, CallbackInfo callbackInfo) {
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
        if (id < 0 || id >= HANDLERS.size()) {
            throw new MixinException("mixin dispatch id " + id + " is not registered (have "
                    + HANDLERS.size() + " handlers)");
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
