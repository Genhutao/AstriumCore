package com.mcchajian.rt.mod;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 三命名空间影子树的<b>懒加载</b>层（P2-03）。
 *
 * <p>默认（named）树沿用原有单树路径：宿主在 JVM 创建前把 {@code classes-real-named} 放进
 * classpath，模组加载器只额外维护一个 {@link ModMixinBinder}。intermediary / SRG 两套树<b>不</b>
 * 进 classpath，也<b>不</b>在启动时打开：只有真的出现该命名空间的模组 jar（
 * {@link ShadowNamespace#detect}）时，才为它建一个独立的 {@code ShadowClassLoader}（父 = 宿主
 * classloader）。</p>
 *
 * <p>因此内存增量 = 该命名空间<b>实际被加载</b>的类，而不是整棵树：</p>
 * <ul>
 *   <li>默认启动（没有模组能力）：本类连实例都不会创建，零 classpath 条目、零磁盘读取；</li>
 *   <li>只有 named 模组：只创建 named 树（与改动前完全一致），另外两套目录<b>从不打开</b>；</li>
 *   <li>出现 intermediary 模组：只为 intermediary 树建 loader；SRG 树仍不打开。</li>
 * </ul>
 *
 * <p>目录解析：named 树用 {@link ModLoader#resolveShadowRoot()}（property &gt; env &gt; classpath
 * &gt; 仓库默认路径）。其它命名空间优先 {@code -Dmcchajian.shadow.dir.<ns>} /
 * {@code MCCHAJIAN_SHADOW_DIR_<NS>}；没有显式配置时用 named 目录的同级兄弟目录
 * （{@code classes-real-named} -&gt; {@code classes-real-intermediary} / {@code classes-real-srg}）。</p>
 */
final class NamespaceShadowLayers implements Closeable {

    /** 系统属性前缀：{@code -Dmcchajian.shadow.dir.<ns>=<dir>}。 */
    static final String PROP_PREFIX = "mcchajian.shadow.dir.";
    /** 环境变量前缀：{@code MCCHAJIAN_SHADOW_DIR_<NS>}。 */
    static final String ENV_PREFIX = "MCCHAJIAN_SHADOW_DIR_";

    /** 一个已打开的命名空间层。{@code binder == null} 表示目录缺失（模组会拿到明确失败原因）。 */
    private static final class Layer {
        final ShadowNamespace.Kind kind;
        final Path root;
        ModMixinBinder binder;
        String error;

        Layer(final ShadowNamespace.Kind kind, final Path root) {
            this.kind = kind;
            this.root = root;
        }
    }

    private final Path namedRoot;
    private final Map<ShadowNamespace.Kind, Layer> layers =
            new LinkedHashMap<ShadowNamespace.Kind, Layer>();
    private boolean closed;

    NamespaceShadowLayers(final Path namedRoot) {
        this.namedRoot = namedRoot;
    }

    /** named 树根（宿主已放进 classpath 的那套）；null = 宿主没提供。 */
    Path namedRoot() {
        return namedRoot;
    }

    /** 某个命名空间解析出的树根目录；null = 还没请求过，或目录缺失。 */
    Path rootOf(final ShadowNamespace.Kind kind) {
        final Layer layer = layers.get(kind);
        return layer == null ? null : layer.root;
    }

    /**
     * 确保某个命名空间的树已打开（幂等，一次运行内只打开一次）。
     *
     * @return 该命名空间的 shadow class loader；目录缺失时返回 null 并把原因记到 {@link #errorOf}
     */
    ModMixinBinder ensure(final ShadowNamespace.Kind kind) {
        if (closed) {
            return null;
        }
        Layer layer = layers.get(kind);
        if (layer == null) {
            layer = new Layer(kind, resolveRoot(kind));
            layers.put(kind, layer);
            if (layer.root == null) {
                layer.error = "影子树目录未配置/未找到（" + PROP_PREFIX + kind.suffix()
                        + " / " + ENV_PREFIX + kind.suffix().toUpperCase()
                        + " / classes-real-" + kind.suffix() + "）";
                return null;
            }
            try {
                layer.binder = kind == ShadowNamespace.Kind.NAMED
                        ? ModMixinBinder.open(layer.root) : ModMixinBinder.openNamespace(layer.root);
            } catch (Throwable t) {
                layer.error = "打开影子树失败: " + describe(t);
                System.out.println("[mod] ERROR shadow-ns=" + kind.suffix() + " " + layer.error
                        + " root=" + layer.root);
                return null;
            }
        }
        return layer.binder;
    }

    /** 目录缺失/打开失败的明确原因；null = 没试过或正常。 */
    String errorOf(final ShadowNamespace.Kind kind) {
        final Layer layer = layers.get(kind);
        return layer == null ? null : layer.error;
    }

    /** 已打开的命名空间（诊断/证据用，按打开顺序）。 */
    String describe() {
        final StringBuilder sb = new StringBuilder();
        for (Map.Entry<ShadowNamespace.Kind, Layer> e : layers.entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey().suffix());
            if (e.getValue().binder != null) {
                sb.append("(open)");
            } else {
                sb.append("(missing)");
            }
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    /** 某个命名空间的模组该用的父 class loader（层没打开时退回宿主 classloader）。 */
    ClassLoader parentOf(final ShadowNamespace.Kind kind) {
        final Layer layer = layers.get(kind);
        if (layer != null && layer.binder != null) {
            return layer.binder.shadowLoader();
        }
        return ModLoader.class.getClassLoader();
    }

    private Path resolveRoot(final ShadowNamespace.Kind kind) {
        final String suffix = kind.suffix();
        if (kind == ShadowNamespace.Kind.NAMED) {
            return namedRoot;
        }
        final String prop = System.getProperty(PROP_PREFIX + suffix);
        if (prop != null && !prop.trim().isEmpty()) {
            final Path path = Path.of(prop.trim()).toAbsolutePath().normalize();
            return Files.exists(path) ? path : missing(prop, path);
        }
        final String env = System.getenv(ENV_PREFIX + suffix.toUpperCase());
        if (env != null && !env.trim().isEmpty()) {
            final Path path = Path.of(env.trim()).toAbsolutePath().normalize();
            return Files.exists(path) ? path : missing(env, path);
        }
        return siblingRoot(kind);
    }

    private Path missing(final String configured, final Path path) {
        System.out.println("[mod] ERROR shadow-ns=" + path.getFileName() + " 显式配置的路径不存在: "
                + configured + " -> " + path);
        return null;
    }

    /**
     * named 树根的同级兄弟目录：{@code classes-real-named} -&gt; {@code classes-real-<ns>}。
     * named 根不是 {@code classes-real-named}（自定义/单树布局）时返回 null。
     */
    private Path siblingRoot(final ShadowNamespace.Kind kind) {
        if (namedRoot == null || !Files.isDirectory(namedRoot)) {
            return null;
        }
        final String name = namedRoot.getFileName() == null
                ? "" : namedRoot.getFileName().toString();
        if (!name.startsWith("classes-real-")) {
            return null;
        }
        final Path sibling = namedRoot.resolveSibling("classes-real-" + kind.suffix());
        return Files.isDirectory(sibling) ? sibling.toAbsolutePath().normalize() : null;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (Layer layer : layers.values()) {
            if (layer.binder != null) {
                try {
                    layer.binder.close();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
        }
        layers.clear();
    }

    private static String describe(final Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getClass().getName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
    }
}
