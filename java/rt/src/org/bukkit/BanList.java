package org.bukkit;

/**
 * L-P1-04：手写真实 {@code BanList} 接口（替换 codegen 生成壳）。
 *
 * <p>签名与真实 paper-api 1.21.11 完全一致（二进制兼容）。数据源是 native 封禁快照
 * （{@code banned-players.json} / {@code banned-ips.json}），实现类
 * {@code com.mcchajian.rt.playerdata.McBanList}：
 * <ul>
 *   <li>读：纯内存哈希查表；</li>
 *   <li>写：{@code addBan/pardon} 立即原子落盘（同目录 tmp + 原子替换），重启后仍生效；</li>
 *   <li>过期：{@code expires} 已过的条目不拦截登录、不出现在列表里（vanilla 语义）。</li>
 * </ul>
 *
 * <p>本接口登记在 {@code tools/codegen/skip-runtime.txt}，生成器不会覆盖。
 *
 * @param <T> 封禁目标类型
 */
public interface BanList<T> {

    /**
     * 按目标文本取封禁条目（玩家 = UUID；IP = IP 文本）。
     *
     * @param target 目标文本
     * @return 条目；不存在 / 已过期 → {@code null}
     */
    <E extends BanEntry<? super T>> E getBanEntry(String target);

    /** 按目标对象取封禁条目。 */
    BanEntry<T> getBanEntry(T target);

    /** 添加一条玩家封禁（{@code target} = 名字或 UUID 文本），返回新条目。 */
    <E extends BanEntry<? super T>> E addBan(String target, String reason,
                                             java.util.Date expires, String source);

    /** 添加一条封禁，返回新条目。 */
    BanEntry<T> addBan(T target, String reason, java.util.Date expires, String source);

    /** 添加一条封禁（Instant 过期时间）。 */
    BanEntry<T> addBan(T target, String reason, java.time.Instant expires, String source);

    /** 添加一条封禁（Duration 过期时间；{@code null} = 永久）。 */
    BanEntry<T> addBan(T target, String reason, java.time.Duration duration, String source);

    /** 当前全部条目（不含已过期；只读快照）。 */
    java.util.Set<BanEntry> getBanEntries();

    <E extends BanEntry<? super T>> java.util.Set<E> getEntries();

    /** 目标是否被封禁（已过期 = 否）。 */
    boolean isBanned(T target);

    boolean isBanned(String target);

    /** 解除封禁并立即落盘。 */
    void pardon(T target);

    void pardon(String target);

    /** 封禁列表类型。 */
    enum Type {
        NAME, IP, PROFILE
    }
}
