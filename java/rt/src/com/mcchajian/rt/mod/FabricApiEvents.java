package com.mcchajian.rt.mod;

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
            final Method countMethod = event.getClass().getDeclaredMethod("listenerCount");
            countMethod.setAccessible(true);
            final int listeners = (Integer) countMethod.invoke(event);
            if (listeners == 0) {
                return 0;
            }
            final Object invoker = event.getClass().getMethod("invoker").invoke(event);
            Method target = null;
            for (Method m : invoker.getClass().getMethods()) {
                if (!m.getDeclaringClass().getName().equals("java.lang.Object")) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                throw new IllegalStateException("事件 invoker 没有 handler 方法: " + invoker.getClass());
            }
            target.invoke(invoker, args);
            return listeners;
        } catch (java.lang.reflect.InvocationTargetException e) {
            final Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("Fabric API 事件监听器抛异常: " + cause, cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Fabric API 事件派发失败: " + e, e);
        }
    }
}
