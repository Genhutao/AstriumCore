package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import com.mcchajian.rt.mixin.RealShadowRuntime;

/**
 * 模组物品的<b>运行时 item registry id</b>（协议 774 槽位编码用）。
 *
 * <p><b>背景</b>：原版 1505 个物品的 registry id 是静态固定的（{@link ItemRegistryIds}）；
 * 模组登记的物品 id（{@code ns:path}）在原版静态注册表里没有 id。世界层要让 {@code /give}
 * 真实进入 41 槽背包并在 {@code Container Set Content(0x12)} / {@code Set Player Inventory(0x6A)}
 * / 掉落物实体里编码，就必须给每个模组物品一个稳定的协议 item id。
 *
 * <p><b>分配规则</b>：运行时 id 从 {@link ItemRegistryIds#COUNT}（1505）起，按
 * {@code minecraft:item} 注册表中非 {@code minecraft:} 条目 id 的<b>字典序</b>一次性分配
 * （与模组加载顺序无关，同一模组集合下每次进程/每次进服一致）。未注册的模组 id 不分配；
 * 读档反序列化到当前未加载模组的物品时再追加分配（id 仅本进程有效）。
 *
 * <p><b>边界（如实）</b>：客户端静态注册表由 core pack 固定（原版 1505 项）；与模组方块/
 * 实体一样，未做 Fabric registry-sync 语义的客户端不会认识运行时 id，需要客户端侧注册表同步
 * （本项目 probe bot 按服务端 registry data / 包体解析）。第 51 轮起模组物品参与容器
 * 点击事务（{@code describeContainerItems}/{@code prepareContainerItems} 以运行时 item id
 * 承载 prototype-only 堆叠：可放入合成格、熔炉输入、箱子并作为光标物品；仍不支持组件）。
 * 模组物品的方块放置/使用行为由其物品 registry 与运行时方块表提供。
 */
public final class ModItemRegistry {

    private ModItemRegistry() {
    }

    /** 运行时 item id 的起始值（原版静态物品数 = 1505）。 */
    public static final int FIRST_RUNTIME_ID = ItemRegistryIds.COUNT;

    /** 模组物品 id（ns:path）→ 运行时 item id。 */
    private static final Map<String, Integer> ID_BY_NAME = new LinkedHashMap<String, Integer>();

    /** 运行时 item id - FIRST_RUNTIME_ID → 模组物品 id。 */
    private static final ArrayList<String> NAME_BY_ID = new ArrayList<String>();

    private static boolean bootstrapped;

    /** 归一化物品 id：小写；裸路径补 {@code minecraft:} 前缀；非法返回 null。 */
    public static String normalizeId(final String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return null;
        }
        if (s.indexOf(':') < 0) {
            s = "minecraft:" + s;
        }
        final int colon = s.indexOf(':');
        if (colon <= 0 || colon == s.length() - 1) {
            return null;
        }
        return s;
    }

    /** 该 id 是否为模组命名空间（非 {@code minecraft:}）。 */
    public static boolean isModNamespace(final String raw) {
        final String id = normalizeId(raw);
        return id != null && !id.startsWith("minecraft:");
    }

    /**
     * 一次性按字典序给当前 {@code minecraft:item} 注册表里的全部模组物品分配运行时 id。
     * 幂等；之后新出现的模组物品按调用顺序追加。
     */
    private static synchronized void ensureBootstrapped() {
        if (bootstrapped) {
            return;
        }
        bootstrapped = true;
        final Map<String, RealShadowRuntime.ContentEntry> items =
                RealShadowRuntime.contentByRegistry("minecraft:item");
        for (final String id : items.keySet()) {
            if (id != null && !id.startsWith("minecraft:") && !ID_BY_NAME.containsKey(id)) {
                allocateLocked(id);
            }
        }
    }

    private static int allocateLocked(final String id) {
        final int value = FIRST_RUNTIME_ID + NAME_BY_ID.size();
        ID_BY_NAME.put(id, Integer.valueOf(value));
        NAME_BY_ID.add(id);
        return value;
    }

    /**
     * 已登记模组物品的运行时 id；未知/非模组命名空间返回 {@code -1}（不分配）。
     */
    public static int runtimeIdFor(final String raw) {
        final String id = normalizeId(raw);
        if (id == null || id.startsWith("minecraft:")) {
            return -1;
        }
        ensureBootstrapped();
        synchronized (ModItemRegistry.class) {
            final Integer known = ID_BY_NAME.get(id);
            if (known != null) {
                return known.intValue();
            }
            if (RealShadowRuntime.contentFind("minecraft:item", id) == null) {
                return -1;
            }
            return allocateLocked(id);
        }
    }

    /**
     * 读档/反序列化用：模组当前未加载时也追加分配（id 仅本进程有效；物品仍按名字保存到磁盘）。
     */
    public static int runtimeIdOrAllocate(final String raw) {
        final String id = normalizeId(raw);
        if (id == null || id.startsWith("minecraft:")) {
            return -1;
        }
        ensureBootstrapped();
        synchronized (ModItemRegistry.class) {
            final Integer known = ID_BY_NAME.get(id);
            if (known != null) {
                return known.intValue();
            }
            return allocateLocked(id);
        }
    }

    /** 运行时 item id → 模组物品 id（非法/未分配返回 null）。 */
    public static synchronized String nameOf(final int runtimeId) {
        final int index = runtimeId - FIRST_RUNTIME_ID;
        if (index < 0 || index >= NAME_BY_ID.size()) {
            return null;
        }
        return NAME_BY_ID.get(index);
    }

    /** 是否为已分配的运行时 item id。 */
    public static synchronized boolean isRuntimeId(final int id) {
        final int index = id - FIRST_RUNTIME_ID;
        return index >= 0 && index < NAME_BY_ID.size();
    }

    /** 已分配的运行时 item id 数量。 */
    public static synchronized int count() {
        ensureBootstrapped();
        return NAME_BY_ID.size();
    }
}
