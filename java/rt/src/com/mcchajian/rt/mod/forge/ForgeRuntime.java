package com.mcchajian.rt.mod.forge;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModContainer;

/**
 * <b>Forge / NeoForge 运行时等价层</b>：让真实 Forge 家族 mod 在无 ModLauncher /
 * 无 SecureJarHandler / 无真实 FML 的环境里走完"构造 → 事件订阅 → 注册表事件 →
 * FMLCommonSetupEvent → 专用服务端 setup → FMLLoadCompleteEvent"的最小生命周期。
 *
 * <h2>它替 ModLauncher/FML 做了什么</h2>
 * <ul>
 *   <li><b>ModContainer / ModList / 每 mod 一条 mod 事件总线</b>：真实 FML 在
 *       {@code FMLModContainer} 构造时建立；这里由 {@link #begin} 建立。</li>
 *   <li><b>@EventBusSubscriber 自动注册</b>：真实 FML 靠 ModLauncher 的 classpath 注解扫描；
 *       这里用 {@link SubscriberScanner} 直接扫 mod jar。</li>
 *   <li><b>构造器注入</b>：真实 FML 支持 {@code (IEventBus)}（NeoForge 1.21）与无参
 *       （Forge 1.20，构造里 {@code FMLJavaModLoadingContext.get()}）；这里按参数类型注入
 *       {@code IEventBus / FMLJavaModLoadingContext / ModContainer / Dist}。</li>
 *   <li><b>生命周期派发</b>：在 {@code ModLoader} 的"全部 mod 构造完成"之后按 FML 顺序派发
 *       RegisterEvent → FMLCommonSetupEvent → FMLDedicatedServerSetupEvent →
 *       FMLLoadCompleteEvent（客户端阶段在专用服务端不派发）。</li>
 *   <li><b>明确失败</b>：缺 Forge/NeoForge API 类 → "缺 xxx（本实现未覆盖）"；缺 Minecraft
 *       类 → "缺 xxx（Minecraft 类，未生成 NMS 影子类）"；未实现的 API 方法直接抛
 *       {@link UnsupportedOperationException}。绝不返回假值让 mod 跑到不可预期状态。</li>
 * </ul>
 *
 * <p><b>与 Fabric / Bukkit 完全独立</b>：只在 {@code ModLoader} 处理
 * {@code mods.toml}/{@code neoforge.mods.toml} 模组时被调用；未启用 {@code --mods} 时本类
 * 连静态初始化都不会发生（零输出契约）。</p>
 */
public final class ForgeRuntime {

    public static final String FORGE_TAG = "[forge] ";
    public static final String NEO_TAG = "[neoforge] ";

    private static final String FLAVOR_FORGE = "forge";
    private static final String FLAVOR_NEO = "neoforge";

    private static final Pattern CLASS_TOKEN = Pattern.compile(
            "(?:L)?(net[./]minecraftforge[\\w./$]*|net[./]neoforged[\\w./$]*|net[./]minecraft[\\w./$]*);?");

    private static final Map<String, ForgeModContext> CONTEXTS =
            new LinkedHashMap<String, ForgeModContext>();
    private static final ThreadLocal<ForgeModContext> CURRENT = new ThreadLocal<ForgeModContext>();

    private static boolean apiSurfaceLogged;
    private static boolean registryNoteLogged;

    private ForgeRuntime() {
    }

    // ------------------------------------------------------------------ 生命周期（ModLoader 调用）

    /**
     * 事务 1：为一个 Forge/NeoForge mod 建立容器 + mod 事件总线，并预检其引用的 API 面。
     *
     * @param modId   mod id
     * @param name    展示名
     * @param version 版本
     * @param flavor  {@code forge} 或 {@code neoforge}
     */
    public static ForgeModContext begin(final String modId, final String name, final String version,
                                        final String flavor, final Path jar, final ClassLoader loader) {
        if (CONTEXTS.containsKey(modId)) {
            throw new ForgeFailure("mod id 重复: " + modId + "（已有 Forge/NeoForge 上下文）");
        }
        final ForgeModContext context = new ForgeModContext(modId, flavor, jar, loader);
        if (context.neoforge()) {
            context.setContainer(new net.neoforged.fml.ModContainer(modId, modId, name, version));
            context.setModBus(new net.neoforged.bus.EventBus("neoforge-mod-bus-" + modId));
        } else {
            context.setContainer(new ModContainer(modId, modId, name, version));
            context.setModBus(new net.minecraftforge.eventbus.EventBus("forge-mod-bus-" + modId));
        }
        CONTEXTS.put(modId, context);
        // 懒加载门控：确实有 Forge/NeoForge 模组上下文 → 打开游戏事件派发门面。
        // （默认无 --mods 时本方法永不被调用，ForgeGameEvents 也绝不加载 Forge API 类。）
        ForgeGameEvents.activate();
        if (!apiSurfaceLogged) {
            apiSurfaceLogged = true;
            System.out.println(FORGE_TAG + "runtime=forge+neoforge api-classes="
                    + ForgeApiSurface.implementedCount() + " minimal-api=" + ForgeApiSurface.minimalCount()
                    + " lifecycle=FMLCommonSetupEvent,FMLDedicatedServerSetupEvent,FMLLoadCompleteEvent"
                    + " buses=mod+game");
        }
        final ApiAudit.Result audit = ApiAudit.audit(jar, loader);
        context.setApiRefs(audit.referenced);
        context.setMissingApi(audit.missing);
        final int covered = audit.referenced - audit.missing.size();
        System.out.println(context.tag() + "api id=" + modId + " refs=" + audit.referenced
                + " covered=" + covered + " missing=" + audit.missing.size());
        for (int i = 0; i < audit.missing.size() && i < 8; i++) {
            System.out.println(context.tag() + "api-missing id=" + modId + " class="
                    + audit.missing.get(i) + " （本实现未覆盖）");
        }
        if (audit.missing.size() > 8) {
            System.out.println(context.tag() + "api-missing id=" + modId + " ... 还有 "
                    + (audit.missing.size() - 8) + " 个（见 mod 内引用）");
        }
        return context;
    }

    /** 事务 2：构造 {@code @Mod} 类（构造器注入）。 */
    public static void construct(final ForgeModContext context, final Class<?> modClass) {
        final ForgeModContext previous = enter(context);
        try {
            final Object instance = instantiate(context, modClass);
            context.setInstance(instance);
            bindContainer(context, instance);
            System.out.println(context.tag() + "construct id=" + context.modId()
                    + " class=" + modClass.getName() + " ctor=" + describeConstructors(modClass));
        } finally {
            exit(previous);
        }
    }

    /** 事务 3：扫描并注册 {@code @EventBusSubscriber} 类（在构造之后、事件派发之前）。 */
    public static void scanSubscribers(final ForgeModContext context) {
        final ForgeModContext previous = enter(context);
        try {
            final List<SubscriberScanner.Subscriber> subscribers = SubscriberScanner.scan(context.jar());
            for (SubscriberScanner.Subscriber subscriber : subscribers) {
                if (!subscriber.modId.isEmpty() && !subscriber.modId.equals(context.modId())) {
                    continue;
                }
                if (!subscriber.appliesToDedicatedServer()) {
                    System.out.println(context.tag() + "subscriber-skip id=" + context.modId()
                            + " class=" + subscriber.className + " dists=" + subscriber.dists
                            + "（专用服务端不加载 client 订阅类）");
                    continue;
                }
                final Class<?> clazz;
                try {
                    clazz = Class.forName(subscriber.className, true, context.loader());
                } catch (ClassNotFoundException e) {
                    throw new ForgeFailure("加载 @EventBusSubscriber 类 " + subscriber.className
                            + " 失败: " + describeAny(e), e);
                } catch (LinkageError e) {
                    throw new ForgeFailure("加载 @EventBusSubscriber 类 " + subscriber.className
                            + " 失败: " + describeAny(e), e);
                }
                registerSubscriber(context, subscriber, clazz);
            }
        } finally {
            exit(previous);
        }
    }

    /** 事务 4a：派发 RegisterEvent（每个已登记注册表一个事件）。 */
    public static void fireRegistration(final ForgeModContext context) {
        final ForgeModContext previous = enter(context);
        try {
            int registries = 0;
            for (String registryName : context.deferredRegistries()) {
                registries++;
                final int count;
                if (context.neoforge()) {
                    final net.neoforged.neoforge.registries.RegisterEvent event =
                            new net.neoforged.neoforge.registries.RegisterEvent(registryName, context.modId());
                    ((net.neoforged.bus.api.IEventBus) context.modBus()).post(event);
                    count = event.registeredCount();
                } else {
                    final net.minecraftforge.registries.RegisterEvent event =
                            new net.minecraftforge.registries.RegisterEvent(registryName, context.modId());
                    ((IEventBus) context.modBus()).post(event);
                    count = event.registeredCount();
                }
                context.addEvent(1);
                if (count > 0) {
                    System.out.println(context.tag() + "register id=" + context.modId()
                            + " registry=" + registryName + " entries=" + count);
                }
            }
            context.setRegistryCount(registries);
            if (context.entryCount() > 0) {
                System.out.println(context.tag() + "registration id=" + context.modId()
                        + " registries=" + registries + " entries=" + context.entryCount());
            }
        } finally {
            exit(previous);
        }
    }

    /** 事务 4b：派发 FMLCommonSetupEvent（所有 mod 构造完成之后）。 */
    public static void fireCommonSetup(final ForgeModContext context) {
        fireParallelEvent(context, "FMLCommonSetupEvent", true);
    }

    /** 事务 4c：派发 FMLDedicatedServerSetupEvent（专用服务端阶段）。 */
    public static void fireDedicatedServerSetup(final ForgeModContext context) {
        fireParallelEvent(context, "FMLDedicatedServerSetupEvent", false);
    }

    /** 事务 4d：派发 FMLLoadCompleteEvent，并跑旧式 mod 的 initialize() 兼容兜底。 */
    public static void fireLoadComplete(final ForgeModContext context) {
        final ForgeModContext previous = enter(context);
        try {
            final int listeners;
            if (context.neoforge()) {
                listeners = ((net.neoforged.bus.EventBus) context.modBus()).postAndCount(
                        new net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent(
                                (net.neoforged.fml.ModContainer) context.container()));
            } else {
                listeners = ((net.minecraftforge.eventbus.EventBus) context.modBus()).postAndCount(
                        new net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent(
                                (ModContainer) context.container()));
            }
            context.addEvent(1);
            System.out.println(context.tag() + "event id=" + context.modId()
                    + " name=FMLLoadCompleteEvent listeners=" + listeners);
            runLegacyInitialize(context);
        } finally {
            exit(previous);
        }
    }

    /** 清理单个 mod 上下文（保持全局容器直到 shutdown）。 */
    public static void end(final ForgeModContext context) {
        if (context == null) {
            return;
        }
        if (CURRENT.get() == context) {
            CURRENT.remove();
        }
    }

    /** 逆序卸载：关闭全部 Forge/NeoForge mod 上下文；从未启用时零输出。 */
    public static void shutdown() {
        if (!CONTEXTS.isEmpty()) {
            int forge = 0;
            int neo = 0;
            for (ForgeModContext context : CONTEXTS.values()) {
                if (context.neoforge()) {
                    neo++;
                } else {
                    forge++;
                }
            }
            System.out.println(FORGE_TAG + "shutdown forge-mods=" + forge + " neoforge-mods=" + neo);
        }
        CONTEXTS.clear();
        CURRENT.remove();
        apiSurfaceLogged = false;
        registryNoteLogged = false;
        ForgeGameEvents.deactivate();
    }

    // ------------------------------------------------------------------ 查询（API 类委托）

    /** 当前 mod 的 Forge 事件总线（{@code FMLJavaModLoadingContext} 用）。 */
    public static IEventBus currentForgeBus() {
        final ForgeModContext context = CURRENT.get();
        if (context == null) {
            throw new ForgeFailure("FMLJavaModLoadingContext.get().getModEventBus() 必须在 mod 构造/初始化期间调用"
                    + "（当前不在任何 mod 上下文里）");
        }
        if (context.neoforge()) {
            throw new ForgeFailure("当前 mod " + context.modId() + " 是 NeoForge mod，"
                    + "不能用 Forge 的 FMLJavaModLoadingContext（应使用 net.neoforged.bus.api.IEventBus）");
        }
        return (IEventBus) context.modBus();
    }

    /** 当前 mod 的 NeoForge 事件总线（{@code net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext} 用）。 */
    public static net.neoforged.bus.api.IEventBus currentNeoBus() {
        final ForgeModContext context = CURRENT.get();
        if (context == null) {
            throw new ForgeFailure("FMLJavaModLoadingContext.get().getModEventBus() 必须在 mod 构造/初始化期间调用"
                    + "（当前不在任何 mod 上下文里）");
        }
        if (!context.neoforge()) {
            throw new ForgeFailure("当前 mod " + context.modId() + " 是 Forge mod，"
                    + "不能用 NeoForge 的 FMLJavaModLoadingContext（应使用 net.minecraftforge.eventbus.api.IEventBus）");
        }
        return (net.neoforged.bus.api.IEventBus) context.modBus();
    }

    public static ModContainer currentForgeContainer() {
        final ForgeModContext context = CURRENT.get();
        if (context == null) {
            throw new ForgeFailure("ModLoadingContext.get().getActiveContainer() 必须在 mod 构造/初始化期间调用"
                    + "（当前不在任何 mod 上下文里）");
        }
        if (context.neoforge()) {
            throw new ForgeFailure("当前 mod " + context.modId() + " 是 NeoForge mod，"
                    + "不能用 Forge 的 ModLoadingContext");
        }
        return (ModContainer) context.container();
    }

    public static net.neoforged.fml.ModContainer currentNeoContainer() {
        final ForgeModContext context = CURRENT.get();
        if (context == null) {
            throw new ForgeFailure("ModLoadingContext.get().getActiveContainer() 必须在 mod 构造/初始化期间调用"
                    + "（当前不在任何 mod 上下文里）");
        }
        if (!context.neoforge()) {
            throw new ForgeFailure("当前 mod " + context.modId() + " 是 Forge mod，"
                    + "不能用 NeoForge 的 ModLoadingContext");
        }
        return (net.neoforged.fml.ModContainer) context.container();
    }

    public static boolean isLoaded(final String modId) {
        return CONTEXTS.containsKey(modId);
    }

    public static List<String> loadedModIds() {
        return new ArrayList<String>(CONTEXTS.keySet());
    }

    public static List<ModContainer> forgeContainers() {
        final List<ModContainer> out = new ArrayList<ModContainer>();
        for (ForgeModContext context : CONTEXTS.values()) {
            if (!context.neoforge()) {
                out.add((ModContainer) context.container());
            }
        }
        return out;
    }

    public static List<net.neoforged.fml.ModContainer> neoContainers() {
        final List<net.neoforged.fml.ModContainer> out = new ArrayList<net.neoforged.fml.ModContainer>();
        for (ForgeModContext context : CONTEXTS.values()) {
            if (context.neoforge()) {
                out.add((net.neoforged.fml.ModContainer) context.container());
            }
        }
        return out;
    }

    public static Optional<ModContainer> forgeContainer(final String modId) {
        final ForgeModContext context = CONTEXTS.get(modId);
        if (context == null || context.neoforge()) {
            return Optional.empty();
        }
        return Optional.of((ModContainer) context.container());
    }

    public static Optional<net.neoforged.fml.ModContainer> neoContainer(final String modId) {
        final ForgeModContext context = CONTEXTS.get(modId);
        if (context == null || !context.neoforge()) {
            return Optional.empty();
        }
        return Optional.of((net.neoforged.fml.ModContainer) context.container());
    }

    /** DeferredRegister 登记注册表（派发 RegisterEvent 的清单）。 */
    public static void noteDeferredRegister(final String modId, final String registryName) {
        final ForgeModContext context = CONTEXTS.get(modId);
        if (context == null) {
            throw new ForgeFailure("DeferredRegister 登记失败：mod " + modId
                    + " 没有 Forge/NeoForge 运行时上下文（是否在 mod 构造外创建了 DeferredRegister？）");
        }
        context.deferredRegistries().add(registryName);
    }

    /** 注册表条目真正产生时记录 + 打日志（第一版不接入本站方块系统）。 */
    public static void recordEntry(final String modId, final String registryName,
                                   final String entryName, final Object value) {
        final ForgeModContext context = CONTEXTS.get(modId);
        if (context != null) {
            context.addEntry(1);
        }
        if (!registryNoteLogged) {
            registryNoteLogged = true;
            System.out.println(FORGE_TAG + "note 注册表条目本实现只做记录 + 日志（"
                    + "DeferredRegister -> RegisterEvent 链路真实执行，但不接入本站方块/物品系统）");
        }
        final String tag = context == null ? FORGE_TAG : context.tag();
        System.out.println(tag + "entry id=" + modId + " registry=" + registryName
                + " name=" + entryName + " type=" + value.getClass().getName());
    }

    /** 统一解析注册表句柄为注册表名（本站扩展签名用）。 */
    public static String registryNameOf(final Object registry) {
        if (registry == null) {
            throw new IllegalArgumentException("注册表句柄为 null");
        }
        if (registry instanceof String) {
            return (String) registry;
        }
        if (registry instanceof net.minecraftforge.registries.IForgeRegistry) {
            return ((net.minecraftforge.registries.IForgeRegistry<?>) registry).registryName();
        }
        if (registry instanceof net.neoforged.neoforge.registries.RegistryHandle) {
            return ((net.neoforged.neoforge.registries.RegistryHandle) registry).name();
        }
        throw new IllegalArgumentException("未知注册表句柄类型 " + registry.getClass().getName()
                + "（本实现只支持 IForgeRegistry / NeoForge RegistryHandle / 字符串注册表名）");
    }

    /** 汇总行（加载结束时由 ModLoader 打印；没有 Forge 家族 mod 时返回 null）。 */
    public static String summaryLine() {
        if (CONTEXTS.isEmpty()) {
            return null;
        }
        int forge = 0;
        int neo = 0;
        int subscribers = 0;
        int handlers = 0;
        int events = 0;
        int enqueued = 0;
        int registries = 0;
        int entries = 0;
        int missing = 0;
        for (ForgeModContext context : CONTEXTS.values()) {
            if (context.neoforge()) {
                neo++;
            } else {
                forge++;
            }
            subscribers += context.subscribers().size();
            handlers += context.handlerCount();
            events += context.eventCount();
            enqueued += context.enqueuedWork();
            registries += context.registryCount();
            entries += context.entryCount();
            missing += context.missingApi().size();
        }
        return FORGE_TAG + "runtime-summary forge-mods=" + forge + " neoforge-mods=" + neo
                + " subscribers=" + subscribers + " handlers=" + handlers + " events=" + events
                + " enqueued=" + enqueued + " registries=" + registries + " entries=" + entries
                + " api-missing=" + missing;
    }

    // ------------------------------------------------------------------ 失败诊断

    /**
     * 把 Forge/NeoForge 链接错误翻译成人话；不是这类错误返回 null。
     *
     * <p>{@code ModLoader.describe(Throwable)} 优先调用本方法，保证
     * {@code ClassNotFoundException}/{@code NoClassDefFoundError} 不再以裸异常形式出现。</p>
     */
    public static String describeFailure(final Throwable throwable) {
        if (throwable == null) {
            return null;
        }
        String best = null;
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof ForgeFailure) {
                final String message = current.getMessage();
                return message == null ? "Forge/NeoForge 运行时接线失败" : message;
            }
            final String classified = classify(current);
            if (classified != null) {
                best = classified;
            }
            final Throwable next = current.getCause();
            if (next == null || next == current) {
                break;
            }
            current = next;
        }
        return best;
    }

    /** 翻译失败原因；不是链接类错误时退化为"异常类名: message"（保证 message 永不为 null）。 */
    public static String describeAny(final Throwable throwable) {
        final String specific = describeFailure(throwable);
        if (specific != null) {
            return specific;
        }
        if (throwable == null) {
            return "unknown";
        }
        final String message = throwable.getMessage();
        return throwable.getClass().getName() + (message == null ? "" : ": " + message);
    }

    private static String classify(final Throwable throwable) {
        final String message = throwable.getMessage();
        if (throwable instanceof NoClassDefFoundError || throwable instanceof ClassNotFoundException
                || throwable instanceof TypeNotPresentException) {
            final String className = extractClass(message);
            if (className != null) {
                return ForgeApiSurface.missingClassMessage(className);
            }
            return null;
        }
        if (throwable instanceof NoSuchMethodError || throwable instanceof NoSuchFieldError) {
            if (message == null) {
                return null;
            }
            final String member = extractMember(message);
            final String owner = extractClass(message);
            final String flavor = ApiAudit.flavorOf(owner);
            if ("forge".equals(flavor) || "neoforge".equals(flavor)) {
                return "缺 " + ("forge".equals(flavor) ? "Forge" : "NeoForge") + " API 成员 "
                        + (member == null ? message : member) + "（类 " + owner
                        + " 已实现但该成员未覆盖；本实现 API 为最小面）";
            }
            return null;
        }
        if (message != null
                && (message.contains("net.minecraftforge") || message.contains("net.neoforged"))
                && throwable instanceof LinkageError) {
            return "Forge/NeoForge 运行时链接失败: " + throwable.getClass().getName() + ": "
                    + message + "（mod 编译目标与本实现 API 不一致，缺的类/方法见上一条）";
        }
        return null;
    }

    private static String extractClass(final String message) {
        if (message == null) {
            return null;
        }
        final Matcher matcher = CLASS_TOKEN.matcher(message);
        if (!matcher.find()) {
            return null;
        }
        String token = matcher.group(1);
        if (token.startsWith("/")) {
            token = token.substring(1);
        }
        token = token.replace('/', '.');
        while (token.endsWith(".") || token.endsWith(";")) {
            token = token.substring(0, token.length() - 1);
        }
        return token.isEmpty() ? null : token;
    }

    private static String extractMember(final String message) {
        final int open = message.indexOf('(');
        final String head = open >= 0 ? message.substring(0, open) : message;
        final int lastDot = head.lastIndexOf('.');
        if (lastDot <= 0) {
            return head;
        }
        final String owner = head.substring(0, lastDot);
        final String name = head.substring(lastDot + 1);
        return owner + "." + name + (open >= 0 ? message.substring(open) : "");
    }

    // ------------------------------------------------------------------ 内部：构造与事件

    private static Object instantiate(final ForgeModContext context, final Class<?> type) {
        final Constructor<?>[] constructors = type.getDeclaredConstructors();
        Arrays.sort(constructors, Comparator
                .comparingInt((Constructor<?> constructor) -> constructor.getParameterCount())
                .reversed()
                .thenComparing(Constructor::toString));
        final List<String> rejected = new ArrayList<String>();
        for (Constructor<?> constructor : constructors) {
            final Class<?>[] parameterTypes = constructor.getParameterTypes();
            final Object[] arguments = new Object[parameterTypes.length];
            boolean resolved = true;
            for (int i = 0; i < parameterTypes.length; i++) {
                final Object argument = resolveArgument(context, parameterTypes[i]);
                if (argument == null) {
                    resolved = false;
                    rejected.add(describeConstructor(constructor));
                    break;
                }
                arguments[i] = argument;
            }
            if (!resolved) {
                continue;
            }
            try {
                constructor.setAccessible(true);
                return constructor.newInstance(arguments);
            } catch (InvocationTargetException e) {
                final Throwable cause = e.getCause() == null ? e : e.getCause();
                throw new ForgeFailure("@Mod 类 " + type.getName() + " 的构造器抛异常: "
                        + describeAny(cause), cause);
            } catch (ReflectiveOperationException e) {
                throw new ForgeFailure("调用 @Mod 类 " + type.getName() + " 的构造器失败: " + e, e);
            }
        }
        throw new ForgeFailure("无法构造 @Mod 类 " + type.getName()
                + "：没有可注入的构造器。支持 无参 / IEventBus / FMLJavaModLoadingContext / ModContainer / Dist"
                + " 参数；已尝试并拒绝: " + rejected);
    }

    private static Object resolveArgument(final ForgeModContext context, final Class<?> parameterType) {
        final Object[] candidates = new Object[] {
                context.container(),
                context.modBus(),
                context.neoforge()
                        ? net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext.get()
                        : net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get(),
                net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER,
                net.neoforged.api.distmarker.Dist.DEDICATED_SERVER
        };
        for (Object candidate : candidates) {
            if (candidate != null && parameterType.isInstance(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static String describeConstructor(final Constructor<?> constructor) {
        final Class<?>[] types = constructor.getParameterTypes();
        final StringBuilder builder = new StringBuilder("(");
        for (int i = 0; i < types.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(types[i].getName());
        }
        return builder.append(')').toString();
    }

    private static String describeConstructors(final Class<?> type) {
        final Constructor<?>[] constructors = type.getDeclaredConstructors();
        if (constructors.length == 0) {
            return "()";
        }
        Arrays.sort(constructors, Comparator
                .comparingInt((Constructor<?> constructor) -> constructor.getParameterCount())
                .reversed()
                .thenComparing(Constructor::toString));
        return describeConstructor(constructors[0]);
    }

    private static void bindContainer(final ForgeModContext context, final Object instance) {
        if (context.neoforge()) {
            final net.neoforged.fml.ModContainer container =
                    (net.neoforged.fml.ModContainer) context.container();
            container.setMod(instance);
            container.setEventBus((net.neoforged.bus.api.IEventBus) context.modBus());
        } else {
            final ModContainer container = (ModContainer) context.container();
            container.setMod(instance);
            container.setEventBus((IEventBus) context.modBus());
        }
    }

    private static void registerSubscriber(final ForgeModContext context,
                                           final SubscriberScanner.Subscriber subscriber,
                                           final Class<?> clazz) {
        final Class<? extends Annotation> subscribeAnnotation = context.neoforge()
                ? net.neoforged.bus.api.SubscribeEvent.class
                : net.minecraftforge.eventbus.api.SubscribeEvent.class;
        String bus = subscriber.bus;
        if (bus == null) {
            // Forge 的 @Mod.EventBusSubscriber 默认 bus=FORGE（游戏总线）；NeoForge 新版不写 bus 时自动判定。
            bus = context.neoforge() ? "AUTO" : "FORGE";
        }
        if ("MOD".equals(bus) || "GAME".equals(bus) || "FORGE".equals(bus)) {
            final int methods = countSubscribeMethods(clazz, subscribeAnnotation);
            if (methods == 0) {
                throw new ForgeFailure("@EventBusSubscriber 类 " + clazz.getName()
                        + " 没有任何 static @" + subscribeAnnotation.getSimpleName() + " 方法");
            }
            final boolean modBus = "MOD".equals(bus);
            if (context.neoforge()) {
                final net.neoforged.bus.api.IEventBus target = modBus
                        ? (net.neoforged.bus.api.IEventBus) context.modBus()
                        : net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
                target.register(clazz);
            } else {
                final IEventBus target = modBus
                        ? (IEventBus) context.modBus()
                        : net.minecraftforge.common.MinecraftForge.EVENT_BUS;
                target.register(clazz);
            }
            context.addSubscriber(clazz.getName());
            context.addHandler(methods);
            System.out.println(context.tag() + "subscriber id=" + context.modId()
                    + " class=" + clazz.getName() + " bus=" + bus + " methods=" + methods);
            return;
        }
        // AUTO：按事件类型逐方法路由（实现 IModBusEvent 的走 mod 总线，其它走游戏总线）。
        int modMethods = 0;
        int gameMethods = 0;
        final List<Method> methods = sortedMethods(clazz);
        for (Method method : methods) {
            if (!method.isAnnotationPresent(subscribeAnnotation)) {
                continue;
            }
            if (!Modifier.isStatic(method.getModifiers())) {
                throw new ForgeFailure("@EventBusSubscriber 类 " + clazz.getName() + " 的监听方法 "
                        + method.getName() + " 必须是 static（自动订阅按 Class 注册）");
            }
            if (method.getParameterCount() != 1) {
                throw new ForgeFailure("@EventBusSubscriber 类 " + clazz.getName() + " 的监听方法 "
                        + method.getName() + " 必须恰好 1 个事件参数");
            }
            final Class<?> eventType = method.getParameterTypes()[0];
            final boolean isModBus = isModBusEvent(eventType, context.neoforge());
            if (context.neoforge()) {
                final net.neoforged.bus.api.IEventBus target = isModBus
                        ? (net.neoforged.bus.api.IEventBus) context.modBus()
                        : net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
                target.register(method);
            } else {
                final IEventBus target = isModBus
                        ? (IEventBus) context.modBus()
                        : net.minecraftforge.common.MinecraftForge.EVENT_BUS;
                target.register(method);
            }
            if (isModBus) {
                modMethods++;
            } else {
                gameMethods++;
            }
        }
        if (modMethods + gameMethods == 0) {
            throw new ForgeFailure("@EventBusSubscriber 类 " + clazz.getName()
                    + " 没有任何 static @" + subscribeAnnotation.getSimpleName() + " 方法");
        }
        context.addSubscriber(clazz.getName());
        context.addHandler(modMethods + gameMethods);
        System.out.println(context.tag() + "subscriber id=" + context.modId()
                + " class=" + clazz.getName() + " bus=AUTO mod-methods=" + modMethods
                + " game-methods=" + gameMethods);
    }

    private static int countSubscribeMethods(final Class<?> clazz,
                                             final Class<? extends Annotation> subscribeAnnotation) {
        int count = 0;
        for (Method method : sortedMethods(clazz)) {
            if (method.isAnnotationPresent(subscribeAnnotation)) {
                count++;
            }
        }
        return count;
    }

    private static List<Method> sortedMethods(final Class<?> clazz) {
        final Method[] methods = clazz.getDeclaredMethods();
        Arrays.sort(methods, Comparator.comparing(Method::getName)
                .thenComparing(method -> Arrays.toString(method.getParameterTypes())));
        return Arrays.asList(methods);
    }

    private static boolean isModBusEvent(final Class<?> eventType, final boolean neoforge) {
        if (neoforge) {
            return net.neoforged.fml.event.IModBusEvent.class.isAssignableFrom(eventType);
        }
        return net.minecraftforge.fml.event.IModBusEvent.class.isAssignableFrom(eventType);
    }

    private static void fireParallelEvent(final ForgeModContext context, final String name,
                                          final boolean commonSetup) {
        final ForgeModContext previous = enter(context);
        try {
            final int listeners;
            final int enqueued;
            if (context.neoforge()) {
                final net.neoforged.bus.api.IEventBus bus =
                        (net.neoforged.bus.api.IEventBus) context.modBus();
                final int postAndCount;
                if (commonSetup) {
                    final net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent event =
                            new net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent(
                                    (net.neoforged.fml.ModContainer) context.container());
                    postAndCount = ((net.neoforged.bus.EventBus) bus).postAndCount(event);
                    enqueued = event.enqueuedWork();
                } else {
                    final net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent event =
                            new net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent(
                                    (net.neoforged.fml.ModContainer) context.container());
                    postAndCount = ((net.neoforged.bus.EventBus) bus).postAndCount(event);
                    enqueued = event.enqueuedWork();
                }
                listeners = postAndCount;
            } else {
                final IEventBus bus = (IEventBus) context.modBus();
                if (commonSetup) {
                    final net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent event =
                            new net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent(
                                    (ModContainer) context.container());
                    listeners = ((net.minecraftforge.eventbus.EventBus) bus).postAndCount(event);
                    enqueued = event.enqueuedWork();
                } else {
                    final net.minecraftforge.fml.event.lifecycle.FMLDedicatedServerSetupEvent event =
                            new net.minecraftforge.fml.event.lifecycle.FMLDedicatedServerSetupEvent(
                                    (ModContainer) context.container());
                    listeners = ((net.minecraftforge.eventbus.EventBus) bus).postAndCount(event);
                    enqueued = event.enqueuedWork();
                }
            }
            context.addEvent(1);
            context.addEnqueuedWork(enqueued);
            System.out.println(context.tag() + "event id=" + context.modId()
                    + " name=" + name + " listeners=" + listeners + " enqueuedWork=" + enqueued);
        } finally {
            exit(previous);
        }
    }

    private static void runLegacyInitialize(final ForgeModContext context) {
        final Object instance = context.instance();
        if (instance == null || context.handlerCount() > 0 || context.entryCount() > 0) {
            return;
        }
        final Method method = findLegacyMethod(instance.getClass());
        if (method == null) {
            return;
        }
        final ForgeModContext previous = enter(context);
        try {
            method.setAccessible(true);
            method.invoke(instance);
            context.setLegacyInitMethod(method.getName() + "()");
            System.out.println(context.tag() + "legacy id=" + context.modId()
                    + " method=" + method.getName() + "()（旧的 无参 initialize/onInitialize 兼容路径："
                    + "该 mod 没有 @SubscribeEvent / DeferredRegister）");
        } catch (InvocationTargetException e) {
            final Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new ForgeFailure("@Mod 类 " + instance.getClass().getName() + "." + method.getName()
                    + "() 抛异常: " + describeAny(cause), cause);
        } catch (ReflectiveOperationException e) {
            throw new ForgeFailure("调用 @Mod 类 " + instance.getClass().getName() + "."
                    + method.getName() + "() 失败: " + e, e);
        } finally {
            exit(previous);
        }
    }

    private static Method findLegacyMethod(final Class<?> type) {
        for (String candidate : new String[] {"initialize", "onInitialize"}) {
            Class<?> current = type;
            while (current != null && current != Object.class) {
                for (Method method : current.getDeclaredMethods()) {
                    if (method.getName().equals(candidate) && method.getParameterCount() == 0) {
                        return method;
                    }
                }
                current = current.getSuperclass();
            }
        }
        return null;
    }

    private static ForgeModContext enter(final ForgeModContext context) {
        final ForgeModContext previous = CURRENT.get();
        CURRENT.set(context);
        return previous;
    }

    private static void exit(final ForgeModContext previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    /** 测试/诊断：当前上下文（无则 null）。 */
    public static ForgeModContext currentContext() {
        return CURRENT.get();
    }

    /** 诊断排序辅助（确定性输出用；暴露给单测）。 */
    public static List<String> sortedCopy(final List<String> values) {
        final List<String> copy = new ArrayList<String>(values);
        Collections.sort(copy);
        return copy;
    }
}
