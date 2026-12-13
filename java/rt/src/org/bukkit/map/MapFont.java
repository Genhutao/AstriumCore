// ============================================================================
//  org.bukkit.map.MapFont —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名 / 嵌套 CharacterSprite 与 paper-api 完全一致（7 + 3 个方法）；
//  实现逐方法对照 paper-api 字节码（§; 颜色段跳过 + 等宽字距）。
// ============================================================================
package org.bukkit.map;

import java.util.HashMap;

/**
 * 地图字体——<b>真实实现</b>（生成壳 10 个方法全部 UOE）。
 *
 * <p>字符宽度语义与 paper-api 一致：逐字符查表累加宽度，末尾追加
 * {@code text.length() - 1} 个像素字距；{@code §xxx;} 颜色段不参与宽度；
 * {@link #isValid(String)} 只接受已注册字符、{@code §} 与换行。
 */
public class MapFont {

    private final HashMap<Character, CharacterSprite> chars = new HashMap<>();
    private int height = 0;
    protected boolean malleable = true;

    public void setChar(final char ch, final CharacterSprite sprite) {
        if (!malleable) {
            throw new IllegalStateException("this font is not malleable");
        }
        chars.put(Character.valueOf(ch), sprite);
        if (sprite.getHeight() > height) {
            height = sprite.getHeight();
        }
    }

    public CharacterSprite getChar(final char ch) {
        return chars.get(Character.valueOf(ch));
    }

    public int getWidth(final String text) {
        if (!isValid(text)) {
            throw new IllegalArgumentException("text contains invalid characters");
        }
        if (text.length() == 0) {
            return 0;
        }
        int width = 0;
        for (int i = 0; i < text.length(); i++) {
            final char ch = text.charAt(i);
            if (ch == org.bukkit.ChatColor.COLOR_CHAR) {
                final int index = text.indexOf(';', i);
                if (index >= 0) {
                    i = index;
                } else {
                    throw new IllegalArgumentException("Text contains unterminated color string");
                }
            } else {
                width += chars.get(Character.valueOf(ch)).getWidth();
            }
        }
        width += text.length() - 1;
        return width;
    }

    public int getHeight() {
        return height;
    }

    public boolean isValid(final String text) {
        for (int i = 0; i < text.length(); i++) {
            final char ch = text.charAt(i);
            if (ch != org.bukkit.ChatColor.COLOR_CHAR && ch != '\n' && chars.get(Character.valueOf(ch)) == null) {
                return false;
            }
        }
        return true;
    }

    /** 单字符像素点阵（width × height，行主序）。 */
    public static class CharacterSprite {

        private final int width;
        private final int height;
        private final boolean[] data;

        public CharacterSprite(final int width, final int height, final boolean[] data) {
            this.width = width;
            this.height = height;
            this.data = data;
            if (data.length != width * height) {
                throw new IllegalArgumentException("size of data does not match dimensions");
            }
        }

        public boolean get(final int row, final int col) {
            if (row < 0 || col < 0 || row >= height || col >= width) {
                return false;
            }
            return data[row * width + col];
        }

        public int getWidth() {
            return width;
        }

        public int getHeight() {
            return height;
        }
    }
}
