package com.mcchajian.rt.mod;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 从 {@code mods} 目录发现模组 jar，解析 Fabric / Forge / NeoForge 元数据。
 *
 * <p>本类只做"读文件 + 解析元数据"，不碰 class loader、依赖图与 mixin（那是
 * {@link ModLoader} / {@link ModDependencyResolver} / {@link ModMixinBinder} 的职责）。
 * 单个 jar 的解析失败变成一条 {@link Failure}（带 jar 名与原因），由调用方打印后继续
 * 处理其余 jar —— 坏 jar 绝不让整个服务端崩掉。</p>
 */
final class ModDiscoverer {

    static final String FABRIC_METADATA = "fabric.mod.json";
    static final String FORGE_METADATA = "META-INF/mods.toml";
    static final String NEOFORGE_METADATA = "META-INF/neoforge.mods.toml";

    private static final int MAX_NESTED_DEPTH = 16;
    private static final int MAX_NESTED_ENTRIES = 4096;
    private static final long MAX_NESTED_JAR_BYTES = 128L * 1024 * 1024;
    private static final long MAX_NESTED_TOTAL_BYTES = 1024L * 1024 * 1024;
    private static final int MAX_METADATA_BYTES = 4 * 1024 * 1024;

    private ModDiscoverer() {
    }

    /** 一个 jar 的发现结果（解析成功时 {@link #mods} 非空）。 */
    static final class JarUnit {
        final Path path;
        final ModLoaderType loaderType;
        final List<ModMetadata> mods;
        final List<JarUnit> children = new ArrayList<JarUnit>();
        final String origin;
        int depth;

        JarUnit(final Path path, final ModLoaderType loaderType, final List<ModMetadata> mods) {
            this(path, loaderType, mods, path.getFileName().toString(), 0);
        }

        JarUnit(final Path path, final ModLoaderType loaderType, final List<ModMetadata> mods,
                final String origin, final int depth) {
            this.path = path;
            this.loaderType = loaderType;
            this.mods = mods;
            this.origin = origin;
            this.depth = depth;
        }
    }

    /** 单 jar 失败记录。 */
    static final class Failure {
        final Path jar;
        final String reason;

        Failure(final Path jar, final String reason) {
            this.jar = jar;
            this.reason = reason;
        }
    }

    /** 发现结果拥有本次扫描的临时归档，class loader 关闭后再释放。 */
    static final class Discovery implements AutoCloseable {
        final List<JarUnit> jars = new ArrayList<JarUnit>();
        final List<Failure> failures = new ArrayList<Failure>();
        private final Map<String, JarUnit> nestedByDigest = new LinkedHashMap<String, JarUnit>();
        private final Set<Path> tempJars = new LinkedHashSet<Path>();
        private Path cacheDir;
        private int nestedEntries;
        private long nestedBytes;

        private Path createTempJar() throws IOException {
            if (cacheDir == null) {
                cacheDir = Files.createTempDirectory("mcchajian-fabric-");
            }
            final Path path = Files.createTempFile(cacheDir, "nested-", ".jar");
            tempJars.add(path);
            return path;
        }

        private void deleteTempJar(final Path jar) throws IOException {
            Files.deleteIfExists(jar);
            tempJars.remove(jar);
        }

        @Override
        public void close() throws IOException {
            IOException failure = null;
            for (Path path : new ArrayList<Path>(tempJars)) {
                try {
                    deleteTempJar(path);
                } catch (IOException e) {
                    if (failure == null) failure = e;
                    else failure.addSuppressed(e);
                }
            }
            if (cacheDir != null && tempJars.isEmpty()) {
                try {
                    Files.deleteIfExists(cacheDir);
                    cacheDir = null;
                } catch (IOException e) {
                    failure = e;
                }
            }
            nestedByDigest.clear();
            if (failure != null) throw failure;
        }

        int modCount() {
            int total = 0;
            for (JarUnit jar : jars) {
                total += jar.mods.size();
            }
            return total;
        }
    }

    /** 扫描目录下所有 {@code *.jar}（不递归；按文件名排序保证确定性）。 */
    static Discovery discover(final Path modsDir) {
        final Discovery discovery = new Discovery();
        try {
            scanDirectory(modsDir, discovery);
            return discovery;
        } catch (RuntimeException | Error e) {
            try {
                discovery.close();
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    private static void scanDirectory(final Path modsDir, final Discovery discovery) {
        List<Path> jars = new ArrayList<Path>();
        try (java.util.stream.Stream<Path> stream = Files.list(modsDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT)
                            .endsWith(".jar"))
                    .forEach(jars::add);
        } catch (IOException e) {
            discovery.failures.add(new Failure(modsDir, "无法列出 mods 目录: " + e));
            return;
        }
        Collections.sort(jars);
        for (Path jar : jars) {
            try {
                parseJar(jar, discovery);
            } catch (ModException e) {
                discovery.failures.add(new Failure(jar, e.getMessage()));
            } catch (RuntimeException e) {
                discovery.failures.add(new Failure(jar, "解析元数据时异常: " + e));
            }
        }
    }

    // ------------------------------------------------------------------ per jar

    private static void parseJar(final Path jar, final Discovery discovery) {
        try (ZipFile zip = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            boolean hasFabric = zip.getEntry(FABRIC_METADATA) != null;
            boolean hasForge = zip.getEntry(FORGE_METADATA) != null;
            boolean hasNeoForge = zip.getEntry(NEOFORGE_METADATA) != null;
            if (hasFabric && (hasForge || hasNeoForge)) {
                throw new ModException("同时包含 " + FABRIC_METADATA + " 与 Forge/NeoForge 的 mods.toml，"
                        + "无法判定加载器（一个 jar 只能是一种元数据）");
            }
            if (hasFabric) {
                scanFabricJar(zip, jar, jar.getFileName().toString(), 0, discovery, jar, null);
            } else if (hasNeoForge) {
                discovery.jars.add(parseForgeJar(zip, jar, NEOFORGE_METADATA, ModLoaderType.NEOFORGE));
            } else if (hasForge) {
                discovery.jars.add(parseForgeJar(zip, jar, FORGE_METADATA, ModLoaderType.FORGE));
            } else {
                throw new ModException("未识别为模组 jar：缺少 " + FABRIC_METADATA + " / "
                        + FORGE_METADATA + " / " + NEOFORGE_METADATA);
            }
        } catch (IOException e) {
            throw new ModException("无法作为 zip/jar 打开: " + e);
        }
    }

    // ------------------------------------------------------------------ Fabric

    private static JarUnit scanFabricJar(final ZipFile zip, final Path jar, final String origin,
                                         final int depth, final Discovery discovery, final Path rootJar,
                                         final String digest) throws IOException {
        Object value = Json.parse(readEntry(zip, FABRIC_METADATA), FABRIC_METADATA + "@" + origin);
        Map<String, Object> root = Json.asObject(value, "<root>", FABRIC_METADATA);
        ModMetadata meta = parseFabricMetadata(root, jar, zip);
        Set<String> nestedEntries = new LinkedHashSet<String>();
        if (root.containsKey("jars")) {
            for (Object item : Json.asArray(root.get("jars"), "jars", FABRIC_METADATA)) {
                Map<String, Object> entry = Json.asObject(item, "jars[]", FABRIC_METADATA);
                nestedEntries.add(requireString(entry, "file", FABRIC_METADATA + " jars[]"));
            }
        }
        JarUnit unit = new JarUnit(jar, ModLoaderType.FABRIC, List.of(meta), origin, depth);
        discovery.jars.add(unit);
        if (digest != null) {
            discovery.nestedByDigest.put(digest, unit);
        }
        if (meta.serverSide()) {
            for (String entry : nestedEntries) {
                final String childOrigin = origin + "!/" + entry;
                try {
                    JarUnit child = scanNestedJar(zip, entry, childOrigin, depth + 1, discovery, rootJar);
                    if (child != null && !unit.children.contains(child)) {
                        unit.children.add(child);
                    }
                } catch (IOException | ModException e) {
                    discovery.failures.add(new Failure(rootJar, childOrigin + ": " + e.getMessage()));
                }
            }
        }
        return unit;
    }

    private static JarUnit scanNestedJar(final ZipFile zip, final String name, final String origin,
                                         final int depth, final Discovery discovery, final Path rootJar)
            throws IOException {
        // Lookup the exact ZIP entry. Never use the descriptor's path to name a filesystem output.
        ZipEntry entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory() || !name.endsWith(".jar")) {
            throw new ModException("jars[].file 必须指向存在的 .jar 文件");
        }
        if (depth > MAX_NESTED_DEPTH || discovery.nestedEntries >= MAX_NESTED_ENTRIES) {
            throw new ModException("嵌套 jar 超过最大深度或条目数");
        }
        discovery.nestedEntries++;
        long size = entry.getSize();
        if (size > MAX_NESTED_JAR_BYTES || size > MAX_NESTED_TOTAL_BYTES - discovery.nestedBytes) {
            throw new ModException("嵌套 jar 超过解包大小限制");
        }
        final Path staged = discovery.createTempJar();
        boolean keep = false;
        try {
            String digest = extractNestedJar(zip, entry, staged, discovery);
            if (discovery.nestedByDigest.containsKey(digest)) {
                JarUnit previous = discovery.nestedByDigest.get(digest);
                if (previous != null) {
                    previous.depth = Math.min(previous.depth, depth);
                }
                return previous;
            }
            try (ZipFile nested = new ZipFile(staged.toFile(), StandardCharsets.UTF_8)) {
                if (nested.getEntry(FABRIC_METADATA) == null) {
                    // Upstream ignores nested archives without Fabric metadata (Loom can generate it).
                    discovery.nestedByDigest.put(digest, null);
                    return null;
                }
                JarUnit child = scanFabricJar(nested, staged, origin, depth, discovery, rootJar, digest);
                keep = true;
                return child;
            }
        } finally {
            if (!keep) {
                discovery.deleteTempJar(staged);
            }
        }
    }

    private static String extractNestedJar(final ZipFile zip, final ZipEntry entry, final Path staged,
                                           final Discovery discovery) throws IOException {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e); // Required by every Java implementation.
        }
        final CRC32 crc = new CRC32();
        long size = 0;
        try (InputStream in = zip.getInputStream(entry); OutputStream out = Files.newOutputStream(staged)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                size += read;
                discovery.nestedBytes += read;
                if (size > MAX_NESTED_JAR_BYTES || discovery.nestedBytes > MAX_NESTED_TOTAL_BYTES) {
                    throw new ModException("嵌套 jar 超过解包大小限制");
                }
                crc.update(buffer, 0, read);
                digest.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        if (size != entry.getSize() || crc.getValue() != entry.getCrc()) {
            throw new ModException("嵌套 jar 的大小或 CRC 校验失败");
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static ModMetadata parseFabricMetadata(final Map<String, Object> root, final Path jar,
                                                    final ZipFile zip) {

        if (root.containsKey("schemaVersion")) {
            Object schema = root.get("schemaVersion");
            if (!(schema instanceof Long) || ((Long) schema).longValue() != 1L) {
                throw new ModException(FABRIC_METADATA + ": 不支持的 schemaVersion=" + schema
                        + "（本实现支持 1）");
            }
        }

        String id = requireString(root, "id", FABRIC_METADATA);
        if (!id.matches("[a-z0-9_.-]+")) {
            throw new ModException(FABRIC_METADATA + ": 非法 mod id '" + id
                    + "'（Fabric 规定为小写字母/数字/下划线/点/连字符）");
        }
        String version = resolveVersion(requireString(root, "version", FABRIC_METADATA),
                zip, FABRIC_METADATA);
        String name = root.containsKey("name")
                ? Json.asString(root.get("name"), "name", FABRIC_METADATA) : id;
        String description = root.containsKey("description")
                ? Json.asString(root.get("description"), "description", FABRIC_METADATA) : "";

        String environment = "*";
        if (root.containsKey("environment")) {
            String raw = Json.asString(root.get("environment"), "environment", FABRIC_METADATA)
                    .trim().toLowerCase(java.util.Locale.ROOT);
            if (raw.equals("*") || raw.equals("client") || raw.equals("server")) {
                environment = raw;
            } else if (raw.equals("both") || raw.equals("universal")) {
                environment = "*";
            } else {
                throw new ModException(FABRIC_METADATA + ": 非法 environment '" + raw
                        + "'（期望 * / client / server）");
            }
        }

        ModMetadata meta = new ModMetadata(ModLoaderType.FABRIC, jar, FABRIC_METADATA,
                id, version, name, description, environment, null, null);

        parseFabricEntrypoints(root.get("entrypoints"), meta);
        parseFabricMixins(root.get("mixins"), meta, zip);
        parseFabricDepends(root.get("depends"), meta);
        if (root.get("provides") != null) {
            for (Object raw : Json.asArray(root.get("provides"), "provides", FABRIC_METADATA)) {
                String alias = Json.asString(raw, "provides[]", FABRIC_METADATA);
                if (alias.isBlank()) throw new ModException("fabric.mod.json: provides[] 不能为空");
                meta.provides.add(alias);
            }
        }
        for (String key : root.keySet()) {
            switch (key) {
                case "schemaVersion":
                case "id":
                case "version":
                case "name":
                case "description":
                case "authors":
                case "contributors":
                case "contact":
                case "license":
                case "icon":
                case "environment":
                case "entrypoints":
                case "mixins":
                case "depends":
                case "recommends":
                case "suggests":
                case "breaks":
                case "conflicts":
                case "custom":
                case "jars":
                    break;
                case "accessWidener": {
                    String file = Json.asString(root.get("accessWidener"), "accessWidener",
                            FABRIC_METADATA);
                    if (file.isBlank()) {
                        throw new ModException(FABRIC_METADATA + ": accessWidener 不能为空");
                    }
                    if (zip.getEntry(file) == null) {
                        throw new ModException(FABRIC_METADATA + ": accessWidener 声明的文件 '"
                                + file + "' 在 jar 中不存在");
                    }
                    meta.accessWidener = file;
                    meta.notes.add("accessWidener " + file + "（服务端启动时按命名空间解析/应用）");
                    break;
                }
                case "languageAdapters":
                    meta.notes.add("languageAdapters 未支持（只支持默认 Java 入口点）");
                    break;
                default:
                    meta.notes.add("忽略未知 fabric.mod.json 键 '" + key + "'");
                    break;
            }
        }
        if (root.containsKey("recommends") || root.containsKey("suggests")) {
            meta.notes.add("recommends/suggests 未校验（只校验 depends）");
        }
        if (root.containsKey("breaks") || root.containsKey("conflicts")) {
            meta.notes.add("breaks/conflicts 未校验（v1 不做冲突检测）");
        }
        return meta;
    }

    private static void parseFabricEntrypoints(final Object value, final ModMetadata meta) {
        if (value == null) {
            return;
        }
        Map<String, Object> entrypoints = Json.asObject(value, "entrypoints", FABRIC_METADATA);
        for (Map.Entry<String, Object> entry : entrypoints.entrySet()) {
            String kind = entry.getKey();
            List<String> target;
            if (kind.equals("main")) {
                target = meta.entrypointsMain;
            } else if (kind.equals("server")) {
                target = meta.entrypointsServer;
            } else if (kind.equals("client")) {
                target = meta.entrypointsClient;
            } else if (kind.equals("mm_kilt:early_risers") || kind.equals("fabric-asm:early_risers")) {
                target = meta.entrypointsEarlyRisers;
            } else {
                meta.notes.add("忽略未知 entrypoints 分组 '" + kind + "'");
                continue;
            }
            for (String className : parseEntrypointList(entry.getValue(), "entrypoints." + kind, meta)) {
                target.add(className);
            }
        }
    }

    private static List<String> parseEntrypointList(final Object value, final String what,
                                                    final ModMetadata meta) {
        List<String> out = new ArrayList<String>();
        for (Object item : Json.asArray(value, what, FABRIC_METADATA)) {
            if (item instanceof String) {
                out.add((String) item);
                continue;
            }
            Map<String, Object> object = Json.asObject(item, what + "[]", FABRIC_METADATA);
            String adapter = object.containsKey("adapter")
                    ? Json.asString(object.get("adapter"), what + "[].adapter", FABRIC_METADATA) : "default";
            if (!adapter.equals("default")) {
                meta.notes.add(what + ": language adapter '" + adapter + "' 未支持，条目被忽略");
                continue;
            }
            String className = requireString(object, "value", what + "[]");
            out.add(className);
        }
        return out;
    }

    private static void parseFabricMixins(final Object value, final ModMetadata meta, final ZipFile zip) {
        if (value == null) {
            return;
        }
        for (Object item : Json.asArray(value, "mixins", FABRIC_METADATA)) {
            String configEntry;
            String mixinEnvironment = null;
            if (item instanceof String) {
                configEntry = (String) item;
            } else {
                Map<String, Object> object = Json.asObject(item, "mixins[]", FABRIC_METADATA);
                configEntry = requireString(object, "config", "mixins[]");
                if (object.containsKey("environment")) {
                    mixinEnvironment = Json.asString(object.get("environment"), "mixins[].environment",
                            FABRIC_METADATA);
                }
            }
            if (mixinEnvironment != null && mixinEnvironment.equalsIgnoreCase("client")) {
                meta.notes.add("mixin 配置 " + configEntry + " 声明 client 环境，服务端跳过");
                continue;
            }
            if (zip.getEntry(configEntry) == null) {
                throw new ModException(FABRIC_METADATA + ": mixins 声明的配置 '" + configEntry
                        + "' 在 jar 中不存在");
            }
            meta.mixinConfigs.add(configEntry);
        }
    }

    private static void parseFabricDepends(final Object value, final ModMetadata meta) {
        if (value == null) {
            return;
        }
        Map<String, Object> depends = Json.asObject(value, "depends", FABRIC_METADATA);
        for (Map.Entry<String, Object> entry : depends.entrySet()) {
            List<String> predicates = new ArrayList<String>();
            Object raw = entry.getValue();
            if (raw instanceof String) {
                predicates.add((String) raw);
            } else if (raw instanceof List) {
                for (Object element : Json.asArray(raw, "depends." + entry.getKey(), FABRIC_METADATA)) {
                    predicates.add(Json.asString(element, "depends." + entry.getKey() + "[]",
                            FABRIC_METADATA));
                }
            } else {
                throw new ModException(FABRIC_METADATA + ": depends." + entry.getKey()
                        + " 必须是字符串或字符串数组");
            }
            if (predicates.isEmpty()) {
                predicates.add("");
            }
            meta.depends.put(entry.getKey(), predicates);
        }
    }

    // ------------------------------------------------------------------ Forge / NeoForge

    private static JarUnit parseForgeJar(final ZipFile zip, final Path jar, final String metadataEntry,
                                         final ModLoaderType loaderType) throws IOException {
        String text = readEntry(zip, metadataEntry);
        Map<String, Object> root = Toml.parse(text, metadataEntry + "@" + jar.getFileName());
        String modLoader = root.containsKey("modLoader")
                ? tomlString(root.get("modLoader"), "modLoader", metadataEntry) : null;
        String loaderVersion = root.containsKey("loaderVersion")
                ? tomlString(root.get("loaderVersion"), "loaderVersion", metadataEntry) : null;
        final String unresolvedLoaderVersion;
        if (loaderVersion != null && loaderVersion.contains("${")) {
            // 构建期占位符（Gradle 未替换）：无法做版本校验，明确记录而不是猜。
            unresolvedLoaderVersion = loaderVersion;
            loaderVersion = null;
        } else {
            unresolvedLoaderVersion = null;
        }
        if (modLoader != null && !modLoader.equals("javafml")) {
            throw new ModException(metadataEntry + ": modLoader='" + modLoader
                    + "' 不受支持（本实现只支持 javafml 的注解扫描 + 直接构造）");
        }
        List<Map<String, Object>> modsList = arrayOfTables(root.get("mods"));
        if (modsList.isEmpty()) {
            throw new ModException(metadataEntry + ": 缺少 [[mods]] 条目");
        }
        Map<String, List<Map<String, Object>>> dependencies = parseForgeDependencies(
                root.get("dependencies"), metadataEntry);
        List<String> mixinConfigs = parseForgeMixins(root.get("mixins"), metadataEntry, zip);

        List<ModMetadata> mods = new ArrayList<ModMetadata>();
        for (Object item : modsList) {
            if (!(item instanceof Map)) {
                throw new ModException(metadataEntry + ": [[mods]] 条目不是 table");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> table = (Map<String, Object>) item;
            String modId = requireTomlString(table, "modId", metadataEntry);
            if (modId.isEmpty()) {
                throw new ModException(metadataEntry + ": [[mods]] modId 不能为空");
            }
            String version = table.containsKey("version")
                    ? tomlString(table.get("version"), "version", metadataEntry) : "unknown";
            version = resolveVersion(version, zip, metadataEntry);
            String displayName = table.containsKey("displayName")
                    ? tomlString(table.get("displayName"), "displayName", metadataEntry) : modId;
            String description = table.containsKey("description")
                    ? tomlString(table.get("description"), "description", metadataEntry) : "";
            ModMetadata meta = new ModMetadata(loaderType, jar, metadataEntry, modId, version,
                    displayName, description, "*", loaderVersion, modLoader);
            if (unresolvedLoaderVersion != null) {
                meta.notes.add("loaderVersion 占位符未解析（" + unresolvedLoaderVersion
                        + "），跳过 loader 版本校验");
            }
            for (String config : mixinConfigs) {
                if (!meta.mixinConfigs.contains(config)) {
                    meta.mixinConfigs.add(config);
                }
            }
            List<Map<String, Object>> deps = dependencies.get(modId);
            if (deps != null) {
                for (Map<String, Object> dep : deps) {
                    applyForgeDependency(meta, dep, metadataEntry);
                }
            }
            if (table.containsKey("updateJSONURL") || table.containsKey("displayTest")) {
                meta.notes.add("Forge 展示/更新字段（updateJSONURL/displayTest）不影响加载");
            }
            mods.add(meta);
        }
        return new JarUnit(jar, loaderType, mods);
    }

    private static Map<String, List<Map<String, Object>>> parseForgeDependencies(
            final Object value, final String metadataEntry) {
        Map<String, List<Map<String, Object>>> out = new java.util.LinkedHashMap<String, List<Map<String, Object>>>();
        if (value == null) {
            return out;
        }
        if (!(value instanceof Map)) {
            throw new ModException(metadataEntry + ": 'dependencies' 不是 table");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> deps = (Map<String, Object>) value;
        for (Map.Entry<String, Object> entry : deps.entrySet()) {
            List<Map<String, Object>> rows = arrayOfTables(entry.getValue());
            out.put(entry.getKey(), rows);
        }
        return out;
    }

    private static void applyForgeDependency(final ModMetadata meta, final Map<String, Object> dep,
                                             final String metadataEntry) {
        String depId = requireTomlString(dep, "modId", metadataEntry);
        if (depId.isEmpty()) {
            throw new ModException(metadataEntry + ": 依赖条目缺 modId");
        }
        boolean mandatory = true;
        if (dep.containsKey("mandatory")) {
            Object raw = dep.get("mandatory");
            if (!(raw instanceof Boolean)) {
                throw new ModException(metadataEntry + ": dependencies." + depId
                        + ".mandatory 必须是布尔值");
            }
            mandatory = ((Boolean) raw).booleanValue();
        }
        String range = dep.containsKey("versionRange")
                ? tomlString(dep.get("versionRange"), "versionRange", metadataEntry) : "";
        String side = dep.containsKey("side")
                ? tomlString(dep.get("side"), "side", metadataEntry).toUpperCase(java.util.Locale.ROOT)
                : "BOTH";
        if (side.equals("CLIENT")) {
            meta.notes.add("依赖 " + depId + " 仅 CLIENT 侧，服务端忽略");
            return;
        }
        List<String> predicates = meta.depends.get(depId);
        if (predicates == null) {
            predicates = new ArrayList<String>();
            meta.depends.put(depId, predicates);
        }
        predicates.add(range);
        if (!mandatory) {
            meta.optionalDeps.add(depId);
        }
        if (dep.containsKey("ordering")) {
            String ordering = tomlString(dep.get("ordering"), "ordering", metadataEntry);
            if (!ordering.equalsIgnoreCase("NONE")) {
                meta.notes.add("依赖 " + depId + " ordering=" + ordering + " 未实现（只按依赖拓扑排序）");
            }
        }
    }

    private static List<String> parseForgeMixins(final Object value, final String metadataEntry,
                                                 final ZipFile zip) {
        List<String> configs = new ArrayList<String>();
        if (value == null) {
            return configs;
        }
        for (Map<String, Object> row : arrayOfTables(value)) {
            if (!row.containsKey("config")) {
                throw new ModException(metadataEntry + ": [[mixins]] 条目缺少 config");
            }
            String config = tomlString(row.get("config"), "config", metadataEntry);
            if (zip.getEntry(config) == null) {
                throw new ModException(metadataEntry + ": [[mixins]] 声明的配置 '" + config
                        + "' 在 jar 中不存在");
            }
            configs.add(config);
        }
        return configs;
    }

    // ------------------------------------------------------------------ shared helpers

    private static String resolveVersion(final String raw, final ZipFile zip, final String where) {
        if (raw == null || !raw.contains("${")) {
            return raw;
        }
        String manifestVersion = readManifestVersion(zip);
        String resolved = raw.replace("${file.jarVersion}", manifestVersion == null ? "" : manifestVersion);
        if (resolved.contains("${")) {
            throw new ModException(where + ": 版本占位符无法解析: " + raw
                    + "（jar manifest 缺 Implementation-Version）");
        }
        return resolved;
    }

    private static String readManifestVersion(final ZipFile zip) {
        try {
            String manifest = readEntryOrNull(zip, "META-INF/MANIFEST.MF");
            if (manifest == null) {
                return null;
            }
            for (String line : manifest.split("\r\n|\r|\n")) {
                if (line.regionMatches(true, 0, "Implementation-Version:", 0, 23)) {
                    return line.substring(23).trim();
                }
            }
        } catch (IOException ignored) {
            // 版本占位符解析失败会在调用方给出明确错误
        }
        return null;
    }

    private static String requireString(final Map<String, Object> map, final String key,
                                        final String source) {
        if (!map.containsKey(key)) {
            throw new ModException(source + ": 缺少必填字段 '" + key + "'");
        }
        return Json.asString(map.get(key), key, source);
    }

    private static String requireTomlString(final Map<String, Object> map, final String key,
                                            final String source) {
        if (!map.containsKey(key)) {
            throw new ModException(source + ": 缺少必填字段 '" + key + "'");
        }
        return tomlString(map.get(key), key, source);
    }

    private static String tomlString(final Object value, final String key, final String source) {
        if (!(value instanceof String)) {
            throw new ModException(source + ": '" + key + "' 必须是字符串");
        }
        return (String) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> arrayOfTables(final Object value) {
        if (value == null) {
            return Collections.emptyList();
        }
        if (!(value instanceof List)) {
            throw new ModException("期望 array-of-tables，实际是 " + Json.describeType(value));
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Object item : (List<Object>) value) {
            if (!(item instanceof Map)) {
                throw new ModException("array-of-tables 中含非 table 元素");
            }
            out.add((Map<String, Object>) item);
        }
        return out;
    }

    static String readEntry(final ZipFile zip, final String name) throws IOException {
        String text = readEntryOrNull(zip, name);
        if (text == null) {
            throw new ModException("jar 中缺少 " + name);
        }
        return text;
    }

    static String readEntryOrNull(final ZipFile zip, final String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) {
            return null;
        }
        if (entry.getSize() > MAX_METADATA_BYTES) {
            throw new ModException(name + ": 元数据超过大小限制");
        }
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, (int) entry.getSize()));
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (out.size() + read > MAX_METADATA_BYTES) {
                    throw new ModException(name + ": 元数据超过大小限制");
                }
                out.write(buffer, 0, read);
            }
            String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                text = text.substring(1);
            }
            return text;
        }
    }

    /** 列出 jar 内的 class entry（内部名，排序）。 */
    static List<String> listClassEntries(final ZipFile zip) {
        List<String> names = new ArrayList<String>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.isDirectory() && entry.getName().endsWith(".class")
                    && !entry.getName().startsWith("META-INF/")) {
                names.add(entry.getName().substring(0, entry.getName().length() - 6));
            }
        }
        Collections.sort(names);
        return names;
    }
}
