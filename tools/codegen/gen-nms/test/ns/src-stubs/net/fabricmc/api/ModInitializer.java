package net.fabricmc.api;

/**
 * Fixture 编译期桩：真实 Fabric 模组不打包 loader 接口，编译期由 Fabric Loader 提供。
 * 运行时由 {@code com.mcchajian.rt.mod.FabricApiStubs} 按需合成；本文件只用于 javac。
 */
public interface ModInitializer {
    void onInitialize();
}
