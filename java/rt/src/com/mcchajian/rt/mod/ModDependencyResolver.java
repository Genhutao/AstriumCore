package com.mcchajian.rt.mod;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 模组依赖解析：缺失依赖、版本不匹配、循环依赖、重复 id 全部明确报错；成功时给出拓扑序。
 *
 * <p>失败策略与 {@code PluginLoader} 一致：单个 mod 的依赖问题只让该 mod（以及依赖它的 mod）
 * 失败，其余独立 mod 继续加载；绝不把"缺依赖"静默当成"已满足"。</p>
 */
final class ModDependencyResolver {

    private ModDependencyResolver() {
    }

    /** 解析结果。 */
    static final class Resolution {
        /** 可加载 mod 的拓扑序（按依赖在前）。 */
        final List<String> order = new ArrayList<String>();
        /** modId -> 失败原因（该 mod 不加载）。 */
        final Map<String, String> failures = new LinkedHashMap<String, String>();
        /** 不致命但需要告诉用户的说明。 */
        final List<String> notes = new ArrayList<String>();
    }

    /**
     * @param mods     发现到的全部 mod（id 唯一；重复 id 在此判定失败）
     * @param provided 运行时提供的 id → 版本（fabricloader/minecraft/java/forge/neoforge）
     */
    static Resolution resolve(final List<ModMetadata> mods, final Map<String, String> provided) {
        Resolution resolution = new Resolution();
        Map<String, ModMetadata> byId = new LinkedHashMap<String, ModMetadata>();
        Map<String, List<ModMetadata>> duplicated = new LinkedHashMap<String, List<ModMetadata>>();

        for (ModMetadata mod : mods) {
            ModMetadata existing = byId.get(mod.id);
            if (existing == null) {
                byId.put(mod.id, mod);
            } else {
                List<ModMetadata> all = duplicated.get(mod.id);
                if (all == null) {
                    all = new ArrayList<ModMetadata>();
                    all.add(existing);
                    duplicated.put(mod.id, all);
                }
                all.add(mod);
            }
        }
        for (Map.Entry<String, List<ModMetadata>> entry : duplicated.entrySet()) {
            StringBuilder jars = new StringBuilder();
            for (ModMetadata mod : entry.getValue()) {
                if (jars.length() > 0) {
                    jars.append(", ");
                }
                jars.append(mod.jar.getFileName());
            }
            resolution.failures.put(entry.getKey(), "重复的 mod id '" + entry.getKey()
                    + "'（多个 jar 提供: " + jars + "）");
        }

        // 真实 id 和宿主版本优先。多个不同提供者时拒绝猜测，避免顺序决定版本。
        Map<String, String> aliases = new LinkedHashMap<>();
        Set<String> ambiguous = new LinkedHashSet<>();
        for (ModMetadata mod : mods) {
            for (String name : mod.provides) {
                if (provided.containsKey(name) || byId.containsKey(name)) continue;
                String previous = aliases.putIfAbsent(name, mod.id);
                if (previous != null && !previous.equals(mod.id)) ambiguous.add(name);
            }
        }
        for (ModMetadata mod : mods) {
            mod.resolvedIds.clear();
            if (mod.loaderType != ModLoaderType.FABRIC) continue;
            for (String name : mod.depends.keySet()) {
                if (ambiguous.contains(name)) {
                    resolution.failures.putIfAbsent(mod.id, "依赖别名 '" + name + "' 有多个提供者");
                } else if (aliases.containsKey(name)) {
                    mod.resolvedIds.put(name, aliases.get(name));
                }
            }
        }

        // 1) 每个 mod 自身的 loaderVersion（Forge/NeoForge）与直接依赖
        for (ModMetadata mod : mods) {
            if (resolution.failures.containsKey(mod.id)) {
                continue;
            }
            String loaderFailure = validateLoaderVersion(mod, provided);
            if (loaderFailure != null) {
                resolution.failures.put(mod.id, loaderFailure);
                continue;
            }
            String depFailure = validateDirectDependencies(mod, byId, provided, resolution);
            if (depFailure != null) {
                resolution.failures.put(mod.id, depFailure);
            }
        }

        // 2) 失败传播：依赖了加载失败 mod 的 mod 也失败（迭代到不动点）
        boolean changed = true;
        while (changed) {
            changed = false;
            for (ModMetadata mod : mods) {
                if (resolution.failures.containsKey(mod.id)) {
                    continue;
                }
                for (String requested : mod.depends.keySet()) {
                    String depId = mod.dependencyId(requested);
                    if (mod.optionalDeps.contains(requested)) {
                        continue;
                    }
                    if (resolution.failures.containsKey(depId)) {
                        resolution.failures.put(mod.id, "依赖的 mod '" + depId + "' 加载失败: "
                                + resolution.failures.get(depId));
                        changed = true;
                        break;
                    }
                }
            }
        }

        // 3) 拓扑排序（Kahn；稳定顺序 = 发现顺序）
        Map<String, Integer> index = new LinkedHashMap<String, Integer>();
        int next = 0;
        for (ModMetadata mod : mods) {
            if (!index.containsKey(mod.id)) {
                index.put(mod.id, Integer.valueOf(next++));
            }
        }
        Map<String, Integer> inDegree = new LinkedHashMap<String, Integer>();
        Map<String, List<String>> dependents = new LinkedHashMap<String, List<String>>();
        for (ModMetadata mod : mods) {
            if (resolution.failures.containsKey(mod.id)) {
                continue;
            }
            if (!inDegree.containsKey(mod.id)) {
                inDegree.put(mod.id, Integer.valueOf(0));
            }
            for (String requested : mod.depends.keySet()) {
                String depId = mod.dependencyId(requested);
                if (mod.optionalDeps.contains(requested)) {
                    continue;
                }
                if (resolution.failures.containsKey(depId)) {
                    continue;
                }
                if (!byId.containsKey(depId)) {
                    continue;   // 运行时内置依赖，不参与排序
                }
                inDegree.put(mod.id, Integer.valueOf(inDegree.get(mod.id).intValue() + 1));
                List<String> list = dependents.get(depId);
                if (list == null) {
                    list = new ArrayList<String>();
                    dependents.put(depId, list);
                }
                list.add(mod.id);
            }
        }
        PriorityQueue<String> ready = new PriorityQueue<String>((left, right) ->
                Integer.compare(index.get(left).intValue(), index.get(right).intValue()));
        for (Map.Entry<String, Integer> entry : inDegree.entrySet()) {
            if (entry.getValue().intValue() == 0) {
                ready.add(entry.getKey());
            }
        }
        Set<String> placed = new LinkedHashSet<String>();
        while (!ready.isEmpty()) {
            String current = ready.poll();
            if (!placed.add(current)) {
                continue;
            }
            resolution.order.add(current);
            List<String> list = dependents.get(current);
            if (list == null) {
                continue;
            }
            for (String dependent : list) {
                int remaining = inDegree.get(dependent).intValue() - 1;
                inDegree.put(dependent, Integer.valueOf(remaining));
                if (remaining == 0) {
                    ready.add(dependent);
                }
            }
        }

        // 4) 剩下没排进去的 = 环（或依赖环）。找一条具体环路径，给用户看得懂的报错。
        List<String> leftover = new ArrayList<String>();
        for (String id : inDegree.keySet()) {
            if (!placed.contains(id) && !resolution.failures.containsKey(id)) {
                leftover.add(id);
            }
        }
        if (!leftover.isEmpty()) {
            List<String> cycle = findCycle(leftover, byId);
            String cycleText = cycle.isEmpty() ? leftover.toString() : String.join(" -> ", cycle);
            for (String id : leftover) {
                if (cycle.contains(id)) {
                    resolution.failures.put(id, "循环依赖: " + cycleText);
                } else {
                    resolution.failures.put(id, "依赖了循环依赖链: " + cycleText);
                }
            }
            // 环导致的失败也要传播给依赖它们的 mod
            changed = true;
            while (changed) {
                changed = false;
                for (ModMetadata mod : mods) {
                    if (resolution.failures.containsKey(mod.id)) {
                        continue;
                    }
                    for (String requested : mod.depends.keySet()) {
                        String depId = mod.dependencyId(requested);
                        if (mod.optionalDeps.contains(requested)) {
                            continue;
                        }
                        if (resolution.failures.containsKey(depId)) {
                            resolution.failures.put(mod.id, "依赖的 mod '" + depId + "' 加载失败: "
                                    + resolution.failures.get(depId));
                            changed = true;
                            break;
                        }
                    }
                }
            }
        }
        return resolution;
    }

    // ------------------------------------------------------------------ checks

    private static String validateLoaderVersion(final ModMetadata mod, final Map<String, String> provided) {
        if (mod.loaderVersionRange == null || mod.loaderVersionRange.trim().isEmpty()) {
            return null;
        }
        String loaderId = mod.loaderType == ModLoaderType.NEOFORGE ? "neoforge" : "forge";
        String providedVersion = provided.get(loaderId);
        if (providedVersion == null) {
            return "缺少 loader 版本信息（" + loaderId + "）";
        }
        try {
            if (!VersionRange.matches(mod.loaderVersionRange, providedVersion)) {
                return "需要 " + loaderId + " " + mod.loaderVersionRange
                        + "，当前提供 " + providedVersion;
            }
        } catch (ModException e) {
            return e.getMessage();
        }
        return null;
    }

    private static String validateDirectDependencies(final ModMetadata mod,
                                                     final Map<String, ModMetadata> byId,
                                                     final Map<String, String> provided,
                                                     final Resolution resolution) {
        for (Map.Entry<String, List<String>> entry : mod.depends.entrySet()) {
            String depId = entry.getKey();
            boolean optional = mod.optionalDeps.contains(depId);
            String providedVersion = provided.get(depId);
            ModMetadata depMod = byId.get(mod.dependencyId(depId));
            if (providedVersion == null && depMod == null) {
                if (optional) {
                    resolution.notes.add(mod.id + ": 可选依赖 '" + depId + "' 缺失（mandatory=false，继续）");
                    continue;
                }
                return "缺少依赖 '" + depId + "'"
                        + (entry.getValue().isEmpty() ? "" : " " + entry.getValue())
                        + "（mods 目录中没有该 id，运行时也不提供）";
            }
            String targetVersion = providedVersion != null ? providedVersion : depMod.version;
            for (String range : entry.getValue()) {
                if (range == null || range.trim().isEmpty()) {
                    continue;
                }
                try {
                    if (!VersionRange.matches(range, targetVersion)) {
                        return "依赖版本不满足: '" + depId + "' 需要 " + range
                                + "，实际 " + targetVersion;
                    }
                } catch (ModException e) {
                    return "依赖 '" + depId + "' 的版本约束无法解析: " + e.getMessage();
                }
            }
        }
        return null;
    }

    /** 在剩余节点中找一条具体环（返回 a -> b -> ... -> a）。 */
    private static List<String> findCycle(final List<String> leftover, final Map<String, ModMetadata> byId) {
        Set<String> allowed = new LinkedHashSet<String>(leftover);
        java.util.Map<String, Integer> state = new LinkedHashMap<String, Integer>();
        List<String> stack = new ArrayList<String>();
        for (String start : leftover) {
            List<String> cycle = dfs(start, allowed, byId, state, stack);
            if (!cycle.isEmpty()) {
                return cycle;
            }
        }
        return new ArrayList<String>();
    }

    private static List<String> dfs(final String current, final Set<String> allowed,
                                    final Map<String, ModMetadata> byId,
                                    final Map<String, Integer> state, final List<String> stack) {
        Integer currentState = state.get(current);
        if (currentState != null) {
            if (currentState.intValue() == 1) {
                int start = stack.indexOf(current);
                List<String> cycle = new ArrayList<String>();
                if (start >= 0) {
                    for (int i = start; i < stack.size(); i++) {
                        cycle.add(stack.get(i));
                    }
                    cycle.add(current);
                }
                return cycle;
            }
            return new ArrayList<String>();
        }
        state.put(current, Integer.valueOf(1));
        stack.add(current);
        ModMetadata mod = byId.get(current);
        if (mod != null) {
            for (String requested : mod.depends.keySet()) {
                String depId = mod.dependencyId(requested);
                if (!allowed.contains(depId)) {
                    continue;
                }
                List<String> cycle = dfs(depId, allowed, byId, state, stack);
                if (!cycle.isEmpty()) {
                    return cycle;
                }
            }
        }
        stack.remove(stack.size() - 1);
        state.put(current, Integer.valueOf(2));
        return new ArrayList<String>();
    }
}
