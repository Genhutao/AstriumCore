package com.mcchajian.rt.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 原版 1.21.11 配方书显示数据（Paper 真实抓包；见 {@link RecipeBookDisplaysData} 与
 * {@code tools/codegen/capture_recipe_displays.py} / {@code gen-recipe-displays.py}）。
 *
 * <p>每条有显示的配方保存：权威 display id（Paper {@code RecipeManager} 分配的
 * {@code RecipeDisplayId}）与 {@code ClientboundRecipeBookAddPacket} 的**原始 entry 字节**
 * （displayId + display 负载 + group + category + requirements + flags）。原样回放 entry
 * 字节可保证显示格式（shaped/shapeless/furnace/stonecutter/smithing 等）与客户端逐字节一致，
 * 无需在本运行时重新编码配方显示；12 个自定义/特殊配方（{@code armor_dye} 等）无显示，
 * 其 entry 为 {@code null}（原版 {@code /recipe give|take} 对它们报失败）。
 *
 * <p>数据来源：真实协议 bot 连接 Paper 1.21.11，逐配方 {@code /recipe give @s <id>} 抓
 * {@code 0x48}（count=1）得到；1458 条显示（id 0..1458，缺 770）+ 12 个无显示 = 1470 配方。
 */
public final class RecipeBookDisplays {

    /** 单条配方的显示记录。 */
    public static final class Entry {
        public final String id;
        public final int displayId;
        /** 原始 0x48 entry 字节（含末尾 flags 字节）；无显示的配方为 null。 */
        public final byte[] raw;

        Entry(final String id, final int displayId, final byte[] raw) {
            this.id = id;
            this.displayId = displayId;
            this.raw = raw;
        }
    }

    public static final int FLAG_NOTIFICATION = 1;
    public static final int FLAG_HIGHLIGHT = 2;

    private static final java.util.regex.Pattern ID =
            java.util.regex.Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Map<String, Entry> BY_ID;
    private static final Map<Integer, String> BY_DISPLAY;
    private static final List<String> ALL_IDS;

    static {
        final byte[] blob = RecipeBookDisplaysData.blob();
        if (blob.length < 9 || blob[0] != 'M' || blob[1] != 'C' || blob[2] != 'R'
                || blob[3] != 'D' || blob[4] != '1') {
            throw new IllegalStateException("recipe display capture: bad magic");
        }
        final int count = readU32(blob, 5);
        int off = 9;
        final Map<String, Entry> byId = new LinkedHashMap<String, Entry>();
        final Map<Integer, String> byDisplay = new HashMap<Integer, String>();
        final List<String> ids = new ArrayList<String>(count);
        for (int i = 0; i < count; i++) {
            if (off + 2 > blob.length) {
                throw new IllegalStateException("recipe display capture: truncated id length");
            }
            final int n = (blob[off] & 0xFF) | ((blob[off + 1] & 0xFF) << 8);
            off += 2;
            if (off + n + 8 > blob.length) {
                throw new IllegalStateException("recipe display capture: truncated entry header");
            }
            final String id = new String(blob, off, n, java.nio.charset.StandardCharsets.US_ASCII);
            off += n;
            final int displayId = readU32(blob, off);
            final int rawLen = readU32(blob, off + 4);
            off += 8;
            if (off + rawLen > blob.length) {
                throw new IllegalStateException("recipe display capture: truncated raw entry");
            }
            byte[] raw = null;
            if (displayId != -1) {
                raw = new byte[rawLen];
                System.arraycopy(blob, off, raw, 0, rawLen);
                if (rawLen == 0) {
                    throw new IllegalStateException("recipe display capture: empty entry for " + id);
                }
                final int prefix = readVarInt(raw, 0);
                if (prefix != displayId) {
                    throw new IllegalStateException("recipe display capture: entry id mismatch for "
                            + id + " (" + prefix + " vs " + displayId + ")");
                }
                if (byDisplay.put(Integer.valueOf(displayId), id) != null) {
                    throw new IllegalStateException("recipe display capture: duplicate display id "
                            + displayId);
                }
            } else if (rawLen != 0) {
                throw new IllegalStateException("recipe display capture: special with entry: " + id);
            }
            off += rawLen;
            ids.add(id);
            byId.put(id, new Entry(id, displayId, raw));
        }
        if (off != blob.length) {
            throw new IllegalStateException("recipe display capture: trailing bytes");
        }
        BY_ID = Collections.unmodifiableMap(byId);
        BY_DISPLAY = Collections.unmodifiableMap(byDisplay);
        ALL_IDS = List.copyOf(ids);
    }

    private RecipeBookDisplays() {
    }

    private static int readU32(final byte[] b, final int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static int readVarInt(final byte[] b, final int off) {
        int value = 0;
        int shift = 0;
        int pos = off;
        while (pos < b.length && shift < 35) {
            final int c = b[pos++] & 0xFF;
            value |= (c & 0x7F) << shift;
            if ((c & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
        throw new IllegalStateException("recipe display capture: bad VarInt in entry");
    }

    /** 规范化配方 id：小写、缺命名空间补 {@code minecraft:}；非法返回 null。 */
    public static String normalizeId(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.indexOf(':') < 0) {
            s = "minecraft:" + s;
        }
        return ID.matcher(s).matches() ? s : null;
    }

    /** 按配方 id 查记录（接受裸 id / 完整 id）；未知返回 null。 */
    public static Entry entry(final String rawId) {
        if (rawId == null) return null;
        final Entry direct = BY_ID.get(rawId);
        if (direct != null) return direct;
        final String id = normalizeId(rawId);
        return id == null ? null : BY_ID.get(id);
    }

    /** 是否为已捕获的原版配方（含无显示的 12 个特殊配方）。 */
    public static boolean isKnownRecipe(final String rawId) {
        return entry(rawId) != null;
    }

    /** 按 display id 反查配方 id；未知返回 null。 */
    public static String recipeForDisplay(final int displayId) {
        return BY_DISPLAY.get(Integer.valueOf(displayId));
    }

    /** 全部原版配方 id（按 id 排序 = 抓包顺序；1470 个）。 */
    public static List<String> allIds() {
        return ALL_IDS;
    }

    /** 有显示的配方数（1458）。 */
    public static int displayCount() {
        return BY_DISPLAY.size();
    }

    /** 配方总数（1470，含 12 个无显示特殊配方）。 */
    public static int recipeCount() {
        return ALL_IDS.size();
    }

    /**
     * 取某配方的原始 entry 字节（副本）。
     *
     * @param flagsOverride {@code -1} = 保留抓包 flags；否则把末尾 flags 字节替换为该值
     *                      （如初始包用 highlight=2 / 非高亮 0）
     * @return 副本；配方无显示/未知返回 null
     */
    public static byte[] rawEntry(final String rawId, final int flagsOverride) {
        final Entry e = entry(rawId);
        if (e == null || e.raw == null) {
            return null;
        }
        final byte[] copy = e.raw.clone();
        if (flagsOverride >= 0) {
            copy[copy.length - 1] = (byte) (flagsOverride & 0xFF);
        }
        return copy;
    }
}
