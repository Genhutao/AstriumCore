package com.mcchajian.rt.mod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Minecraft 命名空间：影子树的三套命名（P2-03）。
 *
 * <p>真实模组 jar 是按<b>构建期映射命名空间</b>编译出来的，类引用直接写死在常量池里：</p>
 * <ul>
 *   <li>Fabric 模组 = <b>intermediary</b>（{@code net/minecraft/class_1234}、{@code method_5678}）；</li>
 *   <li>Forge/MCP 模组 = <b>SRG</b>（{@code net/minecraft/src/C_1234_}、{@code m_5678_}）；</li>
 *   <li>开发环境 / Paper 插件 = <b>named</b>（{@code net/minecraft.world.level.Level}）。</li>
 * </ul>
 *
 * <p>本类只做两件廉价的事：从 jar 常量池<b>按字节搜索</b>命名标记判定命名空间（不加载类、不建
 * class loader、不读完整 jar），以及把命名空间映射到影子树目录名。判定结果按 jar 缓存。</p>
 *
 * <p><b>为什么不用 ASM</b>：只需要"这个 jar 有没有出现某某前缀"这一个布尔/计数结论；直接扫
 * class 字节里的常量池 Utf8 文本（ISO-8859-1 单字节映射，不会误判）比解析常量池快一个量级，
 * 也不需要 ASM 在默认（无模组）启动时进 classpath。</p>
 */
final class ShadowNamespace {

    /** 影子树命名空间。{@code named} 是宿主默认树，另两套按需懒加载。 */
    enum Kind {
        NAMED("named"),
        INTERMEDIARY("intermediary"),
        SRG("srg");

        private final String suffix;

        Kind(final String suffix) {
            this.suffix = suffix;
        }

        /** 影子树目录名的后缀（{@code classes-real-<suffix>}）。 */
        String suffix() {
            return suffix;
        }
    }

    private static final String MARK_INTERMEDIARY = "net/minecraft/class_";
    private static final String MARK_SRG = "net/minecraft/src/C_";
    private static final Map<Path, Kind> CACHE = new LinkedHashMap<Path, Kind>();

    private ShadowNamespace() {
    }

    /**
     * 判定一个模组 jar 的命名空间。
     *
     * <p>计数规则：只要出现 intermediary 标记就是 intermediary（Fabric 模组也可能引用
     * {@code net/minecraft/server/MinecraftServer} 这类<b>未混淆类</b>，它们在三种命名空间里
     * 同名，不能据此判成 named）；没有任何 {@code class_}/{@code src/C_} 标记才是 named。</p>
     */
    static Kind detect(final Path jar) {
        final Path key = jar.toAbsolutePath().normalize();
        final Kind cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        final Kind kind = detectUncached(key);
        CACHE.put(key, kind);
        return kind;
    }

    /** 清空缓存（模组热重载/关闭时）。 */
    static void clearCache() {
        CACHE.clear();
    }

    private static Kind detectUncached(final Path jar) {
        int intermediary = 0;
        int srg = 0;
        try (ZipFile zip = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            final Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")
                        || entry.getName().startsWith("META-INF/")) {
                    continue;
                }
                final byte[] bytes;
                try {
                    bytes = readAll(zip, entry);
                } catch (IOException ignored) {
                    continue;
                }
                // Constant-pool Utf8 entries are stored verbatim; a single-byte view is enough for
                // these pure-ASCII markers and never splits a marker across a byte boundary.
                final String text = new String(bytes, StandardCharsets.ISO_8859_1);
                if (text.indexOf(MARK_INTERMEDIARY) >= 0) {
                    intermediary++;
                }
                if (text.indexOf(MARK_SRG) >= 0) {
                    srg++;
                }
            }
        } catch (IOException ignored) {
            // 坏 jar 由 ModDiscoverer 报明确错误；这里按 named 兜底（不额外制造失败）。
            return Kind.NAMED;
        }
        if (intermediary > 0) {
            return Kind.INTERMEDIARY;
        }
        if (srg > 0) {
            return Kind.SRG;
        }
        return Kind.NAMED;
    }

    private static byte[] readAll(final ZipFile zip, final ZipEntry entry) throws IOException {
        try (java.io.InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }
}
