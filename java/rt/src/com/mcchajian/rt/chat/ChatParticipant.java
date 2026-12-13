package com.mcchajian.rt.chat;

/**
 * 聊天参与者身份契约：聊天事件的发送者/接收者句柄共享同一个“连接键”。
 *
 * <p>为什么需要它：Bukkit 聊天事件暴露的是 {@link org.bukkit.entity.Player} 句柄，
 * 而本运行时的权威玩家数据在 C++ 网络层（每个连接一个 {@code PlaySlot}，字段
 * {@code entity_id} 稳定唯一、{@code name} 真实）。Java 侧没有“每连接 Player 对象”，
 * 因此 {@link ChatPlayer}（Player 句柄）与 {@link ChatViewer}（Audience 句柄）都实现
 * 本接口，用真实 {@code play slot entity id} 做身份键：
 * <ul>
 *   <li>{@code getRecipients().remove(handle)} / {@code viewers().remove(viewer)} 可靠；</li>
 *   <li>{@code Set.contains} 在 Player 句柄与 Audience 句柄之间对称成立（两者相等）。</li>
 * </ul>
 *
 * <p>键值由 native 传入，Java <b>不编造</b>：无 key 的玩家不会出现在聊天事件里。
 */
public interface ChatParticipant {

    /** 连接键（= C++ {@code PlaySlot::entity_id}，进程内唯一且稳定）。 */
    long chatId();

    /** 玩家名（= C++ {@code PlaySlot::name}，真实值）。 */
    String participantName();
}
