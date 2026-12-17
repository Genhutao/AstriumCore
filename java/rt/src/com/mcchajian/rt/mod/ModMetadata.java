package com.mcchajian.rt.mod;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 单个模组的归一化元数据（Fabric / Forge / NeoForge 三种格式解析后落到同一模型）。
 *
 * <p>一个 jar 对应一个 {@link JarUnit}；Fabric 恒为 1 个 mod，Forge/NeoForge 的
 * {@code mods.toml} 允许出现多个 {@code [[mods]]}，因此一个 jar 可带多个
 * {@link ModMetadata}（共享同一个 class loader 与同一份 mixin 配置）。</p>
 */
final class ModMetadata {

    /** 元数据种类。 */
    final ModLoaderType loaderType;
    /** 所在 jar。 */
    final Path jar;
    /** 元数据在 jar 内的路径（错误信息用）。 */
    final String sourceEntry;
    /** 模组 id（Fabric id / Forge modId）。 */
    final String id;
    /** 版本字符串。 */
    final String version;
    /** 展示名。 */
    final String name;
    /** 描述（可空串）。 */
    final String description;
    /** Fabric environment（{@code *}/client/server）；Forge 无此字段，恒为 {@code *}。 */
    final String environment;

    /** Fabric {@code entrypoints.main}。 */
    final List<String> entrypointsMain = new ArrayList<String>();
    /** Fabric {@code entrypoints.server}。 */
    final List<String> entrypointsServer = new ArrayList<String>();
    /** Fabric {@code entrypoints.client}（服务端不执行，仅记录）。 */
    final List<String> entrypointsClient = new ArrayList<String>();
    /** Fabric-ASM {@code mm_kilt:early_risers}（Runnable；需在任何模组入口点之前执行）。 */
    final List<String> entrypointsEarlyRisers = new ArrayList<String>();

    /** 元数据里声明的 mixin 配置 entry（Fabric mixins / Forge [[mixins]]）。 */
    final List<String> mixinConfigs = new ArrayList<String>();
    /** Fabric {@code accessWidener} 文件在 jar 内的路径（可空）。 */
    String accessWidener;

    /** 依赖：modId -> 版本约束列表（空串表示不约束版本）。 */
    final Map<String, List<String>> depends = new LinkedHashMap<String, List<String>>();
    /** Fabric 别名只用于依赖解析，保留原始声明及每条版本约束。 */
    final Set<String> provides = new LinkedHashSet<>();
    final Map<String, String> resolvedIds = new LinkedHashMap<>();

    String dependencyId(String requested) {
        return resolvedIds.getOrDefault(requested, requested);
    }

    /** Forge 非强制依赖（mandatory=false）：缺失只告警。 */
    final Set<String> optionalDeps = new LinkedHashSet<String>();

    /** Forge/NeoForge {@code loaderVersion}（可空）。 */
    final String loaderVersionRange;
    /** Forge/NeoForge {@code modLoader}（如 javafml；可空）。 */
    final String modLoader;

    /** 解析过程记录（不影响加载，但要点明"未支持"的东西）。 */
    final List<String> notes = new ArrayList<String>();

    ModMetadata(final ModLoaderType loaderType, final Path jar, final String sourceEntry,
                final String id, final String version, final String name, final String description,
                final String environment, final String loaderVersionRange, final String modLoader) {
        this.loaderType = loaderType;
        this.jar = jar;
        this.sourceEntry = sourceEntry;
        this.id = id;
        this.version = version;
        this.name = name;
        this.description = description;
        this.environment = environment;
        this.loaderVersionRange = loaderVersionRange;
        this.modLoader = modLoader;
    }

    /** 服务端是否加载该模组（Fabric environment=client 跳过；其余均加载）。 */
    boolean serverSide() {
        return !"client".equalsIgnoreCase(environment);
    }

    /** 一行描述，用于 {@code [mod] load ...} 日志。 */
    String describe() {
        return "id=" + id + " version=" + version + " name=" + name
                + " loader=" + loaderType.displayName() + " env=" + environment;
    }

    /** 依赖的只读视图。 */
    Map<String, List<String>> dependencies() {
        return Collections.unmodifiableMap(depends);
    }
}
