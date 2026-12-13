package com.example.apimod;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;

/**
 * P2-02 端到端 fixture：一个"依赖 Fabric API"的 Fabric 模组（intermediary 命名）。
 *
 * <p>编译期签名来自 {@code DumpFabricApi} dump 出来的最小面 class（与运行时合成版本同名同
 * 描述符）；运行期由 {@code FabricApiClassLoader} 按需合成。覆盖三类成员：</p>
 * <ul>
 *   <li><b>事件注册 + 真派发</b>：{@code ServerLifecycleEvents.SERVER_STARTED} 由加载器在模组
 *       初始化后真的触发；{@code ServerTickEvents} 的 invoker 直接调用验证 handler 语义；</li>
 *   <li><b>tick 事件对象</b>：{@code START_SERVER_TICK} 注册后 invoker 立刻可调用；</li>
 *   <li><b>显式拒绝</b>：{@code FabricBlockEntityTypeBuilder.create(...)} 这类需要 NMS 语义的
 *       成员抛 {@link UnsupportedOperationException}（带 class#member 与原因），不伪装成功。</li>
 * </ul>
 */
public final class ApiMod implements ModInitializer {

    public ApiMod() {
        System.out.println("[apimod] constructed");
    }

    @Override
    public void onInitialize() {
        System.out.println("[apimod] onInitialize() id=apimod");

        // 1) 服务器生命周期：加载器在模组初始化后真的派发 SERVER_STARTED。
        ServerLifecycleEvents.SERVER_STARTED.register(new ServerLifecycleEvents.ServerStarted() {
            @Override
            public void onServerStarted(net.minecraft.server.MinecraftServer server) {
                System.out.println("[apimod] SERVER_STARTED listener fired");
            }
        });

        // 2) tick 事件：注册 + 直接调用 invoker（真实签名 (Lnet/minecraft/server/MinecraftServer;)V）。
        ServerTickEvents.START_SERVER_TICK.register(new ServerTickEvents.StartTick() {
            @Override
            public void onStartTick(net.minecraft.server.MinecraftServer server) {
                System.out.println("[apimod] tick listener fired");
            }
        });
        // 真实 jar 有泛型签名（T invoker()），这里没有 Signature 属性，所以从 Object 显式转型；
        // 运行期擦除后的描述符与真实 jar 完全一致（()Ljava/lang/Object;），二进制兼容。
        ((ServerTickEvents.StartTick) ServerTickEvents.START_SERVER_TICK.invoker()).onStartTick(null);
        System.out.println("[apimod] tick invoker invoked directly");

        // 3) 明确拒绝：需要 NMS 语义的 API 不会伪造成功。
        try {
            FabricBlockEntityTypeBuilder.create(null, null);
            System.out.println("[apimod] ERROR FabricBlockEntityTypeBuilder.create() 不应成功");
        } catch (UnsupportedOperationException expected) {
            System.out.println("[apimod] expected-unsupported blockentity=" + expected.getMessage());
        }

        System.out.println("[apimod] onInitialize done");
    }
}
