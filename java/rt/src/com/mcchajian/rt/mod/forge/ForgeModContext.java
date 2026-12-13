package com.mcchajian.rt.mod.forge;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 单个 Forge / NeoForge mod 的运行时上下文。
 *
 * <p>对应真实 FML 里"每个 mod 一个 {@code ModContainer} + 一条 mod 事件总线"的模型：
 * 容器（元数据）、mod 实例、mod 事件总线、已登记的 DeferredRegister、已注册的
 * {@code @EventBusSubscriber}、以及诊断计数都挂在这里。</p>
 *
 * <p>由 {@link ForgeRuntime} 创建与填充；{@code ModLoader} 只负责按顺序调用生命周期方法。</p>
 */
public final class ForgeModContext {

    private final String modId;
    private final boolean neoforge;
    private final Path jar;
    private final ClassLoader loader;

    private Object modBus;
    private Object container;
    private Object instance;
    private String legacyInitMethod;

    /** 已登记（尚未派发 RegisterEvent）的注册表名，保持登记顺序。 */
    private final Set<String> deferredRegistries = new LinkedHashSet<String>();
    /** 已注册的 @EventBusSubscriber 类（点分名）。 */
    private final List<String> subscribers = new ArrayList<String>();
    /** 引用了但本实现没有的 Forge/NeoForge API 类（点分名，已排序）。 */
    private final List<String> missingApi = new ArrayList<String>();
    /** 构造/初始化期间引用的 Forge/NeoForge API 类数。 */
    private int apiRefs;

    private int handlerCount;
    private int eventCount;
    private int enqueuedWork;
    private int entryCount;
    private int registryCount;

    ForgeModContext(final String modId, final String flavor, final Path jar, final ClassLoader loader) {
        this.modId = modId;
        this.neoforge = "neoforge".equals(flavor);
        this.jar = jar;
        this.loader = loader;
    }

    public String modId() {
        return modId;
    }

    public boolean neoforge() {
        return neoforge;
    }

    /** 日志前缀：[forge] / [neoforge]。 */
    public String tag() {
        return neoforge ? ForgeRuntime.NEO_TAG : ForgeRuntime.FORGE_TAG;
    }

    public Path jar() {
        return jar;
    }

    public String jarName() {
        return jar == null ? "" : jar.getFileName().toString();
    }

    public ClassLoader loader() {
        return loader;
    }

    public Object modBus() {
        return modBus;
    }

    public Object container() {
        return container;
    }

    public Object instance() {
        return instance;
    }

    public String legacyInitMethod() {
        return legacyInitMethod;
    }

    public Set<String> deferredRegistries() {
        return deferredRegistries;
    }

    public List<String> subscribers() {
        return new ArrayList<String>(subscribers);
    }

    public List<String> missingApi() {
        return new ArrayList<String>(missingApi);
    }

    public int apiRefs() {
        return apiRefs;
    }

    public int handlerCount() {
        return handlerCount;
    }

    public int eventCount() {
        return eventCount;
    }

    public int enqueuedWork() {
        return enqueuedWork;
    }

    public int entryCount() {
        return entryCount;
    }

    public int registryCount() {
        return registryCount;
    }

    // ---- 仅 ForgeRuntime 写入（包内可见）----

    void setModBus(final Object modBus) {
        this.modBus = modBus;
    }

    void setContainer(final Object container) {
        this.container = container;
    }

    void setInstance(final Object instance) {
        this.instance = instance;
    }

    void setLegacyInitMethod(final String legacyInitMethod) {
        this.legacyInitMethod = legacyInitMethod;
    }

    void setApiRefs(final int apiRefs) {
        this.apiRefs = apiRefs;
    }

    void addSubscriber(final String className) {
        subscribers.add(className);
    }

    void setMissingApi(final List<String> missing) {
        missingApi.clear();
        missingApi.addAll(missing);
    }

    void addHandler(final int count) {
        handlerCount += count;
    }

    void addEvent(final int count) {
        eventCount += count;
    }

    void addEnqueuedWork(final int count) {
        enqueuedWork += count;
    }

    void addEntry(final int count) {
        entryCount += count;
    }

    void setRegistryCount(final int count) {
        registryCount = count;
    }
}
