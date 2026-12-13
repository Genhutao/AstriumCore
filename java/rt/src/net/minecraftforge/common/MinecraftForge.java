package net.minecraftforge.common;

import net.minecraftforge.eventbus.api.IEventBus;

/**
 * Forge 全局入口：{@link #EVENT_BUS} 是"游戏事件总线"。
 *
 * <p>本实现启动 mod 时派发 mod 生命周期事件（mod 总线）；<b>游戏事件总线也真实派发</b> ——
 * 11 域事件（PlayerLoggedIn/Out/Respawn、BlockEvent.Break/EntityPlace、ServerChatEvent、
 * RegisterCommandsEvent、TickEvent.ServerTickEvent、LivingDamageEvent、LevelEvent.Load、
 * PermissionAPI）由宿主真实事件源经
 * {@code com.mcchajian.rt.mod.forge.ForgeGameEvents} 接线（见该类的设计说明）。
 * 派发点与 Bukkit 事件同一处，且无订阅者时零成本跳过。</p>
 */
public final class MinecraftForge {

    public static final IEventBus EVENT_BUS = new net.minecraftforge.eventbus.EventBus("forge-game-bus");

    private MinecraftForge() {
    }
}
