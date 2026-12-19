package com.mcchajian.rt.mixin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 第 62 轮：Fabric/Sponge {@code *.refmap.json} 支持（named -> 目标命名空间的成员重映射）。
 *
 * <p>真实模组（fish-of-thieves、graveyard、streams 等）的 mixin 注解里仍保留 named
 * （Mojmap）方法名（如 {@code @Inject(method = "getDrops")}），编译产物带 refmap 把
 * named 成员映射到 intermediary（如 {@code Lnet/minecraft/class_4970;method_9560(...)}）。
 * 我们的扫描器直接读注解字符串；未重映射时这些 spec 在影子树（intermediary 类/方法名）里
 * 匹配不到（{@code @Inject injection point not found} / {@code @Shadow not found}）。本类读取
 * refmap 并在扫描期把 {@code method} 参数与 {@code @At(target=...)} 映射为目标命名空间引用。</p>
 *
 * <p>refmap 结构（Fabric Loom）：</p>
 * <pre>
 * {
 *   "mappings": {
 *     "com/example/mixin/MixinFoo": { "namedMember": "Lnet/minecraft/class_1;method_2(...)..." }
 *   },
 *   "data": { "named:intermediary": { "com/example/mixin/MixinFoo": { ... } } }
 * }
 * </pre>
 * 值可以是 {@code Lowner;name(desc)ret}（方法）、{@code Lowner;name:desc}（字段）、
 * {@code name(desc)ret} / {@code name:desc}（无 owner）或裸名。键除简单名外还可能是完整
 * named 引用（{@code Lowner;name(...)} / {@code owner.Class.name(...)} /
 * {@code owner.Class.field:desc}）。本类解析这些形态并建立按归一化 owner+name+desc 的索引。
 */
public final class Refmap {

    /** 每个 mixin（内部名，如 {@code com/foo/MixinBar}）的成员映射。 */
    private final Map<String, MixinMap> perMixin;
    private final String source;

    private Refmap(final Map<String, MixinMap> perMixin, final String source) {
        this.perMixin = perMixin;
        this.source = source;
    }

    public String source() {
        return source;
    }

    /** 读取 {@code config.refmap()} 指向的 jar 条目；配置无 refmap 或条目缺失返回 null。 */
    public static Refmap load(final Path jar, final MixinConfig config) {
        final String refmap = config.refmap();
        if (refmap == null || refmap.isEmpty()) {
            return null;
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = findEntry(zip, config);
            if (entry == null) {
                return null;
            }
            final String text = readEntry(zip, entry);
            return parse(text, config.sourceEntry() + ":" + entry.getName());
        } catch (IOException e) {
            return null;
        }
    }

    private static ZipEntry findEntry(final ZipFile zip, final MixinConfig config) {
        final String refmap = config.refmap().replace('\\', '/');
        ZipEntry entry = zip.getEntry(refmap);
        if (entry != null) {
            return entry;
        }
        final String source = config.sourceEntry();
        final int slash = source.lastIndexOf('/');
        if (slash > 0) {
            entry = zip.getEntry(source.substring(0, slash + 1) + refmap);
            if (entry != null) {
                return entry;
            }
        }
        final String base = refmap.substring(refmap.lastIndexOf('/') + 1);
        java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry candidate = entries.nextElement();
            if (!candidate.isDirectory() && candidate.getName().endsWith("/" + base)) {
                return candidate;
            }
        }
        return null;
    }

    private static String readEntry(final ZipFile zip, final ZipEntry entry) throws IOException {
        try (java.io.InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 解析 refmap JSON。 */
    public static Refmap parse(final String json, final String source) {
        final Object rootObj = MixinConfigParser.parseJson(json);
        if (!(rootObj instanceof Map)) {
            throw new MixinException("refmap " + source + ": root must be a JSON object");
        }
        @SuppressWarnings("unchecked")
        final Map<String, Object> root = (Map<String, Object>) rootObj;
        final Map<String, Map<String, String>> raw = new LinkedHashMap<String, Map<String, String>>();
        collectSection(root.get("mappings"), raw);
        final Object data = root.get("data");
        if (data instanceof Map) {
            for (Object section : ((Map<?, ?>) data).values()) {
                collectSection(section, raw);
            }
        }
        final Map<String, MixinMap> perMixin = new LinkedHashMap<String, MixinMap>();
        for (Map.Entry<String, Map<String, String>> entry : raw.entrySet()) {
            perMixin.put(entry.getKey().replace('.', '/'), new MixinMap(entry.getValue()));
        }
        return new Refmap(perMixin, source);
    }

    @SuppressWarnings("unchecked")
    private static void collectSection(final Object section,
                                       final Map<String, Map<String, String>> out) {
        if (!(section instanceof Map)) {
            return;
        }
        for (Map.Entry<String, Object> mixin : ((Map<String, Object>) section).entrySet()) {
            if (!(mixin.getValue() instanceof Map)) {
                continue;
            }
            final Map<String, String> target = out.computeIfAbsent(
                    mixin.getKey().replace('.', '/'), key -> new LinkedHashMap<String, String>());
            for (Map.Entry<String, Object> member : ((Map<String, Object>) mixin.getValue()).entrySet()) {
                if (member.getValue() instanceof String) {
                    target.putIfAbsent(member.getKey(), (String) member.getValue());
                }
            }
        }
    }

    /** 该 mixin 的映射表（无则 null）。 */
    public Map<String, String> forMixin(final String mixinFqn) {
        final MixinMap map = perMixin.get(mixinFqn.replace('.', '/'));
        return map == null ? null : map.raw;
    }

    // ------------------------------------------------------------------ API

    /**
     * 重映射 {@code @Inject/@ModifyVariable} 的 method 名（+可选内联 desc）。
     * 返回 {@code {name, desc}}；无需/无法映射返回 null（调用方保留原值）。
     */
    public static String[] remapMethod(final Map<String, String> remap, final String name,
                                       final String desc) {
        if (remap == null || name == null || name.isEmpty()) {
            return null;
        }
        if ("*".equals(name) || name.indexOf('*') >= 0 || name.startsWith("<")
                || name.startsWith("method_") || name.startsWith("field_")) {
            return null;
        }
        final MixinMap map = new MixinMap(remap);
        final String keyNameDesc = name + (desc == null ? "" : desc);
        String value = map.byNameDesc.get(keyNameDesc);
        if (value == null && desc != null && !desc.isEmpty()) {
            value = map.byName.get(name);
        }
        if (value == null && (desc == null || desc.isEmpty())) {
            value = map.byName.get(name);
        }
        if (value == null) {
            return null;
        }
        final Ref ref = parseRef(value);
        if (ref != null && ref.method) {
            if (desc == null || desc.isEmpty()) {
                return new String[] {ref.name, ref.desc};
            }
            return new String[] {ref.name, ref.desc.isEmpty() ? desc : ref.desc};
        }
        if (ref != null && !ref.method) {
            return null; // 字段映射不能当方法名用
        }
        // 裸映射（无描述符）：只替换名字，保留注解 desc。
        final String trimmed = value.trim();
        if (trimmed.startsWith("L") && trimmed.indexOf(';') >= 0) {
            return null;
        }
        return new String[] {trimmed, desc == null ? "" : desc};
    }

    /**
     * 重映射 {@code @At(target = "...")} 的方法引用。命中返回目标命名空间的
     * {@code Lowner;name(desc)ret}（或保留原 owner）；未命中返回 null。
     */
    public static String remapAtTarget(final Map<String, String> remap, final String rawTarget) {
        if (remap == null || rawTarget == null || rawTarget.isEmpty()) {
            return null;
        }
        final MixinMap map = new MixinMap(remap);
        final Ref raw = parseRef(rawTarget);
        String value = map.direct.get(rawTarget);
        if (value == null && raw != null && raw.method) {
            value = map.byOwnerNameDesc.get(raw.normKey());
            if (value == null) {
                value = map.byNameDesc.get(raw.name + raw.desc);
            }
            if (value == null) {
                value = map.byName.get(raw.name);
            }
        }
        if (value == null) {
            return null;
        }
        final Ref mapped = parseRef(value);
        if (mapped == null || !mapped.method) {
            return null;
        }
        String owner = mapped.owner;
        if (owner == null && raw != null) {
            owner = raw.owner;
        }
        if (owner == null) {
            return null;
        }
        return "L" + owner + ";" + mapped.name + mapped.desc;
    }

    // ------------------------------------------------------------------ internals

    /** 归一化成员引用。{@code method=true} 时 desc 为 {@code (args)ret}；字段为 {@code :type} 的类型部分。 */
    private static final class Ref {
        final String owner; // internal slashes or null
        final String name;
        final String desc;
        final boolean method;

        Ref(final String owner, final String name, final String desc, final boolean method) {
            this.owner = owner;
            this.name = name;
            this.desc = desc;
            this.method = method;
        }

        String normKey() {
            return (owner == null ? "" : owner) + "#" + name + desc;
        }
    }

    /** 解析 {@code Lowner;name(desc)ret} / {@code name(desc)ret} / {@code owner.name(desc)ret} / 字段形。 */
    private static Ref parseRef(final String rawValue) {
        if (rawValue == null) {
            return null;
        }
        final String raw = rawValue.trim();
        if (raw.isEmpty()) {
            return null;
        }
        final int paren = raw.indexOf('(');
        if (paren >= 0) {
            final String head = raw.substring(0, paren);
            final String desc = raw.substring(paren);
            return splitHead(head, desc, true);
        }
        final int colon = raw.indexOf(':');
        if (colon > 0) {
            final String head = raw.substring(0, colon);
            final String desc = raw.substring(colon + 1);
            return splitHead(head, desc, false);
        }
        return new Ref(null, raw, "", false);
    }

    private static Ref splitHead(final String headRaw, final String desc, final boolean method) {
        String head = headRaw;
        String owner = null;
        if (head.startsWith("L") && head.indexOf(';') > 1) {
            final int semi = head.indexOf(';');
            owner = head.substring(1, semi);
            head = head.substring(semi + 1);
        } else {
            final int dot = head.lastIndexOf('.');
            if (dot > 0) {
                owner = head.substring(0, dot).replace('.', '/');
                head = head.substring(dot + 1);
            }
        }
        head = head.trim();
        if (head.isEmpty()) {
            return null;
        }
        return new Ref(owner, head, desc, method);
    }

    /** 索引视图：由 raw 条目构建（每次调用重建；映射表通常 < 100 条）。 */
    private static final class MixinMap {
        final Map<String, String> raw;
        final Map<String, String> direct;
        final Map<String, String> byName = new LinkedHashMap<String, String>();
        final Map<String, String> byNameDesc = new LinkedHashMap<String, String>();
        final Map<String, String> byOwnerNameDesc = new LinkedHashMap<String, String>();

        MixinMap(final Map<String, String> raw) {
            this.raw = raw;
            this.direct = raw;
            for (Map.Entry<String, String> entry : raw.entrySet()) {
                final String key = entry.getKey();
                final Ref ref = parseRef(key);
                if (ref != null && ref.method) {
                    byNameDesc.putIfAbsent(ref.name + ref.desc, entry.getValue());
                    if (ref.owner != null) {
                        byOwnerNameDesc.putIfAbsent(ref.normKey(), entry.getValue());
                    }
                } else if (key.indexOf('(') < 0 && key.indexOf(':') < 0
                        && key.indexOf('.') < 0 && key.indexOf('/') < 0) {
                    byName.putIfAbsent(key, entry.getValue());
                }
            }
        }
    }
}
