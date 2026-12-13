package org.bukkit;

/**
 * L-P1-04：手写真实 {@code BanEntry} 接口（替换 codegen 生成壳）。
 *
 * <p>签名与真实 paper-api 1.21.11 完全一致（二进制兼容），实现类是
 * {@code com.mcchajian.rt.playerdata.McBanEntry}：它直接映射 native 封禁快照里的
 * 一条记录（uuid → 玩家封禁 / ip → IP 封禁），{@link #save()} 触发原子落盘，
 * {@link #remove()} 等同 pardon。
 *
 * <p>本接口登记在 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 *
 * @param <T> 封禁目标类型（profile / {@link String} 名字 / {@link String} IP）
 */
public interface BanEntry<T> {

    /** 封禁目标的规范文本（玩家 = UUID；IP 封禁 = IP 文本）。 */
    String getTarget();

    /** 封禁目标对象（玩家 = 名字或 profile；IP = IP 文本）。 */
    T getBanTarget();

    /** 创建时间（UTC；快照里没有记录时返回 epoch 0 而不是假造当前时间）。 */
    java.util.Date getCreated();

    void setCreated(java.util.Date date);

    /** 操作者（控制台 / 玩家名）。 */
    String getSource();

    void setSource(String source);

    /** 过期时间；{@code null} = 永久。 */
    java.util.Date getExpiration();

    void setExpiration(java.util.Date expiration);

    String getReason();

    void setReason(String reason);

    /** 把本条目当前字段写回封禁文件（native 原子替换）。 */
    void save();

    /** 解除封禁（等同 pardon，立即落盘）。 */
    void remove();
}
