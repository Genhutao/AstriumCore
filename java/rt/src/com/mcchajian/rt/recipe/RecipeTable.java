package com.mcchajian.rt.recipe;

import com.mcchajian.rt.UnsafeAccess;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * C++ datapack 配方扁平表（{@code MCCHAJIAN_RECIPE_TABLE}）的 Java 只读访问器。
 *
 * <p><b>0 拷贝</b>：宿主在 JVM 创建前把 C++ 侧表基址写进环境变量
 * {@code MCCHAJIAN_RECIPE_TABLE}（十进制地址，见 {@code native/src/datapack/recipe_export.cpp}
 * 与 {@code native/src/datapack/datapack.h}）。本类用 {@link UnsafeAccess#getLong(long)}
 * 直接读同一进程内存，<b>不拷贝、不过 JNI</b>；定长 char 数组里的字符串按需解码成
 * Java String（只有真正被查询的字符串才分配）。
 *
 * <p>表内存布局（小端，ABI 冻结，与 {@code datapack.h} 逐字节一致）：
 * <pre>
 *   +0   u64 magic            = 0x4D43525054544231 ("MCRPTTB1")
 *   +8   u64 abi              = 1
 *   +16  u64 recipe_count
 *   +24  u64 unsupported_count
 *   +32  u64 record_bytes     = 896
 *   +40  u64 header_bytes     = 64
 *   +48  u64 reserved[2]
 *   +64  record[recipe_count]（每条 896 B）：
 *          +0    id[128]        +128  type[48]
 *          +176  namespace_id[64]  +240 result[64]
 *          +304  u32 result_count  +308 u32 ingredient_count
 *          +312  u32 supported     +316 u32 reserved
 *          +320  ingredients[9][64]
 *   ...  unsupported[unsupported_count]（每条 56 B：type[48] + u32 count + u32 reserved）
 * </pre>
 *
 * <p><b>不伪造/失败语义</b>：环境变量缺失 = 宿主没有加载 datapack（合法，返回
 * {@code null}）；环境变量存在但 magic/abi/尺寸不符 = 数据源损坏，类初始化时
 * fail-fast 抛 {@link IllegalStateException}（绝不静默读错内存）。
 *
 * <p><b>测试回退</b>：独立 JVM（读不到宿主地址空间）可用
 * {@code -Dmcchajian.recipe.table.file=<文件>} / 环境变量
 * {@code MCCHAJIAN_RECIPE_TABLE_FILE} 读取宿主经 {@code MCCHAJIAN_RECIPE_DUMP}
 * 落盘的同一份字节；这只是诊断路径，宿主内仍走 0 拷贝地址路径。
 */
public final class RecipeTable {

    /** 表 magic（{@code "MCRPTTB1"} 小端）。 */
    public static final long MAGIC = 0x4D43525054544231L;
    /** 表 ABI 版本。 */
    public static final long ABI = 1L;
    /** 表头字节数。 */
    public static final int HEADER_BYTES = 64;
    /** 单条记录字节数。 */
    public static final int RECORD_BYTES = 896;
    /** 单条信息部分字节数（记录内 ingredients 前）。 */
    public static final int INFO_BYTES = 320;
    /** 未支持类型条目字节数。 */
    public static final int UNSUPPORTED_BYTES = 56;

    // ---- 记录内字段偏移 ----
    private static final int OFF_ID = 0;
    private static final int OFF_TYPE = 128;
    private static final int OFF_NAMESPACE = 176;
    private static final int OFF_RESULT = 240;
    private static final int OFF_RESULT_COUNT = 304;
    private static final int OFF_INGREDIENT_COUNT = 308;
    private static final int OFF_INGREDIENTS = 320;
    private static final int INGREDIENT_SLOTS = 9;
    private static final int INGREDIENT_STRIDE = 64;

    private static final int MAX_ID = 128;
    private static final int MAX_TYPE = 48;
    private static final int MAX_NAMESPACE = 64;
    private static final int MAX_ITEM = 64;

    /** 环境变量：表基址（十六/十进制地址，宿主进程 VA）。 */
    private static final String ENV_TABLE = "MCCHAJIAN_RECIPE_TABLE";
    /** 系统属性回退（便于自测；与 ShmLayout 同风格）。 */
    private static final String PROP_TABLE = "mcchajian.recipe.table";
    /** 环境变量：落盘表文件（独立 JVM 诊断路径）。 */
    private static final String ENV_FILE = "MCCHAJIAN_RECIPE_TABLE_FILE";
    /** 系统属性：落盘表文件。 */
    private static final String PROP_FILE = "mcchajian.recipe.table.file";
    /** 环境变量：期望总字节数（可选，存在时校验，防止版本漂移）。 */
    private static final String ENV_BYTES = "MCCHAJIAN_RECIPE_BYTES";

    /** 单条记录/字符串读取源（地址路径 0 拷贝；文件路径仅诊断）。 */
    private interface Source {
        long u64(long offset);

        byte b(long offset);
    }

    private final Source source;
    private final String sourceDescription;
    private final int recipeCount;
    private final int unsupportedCount;
    private final long totalBytes;

    private RecipeTable(final Source source, final String sourceDescription,
                        final int recipeCount, final int unsupportedCount,
                        final long totalBytes) {
        this.source = source;
        this.sourceDescription = sourceDescription;
        this.recipeCount = recipeCount;
        this.unsupportedCount = unsupportedCount;
        this.totalBytes = totalBytes;
    }

    /**
     * 打开表：地址路径优先，其次落盘文件路径；都没有返回 {@code null}。
     *
     * @return 只读表视图；未挂载返回 {@code null}
     * @throws IllegalStateException 数据源存在但 magic/abi/尺寸不符（fail-fast）
     */
    public static RecipeTable open() {
        String raw = System.getenv(ENV_TABLE);
        if (raw == null || raw.trim().isEmpty()) {
            raw = System.getProperty(PROP_TABLE);
        }
        if (raw != null && !raw.trim().isEmpty()) {
            final long address;
            try {
                address = Long.parseUnsignedLong(raw.trim());
            } catch (NumberFormatException ex) {
                throw new IllegalStateException(ENV_TABLE + " 非法地址: " + raw, ex);
            }
            if (address == 0L) {
                throw new IllegalStateException(ENV_TABLE + " 为 0（宿主未发布配方表）");
            }
            return load(new AddressSource(address), "address=0x" + Long.toHexString(address));
        }
        String file = System.getenv(ENV_FILE);
        if (file == null || file.trim().isEmpty()) {
            file = System.getProperty(PROP_FILE);
        }
        if (file != null && !file.trim().isEmpty()) {
            return load(openFile(file.trim()), "file=" + file.trim());
        }
        return null;
    }

    private static Source openFile(final String pathText) {
        final Path path = Paths.get(pathText);
        final byte[] bytes;
        try {
            bytes = Files.readAllBytes(path);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "not implemented: 读取配方表文件失败 " + pathText + "（" + ex + "）", ex);
        }
        if (bytes.length < HEADER_BYTES) {
            throw new IllegalStateException("配方表文件过短: " + bytes.length + " B");
        }
        return new BufferSource(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN));
    }

    private static RecipeTable load(final Source source, final String description) {
        final long magic = source.u64(0L);
        final long abi = source.u64(8L);
        if (magic != MAGIC || abi != ABI) {
            throw new IllegalStateException(String.format(
                    "配方表头不符：magic=0x%016X (期望 0x%016X) abi=%d (期望 %d) [%s]",
                    magic, MAGIC, abi, ABI, description));
        }
        final long recordBytes = source.u64(32L);
        final long headerBytes = source.u64(40L);
        if (recordBytes != RECORD_BYTES || headerBytes != HEADER_BYTES) {
            throw new IllegalStateException(String.format(
                    "配方表 ABI 漂移：record_bytes=%d (期望 %d) header_bytes=%d (期望 %d) [%s]",
                    recordBytes, RECORD_BYTES, headerBytes, HEADER_BYTES, description));
        }
        final long count = source.u64(16L);
        final long unsupported = source.u64(24L);
        if (count < 0L || count > 1_000_000L || unsupported < 0L || unsupported > 1_000_000L) {
            throw new IllegalStateException(String.format(
                    "配方表计数非法：count=%d unsupported=%d [%s]", count, unsupported, description));
        }
        final long total = HEADER_BYTES + count * RECORD_BYTES + unsupported * UNSUPPORTED_BYTES;
        final String bytesRaw = System.getenv(ENV_BYTES);
        if (bytesRaw != null && !bytesRaw.trim().isEmpty()) {
            try {
                final long expected = Long.parseUnsignedLong(bytesRaw.trim());
                if (expected != total) {
                    throw new IllegalStateException(String.format(
                            "配方表尺寸漂移：宿主发布 %d B，按表头计算 %d B [%s]",
                            expected, total, description));
                }
            } catch (NumberFormatException ignored) {
                // 非法期望值只作诊断忽略；表自身校验仍然生效
            }
        }
        return new RecipeTable(source, description, (int) count, (int) unsupported, total);
    }

    // ---------------------------------------------------------------- 查询

    /** 已支持配方数。 */
    public int recipeCount() {
        return recipeCount;
    }

    /** 未支持类型种数。 */
    public int unsupportedCount() {
        return unsupportedCount;
    }

    /** 表总字节数（按表头计算）。 */
    public long totalBytes() {
        return totalBytes;
    }

    /** 数据源描述（诊断用）。 */
    public String sourceDescription() {
        return sourceDescription;
    }

    /** 第 index 条配方 id（{@code ns:path}）。 */
    public String id(final int index) {
        return str(recordBase(index) + OFF_ID, MAX_ID);
    }

    /** 第 index 条配方原始 type（如 {@code minecraft:crafting_shaped}）。 */
    public String type(final int index) {
        return str(recordBase(index) + OFF_TYPE, MAX_TYPE);
    }

    /** 第 index 条配方命名空间。 */
    public String namespace(final int index) {
        return str(recordBase(index) + OFF_NAMESPACE, MAX_NAMESPACE);
    }

    /** 第 index 条配方结果物品 id。 */
    public String resultItem(final int index) {
        return str(recordBase(index) + OFF_RESULT, MAX_ITEM);
    }

    /** 第 index 条配方结果数量。 */
    public int resultCount(final int index) {
        return u32(recordBase(index) + OFF_RESULT_COUNT);
    }

    /** 第 index 条配方原料个数（shaped 为非空格子数）。 */
    public int ingredientCount(final int index) {
        return u32(recordBase(index) + OFF_INGREDIENT_COUNT);
    }

    /**
     * 第 index 条配方的第 slot 个原料串（{@code "minecraft:stone"} 或 {@code "#ns:tag"}；
     * 空白格为空串）。
     */
    public String ingredient(final int index, final int slot) {
        if (slot < 0 || slot >= INGREDIENT_SLOTS) {
            throw new IllegalArgumentException("slot 越界: " + slot);
        }
        return str(recordBase(index) + OFF_INGREDIENTS + (long) slot * INGREDIENT_STRIDE,
                MAX_ITEM);
    }

    /** 第 index 个未支持类型的原始 type。 */
    public String unsupportedType(final int index) {
        final long base = (long) HEADER_BYTES + (long) recipeCount * RECORD_BYTES
                + (long) index * UNSUPPORTED_BYTES;
        return str(base, MAX_TYPE);
    }

    /** 第 index 个未支持类型被跳过的配方数。 */
    public int unsupportedRecipeCount(final int index) {
        final long base = (long) HEADER_BYTES + (long) recipeCount * RECORD_BYTES
                + (long) index * UNSUPPORTED_BYTES;
        return u32(base + 48L);
    }

    // ---------------------------------------------------------------- 底层读取

    private long recordBase(final int index) {
        if (index < 0 || index >= recipeCount) {
            throw new IndexOutOfBoundsException("recipe index 越界: " + index
                    + "（count=" + recipeCount + "）");
        }
        return (long) HEADER_BYTES + (long) index * RECORD_BYTES;
    }

    /** 读 u32 字段：按 8 字节对齐读 u64 后移位（不越界、不依赖未对齐访问）。 */
    private int u32(final long offset) {
        final long aligned = offset & ~7L;
        final long word = source.u64(aligned);
        return (int) (word >>> ((int) (offset - aligned) * 8));
    }

    /** 读定长 UTF-8 字符串（到首个 NUL，最多 cap 字节）。 */
    private String str(final long offset, final int cap) {
        final byte[] bytes = new byte[cap];
        int length = 0;
        while (length < cap) {
            final byte value = source.b(offset + length);
            if (value == 0) {
                break;
            }
            bytes[length++] = value;
        }
        return new String(bytes, 0, length, StandardCharsets.UTF_8);
    }

    /** 宿主进程内地址读取（0 拷贝、0 JNI）。 */
    private static final class AddressSource implements Source {

        private final long base;

        AddressSource(final long base) {
            this.base = base;
        }

        @Override
        public long u64(final long offset) {
            return UnsafeAccess.getLong(base + offset);
        }

        @Override
        public byte b(final long offset) {
            // 8 字节对齐读 + 移位：全程有界（字段都在记录/表头内），不产生未对齐读。
            final long aligned = offset & ~7L;
            final long word = UnsafeAccess.getLong(base + aligned);
            return (byte) (word >>> ((int) (offset - aligned) * 8));
        }
    }

    /** 落盘文件读取（仅独立 JVM 诊断路径；1 次文件读，非 0 拷贝）。 */
    private static final class BufferSource implements Source {

        private final ByteBuffer buffer;

        BufferSource(final ByteBuffer buffer) {
            this.buffer = buffer;
        }

        @Override
        public long u64(final long offset) {
            return buffer.getLong((int) offset);
        }

        @Override
        public byte b(final long offset) {
            return buffer.get((int) offset);
        }
    }
}
