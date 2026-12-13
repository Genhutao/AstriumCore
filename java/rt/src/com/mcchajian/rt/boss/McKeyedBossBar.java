package com.mcchajian.rt.boss;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.KeyedBossBar;

/**
 * {@link KeyedBossBar} 的真实实现：{@link McBossBar} + {@link NamespacedKey}。
 *
 * <p>继承自 {@code McBossBar} 会得到同一套 774 下发语义；本类只补
 * {@link Keyed#getKey()} 与注册表身份。{@code Keyed} 由 {@code org.bukkit.Keyed} 生成壳
 * 提供（纯接口声明，无需实现细节）。
 */
public final class McKeyedBossBar extends McBossBar implements KeyedBossBar {

    private final NamespacedKey key;

    McKeyedBossBar(final NamespacedKey key, final String title, final BarColor color,
                   final BarStyle style, final BarFlag... flags) {
        super(title, color, style, flags);
        if (key == null) {
            throw new IllegalArgumentException("key is null");
        }
        this.key = key;
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    /**
     * Adventure 的 {@code Key} 视图（{@code org.bukkit.Keyed} 生成壳的 {@code key()}
     * 默认方法会抛 UOE；这里返回真实 key，避免插件调 {@code key()} 时踩壳）。
     */
    @Override
    public net.kyori.adventure.key.Key key() {
        return key;
    }

    @Override
    public String toString() {
        return "McKeyedBossBar{key=" + key + ", " + super.toString() + "}";
    }
}
