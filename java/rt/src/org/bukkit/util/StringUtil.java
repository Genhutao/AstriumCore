// ============================================================================
//  org.bukkit.util.StringUtil —— 手写真实实现（skip-runtime 白名单）
//
//  公开签名与 paper-api 完全一致（2 个静态方法）；实现逐方法对照 paper-api 字节码
//  （Guava Preconditions 校验 + regionMatches 大小写不敏感前缀匹配）。
// ============================================================================
package org.bukkit.util;

import java.util.Collection;

/**
 * 字符串工具——<b>真实实现</b>（生成壳 2 个方法全部 UOE）。
 *
 * <p>用于命令 Tab 补全的"部分匹配"语义：前缀比较大小写不敏感
 * （{@link String#regionMatches(boolean, int, String, int, int)}，等价 paper-api）。
 */
public class StringUtil {

    public static <T extends Collection<? super String>> T copyPartialMatches(final String token,
            final Iterable<String> originals, final T collection)
            throws UnsupportedOperationException, IllegalArgumentException {
        com.google.common.base.Preconditions.checkArgument(token != null,
                "Search token cannot be null");
        com.google.common.base.Preconditions.checkArgument(collection != null,
                "Collection cannot be null");
        com.google.common.base.Preconditions.checkArgument(originals != null,
                "Originals cannot be null");
        for (final String string : originals) {
            if (startsWithIgnoreCase(string, token)) {
                collection.add(string);
            }
        }
        return collection;
    }

    public static boolean startsWithIgnoreCase(final String string, final String prefix)
            throws IllegalArgumentException, NullPointerException {
        com.google.common.base.Preconditions.checkArgument(string != null,
                "Cannot check a null string for a match");
        if (string.length() < prefix.length()) {
            return false;
        }
        return string.regionMatches(true, 0, prefix, 0, prefix.length());
    }
}
