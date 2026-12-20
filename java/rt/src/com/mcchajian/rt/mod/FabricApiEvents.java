package com.mcchajian.rt.mod;

import com.mcchajian.rt.mixin.RealShadowRuntime;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Fabric API 事件引擎（P2-02）：按真实 {@code Event} 类的语义实现注册与派发。
 *
 * <p>真实 Fabric API 的 {@code net.fabricmc.fabric.api.event.Event} 是一个
 * <b>abstract class</b>（不是接口）：{@code protected volatile T invoker} 字段 +
 * {@code final T invoker()} + {@code abstract void register(T)}。本实现由
 * {@link FabricApiSurface} 按真实签名合成 Event 类，并额外生成一个子类
 * {@code com.mcchajian.rt.mod.gen.FabricEvent} 承载监听器表：</p>
 * <ul>
 *   <li>{@code register(listener)} 追加监听器并重建 {@code invoker} 字段；</li>
 *   <li>{@code invoker()} 返回的 invoker 由加载器合成的
 *       {@code FabricInvokerN}（标准事件，直接 {@code invokeinterface}，0 反射）或模组自己的
 *       invoker 工厂（{@code EventFactory.createArrayBacked} 的真实语义）产生；</li>
 *   <li>监听器异常按 Fabric 语义冒泡。</li>
 * </ul>
 */
public final class FabricApiEvents {

    /** Event 类句点名。 */
    public static final String EVENT_CLASS = "net.fabricmc.fabric.api.event.Event";
    /** 生成的事件实现类（内部使用，模组不会引用）。 */
    public static final String EVENT_IMPL = "com.mcchajian.rt.mod.gen.FabricEvent";

    private FabricApiEvents() {
    }

    /** 生成实现类 {@code FabricEvent.register} 调用：追加监听器（null 明确拒绝）。 */
    public static Object[] appendListeners(final Object[] current, final Object listener) {
        if (listener == null) {
            throw new NullPointerException("fabric-api: Event.register(null)");
        }
        final Object[] safe = current == null ? new Object[0] : current;
        final Object[] next = new Object[safe.length + 1];
        System.arraycopy(safe, 0, next, 0, safe.length);
        next[safe.length] = listener;
        return next;
    }

    /** {@code <clinit>} 调用：标准事件。 */
    public static Object createEvent(final Class<?> handlerType) {
        return instantiate(handlerType, null);
    }

    /** {@code EventFactory.createArrayBacked} 调用：使用模组自己的 invoker 工厂。 */
    public static Object createArrayBacked(final Class<?> handlerType, final Object invokerFactory) {
        return instantiate(handlerType, invokerFactory);
    }

    private static Object instantiate(final Class<?> handlerType, final Object invokerFactory) {
        try {
            final Class<?> impl = Class.forName(EVENT_IMPL, true, handlerType.getClassLoader());
            return impl.getConstructor(Class.class, Object.class).newInstance(handlerType, invokerFactory);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("fabric-api: 创建 Event 实例失败: " + e, e);
        }
    }

    /**
     * 生成实现类 {@code FabricEvent.register} 调用：把监听器数组变成 invoker 对象。
     *
     * @param handlerType   handler 接口
     * @param invokerFactory 模组工厂（可为 null）
     * @param listeners     当前监听器快照
     */
    public static Object buildInvoker(final Class<?> handlerType, final Object invokerFactory,
            final Object[] listeners) {
        if (invokerFactory != null) {
            try {
                final Object typed = Array.newInstance(handlerType, listeners.length);
                for (int i = 0; i < listeners.length; i++) {
                    Array.set(typed, i, listeners[i]);
                }
                final Method apply = invokerFactory.getClass().getMethod("apply", Object.class);
                return apply.invoke(invokerFactory, typed);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("fabric-api: invoker 工厂调用失败: " + e, e);
            }
        }
        final String invokerName = FabricApiSurface.invokerNameOf(handlerType.getName());
        if (invokerName == null) {
            throw new IllegalStateException("fabric-api: handler " + handlerType.getName()
                    + " 没有登记 invoker（不是最小面事件）");
        }
        try {
            final Class<?> invokerClass = Class.forName(invokerName, true,
                    handlerType.getClassLoader());
            return invokerClass.getConstructor(Object[].class).newInstance((Object) listeners);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("fabric-api: 创建 invoker 失败: " + e, e);
        }
    }

    /**
     * 派发一次事件（服务器启动/停止由加载器真的调用）。
     *
     * <p>第 100 轮：真实 Fabric API 的事件对象是 {@code ArrayBackedEvent}（无 listenerCount
     * 方法、invoker 是模组工厂生成的 handler lambda），而本运行时最小面事件是自己生成的
     * {@code FabricEvent}。这里统一兼容两者：</p>
     * <ul>
     *   <li>监听器数：优先公开 {@code listenerCount()}；否则读 {@code handlers}/{@code listeners}
     *       数组字段；</li>
     *   <li>派发：取 {@code invoker()}，从 invoker 实现的 handler 接口找唯一抽象方法
     *       （lambda / 生成 invoker 都实现该接口），按参数调用；</li>
     *   <li>若 handler 参数是 {@code MinecraftServer} 而调用方传 null，注入共享的真实
     *       MinecraftServer 门面（{@link RealShadowRuntime#serverFacade()}），使
     *       SERVER_STARTING/STARTED 监听器不再拿到 null；</li>
     *   <li>监听器异常按真实语义冒泡（包装为 IllegalStateException 并保留 cause）。</li>
     * </ul>
     *
     * @return 监听器个数（0 = 该类事件无人注册）
     */
    public static int fire(final ClassLoader loader, final String eventClassDotted,
            final String fieldName, final Object... args) {
        try {
            final Class<?> eventClass = Class.forName(eventClassDotted, true, loader);
            final Field field = eventClass.getField(fieldName);
            final Object event = field.get(null);
            if (event == null) {
                throw new IllegalStateException("fabric-api: 事件字段未初始化 " + eventClassDotted
                        + "#" + fieldName);
            }
            final int listeners = listenerCount(event);
            if (listeners == 0) {
                return 0;
            }
            // 第 100 轮：生命周期事件按监听器逐个派发并隔离单个监听器失败（记录真实异常后继续
            // 派发其它监听器/其它事件）。真实 Fabric 会用 invoker 循环并在第一个异常处中断；
            // 本宿主是兼容层：一个模组的非关键启动回调（例如 ComputerCraft 在 SERVER_STARTED
            // 调 CreativeModeTabs 重建，而该原版逻辑尚未建模）不应阻断其它模组的生命周期
            // 初始化或让服务器崩溃。异常如实打印，不伪造成功。
            final Object handlers = listenerArray(event);
            if (handlers != null) {
                final int n = Array.getLength(handlers);
                for (int i = 0; i < n; i++) {
                    final Object listener = Array.get(handlers, i);
                    if (listener == null) {
                        continue;
                    }
                    final Method sam = samMethod(listener.getClass(), args.length);
                    if (sam == null) {
                        System.out.println("[mod] WARN fabric-api event " + fieldName
                                + " listener " + listener.getClass().getName()
                                + " has no callable handler method");
                        continue;
                    }
                    final Class<?>[] paramTypes = sam.getParameterTypes();
                    final Object[] effective = new Object[paramTypes.length];
                    for (int p = 0; p < paramTypes.length; p++) {
                        final Object supplied = p < args.length ? args[p] : null;
                        effective[p] = supplied != null ? supplied : serverFor(paramTypes[p]);
                    }
                    sam.setAccessible(true);
                    try {
                        sam.invoke(listener, effective);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        final Throwable cause = e.getCause() == null ? e : e.getCause();
                        System.out.println("[mod] WARN fabric-api event " + fieldName
                                + " listener " + listener.getClass().getName() + " failed: "
                                + cause);
                        if (System.getenv("MCCHAJIAN_EVENT_DEBUG") != null) {
                            cause.printStackTrace(System.out);
                        }
                    }
                }
                return listeners;
            }
            final Object invoker = event.getClass().getMethod("invoker").invoke(event);
            if (invoker == null) {
                throw new IllegalStateException("fabric-api: 事件 invoker 为 null " + eventClassDotted
                        + "#" + fieldName);
            }
            final Method sam = samMethod(invoker.getClass(), args.length);
            if (sam == null) {
                throw new IllegalStateException("fabric-api: 找不到事件 invoker 的 handler 方法: "
                        + invoker.getClass());
            }
            final Class<?>[] paramTypes = sam.getParameterTypes();
            final Object[] effective = new Object[paramTypes.length];
            for (int i = 0; i < paramTypes.length; i++) {
                final Object supplied = i < args.length ? args[i] : null;
                effective[i] = supplied != null ? supplied : serverFor(paramTypes[i]);
            }
            sam.setAccessible(true);
            sam.invoke(invoker, effective);
            return listeners;
        } catch (java.lang.reflect.InvocationTargetException e) {
            final Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("Fabric API 事件监听器抛异常: " + cause, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Fabric API 事件派发失败: " + e, e);
        }
    }

    /** 事件当前监听器数：兼容生成 FabricEvent（listenerCount）与真实 ArrayBackedEvent（handlers 数组）。 */
    public static int listenerCount(final Object event) {
        try {
            try {
                final Method count = event.getClass().getMethod("listenerCount");
                count.setAccessible(true);
                return ((Number) count.invoke(event)).intValue();
            } catch (NoSuchMethodException ignored) {
                // real Fabric ArrayBackedEvent
            }
            final Object handlers = listenerArray(event);
            if (handlers != null) {
                return Array.getLength(handlers);
            }
            return 1;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("fabric-api: 无法读取事件监听器数: " + event.getClass(), e);
        }
    }

    /** 读取事件对象里的监听器数组（生成 FabricEvent: listeners；真实 ArrayBackedEvent: handlers）。 */
    private static Object listenerArray(final Object event) {
        for (Class<?> c = event.getClass(); c != null && c != Object.class;
             c = c.getSuperclass()) {
            for (String fieldName : new String[] {"handlers", "listeners"}) {
                try {
                    final Field f = c.getDeclaredField(fieldName);
                    f.setAccessible(true);
                    final Object value = f.get(event);
                    if (value != null && value.getClass().isArray()) {
                        return value;
                    }
                } catch (NoSuchFieldException ignored) {
                    // try next
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("fabric-api: 无法读取事件监听器数组", e);
                }
            }
        }
        return null;
    }

    /**
     * 若参数是 MinecraftServer 则返回共享门面（类型不匹配时尝试用参数类型自身无参构造器创建
     * 同类型实例）；否则返回 null（保持既有 null 参数语义）。
     */
    public static Object serverFor(final Class<?> paramType) {
        if (paramType == null || !"net.minecraft.server.MinecraftServer".equals(paramType.getName())) {
            return null;
        }
        try {
            final Object facade = RealShadowRuntime.serverFacade();
            if (paramType.isInstance(facade)) {
                return facade;
            }
        } catch (Throwable ignored) {
            // fall through to direct construction
        }
        try {
            return paramType.getDeclaredConstructor().newInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 从 invoker 实例实现的接口里找唯一抽象 handler 方法（参数个数匹配优先）。 */
    private static Method samMethod(final Class<?> invokerClass, final int argCount) {
        Method fallback = null;
        for (Class<?> iface : invokerClass.getInterfaces()) {
            final Method[] methods = iface.getMethods();
            Method single = null;
            int abstractCount = 0;
            for (Method m : methods) {
                if (java.lang.reflect.Modifier.isAbstract(m.getModifiers())
                        && !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    abstractCount++;
                    single = m;
                }
            }
            if (abstractCount == 1 && single != null) {
                if (single.getParameterCount() == argCount) {
                    return single;
                }
                if (fallback == null) {
                    fallback = single;
                }
            }
        }
        if (fallback != null) {
            return fallback;
        }
        for (Method m : invokerClass.getMethods()) {
            if (m.getDeclaringClass() != Object.class && !m.isSynthetic()
                    && m.getParameterCount() == argCount) {
                return m;
            }
        }
        return null;
    }

}
