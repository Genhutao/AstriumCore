// ============================================================================
//  org.bukkit.map.MapCursorCollection —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（10 个方法）；实现逐方法对照 paper-api 字节码
//  （ArrayList 持有 + 各 addCursor 便捷重载）。
// ============================================================================
package org.bukkit.map;

import java.util.ArrayList;
import java.util.List;

import net.kyori.adventure.text.Component;

/**
 * 地图光标集合——<b>真实实现</b>（生成壳 10 个方法全部 UOE）。
 *
 * <p>纯集合容器：{@link #addCursor} 返回加入的光标；便捷重载按坐标/方向/类型/
 * 可见性/标题构造 {@link MapCursor}（需要 {@link MapCursor} 手写真实类）。
 */
public final class MapCursorCollection {

    private final List<MapCursor> cursors = new ArrayList<>();

    public int size() {
        return cursors.size();
    }

    public MapCursor getCursor(final int index) {
        return cursors.get(index);
    }

    public boolean removeCursor(final MapCursor cursor) {
        return cursors.remove(cursor);
    }

    public MapCursor addCursor(final MapCursor cursor) {
        cursors.add(cursor);
        return cursor;
    }

    public MapCursor addCursor(final int x, final int y, final byte direction) {
        return addCursor(x, y, direction, (byte) 0, true);
    }

    public MapCursor addCursor(final int x, final int y, final byte direction, final byte type) {
        return addCursor(x, y, direction, type, true);
    }

    public MapCursor addCursor(final int x, final int y, final byte direction, final byte type,
                               final boolean visible) {
        return addCursor(new MapCursor((byte) x, (byte) y, direction, type, visible));
    }

    public MapCursor addCursor(final int x, final int y, final byte direction, final byte type,
                               final boolean visible, final String caption) {
        return addCursor(new MapCursor((byte) x, (byte) y, direction, type, visible, caption));
    }

    public MapCursor addCursor(final int x, final int y, final byte direction, final byte type,
                               final boolean visible, final Component caption) {
        return addCursor(new MapCursor((byte) x, (byte) y, direction, type, visible, caption));
    }
}
