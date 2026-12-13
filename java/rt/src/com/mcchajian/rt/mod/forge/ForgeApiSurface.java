package com.mcchajian.rt.mod.forge;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 手搓的 Forge / NeoForge API 面清单（"最小必需 API 清单"的可执行版本）。
 *
 * <p>{@link #IMPLEMENTED} 是 {@code java/rt/src/net/minecraftforge/**}、
 * {@code java/rt/src/net/neoforged/**} 下真实存在的类；{@link #MINIMAL} 是"一个普通 mod
 * 能启动并收到 FMLCommonSetupEvent"所必需的最小集合。诊断文案里的"本实现覆盖 N 个类"取自
 * 这里，避免错误信息跟代码漂移。</p>
 */
public final class ForgeApiSurface {

    /** 最小启动必需面（按 mod 启动顺序排列）。 */
    private static final List<String> MINIMAL = Collections.unmodifiableList(Arrays.asList(
            // 1) @Mod 注解（ASM 扫描）
            "net.minecraftforge.fml.common.Mod",
            "net.neoforged.fml.common.Mod",
            // 2) 事件总线
            "net.minecraftforge.eventbus.api.Event",
            "net.minecraftforge.eventbus.api.GenericEvent",
            "net.minecraftforge.eventbus.api.EventPriority",
            "net.minecraftforge.eventbus.api.SubscribeEvent",
            "net.minecraftforge.eventbus.api.IEventBus",
            "net.neoforged.bus.api.Event",
            "net.neoforged.bus.api.GenericEvent",
            "net.neoforged.bus.api.EventPriority",
            "net.neoforged.bus.api.SubscribeEvent",
            "net.neoforged.bus.api.IEventBus",
            // 3) 生命周期事件
            "net.minecraftforge.fml.event.lifecycle.ModLifecycleEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent",
            "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent",
            "net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
            "net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent",
            // 4) 取 mod 事件总线的入口
            "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext",
            "net.minecraftforge.fml.ModLoadingContext",
            "net.minecraftforge.fml.ModContainer",
            "net.minecraftforge.fml.ModList",
            "net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext",
            "net.neoforged.fml.ModLoadingContext",
            "net.neoforged.fml.ModContainer",
            "net.neoforged.fml.ModList",
            // 5) 注册表
            "net.minecraftforge.registries.DeferredRegister",
            "net.minecraftforge.registries.RegistryObject",
            "net.minecraftforge.registries.ForgeRegistries",
            "net.minecraftforge.registries.RegisterEvent",
            "net.neoforged.neoforge.registries.DeferredRegister",
            "net.neoforged.neoforge.registries.DeferredHolder",
            "net.neoforged.neoforge.registries.RegisterEvent",
            // 6) 自动订阅 + 全局总线
            "net.minecraftforge.fml.common.Mod$EventBusSubscriber",
            "net.neoforged.fml.common.EventBusSubscriber",
            "net.minecraftforge.common.MinecraftForge",
            "net.neoforged.neoforge.common.NeoForge"));

    /** 本实现真实提供的全部类（含嵌套类型）。 */
    private static final List<String> IMPLEMENTED;

    static {
        final List<String> classes = new ArrayList<String>(Arrays.asList(
                // ==== 11 域游戏事件面（真实 Forge 类名；宿主事件源已接线）====
                "net.minecraftforge.event.RegisterCommandsEvent",
                "net.minecraftforge.event.ServerChatEvent",
                "net.minecraftforge.event.TickEvent",
                "net.minecraftforge.event.TickEvent$Phase",
                "net.minecraftforge.event.TickEvent$ServerTickEvent",
                "net.minecraftforge.event.entity.EntityEvent",
                "net.minecraftforge.event.entity.living.LivingDamageEvent",
                "net.minecraftforge.event.entity.living.LivingEvent",
                "net.minecraftforge.event.entity.player.PlayerEvent",
                "net.minecraftforge.event.entity.player.PlayerEvent$PlayerLoggedInEvent",
                "net.minecraftforge.event.entity.player.PlayerEvent$PlayerLoggedOutEvent",
                "net.minecraftforge.event.entity.player.PlayerEvent$PlayerRespawnEvent",
                "net.minecraftforge.event.level.BlockEvent",
                "net.minecraftforge.event.level.BlockEvent$BreakEvent",
                "net.minecraftforge.event.level.BlockEvent$EntityPlaceEvent",
                "net.minecraftforge.event.level.BlockEvent$Pos",
                "net.minecraftforge.event.level.LevelEvent",
                "net.minecraftforge.event.level.LevelEvent$Load",
                "net.minecraftforge.server.permission.PermissionAPI",
                "net.minecraftforge.server.permission.PermissionAPI$PermissionHandler",
                // ==== 原有点分类清单（保持不变）====
                "net.minecraftforge.api.distmarker.Dist",
                "net.minecraftforge.api.distmarker.OnlyIn",
                "net.minecraftforge.common.MinecraftForge",
                "net.minecraftforge.eventbus.EventBus",
                "net.minecraftforge.eventbus.api.BusBuilder",
                "net.minecraftforge.eventbus.api.Event",
                "net.minecraftforge.eventbus.api.Event$Phase",
                "net.minecraftforge.eventbus.api.Event$Result",
                "net.minecraftforge.eventbus.api.EventListener",
                "net.minecraftforge.eventbus.api.EventPriority",
                "net.minecraftforge.eventbus.api.GenericEvent",
                "net.minecraftforge.eventbus.api.IEventBus",
                "net.minecraftforge.eventbus.api.SubscribeEvent",
                "net.minecraftforge.fml.ModContainer",
                "net.minecraftforge.fml.ModList",
                "net.minecraftforge.fml.ModLoadingContext",
                "net.minecraftforge.fml.common.Mod",
                "net.minecraftforge.fml.common.Mod$EventBusSubscriber",
                "net.minecraftforge.fml.common.Mod$EventBusSubscriber$Bus",
                "net.minecraftforge.fml.common.Mod$Instance",
                "net.minecraftforge.fml.config.IConfigSpec",
                "net.minecraftforge.fml.config.ModConfig",
                "net.minecraftforge.fml.config.ModConfig$Type",
                "net.minecraftforge.fml.event.IModBusEvent",
                "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent",
                "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent",
                "net.minecraftforge.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
                "net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent",
                "net.minecraftforge.fml.event.lifecycle.ModLifecycleEvent",
                "net.minecraftforge.fml.event.lifecycle.ParallelDispatchEvent",
                "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext",
                "net.minecraftforge.registries.DeferredRegister",
                "net.minecraftforge.registries.ForgeRegistries",
                "net.minecraftforge.registries.IForgeRegistry",
                "net.minecraftforge.registries.RegisterEvent",
                "net.minecraftforge.registries.RegistryObject",
                "net.neoforged.api.distmarker.Dist",
                "net.neoforged.api.distmarker.OnlyIn",
                "net.neoforged.bus.EventBus",
                "net.neoforged.bus.api.BusBuilder",
                "net.neoforged.bus.api.Event",
                "net.neoforged.bus.api.EventPriority",
                "net.neoforged.bus.api.GenericEvent",
                "net.neoforged.bus.api.ICancellableEvent",
                "net.neoforged.bus.api.IEventBus",
                "net.neoforged.bus.api.SubscribeEvent",
                "net.neoforged.fml.ModContainer",
                "net.neoforged.fml.ModList",
                "net.neoforged.fml.ModLoadingContext",
                "net.neoforged.fml.common.EventBusSubscriber",
                "net.neoforged.fml.common.EventBusSubscriber$Bus",
                "net.neoforged.fml.common.Mod",
                "net.neoforged.fml.event.IModBusEvent",
                "net.neoforged.fml.event.ParallelDispatchEvent",
                "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent",
                "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent",
                "net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
                "net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent",
                "net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext",
                "net.neoforged.neoforge.common.NeoForge",
                "net.neoforged.neoforge.registries.DeferredHolder",
                "net.neoforged.neoforge.registries.DeferredRegister",
                "net.neoforged.neoforge.registries.NeoForgeRegistries",
                "net.neoforged.neoforge.registries.RegisterEvent",
                "net.neoforged.neoforge.registries.RegistryHandle"));
        Collections.sort(classes);
        IMPLEMENTED = Collections.unmodifiableList(classes);
    }

    private ForgeApiSurface() {
    }

    public static int implementedCount() {
        return IMPLEMENTED.size();
    }

    public static int minimalCount() {
        return MINIMAL.size();
    }

    public static List<String> implemented() {
        return IMPLEMENTED;
    }

    public static List<String> minimal() {
        return MINIMAL;
    }

    /** 该点分类名是否在"本实现提供"清单里。 */
    public static boolean isImplemented(final String dotted) {
        return Collections.binarySearch(IMPLEMENTED, dotted) >= 0;
    }

    /**
     * 把"缺失的类"翻译成人话。
     *
     * @return 诊断文案；不是 Forge/NeoForge/Minecraft 类时返回 null
     */
    public static String missingClassMessage(final String dotted) {
        final String flavor = ApiAudit.flavorOf(dotted);
        if ("forge".equals(flavor)) {
            return "缺 " + dotted + "（Forge API 类；本实现覆盖 " + implementedCount()
                    + " 个 Forge/NeoForge API 类，该类未覆盖）";
        }
        if ("neoforge".equals(flavor)) {
            return "缺 " + dotted + "（NeoForge API 类；本实现覆盖 " + implementedCount()
                    + " 个 Forge/NeoForge API 类，该类未覆盖）";
        }
        if ("minecraft".equals(flavor)) {
            return "缺 " + dotted + "（Minecraft 类；本实现只覆盖 Forge/NeoForge API 层，"
                    + "未生成该 NMS 影子类）";
        }
        return null;
    }
}
