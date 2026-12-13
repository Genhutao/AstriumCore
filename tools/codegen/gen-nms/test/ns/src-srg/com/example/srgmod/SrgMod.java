package com.example.srgmod;

import net.fabricmc.api.ModInitializer;

/**
 * P2-03 端到端 fixture：一个 <b>SRG 命名</b>的模组（Forge/MCP 构建期映射的命名空间）。
 *
 * <p>直接引用 {@code net.minecraft.src.C_328_}（= named 的
 * {@code net.minecraft.advancements.TreeNodePosition}、intermediary 的
 * {@code net.minecraft.class_328}）。它和 {@link com.example.nsmod.NsMod} 同时装载时，
 * 加载器必须为两个命名空间各开一棵影子树，且两棵树互不可见（类型不串味）。</p>
 */
public final class SrgMod implements ModInitializer {

    public SrgMod() {
        System.out.println("[srgmod] constructed (srg-named jar)");
    }

    @Override
    public void onInitialize() {
        System.out.println("[srgmod] onInitialize() id=srgmod");
        net.minecraft.src.C_328_ node = new net.minecraft.src.C_328_();
        System.out.println("[srgmod] loaded=" + net.minecraft.src.C_328_.class.getName()
                + " tree=" + (net.minecraft.src.C_328_.class.getClassLoader() == null
                        ? "bootstrap" : net.minecraft.src.C_328_.class.getClassLoader().getClass().getSimpleName()));
        int x = node.getF_16561_();
        System.out.println("[srgmod] C_328_.x=" + x);
    }
}
