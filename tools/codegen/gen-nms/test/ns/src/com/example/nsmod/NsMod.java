package com.example.nsmod;

import net.fabricmc.api.ModInitializer;

/**
 * P2-03 端到端 fixture：一个 <b>intermediary 命名</b>的 Fabric 模组。
 *
 * <p>真实 Fabric 模组 jar 里的 Minecraft 引用是 {@code net/minecraft/class_NNN}
 * （构建期由 Loom 重映射到 intermediary），不是 named 名。本类直接引用
 * {@code net.minecraft.class_328}（= {@code net.minecraft.advancements.TreeNodePosition}），
 * 加载器必须为它打开 intermediary 影子树才能解析。</p>
 */
public final class NsMod implements ModInitializer {

    public NsMod() {
        System.out.println("[nsmod] constructed (intermediary-named jar)");
    }

    @Override
    public void onInitialize() {
        System.out.println("[nsmod] onInitialize() id=nsmod");
        net.minecraft.class_328 node = new net.minecraft.class_328();
        System.out.println("[nsmod] loaded=" + net.minecraft.class_328.class.getName()
                + " tree=" + (net.minecraft.class_328.class.getClassLoader() == null
                        ? "bootstrap" : net.minecraft.class_328.class.getClassLoader().getClass().getSimpleName()));
        int x = node.getField_16561();
        System.out.println("[nsmod] class_328.x=" + x);
        System.out.println("[nsmod] srg-visible=" + srgClassVisible());
    }

    /** 反证：intermediary 模组的父 loader 链里<b>不应该</b>同时暴露 SRG 树。 */
    private static boolean srgClassVisible() {
        try {
            Class.forName("net.minecraft.src.C_328_", false, NsMod.class.getClassLoader());
            System.out.println("[nsmod] ERROR srg tree leaked into intermediary loader chain");
            return true;
        } catch (ClassNotFoundException expected) {
            return false;
        }
    }
}
