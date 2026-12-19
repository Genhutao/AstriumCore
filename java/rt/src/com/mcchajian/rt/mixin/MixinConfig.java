package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One parsed {@code *.mixins.json} config (Fabric compatible subset).
 *
 * <p>Example (all keys we read):</p>
 * <pre>
 * {
 *   "required": true,
 *   "package": "com.example.mixin",
 *   "compatibilityLevel": "JAVA_21",
 *   "mixins": ["MixinFoo"],
 *   "client": [],
 *   "server": [],
 *   "injectors": {"defaultRequire": 1}
 * }
 * </pre>
 *
 * <p>Unknown keys are tolerated (Fabric configs carry many metadata keys such as
 * {@code minVersion}/{@code refmap}); they are recorded in {@link #unknownKeys()} for
 * diagnostics. Keys that change injection behaviour in a way we cannot honour
 * ({@code injectors.defaultRequire} other than a non-negative int) are rejected.</p>
 */
public final class MixinConfig {

    private final String sourceEntry;
    private final boolean required;
    private final String packageName;
    private final String compatibilityLevel;
    private final String refmap;
    private final List<String> mixins;
    private final List<String> client;
    private final List<String> server;
    private final int defaultRequire;
    private final List<String> unknownKeys;

    MixinConfig(String sourceEntry,
                boolean required,
                String packageName,
                String compatibilityLevel,
                String refmap,
                List<String> mixins,
                List<String> client,
                List<String> server,
                int defaultRequire,
                List<String> unknownKeys) {
        this.sourceEntry = sourceEntry;
        this.required = required;
        this.packageName = packageName;
        this.compatibilityLevel = compatibilityLevel;
        this.refmap = refmap;
        this.mixins = Collections.unmodifiableList(new ArrayList<String>(mixins));
        this.client = Collections.unmodifiableList(new ArrayList<String>(client));
        this.server = Collections.unmodifiableList(new ArrayList<String>(server));
        this.defaultRequire = defaultRequire;
        this.unknownKeys = Collections.unmodifiableList(new ArrayList<String>(unknownKeys));
    }

    /** Jar entry name the config was read from, e.g. {@code testmod.mixins.json}. */
    public String sourceEntry() {
        return sourceEntry;
    }

    /** {@code required} flag (whether a load failure must abort the mod). */
    public boolean required() {
        return required;
    }

    /** Package that simple mixin class names are resolved against. */
    public String packageName() {
        return packageName;
    }

    /** Declared compatibility level, e.g. {@code JAVA_21}; may be {@code null}. */
    public String compatibilityLevel() {
        return compatibilityLevel;
    }

    /** Refmap resource path declared by the config (may be {@code null}). */
    public String refmap() {
        return refmap;
    }

    /** Raw {@code mixins} list. */
    public List<String> mixins() {
        return mixins;
    }

    /** Raw {@code client} list. */
    public List<String> client() {
        return client;
    }

    /** Raw {@code server} list. */
    public List<String> server() {
        return server;
    }

    /** Config wide default for injector {@code require} (default 1). */
    public int defaultRequire() {
        return defaultRequire;
    }

    /** Config keys we ignored, for diagnostics. */
    public List<String> unknownKeys() {
        return unknownKeys;
    }

    /**
     * Fully qualified mixin class names that apply on the given side, in config order.
     * Names may already be fully qualified or relative to {@link #packageName()}.
     */
    public List<String> mixinFqns(MixinSide side) {
        List<String> out = new ArrayList<String>();
        addFqns(out, mixins, side.includes(MixinSide.ClassListKind.MIXINS));
        addFqns(out, client, side.includes(MixinSide.ClassListKind.CLIENT));
        addFqns(out, server, side.includes(MixinSide.ClassListKind.SERVER));
        return out;
    }

    private void addFqns(List<String> out, List<String> names, boolean include) {
        if (!include) {
            return;
        }
        for (String name : names) {
            if (name == null || name.isEmpty()) {
                continue;
            }
            // Fabric Mixin 规范：mixins/client/server 列表里的条目一律相对 config 的 package
            // （子包用点号，例如 "fabric.MinecraftServerMixin"）。旧实现把含 '.' 的条目误当
            // 已限定 FQN，导致真实模组全部找不到 mixin class。已以 package 开头的 FQN 仍兼容。
            String normalized = name.replace('/', '.');
            String fqn;
            if (packageName.isEmpty() || normalized.equals(packageName)
                    || normalized.startsWith(packageName + ".")) {
                fqn = normalized;
            } else {
                fqn = qualify(normalized);
            }
            if (!out.contains(fqn)) {
                out.add(fqn);
            }
        }
    }

    private String qualify(String simpleName) {
        return packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
    }

    @Override
    public String toString() {
        return "MixinConfig[" + sourceEntry + ", package=" + packageName
                + ", mixins=" + mixins + ", client=" + client + ", server=" + server
                + ", defaultRequire=" + defaultRequire + "]";
    }
}
