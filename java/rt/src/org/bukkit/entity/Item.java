// ============================================================================
//  org.bukkit.entity.Item —— 手写真实接口（skip-runtime 白名单：生成器不再产出）
//  公开签名 / 父接口与 paper-api 一致；实现由 com.mcchajian.rt.entity.McItem 提供
//  （真值在 C++ ITEMDROP 侧车，见 native/src/bridge/itemdrop.h）。
// ============================================================================
package org.bukkit.entity;

/**
 * 掉落物实体（vanilla {@code minecraft:item}）——<b>真实实现</b>。
 *
 * <p>本运行时把掉落物建模为<b>实体</b>（而不是"直接进背包"）：破块产物 / 插件
 * {@code World.dropItem(...)} 会在 C++ 侧车生成 Item 实体（带重力、落地、合并、
 * 5 分钟超时），玩家走近由 C++ 拾取判定放入背包。
 *
 * <p>真值来源（0 JNI）：
 * <ul>
 *   <li>坐标 / 血量 / 死亡 / wire entity id → C++ ITEMDROP 侧车 core 槽（与冻结
 *       实体池槽同布局 48 B）；</li>
 *   <li>{@link #getItemStack()} / {@link #getPickupDelay()} / 速度 / 年龄 →
 *       ITEMDROP 侧车 extra 槽；</li>
 *   <li>物理（重力/落地/合并/超时）与拾取判定在 C++（{@code itemdrop.cpp}）。</li>
 * </ul>
 *
 * <p><b>明确未实现</b>（不伪造）：ItemStack 的 DataComponent/NBT 线缆（当前背包
 * 系统同样只发"无组件"物品）、owner/thrower 的拾取限制（仅记录状态）、生物拾取
 * （C++ 只有玩家拾取路径）、物品附魔/耐久展示。
 */
public interface Item extends org.bukkit.entity.Entity, io.papermc.paper.entity.Frictional {

    /** 实体携带的物品栈（真实数量；C++ 合并/拾取后立即反映）。 */
    org.bukkit.inventory.ItemStack getItemStack();

    /** 替换实体携带的物品（写 C++ 侧车；空栈/无网络物品 id 抛异常，不伪造）。 */
    void setItemStack(org.bukkit.inventory.ItemStack p0);

    /** 剩余拾取延迟（tick；0 = 可拾取）。 */
    int getPickupDelay();

    /** 设置拾取延迟（tick）。 */
    void setPickupDelay(int p0);

    /** 设置是否永不过期（C++ 侧车 flags；默认 false = 6000 tick / 5 分钟回收）。 */
    void setUnlimitedLifetime(boolean p0);

    /** 是否永不过期。 */
    boolean isUnlimitedLifetime();

    /** 记录所有者 UUID（不参与拾取判定）。 */
    void setOwner(java.util.UUID p0);

    /** @see #setOwner(java.util.UUID) */
    java.util.UUID getOwner();

    /** 记录投掷者 UUID（不参与拾取判定）。 */
    void setThrower(java.util.UUID p0);

    /** @see #setThrower(java.util.UUID) */
    java.util.UUID getThrower();

    /** 是否允许生物拾取（状态位真实；C++ 目前只有玩家拾取路径）。 */
    boolean canMobPickup();

    /** @see #canMobPickup() */
    void setCanMobPickup(boolean p0);

    /** 是否允许玩家拾取（C++ 拾取会跳过 false 的实体）。 */
    boolean canPlayerPickup();

    /** @see #canPlayerPickup() */
    void setCanPlayerPickup(boolean p0);

    /** 是否随时间回收（= !unlimited 且未禁用 aging）。 */
    boolean willAge();

    /** @see #willAge() */
    void setWillAge(boolean p0);

    /** 物品实体耐久（vanilla 默认 5；真值在 C++ 侧车 core.health）。 */
    int getHealth();

    /** 设置物品实体耐久（0 = 破坏）。 */
    void setHealth(int p0);
}
