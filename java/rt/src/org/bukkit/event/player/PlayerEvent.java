package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;

/**
 * 所有玩家相关事件的基类（与真实 Paper API 同名同签名，手写真实实现）。
 *
 * <p>真实继承链（Paper 1.21.11 实测 {@code javap}）：{@code AsyncPlayerChatEvent /
 * PlayerChatEvent / PlayerCommandPreprocessEvent → PlayerEvent → Event}。真实 Paper
 * <b>没有</b> {@code AsyncEvent} 类：异步性由 {@link Event#isAsynchronous()}（构造器
 * {@code Event(boolean async)}）表达，本类与子类遵循同一真实语义，不另造伪基类。
 *
 * <p>本类登记在 {@code tools/codegen/skip-runtime.txt} 的
 * <b>不跳过</b>名单（见该文件说明）：生成器仍需生成 {@code PlayerEvent} 供其众多
 * 生成的 {@code PlayerXxxEvent} 空壳编译；运行时 merge 阶段“手写类优先、不覆盖”，
 * 故运行期实际加载的是本类。
 */
public abstract class PlayerEvent extends Event {

    /** 事件涉及的玩家（真实 Bukkit 字段名/可见性一致）。 */
    protected Player player;

    protected PlayerEvent(final Player player) {
        this(player, false);
    }

    protected PlayerEvent(final Player player, final boolean async) {
        super(async);
        this.player = player;
    }

    /** 事件涉及的玩家（真实 Bukkit 为 final）。 */
    public final Player getPlayer() {
        return player;
    }
}
