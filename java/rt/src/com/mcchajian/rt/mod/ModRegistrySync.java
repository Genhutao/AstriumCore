package com.mcchajian.rt.mod;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.CommandFunctions;
import com.mcchajian.rt.mixin.RealShadowRuntime;

/**
 * 配置阶段 Registry Data / Update Tags 模组命名空间同步（第 32 轮 / goal round 32）。
 *
 * <p>真实数据源：已加载模组 jar + 已启用世界数据包的 {@code data/<ns>/...}。
 *
 * <ul>
 *   <li><b>动态注册表条目</b>（Registry Data）：扫描 23 个原版同步动态注册表的数据目录
 *       （如 {@code data/bigglobe/worldgen/biome/*.json}）以及模组经 Fabric
 *       {@code DynamicRegistries.registerSynced} 声明的自定义同步注册表（如
 *       {@code fishofthieves:pondie_variant}；注册表 key 从 Fabric 运行期写入的
 *       {@code RegistryDataLoader}/{@code RegistrySynchronization} 集合反射取得），把条目
 *       id 追加到运行时注册表（原版条目在前，模组条目按字典序在后）。</li>
 *   <li><b>模组标签</b>（Update Tags）：扫描 {@code data/<ns>/tags/<registry-folder>/...}，
 *       映射到注册表 key（6 个静态注册表 + 23 个同步动态注册表 + 自定义同步注册表），
 *       把原始 values（{@code "ns:path"} / {@code "#ns:tag"}）与 replace 语义登记给
 *       native {@code tags_runtime}，由它按真实 id 空间解析成 Update Tags 帧。</li>
 * </ul>
 *
 * <p><b>边界</b>：静态注册表（block/item/entity_type/...）里的模组条目 id 由客户端静态注册表
 * 决定（Fabric registry sync 载荷未实现），native 解析时跳过并计数；不在网络注册表空间的
 * 标签（worldgen/structure、模组私有注册表等）不发送。数据包若禁用则不扫描（与
 * {@code /datapack disable} 一致）。
 */
public final class ModRegistrySync {

    private static final String PREFIX = "[registry-sync] ";

    /** 23 个原版同步动态注册表 -> data 目录（registry key 去掉 minecraft: 前缀）。 */
    private static final String[][] DYNAMIC_FOLDERS = {
        {"minecraft:worldgen/biome", "worldgen/biome"},
        {"minecraft:chat_type", "chat_type"},
        {"minecraft:trim_pattern", "trim_pattern"},
        {"minecraft:trim_material", "trim_material"},
        {"minecraft:wolf_variant", "wolf_variant"},
        {"minecraft:wolf_sound_variant", "wolf_sound_variant"},
        {"minecraft:pig_variant", "pig_variant"},
        {"minecraft:frog_variant", "frog_variant"},
        {"minecraft:cat_variant", "cat_variant"},
        {"minecraft:cow_variant", "cow_variant"},
        {"minecraft:chicken_variant", "chicken_variant"},
        {"minecraft:zombie_nautilus_variant", "zombie_nautilus_variant"},
        {"minecraft:painting_variant", "painting_variant"},
        {"minecraft:dimension_type", "dimension_type"},
        {"minecraft:damage_type", "damage_type"},
        {"minecraft:banner_pattern", "banner_pattern"},
        {"minecraft:enchantment", "enchantment"},
        {"minecraft:jukebox_song", "jukebox_song"},
        {"minecraft:instrument", "instrument"},
        {"minecraft:test_environment", "test_environment"},
        {"minecraft:test_instance", "test_instance"},
        {"minecraft:dialog", "dialog"},
        {"minecraft:timeline", "timeline"},
    };

    private static final String[] STATIC_FOLDERS = {
        "block", "item", "entity_type", "fluid", "game_event", "point_of_interest_type",
    };

    private static final String[] STATIC_KEYS = {
        "minecraft:block", "minecraft:item", "minecraft:entity_type", "minecraft:fluid",
        "minecraft:game_event", "minecraft:point_of_interest_type",
    };

    private static volatile boolean synced;

    private ModRegistrySync() {
    }

    /** 是否已执行过同步（日志/探针用）。 */
    public static boolean synced() {
        return synced;
    }

    /**
     * 在全部模组入口点执行后调用一次：扫描数据并登记到 native。
     *
     * @param primary 影子类加载器（用于反射读取 Fabric 声明的同步注册表 key）
     */
    public static synchronized void syncIntoNative(final ClassLoader primary) {
        if (synced) {
            return;
        }
        synced = true;
        try {
            final Set<String> customRegistries = discoverSyncedRegistries(primary);
            final Map<String, String> folderToRegistry = new LinkedHashMap<String, String>();
            final Set<String> dynamicKeys = new LinkedHashSet<String>();
            final Set<String> networkKeys = new LinkedHashSet<String>();
            for (final String[] pair : DYNAMIC_FOLDERS) {
                folderToRegistry.put(pair[1], pair[0]);
                dynamicKeys.add(pair[0]);
                networkKeys.add(pair[0]);
            }
            // 最长目录优先匹配（worldgen/biome 等含斜杠目录）。
            final List<String> dynamicFolders = new ArrayList<String>();
            for (final String[] pair : DYNAMIC_FOLDERS) {
                dynamicFolders.add(pair[1]);
            }
            dynamicFolders.sort((a, b) -> Integer.compare(b.length(), a.length()));
            for (final String key : customRegistries) {
                final int colon = key.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                final String folder = key.substring(colon + 1);
                if (folderToRegistry.containsKey(folder) || folder.contains(":")) {
                    continue;
                }
                folderToRegistry.put(folder, key);
                dynamicKeys.add(key);
                networkKeys.add(key);
                dynamicFolders.add(folder);
            }
            for (int i = 0; i < STATIC_FOLDERS.length; i++) {
                folderToRegistry.put(STATIC_FOLDERS[i], STATIC_KEYS[i]);
                networkKeys.add(STATIC_KEYS[i]);
            }
            dynamicFolders.sort((a, b) -> Integer.compare(b.length(), a.length()));

            final Map<String, TreeSet<String>> entriesByRegistry =
                    new TreeMap<String, TreeSet<String>>();
            // key = registry + '|' + tag -> state
            final Map<String, TagState> tags = new LinkedHashMap<String, TagState>();

            for (final Source src : sources()) {
                for (final String path : src.paths()) {
                    handlePath(path, src, folderToRegistry, dynamicKeys, dynamicFolders,
                            entriesByRegistry, tags);
                }
                src.close();
            }

            int entryCount = 0;
            int extraRegistries = 0;
            for (final Map.Entry<String, TreeSet<String>> e : entriesByRegistry.entrySet()) {
                if (!dynamicKeys.contains(e.getKey())) {
                    continue;
                }
                boolean any = false;
                for (final String entry : e.getValue()) {
                    if (NativeBridge.regAddRuntimeRegistryEntry(e.getKey(), entry) == 1) {
                        entryCount++;
                        any = true;
                    }
                }
                if (any && !isVanillaDynamic(e.getKey())) {
                    extraRegistries++;
                }
            }
            int tagCount = 0;
            for (final TagState st : tags.values()) {
                final String[] arr = st.entries.toArray(new String[0]);
                if (NativeBridge.regAddRuntimeTag(st.registry, st.tagId, arr, st.replace) == 1) {
                    tagCount++;
                }
                // 第 34 轮：从 minecraft:block 的 mineable/<tool> 标签收集模组方块的正确工具类型
                // （"minecraft:mineable/pickaxe" 等 → blockId -> pickaxe），供挖掘速度/掉落判定。
                if ("minecraft:block".equals(st.registry)
                        && st.tagId.startsWith("minecraft:mineable/")) {
                    final String tool = st.tagId.substring("minecraft:mineable/".length());
                    if ("pickaxe".equals(tool) || "axe".equals(tool) || "shovel".equals(tool)
                            || "hoe".equals(tool)) {
                        for (final String raw : st.entries) {
                            final String blockId = CommandFunctions.normalizeId(
                                    raw.startsWith("#") ? raw.substring(1) : raw);
                            if (blockId != null) {
                                RealShadowRuntime.setRuntimeBlockToolType(blockId, tool);
                            }
                        }
                    }
                }
                // 第 48 轮（B3-2）：needs_<tier>_tool 标签 → 模组方块所需工具层级
                // （1 石 / 2 铁 / 3 钻石；铜按石级），与 mineable/<tool> 一起驱动工具门控。
                if ("minecraft:block".equals(st.registry)
                        && st.tagId.startsWith("minecraft:needs_")
                        && st.tagId.endsWith("_tool")) {
                    final String mat = st.tagId.substring("minecraft:needs_".length(),
                            st.tagId.length() - "_tool".length());
                    final int tier = ("diamond".equals(mat) || "netherite".equals(mat)) ? 3
                            : "iron".equals(mat) ? 2
                            : ("stone".equals(mat) || "copper".equals(mat)) ? 1 : 0;
                    if (tier > 0) {
                        for (final String raw : st.entries) {
                            final String blockId = CommandFunctions.normalizeId(
                                    raw.startsWith("#") ? raw.substring(1) : raw);
                            if (blockId != null) {
                                RealShadowRuntime.setRuntimeBlockToolTier(blockId, tier);
                            }
                        }
                    }
                }
            }
            final List<String> customList = new ArrayList<String>(customRegistries);
            System.out.println(PREFIX + "done: sources=" + sourceCount
                    + " dynamic_registries=" + dynamicKeys.size()
                    + " extra_runtime_registries=" + extraRegistries
                    + " entries_added=" + entryCount
                    + " tags=" + tagCount
                    + " custom_synced=[" + String.join(",", customList) + "]"
                    + " native_tags=" + NativeBridge.regRuntimeTagCount());
        } catch (final Throwable t) {
            System.out.println(PREFIX + "failed: " + t);
        }
    }

    private static boolean isVanillaDynamic(final String key) {
        for (final String[] pair : DYNAMIC_FOLDERS) {
            if (pair[0].equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static int sourceCount;

    // ------------------------------------------------------------------ 数据源

    private static final class TagState {
        final String registry;
        final String tagId;
        final LinkedHashSet<String> entries = new LinkedHashSet<String>();
        boolean replace;

        TagState(final String registry, final String tagId) {
            this.registry = registry;
            this.tagId = tagId;
        }
    }

    private interface Source extends AutoCloseable {
        List<String> paths();
        String read(String path);
        @Override void close();
    }

    /** 数据包目录 + 模组 jar（数据包在前：数据包覆盖模组 jar）。 */
    private static List<Source> sources() {
        final List<Source> out = new ArrayList<Source>();
        try {
            for (final Path pack : CommandFunctions.worldDatapackDirs()) {
                final Path data = pack.resolve("data");
                if (!Files.isDirectory(data)) {
                    continue;
                }
                out.add(new DirSource(data));
                sourceCount++;
            }
        } catch (final Throwable ignored) {
            // 数据包不可用：只扫描模组 jar
        }
        try {
            for (final Path jar : ModLoader.loadedJarPaths()) {
                if (jar == null || !Files.isRegularFile(jar)) {
                    continue;
                }
                out.add(new JarSource(jar));
                sourceCount++;
            }
        } catch (final Throwable ignored) {
            // 无模组：跳过
        }
        return out;
    }

    private static final class DirSource implements Source {
        private final Path data;
        private final List<String> relative = new ArrayList<String>();

        DirSource(final Path data) {
            this.data = data;
            try (Stream<Path> walk = Files.walk(data)) {
                for (final Path p : (Iterable<Path>) walk::iterator) {
                    if (Files.isRegularFile(p)) {
                        relative.add(data.relativize(p).toString().replace('\\', '/'));
                    }
                }
            } catch (final IOException ignored) {
                // 目录不可读：空源
            }
        }

        @Override public List<String> paths() {
            return relative;
        }

        @Override public String read(final String path) {
            try {
                return Files.readString(data.resolve(path), StandardCharsets.UTF_8);
            } catch (final IOException ex) {
                return null;
            }
        }

        @Override public void close() {
        }
    }

    private static final class JarSource implements Source {
        private final Path jar;
        private final List<String> names = new ArrayList<String>();

        JarSource(final Path jar) {
            this.jar = jar;
            try (ZipFile zf = new ZipFile(jar.toFile())) {
                final java.util.Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    final ZipEntry e = en.nextElement();
                    if (e.isDirectory() || !e.getName().startsWith("data/")) {
                        continue;
                    }
                    names.add(e.getName().substring("data/".length()));
                }
            } catch (final IOException ignored) {
                // 坏 jar：空源
            }
        }

        @Override public List<String> paths() {
            return names;
        }

        @Override public String read(final String path) {
            try (ZipFile zf = new ZipFile(jar.toFile())) {
                final ZipEntry e = zf.getEntry("data/" + path);
                if (e == null) {
                    return null;
                }
                try (InputStream in = zf.getInputStream(e)) {
                    return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
            } catch (final IOException ex) {
                return null;
            }
        }

        @Override public void close() {
        }
    }

    // ------------------------------------------------------------------ 路径处理

    private static void handlePath(final String rel, final Source src,
                                   final Map<String, String> folderToRegistry,
                                   final Set<String> dynamicKeys, final List<String> dynamicFolders,
                                   final Map<String, TreeSet<String>> entriesByRegistry,
                                   final Map<String, TagState> tags) {
        if (!rel.endsWith(".json")) {
            return;
        }
        final int first = rel.indexOf('/');
        if (first <= 0) {
            return;
        }
        final String ns = rel.substring(0, first);
        final String rest = rel.substring(first + 1);
        if (rest.startsWith("tags/")) {
            final String after = rest.substring("tags/".length());
            for (final String folder : sortedFolders(folderToRegistry)) {
                if (!after.startsWith(folder + "/")) {
                    continue;
                }
                final String registry = folderToRegistry.get(folder);
                if (registry == null) {
                    continue;
                }
                final String tagPath = after.substring(folder.length() + 1,
                        after.length() - ".json".length());
                if (tagPath.isEmpty()) {
                    return;
                }
                final String tagId = ns + ":" + tagPath;
                final String raw = src.read(rel);
                if (raw == null) {
                    return;
                }
                mergeTag(tags, registry, tagId, raw);
                return;
            }
            return;
        }
        // 动态注册表条目（数据目录 = 注册表路径）。
        for (final String folder : dynamicFolders) {
            if (!rest.startsWith(folder + "/")) {
                continue;
            }
            final String registry = folderToRegistry.get(folder);
            if (registry == null || !dynamicKeys.contains(registry)) {
                return;
            }
            final String entryPath = rest.substring(folder.length() + 1,
                    rest.length() - ".json".length());
            if (entryPath.isEmpty() || entryPath.endsWith("_")) {
                return;
            }
            entriesByRegistry.computeIfAbsent(registry, k -> new TreeSet<String>())
                    .add(ns + ":" + entryPath);
            return;
        }
    }

    private static List<String> sortedFoldersCache;
    private static String sortedFoldersKey = "";

    private static List<String> sortedFolders(final Map<String, String> folderToRegistry) {
        final String key = String.join(",", folderToRegistry.keySet());
        if (sortedFoldersCache != null && sortedFoldersKey.equals(key)) {
            return sortedFoldersCache;
        }
        final List<String> out = new ArrayList<String>(folderToRegistry.keySet());
        out.sort((a, b) -> Integer.compare(b.length(), a.length()));
        sortedFoldersCache = out;
        sortedFoldersKey = key;
        return out;
    }

    private static void mergeTag(final Map<String, TagState> tags, final String registry,
                                 final String tagId, final String raw) {
        final JsonObject root;
        try {
            final JsonElement el = JsonParser.parseString(raw);
            if (!el.isJsonObject()) {
                return;
            }
            root = el.getAsJsonObject();
        } catch (final RuntimeException ex) {
            return;
        }
        final JsonElement valuesEl = root.get("values");
        if (valuesEl == null || !valuesEl.isJsonArray()) {
            return;
        }
        boolean replace = false;
        if (root.has("replace") && root.get("replace").isJsonPrimitive()) {
            replace = root.get("replace").getAsBoolean();
        }
        final String key = registry + "|" + tagId;
        TagState st = tags.get(key);
        if (st == null) {
            st = new TagState(registry, tagId);
            tags.put(key, st);
        }
        if (replace) {
            st.entries.clear();
            st.replace = true;
        }
        final JsonArray values = valuesEl.getAsJsonArray();
        for (final JsonElement v : values) {
            String id = null;
            if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
                id = v.getAsString();
            } else if (v.isJsonObject()) {
                final JsonObject o = v.getAsJsonObject();
                if (o.has("id") && o.get("id").isJsonPrimitive()) {
                    id = o.get("id").getAsString();
                }
            }
            if (id == null || id.trim().isEmpty()) {
                continue;
            }
            id = id.trim().toLowerCase(Locale.ROOT);
            st.entries.add(id);
        }
    }

    // ------------------------------------------------------------------ Fabric 同步注册表发现

    /**
     * 读取 Fabric API 在 {@code DynamicRegistries.registerSynced} 时写入影子类的注册表 key：
     * {@code RegistrySynchronization.NETWORK_REGISTRIES}（class_7782.field_48771，Set）与
     * {@code RegistryDataLoader.DYNAMIC_REGISTRIES}（class_7655.field_48709，List&lt;Entry&gt;）。
     * 读取失败返回空集（不影响原版动态注册表条目同步）。
     */
    private static Set<String> discoverSyncedRegistries(final ClassLoader loader) {
        final Set<String> out = new LinkedHashSet<String>();
        if (loader == null) {
            return out;
        }
        // 影子类的静态字段同时存在"真实静态字段"（Fabric/原版字节码的 getstatic/putstatic 直接
        // 读写它）与 ShadowMemory 槽（影子访问器 getField_xxx() 读写）。两者都可能承载数据，
        // 因此都读并合并。Fabric 在 DynamicRegistries.registerSynced 里写入这两处：
        //   class_7782.field_48771 (Set<ResourceKey>) — 网络同步注册表集合
        //   class_7655.field_48709 (List<class_7657>) — RegistryDataLoader 动态注册表清单
        int before = out.size();
        try {
            final Class<?> sync = Class.forName("net.minecraft.class_7782", false, loader);
            for (final Object holder : readShadowStatic(sync, "getField_48771", "field_48771")) {
                collectRegistryKeys(out, holder, false);
            }
        } catch (final Throwable t) {
            System.out.println(PREFIX + "discover 7782 failed: " + t);
        }
        try {
            final Class<?> loaderCls = Class.forName("net.minecraft.class_7655", false, loader);
            for (final Object holder : readShadowStatic(loaderCls, "getField_48709",
                    "field_48709")) {
                collectRegistryKeys(out, holder, true);
            }
        } catch (final Throwable t) {
            System.out.println(PREFIX + "discover 7655 failed: " + t);
        }
        System.out.println(PREFIX + "discover synced_registries=" + (out.size() - before)
                + " total=" + out.size());
        return out;
    }

    /** 读影子静态字段：同时尝试 ShadowMemory 访问器与真实静态字段，返回非空值列表。 */
    private static Object[] readShadowStatic(final Class<?> cls, final String getter,
                                             final String field) {
        Object viaAccessor = null;
        Object viaField = null;
        try {
            viaAccessor = cls.getMethod(getter).invoke(null);
        } catch (final Throwable t) {
            System.out.println(PREFIX + "diag " + cls.getName() + "." + getter + " err=" + t);
            viaAccessor = null;
        }
        try {
            viaField = cls.getField(field).get(null);
        } catch (final Throwable t) {
            System.out.println(PREFIX + "diag " + cls.getName() + "." + field + " err=" + t);
            viaField = null;
        }
        if (viaAccessor == null && viaField == null) {
            return new Object[0];
        }
        if (viaAccessor != null && viaField != null && viaAccessor != viaField) {
            return new Object[] {viaAccessor, viaField};
        }
        return new Object[] {viaAccessor != null ? viaAccessor : viaField};
    }

    private static void collectRegistryKeys(final Set<String> out, final Object holder,
                                            final boolean loaderEntries) {
        if (!(holder instanceof Iterable)) {
            return;
        }
        for (final Object item : (Iterable<?>) holder) {
            if (item == null) {
                continue;
            }
            if (!loaderEntries) {
                addRegistryKey(out, item);
                continue;
            }
            Object key = null;
            try {
                key = item.getClass().getMethod("getComp_985").invoke(item);
            } catch (final Throwable ignored) {
                try {
                    key = item.getClass().getField("comp_985").get(item);
                } catch (final Throwable ignored2) {
                    // 非 class_7657 条目：可能本身就是 ResourceKey
                    key = item;
                }
            }
            if (key != null) {
                addRegistryKey(out, key);
            }
        }
    }

    private static void addRegistryKey(final Set<String> out, final Object key) {
        String id = null;
        String err = null;
        try {
            final Object ident = RealShadowRuntime.resourceKeyIdentifier(key);
            id = RealShadowRuntime.identifierToString(ident);
        } catch (final Throwable t) {
            err = "rki:" + t;
        }
        if (id == null) {
            try {
                final Object ident = key.getClass().getMethod("getField_25138").invoke(key);
                id = RealShadowRuntime.identifierToString(ident);
                if (id == null && ident != null) {
                    id = String.valueOf(ident);
                }
            } catch (final Throwable t) {
                err = (err == null ? "" : err + "; ") + "direct:" + t;
            }
        }
        if (id == null) {
            System.out.println(PREFIX + "addRegistryKey key=" + key.getClass().getName()
                    + " err=" + err + " str=" + String.valueOf(key));
            return;
        }
        if (id == null || !id.contains(":")) {
            return;
        }
        if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
            System.out.println(PREFIX + "addRegistryKey rejected id=" + id);
            return;
        }
        // 只跳过 23 个原版同步动态注册表（由 DYNAMIC_FOLDERS 覆盖）。模组自定义同步注册表
        // 可以带任意命名空间——例如 fish-of-thieves 用 Identifier.withDefaultNamespace
        // 创建变体注册表（minecraft:pondie_variant 等），条目位于
        // data/fishofthieves/<registry-path>/；因此不能按 "minecraft:" 前缀过滤。
        for (final String[] pair : DYNAMIC_FOLDERS) {
            if (pair[0].equals(id)) {
                return;
            }
        }
        out.add(id);
    }
}
