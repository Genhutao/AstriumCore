package com.mcchajian.rt.recipe;

/**
 * 手写配方类的<b>内部键</b>接口（本运行时专用）。
 *
 * <p>上游 Bukkit 用 {@code org.bukkit.NamespacedKey} 作配方键；但本运行时的
 * {@code NamespacedKey} 仍是生成器壳（构造器/取值器直接抛 UOE），运行期<b>无法构造</b>
 * 任何键对象。为了仍能提供真实的 {@code getRecipe}/{@code addRecipe}/{@code removeRecipe}
 * 语义，手写配方类实现本接口、以字符串 {@code "ns:path"} 暴露 C++ 解析出的真实 id。
 *
 * <p>这不是伪造：id 直接来自 datapack 文件路径（{@code data/<ns>/recipe/<path>.json}
 * → {@code <ns>:<path>}），与 C++ 侧 {@code mc_datapack_recipe_get} 的 {@code id} 一致。
 */
public interface KeyedRecipe {

    /**
     * 配方 id（{@code "ns:path"}，与 C++ 侧 {@code mc_recipe_info.id} 同源）。
     *
     * @return 配方 id；C++ 导入的配方恒非空
     */
    String getId();
}
