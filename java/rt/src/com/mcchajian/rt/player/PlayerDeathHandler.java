package com.mcchajian.rt.player;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import com.mcchajian.rt.bukkit.McPlayer;

/**
 * 玩家死亡处理（round 142）：{@code /gamerule keepInventory} 的真实行为 + 死亡掉落。
 *
 * <p><b>触发</b>：{@link #onTick(long)} 由 {@code Bootstrap.onTick} 每 tick 调用，检查
 * {@link PlayerRegistry#online()} 中真实在线玩家的血量（{@link McPlayer#getHealth()}，
 * 读 C++ 实体池真值）：此前至少被观察到存活过（{@code health > 0}）的玩家当前
 * {@code health <= 0} 且本"命"尚未处理 → 执行一次死亡处理。覆盖所有致死来源
 * （{@code /kill}、{@code /damage}、玩家/生物攻击、环境伤害等，只要池血量归零）。
 * 同一实体 id 同一 UUID 只处理一次；{@link #onRespawn(int)} 在真实重生
 * （{@code Bootstrap.networkPlayerRespawn}）后清除标记，下一次死亡重新生效；BY_ENTITY_ID
 * 复用给新 UUID 时不沿用旧标记。</p>
 *
 * <p><b>语义</b>：
 * <ul>
 *   <li>{@code keepInventory=true}：背包（41 槽）、XP 等级/进度/总经验全部保留；
 *       不生成掉落物；</li>
 *   <li>{@code keepInventory=false}（默认）：把背包中每个非空堆叠经
 *       {@code World.dropItemNaturally} 在死亡位置生成真实掉落物实体（每堆叠 1 个
 *       item 实体，含护甲/副手；确定性散布见 McWorld），随后清空背包；XP 归零
 *       （{@code setTotalExperience(0)}，真实 0x65 同步）；</li>
 *   <li>两种模式都清除药水效果（{@code clearActivePotionEffects}，vanilla 死亡清除）；
 *       生命/饥饿/位置由既有重生流程（{@code networkPlayerRespawn}）重置为 20/20/5 与
 *       出生点；</li>
 *   <li>运行期 gamerule：不写 level.dat，重启回到默认 {@code false}（与
 *       pvp/doTileDrops/doMobLoot 等运行期规则同一边界）。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：① XP 不生成经验球实体（本运行时没有 XP orb 实体/拾取模型），
 * {@code keepInventory=false} 时直接清零（等价"经验丢失"，不是"掉经验球可拾回"）；
 * ② 掉落物只按原堆叠逐个生成（不做 vanilla 的随机槽位顺序/耐久损耗/附魔拆分）；
 * ③ 不派发 Bukkit {@code PlayerDeathEvent}（本运行时的 {@code EntityDeathEvent} 仅在
 * 战斗攻击致死路径派发；{@code /kill}/{@code /damage} 路径原本也不派发），不修改掉落
 * 内容；④ 死亡瞬间清除背包时客户端槽位不会立刻收到 0x14：native 的背包差分重同步在
 * 该玩家下一次命令执行成功后（{@code play_inventory_broadcast_changes}）或重连时生效；
 * 服务端权威状态立即为空（{@code /item}、{@code /execute if items}、拾取/交互均读
 * Java 真实背包）。重生时重发 0x12 首屏不在本轮范围；⑤ 若死亡位置无可用世界
 * （理论上仅非宿主/异常状态），不丢物品也不清空背包（避免静默丢物），只记日志。
 */
public final class PlayerDeathHandler {

    /** 运行期 {@code keepInventory}（默认 false，vanilla 默认）。 */
    private static volatile boolean keepInventory = false;

    /** 运行期 {@code doImmediateRespawn}（1.21.11 ID {@code immediate_respawn}，默认 false）。 */
    private static volatile boolean immediateRespawn = false;

    /** 本"命"已处理死亡的 (entityId → UUID)；同一 id 换新 UUID 不沿用。仅 tick 线程读写。 */
    private static final Map<Integer, UUID> HANDLED = new HashMap<>();
    /** 至少被观察到一次 health > 0 的 entityId（避免进服瞬间池值 0 误判死亡）。 */
    private static final Set<Integer> SEEN_ALIVE = new HashSet<>();

    private PlayerDeathHandler() {
    }

    /** 当前运行期 {@code keepInventory} 值（默认 false）。 */
    public static boolean keepInventory() {
        return keepInventory;
    }

    /** 设置运行期 {@code keepInventory}（启动时从 level.dat 载入；变更镜像到 native 持久化）。 */
    public static void setKeepInventory(final boolean enabled) {
        keepInventory = enabled;
        mirrorDeathRulesToNative();
    }

    /** 当前运行期 {@code doImmediateRespawn} 值（默认 false）。 */
    public static boolean immediateRespawn() {
        return immediateRespawn;
    }

    /** 设置运行期 {@code doImmediateRespawn}（启动时从 level.dat 载入；变更镜像到 native 持久化）。 */
    public static void setImmediateRespawn(final boolean enabled) {
        immediateRespawn = enabled;
        mirrorDeathRulesToNative();
    }

    /**
     * 把两个 Java 侧运行期规则镜像到 native（关停写入 level.dat；round 145）。
     * 纯 JVM/无 native 库时忽略异常：Java 标志仍生效（自测场景）。
     */
    private static void mirrorDeathRulesToNative() {
        try {
            com.mcchajian.rt.NativeBridge.mirrorDeathRules(keepInventory, immediateRespawn);
        } catch (final RuntimeException | LinkageError unavailable) {
            // 原生未接线（纯 JVM 自检）：无持久化写入，Java 标志照常生效。
        }
    }

    /** 重生成功后清除该玩家的死亡处理标记（由 {@code networkPlayerRespawn} 调用）。 */
    public static synchronized void onRespawn(final int entityId) {
        HANDLED.remove(Integer.valueOf(entityId));
    }

    /**
     * 每 tick 死亡扫描（由 {@code Bootstrap.onTick} 调用；非线程安全假设：仅 tick 线程）。
     */
    public static synchronized void onTick(final long tick) {
        final List<McPlayer> online = PlayerRegistry.online();
        if (online.isEmpty()) {
            if (!HANDLED.isEmpty() || !SEEN_ALIVE.isEmpty()) {
                HANDLED.clear();
                SEEN_ALIVE.clear();
            }
            return;
        }
        final Set<Integer> aliveNow = new HashSet<>();
        for (final McPlayer player : online) {
            if (player == null) {
                continue;
            }
            final int entityId;
            final UUID uuid;
            try {
                entityId = player.getEntityId();
                uuid = player.getUniqueId();
            } catch (final RuntimeException ex) {
                continue;
            }
            if (entityId <= 0) {
                continue;
            }
            aliveNow.add(Integer.valueOf(entityId));
            double health;
            try {
                health = player.getHealth();
            } catch (final RuntimeException | LinkageError unavailable) {
                continue;
            }
            if (health > 0.0d) {
                SEEN_ALIVE.add(Integer.valueOf(entityId));
                // 未走重生流程而恢复存活（如外部 setHealth）：清除本命死亡标记。
                final UUID handledUuid = HANDLED.get(Integer.valueOf(entityId));
                if (handledUuid != null && handledUuid.equals(uuid)) {
                    HANDLED.remove(Integer.valueOf(entityId));
                }
                continue;
            }
            if (!SEEN_ALIVE.contains(Integer.valueOf(entityId))) {
                continue; // 进服初始值尚未观察到存活：不误判
            }
            final UUID handledUuid = HANDLED.get(Integer.valueOf(entityId));
            if (handledUuid != null && handledUuid.equals(uuid)) {
                continue; // 本命已处理（等待重生）
            }
            HANDLED.put(Integer.valueOf(entityId), uuid);
            handleDeath(player, tick);
        }
        HANDLED.keySet().retainAll(aliveNow);
        SEEN_ALIVE.retainAll(aliveNow);
    }

    private static void handleDeath(final McPlayer player, final long tick) {
        final boolean keep = keepInventory;
        final String name = player.getName();
        int droppedStacks = 0;
        int droppedItems = 0;
        boolean xpReset = false;
        boolean inventoryCleared = false;
        Location loc = null;
        try {
            loc = player.getLocation();
        } catch (final RuntimeException ignored) {
            // 位置不可用：不丢物品
        }
        if (keep) {
            // 保留背包与 XP，仅清除药水效果（vanilla 死亡清除效果）。
        } else {
            final PlayerInventory inventory;
            try {
                inventory = player.getInventory();
            } catch (final RuntimeException ex) {
                System.out.printf("[death] player=%s tick=%d could not read inventory: %s%n",
                        name, tick, ex);
                return;
            }
            ItemStack[] contents = null;
            if (inventory != null) {
                try {
                    contents = inventory.getContents();
                } catch (final RuntimeException ex) {
                    System.out.printf("[death] player=%s tick=%d could not snapshot inventory: %s%n",
                            name, tick, ex);
                }
            }
            final boolean canDrop = loc != null && loc.getWorld() != null;
            if (canDrop && contents != null) {
                for (final ItemStack stack : contents) {
                    if (stack == null || stack.isEmpty()) {
                        continue;
                    }
                    try {
                        loc.getWorld().dropItemNaturally(loc, stack.clone());
                        droppedStacks++;
                        droppedItems += stack.getAmount();
                    } catch (final RuntimeException ex) {
                        System.out.printf("[death] player=%s tick=%d failed to drop %s x%d: %s%n",
                                name, tick, stack.getType(), stack.getAmount(), ex);
                    }
                }
                try {
                    inventory.clear();
                    inventoryCleared = true;
                } catch (final RuntimeException ex) {
                    System.out.printf("[death] player=%s tick=%d failed to clear inventory: %s%n",
                            name, tick, ex);
                }
                try {
                    player.setTotalExperience(0);
                    xpReset = true;
                } catch (final RuntimeException ex) {
                    System.out.printf("[death] player=%s tick=%d failed to reset xp: %s%n",
                            name, tick, ex);
                }
            } else if (contents != null) {
                System.out.printf("[death] player=%s tick=%d no world/location at death:"
                        + " inventory NOT dropped and NOT cleared (kept to avoid silent loss)%n",
                        name, tick);
            }
        }
        boolean effectsCleared = false;
        try {
            effectsCleared = player.clearActivePotionEffects();
        } catch (final RuntimeException ex) {
            System.out.printf("[death] player=%s tick=%d failed to clear potion effects: %s%n",
                    name, tick, ex);
        }
        // round 144：doImmediateRespawn —— 死亡处理（掉落/清背包/清 XP/清效果）全部完成后
        // 才请求 native 自动重生；native 保证 0x42 死亡事件先写出，再发 0x50 等重生帧。
        boolean autoRespawnRequested = false;
        if (immediateRespawn) {
            try {
                final int entityId = player.getEntityId();
                if (entityId > 0) {
                    com.mcchajian.rt.NativeBridge.requestImmediateRespawn(entityId);
                    autoRespawnRequested = true;
                }
            } catch (final RuntimeException | LinkageError unavailable) {
                System.out.printf("[death] player=%s tick=%d doImmediateRespawn request"
                        + " failed: %s%n", name, tick, unavailable);
            }
        }
        System.out.printf("[death] player=%s tick=%d keepInventory=%s -> dropped %d stack(s)"
                + " / %d item(s); inventoryCleared=%s xpReset=%s effectsCleared=%s"
                + " autoRespawnRequested=%s%n",
                name, tick, keep, droppedStacks, droppedItems, inventoryCleared, xpReset,
                effectsCleared, autoRespawnRequested);
    }
}
