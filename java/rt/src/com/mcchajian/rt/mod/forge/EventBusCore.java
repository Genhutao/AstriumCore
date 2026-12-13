package com.mcchajian.rt.mod.forge;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * <b>独立事件总线内核</b>（Forge 与 NeoForge 两套 API 共用同一份派发逻辑）。
 *
 * <p>本实现手搓 FML 事件总线的<b>最小可用语义</b>，不依赖真实 Forge/NeoForge 运行时：</p>
 * <ul>
 *   <li>{@code register(实例/Class)}：反射扫描 {@code @SubscribeEvent} 方法（Forge 是
 *       {@code net.minecraftforge.eventbus.api.SubscribeEvent}，NeoForge 是
 *       {@code net.neoforged.bus.api.SubscribeEvent}），方法必须<b>恰好一个</b>事件参数；</li>
 *   <li>{@code addListener(Class, Consumer)} / {@code addListener(Consumer)}：消费者监听器。
 *       后者的事件类型在 Java 里被泛型擦除（lambda 的泛型接口是 raw），本实现先按
 *       {@link ConsumerTypeResolver} 静态解析；解析不出来时退化为<b>动态类型过滤</b>——
 *       真实 Forge 依赖 {@code --add-opens jdk.internal.access} 读 lambda 常量池，本实现用
 *       "调用时若在 lambda 边界发生 {@code ClassCastException} 即视为事件类型不匹配并跳过"，
 *       语义等价且不需要 JVM 参数；</li>
 *   <li>按事件类继承链派发（监听父类事件类型也能收到子类事件），同一事件类型内按
 *       {@code EventPriority}（HIGHEST→LOWEST）+ 注册顺序稳定排序；</li>
 *   <li>取消语义：事件被取消后，未声明 {@code receiveCancelled/receiveCanceled} 的监听器
 *       不再收到；</li>
 *   <li>监听器抛出的异常包装成 {@link DispatchException} 向上抛出（FML 的失败语义是
 *       "错误必须冒泡"，不允许静默吞掉）。</li>
 * </ul>
 *
 * <p><b>与 Bukkit 事件总线不混</b>：本类只服务 {@code net.minecraftforge.*} /
 * {@code net.neoforged.*} 事件体系，和 {@code com.mcchajian.rt.event.EventBus} 完全独立。</p>
 */
public final class EventBusCore {

    /**
     * 两套 API 的差异点收敛在这里：注解类型、优先级取值、取消状态读取。
     */
    public interface Policy {

        /** 该总线认识的订阅注解类型。 */
        Class<? extends Annotation> subscribeAnnotation();

        /** 注解上的优先级（取 enum ordinal，HIGHEST=0 最先执行）。 */
        int priorityOf(Annotation annotation);

        /** 注解上的"接收已取消事件"开关。 */
        boolean receiveCancelledOf(Annotation annotation);

        /** 事件当前是否已被取消。 */
        boolean isCancelled(Object event);
    }

    /** 监听器异常（带事件类型 + 监听器描述，便于 FML 层明确报错）。 */
    public static final class DispatchException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        DispatchException(final String message, final Throwable cause) {
            super(message, cause);
        }
    }

    private static final Comparator<Handler> ORDER = (left, right) -> {
        final int byPriority = Integer.compare(left.priority, right.priority);
        return byPriority != 0 ? byPriority : Long.compare(left.seq, right.seq);
    };

    private final String name;
    private final Class<?> baseEvent;
    private final Policy policy;

    /** 事件类型（含父类/接口）-> 监听器（按 ORDER 插入，天然有序）。 */
    private final Map<Class<?>, List<Handler>> listeners = new HashMap<Class<?>, List<Handler>>();
    /** 无法静态解析事件类型的消费者监听器（动态过滤）。 */
    private final List<Handler> dynamicListeners = new ArrayList<Handler>();
    /** target -> 其注册产生的监听器（unregister 用，身份比较）。 */
    private final Map<Object, List<Handler>> byTarget = new IdentityHashMap<Object, List<Handler>>();

    private long sequence;
    private boolean started = true;
    /**
     * "总线上是否至少有一个监听器"的缓存（注册/注销时更新，读取是 1 次 volatile 读）。
     *
     * <p>用途：宿主派发点（join/quit/break/place/chat/damage/tick/world）在<b>无订阅者</b>时
     * 直接跳过，既不构造事件对象也不遍历监听链 —— 满足"只在有订阅者时遍历"的性能契约。</p>
     */
    private volatile boolean hasListeners;

    public EventBusCore(final String name, final Class<?> baseEvent, final Policy policy) {
        if (baseEvent == null) {
            throw new IllegalArgumentException("baseEvent is null");
        }
        if (policy == null) {
            throw new IllegalArgumentException("policy is null");
        }
        this.name = name == null ? "eventbus" : name;
        this.baseEvent = baseEvent;
        this.policy = policy;
    }

    public String name() {
        return name;
    }

    public boolean isStarted() {
        return started;
    }

    public void start() {
        started = true;
    }

    /**
     * 注册一个监听目标：实例（扫非静态方法）、{@code Class}（扫静态方法）或
     * {@code Method}（静态方法直接注册）。
     */
    public synchronized void register(final Object target) {
        if (target == null) {
            throw new IllegalArgumentException("register(null)");
        }
        if (target instanceof Method) {
            final Method method = (Method) target;
            if (!Modifier.isStatic(method.getModifiers())) {
                throw new IllegalArgumentException("register(Method) 只支持静态方法: " + method);
            }
            final Handler handler = handlerFor(null, method);
            addHandler(method, handler);
            return;
        }
        final boolean staticOnly = target instanceof Class<?>;
        final Class<?> type = staticOnly ? (Class<?>) target : target.getClass();
        final Method[] methods = type.getDeclaredMethods();
        Arrays.sort(methods, Comparator.comparing(EventBusCore::methodKey));
        int found = 0;
        for (Method method : methods) {
            final Annotation annotation = method.getAnnotation(policy.subscribeAnnotation());
            if (annotation == null) {
                continue;
            }
            final boolean isStatic = Modifier.isStatic(method.getModifiers());
            if (isStatic != staticOnly) {
                throw new IllegalArgumentException(staticOnly
                        ? "@SubscribeEvent 方法 " + method + " 必须是 static（register(Class) 只扫静态方法）"
                        : "@SubscribeEvent 方法 " + method + " 不能是 static（register(实例) 只扫实例方法）");
            }
            final Handler handler = handlerFor(staticOnly ? null : target, method);
            addHandler(target, handler);
            found++;
        }
        if (found == 0) {
            throw new IllegalArgumentException(type.getName()
                    + " 没有任何 @" + policy.subscribeAnnotation().getSimpleName()
                    + " 方法，register() 拒绝空注册（与真实 FML 事件总线一致）");
        }
    }

    /** 注册消费者监听器；eventType 为 null 表示尝试静态解析，失败则动态过滤。 */
    public synchronized void addListener(final Class<?> eventType, final Consumer<Object> consumer,
                                         final int priority, final boolean receiveCancelled,
                                         final Object target) {
        if (consumer == null) {
            throw new IllegalArgumentException("addListener(null)");
        }
        Class<?> resolved = eventType;
        boolean dynamic = false;
        if (resolved == null) {
            resolved = ConsumerTypeResolver.resolve(consumer, baseEvent);
            if (resolved == null) {
                dynamic = true;
                resolved = baseEvent;
            }
        } else if (!baseEvent.isAssignableFrom(resolved)) {
            throw new IllegalArgumentException("监听事件类型 " + resolved.getName()
                    + " 不是 " + baseEvent.getName() + " 的子类");
        }
        final Handler handler = new Handler(null, null, consumer, resolved, priority,
                receiveCancelled, ++sequence, dynamic,
                "consumer(" + consumer.getClass().getName() + ")");
        if (dynamic) {
            dynamicListeners.add(handler);
        } else {
            bucket(resolved).add(handler);
            bucket(resolved).sort(ORDER);
        }
        track(target == null ? consumer : target, handler);
        hasListeners = true;
    }

    /** 取消注册某个 target（实例/Class/Method/Consumer）注册过的全部监听器。 */
    public synchronized void unregister(final Object target) {
        if (target == null) {
            return;
        }
        final List<Handler> handlers = byTarget.remove(target);
        if (handlers == null) {
            return;
        }
        for (Handler handler : handlers) {
            if (handler.dynamic) {
                dynamicListeners.remove(handler);
            } else {
                final List<Handler> bucket = listeners.get(handler.eventType);
                if (bucket != null) {
                    bucket.remove(handler);
                }
            }
        }
        // 注销是低频路径：重新计算缓存，避免计数漂移导致"永远认为有监听器"。
        int remaining = dynamicListeners.size();
        for (List<Handler> bucket : listeners.values()) {
            remaining += bucket.size();
        }
        hasListeners = remaining > 0;
    }

    /**
     * 派发事件。
     *
     * @return 实际收到事件的监听器数（被取消过滤 / 动态类型不匹配跳过的不算）
     */
    public int post(final Object event) {
        if (event == null) {
            throw new IllegalArgumentException("post(null)");
        }
        if (!baseEvent.isAssignableFrom(event.getClass())) {
            throw new IllegalArgumentException("事件 " + event.getClass().getName()
                    + " 不是 " + baseEvent.getName() + " 的子类，不能在此总线派发");
        }
        final List<Handler> chain = snapshotChain(event.getClass());
        int invoked = 0;
        for (Handler handler : chain) {
            if (!started) {
                break;
            }
            // 取消状态在<b>每个监听器调用前</b>重新读取：优先级更高的监听器可能刚刚取消事件，
            // 后续未声明 receiveCancelled 的监听器必须被跳过（真实 Forge 的 Predicate 语义）。
            if (!handler.receiveCancelled && policy.isCancelled(event)) {
                continue;
            }
            if (invoke(handler, event)) {
                invoked++;
            }
        }
        return invoked;
    }

    /** 当前监听器总数（诊断/汇总用）。 */
    public synchronized int listenerCount() {
        int total = dynamicListeners.size();
        for (List<Handler> bucket : listeners.values()) {
            total += bucket.size();
        }
        return total;
    }

    /** 已注册的监听目标数（诊断/汇总用）。 */
    public synchronized int targetCount() {
        return byTarget.size();
    }

    /**
     * 总线上是否存在任何监听器（1 次 volatile 读，派发点的零订阅者快路径）。
     *
     * @return true = 至少一个监听器（此时 {@link #post(Object)} 才值得构造事件）
     */
    public boolean hasListeners() {
        return hasListeners;
    }

    /**
     * 某事件类型是否可能收到监听器（无分配遍历继承链/接口链）。
     *
     * <p>用于"事件对象构造代价高/频率高"的派发点（如每 tick 的
     * {@code ServerTickEvent}）：没有匹配的监听器时连事件对象都不构造。
     * 动态监听器（lambda 泛型擦除）一律视为"可能匹配"，保证语义不丢。</p>
     *
     * @param eventClass 事件运行时类
     * @return true = 至少一个监听器可能收到该事件
     */
    public synchronized boolean hasListenersFor(final Class<?> eventClass) {
        if (eventClass == null) {
            return false;
        }
        if (!dynamicListeners.isEmpty()) {
            return true;
        }
        Class<?> current = eventClass;
        while (current != null && baseEvent.isAssignableFrom(current)) {
            final List<Handler> bucket = listeners.get(current);
            if (bucket != null && !bucket.isEmpty()) {
                return true;
            }
            for (Class<?> itf : current.getInterfaces()) {
                final List<Handler> ibucket = listeners.get(itf);
                if (ibucket != null && !ibucket.isEmpty()) {
                    return true;
                }
            }
            current = current.getSuperclass();
        }
        return false;
    }

    // ------------------------------------------------------------- internals

    private List<Handler> snapshotChain(final Class<?> eventClass) {
        final List<Handler> chain = new ArrayList<Handler>();
        synchronized (this) {
            Class<?> current = eventClass;
            while (current != null && baseEvent.isAssignableFrom(current)) {
                final List<Handler> bucket = listeners.get(current);
                if (bucket != null) {
                    chain.addAll(bucket);
                }
                for (Class<?> itf : current.getInterfaces()) {
                    final List<Handler> ibucket = listeners.get(itf);
                    if (ibucket != null) {
                        chain.addAll(ibucket);
                    }
                }
                current = current.getSuperclass();
            }
            chain.addAll(dynamicListeners);
        }
        chain.sort(ORDER);
        return chain;
    }

    private Handler handlerFor(final Object target, final Method method) {
        if (method.getParameterCount() != 1) {
            throw new IllegalArgumentException("@SubscribeEvent 方法 " + method
                    + " 有 " + method.getParameterCount() + " 个参数，事件处理器必须只有 1 个事件参数");
        }
        final Class<?> paramType = method.getParameterTypes()[0];
        if (!baseEvent.isAssignableFrom(paramType)) {
            throw new IllegalArgumentException("@SubscribeEvent 方法 " + method
                    + " 的参数 " + paramType.getName() + " 不是 " + baseEvent.getName() + " 的子类");
        }
        final Annotation annotation = method.getAnnotation(policy.subscribeAnnotation());
        final int priority = policy.priorityOf(annotation);
        final boolean receiveCancelled = policy.receiveCancelledOf(annotation);
        return new Handler(target, method, null, paramType, priority, receiveCancelled,
                ++sequence, false, method.getDeclaringClass().getName() + "." + method.getName() + "()");
    }

    private List<Handler> bucket(final Class<?> eventType) {
        List<Handler> bucket = listeners.get(eventType);
        if (bucket == null) {
            bucket = new ArrayList<Handler>();
            listeners.put(eventType, bucket);
        }
        return bucket;
    }

    private void addHandler(final Object target, final Handler handler) {
        bucket(handler.eventType).add(handler);
        bucket(handler.eventType).sort(ORDER);
        track(target, handler);
        hasListeners = true;
    }

    private void track(final Object target, final Handler handler) {
        List<Handler> handlers = byTarget.get(target);
        if (handlers == null) {
            handlers = new ArrayList<Handler>();
            byTarget.put(target, handlers);
        }
        handlers.add(handler);
    }

    /**
     * @return true = 监听器真的被调用；false = 动态类型不匹配被跳过
     */
    private boolean invoke(final Handler handler, final Object event) {
        if (handler.method != null) {
            try {
                handler.method.setAccessible(true);
                handler.method.invoke(handler.target, event);
                return true;
            } catch (InvocationTargetException e) {
                throw new DispatchException("事件 " + event.getClass().getSimpleName()
                        + " 的监听器 " + handler.description + " 抛异常: " + describe(e.getCause()), e.getCause());
            } catch (IllegalAccessException e) {
                throw new DispatchException("事件 " + event.getClass().getSimpleName()
                        + " 的监听器 " + handler.description + " 无法访问: " + e, e);
            }
        }
        try {
            handler.consumer.accept(event);
            return true;
        } catch (ClassCastException e) {
            if (handler.dynamic && isLambdaBoundaryCast(handler, e)) {
                // 动态监听器：lambda 在入口 checkcast 失败 => 该事件类型不是它要的，跳过。
                return false;
            }
            throw new DispatchException("事件 " + event.getClass().getSimpleName()
                    + " 的监听器 " + handler.description + " 抛异常: " + describe(e), e);
        } catch (RuntimeException e) {
            throw new DispatchException("事件 " + event.getClass().getSimpleName()
                    + " 的监听器 " + handler.description + " 抛异常: " + describe(e), e);
        }
    }

    /**
     * 判断 {@link ClassCastException} 是不是 lambda 入口的参数 checkcast。
     *
     * <p>隐藏类（lambda）不出现在 Java 栈轨迹里：如果用户在监听器<b>内部</b>抛 CCE，
     * 栈顶一定是用户类的方法帧；如果只是事件类型不匹配在 lambda 入口被拒，栈上只会剩下
     * 本实现自己的帧。据此区分，避免把用户代码里的 CCE 静默吞掉。</p>
     */
    private static boolean isLambdaBoundaryCast(final Handler handler, final ClassCastException e) {
        final StackTraceElement[] trace = e.getStackTrace();
        if (trace.length == 0) {
            return false;
        }
        final String lambdaClass = handler.consumer.getClass().getName();
        if (lambdaClass.equals(trace[0].getClassName())) {
            return true;
        }
        for (StackTraceElement frame : trace) {
            final String frameClass = frame.getClassName();
            if (frameClass.startsWith("com.mcchajian.rt") || frameClass.startsWith("java.")
                    || frameClass.startsWith("jdk.") || frameClass.startsWith("sun.")
                    || frameClass.startsWith("net.minecraftforge.")
                    || frameClass.startsWith("net.neoforged.")) {
                continue;
            }
            // 用户/模组自己的帧：说明 CCE 发生在监听器体内，不是 lambda 入口的类型不匹配。
            return false;
        }
        return true;
    }

    private static String methodKey(final Method method) {
        return method.getName() + "#" + method.getParameterCount();
    }

    private static String describe(final Throwable throwable) {
        if (throwable == null) {
            return "unknown";
        }
        final String message = throwable.getMessage();
        return throwable.getClass().getName() + (message == null ? "" : ": " + message);
    }

    /** 一个监听器。 */
    private static final class Handler {

        /** 实例监听器的 target；静态监听器为 null。 */
        final Object target;
        /** 反射监听器方法；消费者监听器为 null。 */
        final Method method;
        /** 消费者监听器；反射监听器为 null。 */
        final Consumer<Object> consumer;
        final Class<?> eventType;
        final int priority;
        final boolean receiveCancelled;
        final long seq;
        /** 事件类型无法静态解析（lambda 泛型被擦除），依赖调用期类型过滤。 */
        final boolean dynamic;
        final String description;

        Handler(final Object target, final Method method, final Consumer<Object> consumer,
                final Class<?> eventType, final int priority, final boolean receiveCancelled,
                final long seq, final boolean dynamic, final String description) {
            this.target = target;
            this.method = method;
            this.consumer = consumer;
            this.eventType = eventType;
            this.priority = priority;
            this.receiveCancelled = receiveCancelled;
            this.seq = seq;
            this.dynamic = dynamic;
            this.description = description;
        }
    }
}
