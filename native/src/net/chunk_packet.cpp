// ============================================================================
//  native/src/net/chunk_packet.cpp —— 区块数据包（Chunk Data）编码器实现
//  契约见 chunk_packet.h（协议 774 / 1.21.11）。
//
//  实现要点：
//    1. Block states 用**实际最小位宽**的间接调色板（>=4），palette > 256 时
//       退化为 15-bit 直接调色板（全局 stateId 直存）；
//    2. packed long **不跨 long 边界**（1.16+ 规则），与 anvil.cpp 的
//       value_at 解码公式逐位互逆：
//         longIdx = idx / (64/bits);  shift = (idx % (64/bits)) * bits;
//         value   = (longs[longIdx] >> shift) & ((1<<bits)-1)
//    3. 所有写操作先判 cap，缓冲不足返回 -3（*out_len 给出所需大小），绝不越界；
//    4. 不伪造数据：区块未装载返回 -2，stateId 超出 15-bit 直接调色板上限返回 -4；
//       light 掩码置位但段指针为 NULL 返回 -5（INTERNAL，绝不写全 0 假装"该段黑"）；
//    5. s == nullptr 表示"全 air 区块"，与真实区块共用本编码器（唯一实现）；
//    6. Heightmaps 是 774 的 map 格式（不再是 1.21.4 的 NBT），段长 static_assert
//       + 运行期双重锁死为 895 字节；
//    7. 光照两级路径：mc_net_encode_chunk_data() == _light(s, NULL, ...) 是**逐字节
//       冻结的旧路径**（sky 全 15 + block 空）；只有传入带数据的 mc_light_chunk*
//       才写真实逐区块光照（掩码/数组见 light.h）。
//    8. 空段压缩（Empty Mask，vanilla 同款）：真实光照路径把 26 段逐段做 2048 字节
//       "真全 0" 检查（memcmp 静态零页；CRT 的 memcmp 是 SIMD 实现）。全 0 段从
//       Sky/Block Light Mask 里剔除、不发 2050 字节数组，改由 Empty Sky/Block
//       Light Mask 明确声明"该段全 0"（客户端对空掩码段按全 0 处理，语义等价）。
//       **只**在真实光照路径启用：旧路径（lc == NULL / 无数据）字节完全不变。
//       payload_size 用过滤后的数据掩码计算（Empty 掩码 = 26 位补集），保证预检精确。
//    9. R4（audit-perf3）编码批量化——**字节布局与旧实现逐字节一致**，只改写入方式：
//       · Writer 改为"预分配 + 批量写"：容量检查上提到**每段/每组件一次**（ensure），
//         段内用无检查的定长写（be16/be32/be64/varint），大块数据一律 memcpy；
//         旧实现每个字节/每个 long 都做一次 cap 判断 + memcpy 函数调用（Debug /Od
//         下每次都是真实调用），这是 264 us/区块的主因之一。
//       · Heightmaps（895 B 全定长）与旧路径光照段（2050 B × 26，定长）在编译期
//         生成常量块，运行期各一次 memcpy；Data 段的统一段（全 air / 全同方块）
//         走 O(1) 快路径，不再逐格扫 4096 次。
//       · 非统一段的调色板查找用**线程局部** 65536 槽表（O(1) 查表 + 只清除本段
//         用过的表项），替代逐格线性搜索 palette（O(4096 × palette_len)）。
//       · Data 暂存缓冲与调色板表都是 thread_local：连接线程复用，写入零分配。
// ============================================================================
#include "chunk_packet.h"
#include "../bridge/biome_overrides.h"

#include <array>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <mutex>
#include <vector>

#include "anvil.h"
#include "light.h"
#include "store.h"
#include "../world/classic_754.h"
#include "end_gateway.h"
#include "blaze_spawner.h"
#include "beacon.h"
#include "sign_text.h"
#include "worldgen.h"  // P0：生成区块的群系（worldgen → 0x2C biome cells）
// 区块 NBT（biomes / block_entities）：store 只保存方块状态，群系/方块实体只能
// 从区块 NBT 读；NBT 解压/解析走 bridge/nbt.{h,cpp}（与 attrs/anvil 同一实现）。
#include "nbt.h"
// 方块注册表（heightmap 谓词按方块分类，见下方 BlockKind 表）。
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "biome_palette.h"

namespace {

// ------------------------------------------------------------------ 常量
constexpr int kSections = 24;                    // 世界 y=-64..319
constexpr int kSectionVolume = 16 * 16 * 16;     // 4096
constexpr int kLightSections = kSections + 2;    // 光照数据带上下各一段：26
constexpr std::uint32_t kAirState = 0;           // 注册表里 air 的 stateId
constexpr std::uint32_t kMaxWireState = 0x7FFFu; // 15-bit 直接调色板上限
using BiomeId = std::uint8_t;                    // Protocol 774 uses 7-bit wire IDs.
constexpr std::uint32_t kBiomeIdMax = 64;        // 65 vanilla biomes, IDs 0..64.
constexpr BiomeId kBiomePlains = 40;             // vanilla 字典序下标
static_assert(kBiomeIdMax < (1u << 7) && kBiomePlains <= kBiomeIdMax);
constexpr std::uint32_t kLightArrayBytes = 2048;

// 光照段掩码的合法位集：26 bit（bit0 = 世界下方边界段，bit1..24 = 世界段，
// bit25 = 世界上方边界段）。
constexpr std::uint32_t kLightMaskAll = (std::uint32_t{1} << kLightSections) - 1u;
static_assert(kLightMaskAll == 0x03FFFFFFu, "光照段掩码必须是 26 位");

// BitSet 置位数（只按 26 位算；用作光照数组个数）。
constexpr std::size_t light_popcount(std::uint32_t mask) noexcept {
    std::size_t n = 0;
    while (mask != 0u) {
        mask &= mask - 1u; // 清最低置位
        ++n;
    }
    return n;
}

// BitSet 的线缆长度：0 个置位 -> VarInt(0) = 1 字节；
// 否则 1 个 long（VarInt(1) + 8 字节 = 9 字节；26 位只需 1 个 long）。
constexpr std::size_t bitset_bytes(std::uint32_t mask) noexcept {
    return mask == 0u ? 1u : 9u;
}

// 一类光照数组的字节数（每元素 = VarInt(2048) + 2048 字节 = 2050）。
// VarInt(2048) 恒为 2 字节（0x800 -> 0x80 0x10）；后面对 varint_size 的断言锁死。
constexpr std::size_t kLightArrayWireBytes = 2048u + 2u;
constexpr std::size_t light_arrays_bytes(std::uint32_t mask) noexcept {
    return light_popcount(mask) * kLightArrayWireBytes;
}

// 全 0 判定用的静态零页（2048 字节，只读）。memcmp 走 CRT 的 SIMD 实现，
// 比手写逐字节循环快一个数量级；26 段 × 2 类 × 2048B ≈ 106 KB 扫描约几 µs。
// **逐字节**比较（不是"看起来空"）：只有 2048 字节全等于 0 才返回 true。
alignas(64) constexpr std::uint8_t kZeroLightArray[kLightArrayBytes] = {};
static_assert(sizeof(kZeroLightArray) == kLightArrayBytes, "零页长度必须是 2048 字节");

inline bool light_array_all_zero(const std::uint8_t* arr) noexcept {
    return std::memcmp(arr, kZeroLightArray, kLightArrayBytes) == 0;
}

// Data 段最坏情况：24 × 每段 8197 字节（15-bit 直存：2+1+VarInt(1024)+1024×8=8197），
// 取 8200 留一点余量 -> 196800 字节。
constexpr std::size_t kSectionDataMaxBytes = 24u * 8200u;

// Heightmaps（774 = 1.21.11 起改为 **map<Heightmap.Types, long[]>**，不再用 NBT）：
//   VarInt 条目数 + N × ( VarInt type id + VarInt long 数 + long 数 × i64 BE )
//
// 依据（1.21.11 服务端 jar 反汇编，见交付说明里的 javap 片段）：
//   ClientboundLevelChunkPacketData.<clinit>:
//     HEIGHTMAPS_STREAM_CODEC = ByteBufCodecs.map(EnumMap::new,
//         Heightmap$Types.STREAM_CODEC, ByteBufCodecs.LONG_ARRAY)
//   ByteBufCodecs$29.encode: writeCount(ByteBuf,size,max) 即 VarInt(size)，
//     再对每个 entry 依次 encode(key) / encode(value)；
//   Heightmap$Types.STREAM_CODEC = ByteBufCodecs.idMapper(BY_ID, Types::getId)
//     -> VarInt(getId())；
//   ByteBufCodecs.LONG_ARRAY -> FriendlyByteBuf.writeLongArray:
//     VarInt(arraylength) 再逐元素 ByteBuf.writeLong（大端 8 字节）。
//
// 服务端只发 sendToClient()==true（Usage.CLIENT）的高度图：WORLD_SURFACE=1、
// MOTION_BLOCKING=4、MOTION_BLOCKING_NO_LEAVES=5。共 **3 组**（不是 9 组）：
// Heightmap$Types 只有 6 个枚举常量，其中 Usage.CLIENT 的恰好 3 个
// （WORLD_SURFACE / MOTION_BLOCKING / MOTION_BLOCKING_NO_LEAVES），
// WORLD_SURFACE_WG / OCEAN_FLOOR_WG / OCEAN_FLOOR 分别属于 WORLDGEN/LIVE_WORLD。
//
// 每组 long 数 = ceil(256 / (64/9)) = 37：
//   Heightmap.<init> 用 Mth.ceillog2(chunk.getHeight()+1) 位、256 列；
//   1.21 世界高度 384 -> 385 -> 9 bit；SimpleBitStorage 按 valuesPerLong=7
//   打包且**不跨 long 边界**（1.16+ 规则），ceil(256/7)=37。
//   **打包细节（Paper 抓包字节反推验证）**：
//     · 每 long 内第 k 个值在 bit k*9（**低位移先**，little-endian 打包）；
//     · 37 = 36 个装满 7 值 + 1 个只装 4 值（索引 252..255），不是"2304 bit=36 long"；
//     · long 上**线缆时按大端 8 字节写**（FriendlyByteBuf.writeLong 是 BE），
//       所以"内部小端打包 + 外部大端写 long"同时成立：
//       全 5 的首 long = 0x0140A05028140A05、末 long = 0x0000000028140A05。
//   §2 的 Paper R5 (0,1) 抓包字节 `03 01 25 01 40 a0 50 28 14 0a 05 …` 即此。
//     · map 的 entry 顺序**无语义**（按 Heightmap$Types 键的 EnumMap，客户端按键写入），
//       且 Paper 每次 JVM 启动的顺序并不固定（R1/R4 = 4,5,1；R5 = 1,5,4，实测），
//       因此与 Paper 比对必须**按 type 配对逐字节比 37 个 long**，不能按数组下标比。
//       本实现固定写 {1,5,4}（与 R5 抓包一致，便于整段字节对照）。
//
// 单项定长（type id 1..5、long 数 37 都只占 1 字节 VarInt）：
//   VarInt(37) + 37×8 = 298 字节；总长 1 + 3×298 = 895 字节。
constexpr int kHeightmapBits = 9;                                // 世界高度 385 -> 9 bit
constexpr int kHeightmapLongCount = 37;                          // ceil(256 / (64/9))
constexpr int kHeightmapValuesPerLong = 64 / kHeightmapBits;     // 7
constexpr std::uint32_t kHeightmapTypeIds[] = {1u, 5u, 4u};      // WORLD_SURFACE / NO_LEAVES / MOTION_BLOCKING
constexpr std::size_t kHeightmapTypeCount =
    sizeof(kHeightmapTypeIds) / sizeof(kHeightmapTypeIds[0]);
constexpr std::size_t kHeightmapEntryBytes =
    1 /* VarInt(type id) */ + 1 /* VarInt(37) */ +
    static_cast<std::size_t>(kHeightmapLongCount) * 8;
constexpr std::size_t kHeightmapsMapBytes =
    1 /* VarInt(3) */ + kHeightmapTypeCount * kHeightmapEntryBytes;
// 锁死段长：总长度算错会让整包错位（客户端解析直接失败）。
static_assert(kHeightmapsMapBytes == 895,
              "Heightmaps（774 map 格式）段长必须恒为 895 字节");
static_assert(kHeightmapValuesPerLong == 7 && kHeightmapLongCount == 37,
              "9 bit/256 列的 heightmap 打包必须恰好 7 值/long、37 long");

// ------------------------------------------------------------------ 写缓冲（R4）
// 定长缓冲写入器：容量检查由调用方**按段/按组件**用 ensure() 上提；段内写入无检查
// （be16/be32/be64/varint/bytes 都是纯存储），大块数据一次 memcpy。
//   · 任何一次 ensure 失败只把 ok_ 置 false（绝不越界写），上层据此返回负错误码；
//   · 成功路径写出的**字节序列与旧逐字节 Writer 完全相同**（线缆格式不变）。
// 这样热路径上不再有"每个字节一次 cap 判断 + memcpy 函数调用"的成本。
class Writer {
public:
    Writer(std::uint8_t* buf, std::size_t cap) noexcept : buf_(buf), cap_(cap) {}

    bool ok() const noexcept { return ok_; }
    std::size_t size() const noexcept { return len_; }

    // 预留 n 字节。false = 缓冲不足（ok_ 已置 false），调用方必须立即停止写该段。
    bool ensure(std::size_t n) noexcept {
        if (!ok_) {
            return false;
        }
        if (n > cap_ - len_) { // len_ <= cap_ 恒成立
            ok_ = false;
            return false;
        }
        return true;
    }

    // 以下写入都要求调用方已 ensure 过对应字节数。
    void put(const void* src, std::size_t n) noexcept { // 大块数据：一次 memcpy
        if (n != 0) {
            std::memcpy(buf_ + len_, src, n);
            len_ += n;
        }
    }

    void u8(std::uint8_t v) noexcept { buf_[len_++] = v; }

    void be16(std::uint16_t v) noexcept {
        buf_[len_] = static_cast<std::uint8_t>(v >> 8);
        buf_[len_ + 1] = static_cast<std::uint8_t>(v);
        len_ += 2;
    }

    void be32(std::uint32_t v) noexcept {
        buf_[len_] = static_cast<std::uint8_t>(v >> 24);
        buf_[len_ + 1] = static_cast<std::uint8_t>(v >> 16);
        buf_[len_ + 2] = static_cast<std::uint8_t>(v >> 8);
        buf_[len_ + 3] = static_cast<std::uint8_t>(v);
        len_ += 4;
    }

    void be64(std::uint64_t v) noexcept {
        buf_[len_] = static_cast<std::uint8_t>(v >> 56);
        buf_[len_ + 1] = static_cast<std::uint8_t>(v >> 48);
        buf_[len_ + 2] = static_cast<std::uint8_t>(v >> 40);
        buf_[len_ + 3] = static_cast<std::uint8_t>(v >> 32);
        buf_[len_ + 4] = static_cast<std::uint8_t>(v >> 24);
        buf_[len_ + 5] = static_cast<std::uint8_t>(v >> 16);
        buf_[len_ + 6] = static_cast<std::uint8_t>(v >> 8);
        buf_[len_ + 7] = static_cast<std::uint8_t>(v);
        len_ += 8;
    }

    // 协议 VarInt：7 bit/字节、低位在前、最高位续位、最多 5 字节。
    void varint(std::uint32_t v) noexcept {
        while (v >= 0x80u) {
            buf_[len_++] = static_cast<std::uint8_t>((v & 0x7Fu) | 0x80u);
            v >>= 7;
        }
        buf_[len_++] = static_cast<std::uint8_t>(v);
    }

private:
    std::uint8_t* buf_;
    std::size_t cap_;
    std::size_t len_ = 0;
    bool ok_ = true;
};

// 与 Writer::varint 一致的编码长度（用于预先算出每段/整包字节数）。
constexpr std::size_t varint_size(std::uint32_t v) noexcept {
    std::size_t n = 1;
    while (v >= 0x80u) {
        v >>= 7;
        ++n;
    }
    return n;
}

// ============================================================================
//  Heightmaps：从 store 的 24 段方块数据逐列计算 3 类高度图（不再写死 0）
//
//  谓词权威（paper-1.21.11.jar 反汇编，见交付说明的 javap 片段）：
//    Heightmap$Types.<clinit> 构造参数 + Heightmap.NOT_AIR / 三个 lambda：
//      WORLD_SURFACE(1)              -> !state.isAir()
//      MOTION_BLOCKING(4)            -> state.blocksMotion() || !fluidState.isEmpty()
//      MOTION_BLOCKING_NO_LEAVES(5)  -> 同上 && !(block instanceof LeavesBlock)
//    BlockBehaviour$BlockStateBase.blocksMotion() = block != COBWEB &&
//      block != BAMBOO_SAPLING && isSolid()；isSolid() = legacySolid（整块碰撞）。
//    Heightmap.setHeight(x,z,y+1) 存 (y+1)-minY（minY=-64），空列存 0。
//
//  isAir 在 vanilla 只对 air/cave_air/void_air 为真（Blocks.<clinit> 里
//  Properties.air() 恰好出现 3 次）——按名字判；fluid 按名字判（水面列取最高流体方块）。
//  本项目注册表只暴露 MC_REG_FLAG_SOLID（= blocks.json boundingBox != empty；数据里
//  只有 block/empty 两值 = 整块碰撞），对 fixture 的 superflat 世界
//  （bedrock/dirt/grass_block 全是整块）与 legacySolid 逐字节等价。
// ============================================================================
struct BlockKind {
    bool air_like;      // !isAir()
    bool blocks_motion; // blocksMotion()
    bool fluid;         // !getFluidState().isEmpty()
    bool leaves;        // Block instanceof LeavesBlock
};

constexpr bool name_is(const char* name, const char* literal) noexcept {
    return (name != nullptr) && (std::strcmp(name, literal) == 0);
}

bool name_ends_with(const char* name, const char* suffix) noexcept {
    if (name == nullptr) {
        return false;
    }
    const std::size_t name_len = std::strlen(name);
    const std::size_t suffix_len = std::strlen(suffix);
    return name_len >= suffix_len &&
           std::strcmp(name + (name_len - suffix_len), suffix) == 0;
}

bool name_is_fluid(const char* name) noexcept {
    // vanilla 中 getFluidState() 非空的方块（水/岩浆/气泡柱/水生植物）。
    return name_is(name, "water") || name_is(name, "lava") ||
           name_is(name, "bubble_column") || name_is(name, "kelp") ||
           name_is(name, "kelp_plant") || name_is(name, "seagrass") ||
           name_is(name, "tall_seagrass");
}

const std::vector<BlockKind>& block_kind_table() noexcept {
    // 进程内一次性建表（1166 项）；只读，线程安全（C++11 起函数内 static 初始化）。
    static const std::vector<BlockKind> table = [] {
        const std::uint32_t count = mc_reg_block_count();
        std::vector<BlockKind> rows(count);
        for (std::uint32_t bi = 0; bi < count; ++bi) {
            const char* name = mc_reg_block_name(bi);
            BlockKind row{};
            row.air_like = name_is(name, "air") || name_is(name, "cave_air") ||
                           name_is(name, "void_air");
            const bool solid = (mc_reg_flags(bi) & MC_REG_FLAG_SOLID) != 0u;
            row.blocks_motion = solid && !name_is(name, "cobweb") &&
                                !name_is(name, "bamboo_sapling");
            row.fluid = name_is_fluid(name);
            row.leaves = name_ends_with(name, "_leaves");
            rows[bi] = row;
        }
        return rows;
    }();
    return table;
}

BlockKind block_kind_of_state(std::uint16_t state) noexcept {
    const std::uint32_t block_index = mc_reg_block_of_state(state);
    const std::vector<BlockKind>& table = block_kind_table();
    if (block_index >= table.size()) {
        return BlockKind{};
    }
    return table[block_index];
}

struct HeightColumns {
    std::uint16_t value[256]; // (最高满足谓词的方块 y + 1) - minY；0 = 无
};

// heightmap 谓词位（每 stateId 一个字节，进程内一次性建表，128 KB 常量）：
//   bit0 = !isAir()（air/cave_air/void_air 为 0，其余为 1）
//   bit1 = blocksMotion() || !fluid.isEmpty()（MOTION_BLOCKING 的"阻挡"部分）
//   bit2 = LeavesBlock
// 把"逐格调用 mc_reg_block_of_state + vector 间接寻址"降到一次数组载入；
// stateId 越界/未知项的位值 0（= 非 air、非阻挡、非树叶），与旧
// block_kind_of_state() 对越界 block 返回 BlockKind{} 的行为一致。
constexpr std::uint32_t kStateIdCount = 65536u; // store 段内是 u16 stateId
constexpr std::uint8_t kKindNotAir = 1u;
constexpr std::uint8_t kKindBlocking = 2u;
constexpr std::uint8_t kKindLeaves = 4u;
constexpr std::uint8_t kKindFloor = 8u;

bool contains_water(std::uint32_t state) noexcept {
    const char* names[16]{};
    const char* values[16]{};
    const auto count = mc_reg_state_props(state, names, values, 16);
    for (std::uint32_t i = 0; i < count && i < 16; ++i) {
        if (name_is(names[i], "waterlogged")) return name_is(values[i], "true");
    }
    return false;
}

const std::uint8_t* block_kind_flags() noexcept {
    static const std::vector<std::uint8_t> flags = [] {
        std::vector<std::uint8_t> rows(kStateIdCount, 0u);
        const std::uint32_t state_count = mc_reg_state_count();
        const std::uint32_t limit =
            (state_count < kStateIdCount) ? state_count : kStateIdCount;
        for (std::uint32_t st = 0; st < limit; ++st) {
            const BlockKind kind =
                block_kind_of_state(static_cast<std::uint16_t>(st));
            std::uint8_t f = 0;
            if (!kind.air_like) {
                f |= kKindNotAir;
            }
            if (kind.blocks_motion) f |= kKindFloor;
            if (kind.blocks_motion || kind.fluid || contains_water(st)) {
                f |= kKindBlocking;
            }
            if (kind.leaves) {
                f |= kKindLeaves;
            }
            rows[st] = f;
        }
        return rows;
    }();
    return flags.data();
}

// 一行 = 16 格 u16（32 B）是否全 air：按 4 个 u64 判零（memcpy 取值，规避严格
// 别名/未对齐问题；MSVC/GCC/Clang 都会编成单条 mov + or）。全 air 行整行跳过。
inline bool row_is_all_air(const std::uint16_t* row) noexcept {
    for (int i = 0; i < 4; ++i) {
        std::uint64_t word = 0;
        std::memcpy(&word, row + i * 4, sizeof(word));
        if (word != 0) {
            return false;
        }
    }
    return true;
}

// heightmap 计算：**自顶向下 + 按列早停**——结果与旧的"全 24 段逐格取最大"逐字节
// 相同（三条 heightmap 都只取每列**最高**满足谓词的那一格，具体方块行的 value 公式
// si*16+ly+1 不变）。旧实现每个真实区块都要扫 24 段 × 4096 格 + 每格一次方块分类；
// 本实现：
//   1) 未分配段 = 全 air，直接跳过（原实现同）；
//   2) 从 world 顶部往下扫，某列三类都找到即不再看该列更低的格（真实地形通常
//      只扫到"地表所在段/层"的少数几行）；三列... 即 256 列全部找到就整体结束；
//   3) 全 air 的 16 格整行用一次 u64 四连判零跳过（平地空气层的主力快路径）；
//   4) 谓词用 65536 项 stateId 位表，避免逐格函数调用/vector 间接寻址。
// 增量语义保持：不做跨编码缓存，因此方块变更后**下一次编码自然重算**，不存在
// "缓存过期 → heightmaps 与方块不一致"的正确性风险（用户硬约束：正确性不能退）。
// B2：维度参数 base/count —— overworld base=0,count=24（值 = si*16+ly+1 = y+64+1）；
// nether/end base=4,count=16（store 段 4..19 对应世界 y 0..255，值 = (si-4)*16+ly+1）。
void compute_heightmaps(const mc_chunk_store* s, int cx, int cz, HeightColumns& surface,
                        HeightColumns& motion, HeightColumns& no_leaves, int base,
                        int count) noexcept {
    std::memset(&surface, 0, sizeof(surface));
    std::memset(&motion, 0, sizeof(motion));
    std::memset(&no_leaves, 0, sizeof(no_leaves));

    // 一次性取本维度段指针：store 定位走线程局部缓存，避免逐列/逐层重复调用。
    const std::uint16_t* secs[kSections];
    for (int i = 0; i < kSections; ++i) secs[i] = nullptr;
    bool any_section = false;
    for (int si = base; si < base + count; ++si) {
        secs[si] = mc_store_section_ptr(s, cx, cz, si);
        any_section = any_section || (secs[si] != nullptr);
    }
    if (!any_section) {
        return; // 全 air 区块：3 组全 0（与旧实现相同结果，省掉 24 × 4096 次扫描）
    }

    const std::uint8_t* const kind_flags = block_kind_flags();
    // need[col] 位：1 = WORLD_SURFACE 未找到，2 = MOTION_BLOCKING 未找到，
    //                4 = MOTION_BLOCKING_NO_LEAVES 未找到；0 = 该列三类都找到。
    std::uint8_t need[256];
    std::memset(need, 7, sizeof(need));
    int remaining = 256;

    for (int si = base + count - 1; si >= base && remaining > 0; --si) {
        const std::uint16_t* const sec = secs[si];
        if (sec == nullptr) {
            continue;
        }
        // 段内索引 i = (ly*16+lz)*16+lx = ly*256 + lz*16 + lx。
        for (int ly = 15; ly >= 0 && remaining > 0; --ly) {
            const std::uint16_t* const layer =
                sec + static_cast<std::size_t>(ly) * 256u;
            const std::uint16_t value =
                static_cast<std::uint16_t>((si - base) * 16 + ly + 1);
            for (int lz = 0; lz < 16 && remaining > 0; ++lz) {
                const std::uint16_t* const row =
                    layer + static_cast<std::size_t>(lz) * 16u;
                if (row_is_all_air(row)) {
                    continue; // 整行 16 格全 air
                }
                const int col_base = lz * 16;
                for (int lx = 0; lx < 16; ++lx) {
                    const std::uint16_t state = row[lx];
                    if (state == static_cast<std::uint16_t>(kAirState)) {
                        continue;
                    }
                    const int col = col_base + lx;
                    std::uint8_t left = need[col];
                    if (left == 0u) {
                        continue; // 该列三类都已找到
                    }
                    const std::uint8_t kind = kind_flags[state];
                    if ((left & 1u) != 0u && (kind & kKindNotAir) != 0u) {
                        surface.value[col] = value;
                        left = static_cast<std::uint8_t>(left & ~1u);
                    }
                    if ((kind & kKindBlocking) != 0u) {
                        if ((left & 2u) != 0u) {
                            motion.value[col] = value;
                            left = static_cast<std::uint8_t>(left & ~2u);
                        }
                        if ((left & 4u) != 0u && (kind & kKindLeaves) == 0u) {
                            no_leaves.value[col] = value;
                            left = static_cast<std::uint8_t>(left & ~4u);
                        }
                    }
                    need[col] = left;
                    if (left == 0u) {
                        --remaining;
                    }
                }
            }
        }
    }
}

// 写一组 heightmap（type id + VarInt(37) + 37 × i64 BE）。
//   值 k 在 long 内 bit k*9（低位移先）；long 本身按线缆 **大端** 8 字节写
//   （FriendlyByteBuf.writeLong）。调用方已 ensure(kHeightmapEntryBytes)。
void write_heightmap_entry(Writer& w, std::uint32_t type_id,
                           const HeightColumns& cols) noexcept {
    w.u8(static_cast<std::uint8_t>(type_id));
    w.u8(static_cast<std::uint8_t>(kHeightmapLongCount)); // VarInt(37)，恒 1 字节
    for (int word = 0; word < kHeightmapLongCount; ++word) {
        std::uint64_t acc = 0;
        for (int k = 0; k < kHeightmapValuesPerLong; ++k) {
            const int col = word * kHeightmapValuesPerLong + k;
            if (col >= 256) {
                break; // 末 long 只装 4 值，尾部 padding 恒 0
            }
            acc |= static_cast<std::uint64_t>(cols.value[col])
                   << static_cast<std::uint64_t>(k * kHeightmapBits);
        }
        w.be64(acc);
    }
}

// 整段 Heightmaps（895 B）：VarInt(3) + 3 组，线缆顺序固定 {1,5,4}
// （= Paper R5 抓包顺序；map 条目顺序本身无语义，见常量区注释）。
void write_heightmaps(Writer& w, const HeightColumns& surface,
                      const HeightColumns& no_leaves,
                      const HeightColumns& motion) noexcept {
    static_assert(kHeightmapsMapBytes ==
                      1u + 3u * kHeightmapEntryBytes,
                  "Heightmaps 段长推导 = 1 + 3 × (1+1+37×8)");
    w.u8(static_cast<std::uint8_t>(kHeightmapTypeCount)); // VarInt(3)
    write_heightmap_entry(w, 1u, surface);    // WORLD_SURFACE
    write_heightmap_entry(w, 5u, no_leaves);  // MOTION_BLOCKING_NO_LEAVES
    write_heightmap_entry(w, 4u, motion);     // MOTION_BLOCKING
}

// ============================================================================
//  区块侧数据：biomes 与 block_entities（**只能**来自区块 NBT）
//
//  store 只保存方块状态；群系（sections[].biomes）与方块实体（block_entities）在
//  region 文件的区块 NBT 里。本实现按需读区块 NBT（与 attrs.cpp / blockentity.cpp
//  同一数据源、同一 nbt.h 解析实现），并做两级缓存：
//    · 线程内 region 文件字节缓存（同一 region 只读一次盘）；
//    · 线程内每区块解析结果缓存（光照传播会重复调用编码器重发同一区块）。
//
//  biome 线缆 id = `minecraft:worldgen/biome` 注册表下标（= tags_data 生成表顺序，
//  plains=40；config core/minimal 两条路径的群系表顺序完全相同，已核对）。
//  方块实体 type = `BuiltInRegistries.BLOCK_ENTITY_TYPE` 注册顺序 id（见下表）。
// ============================================================================

// ---------------------------------------------------------- 方块实体类型注册 id
// 权威：paper-1.21.11.jar 反汇编 net/minecraft/world/level/block/entity/
//       BlockEntityType.<clinit> —— 每个 register("<name>", ...) 内部直接调用
//       Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, ...)，
//       注册顺序即线缆 VarInt id（0..48，共 49 项）。
// 交叉证据：ClientboundLevelChunkPacketData$BlockEntityInfo.write 用
//       ByteBufCodecs.registry(Registries.BLOCK_ENTITY_TYPE)（VarInt 注册 id）。
constexpr const char* kBlockEntityTypeNames[] = {
    "furnace",          "chest",           "trapped_chest",     "ender_chest",
    "jukebox",          "dispenser",       "dropper",           "sign",
    "hanging_sign",     "mob_spawner",     "creaking_heart",    "piston",
    "brewing_stand",    "enchanting_table","end_portal",        "beacon",
    "skull",            "daylight_detector","hopper",           "comparator",
    "banner",           "structure_block", "end_gateway",       "command_block",
    "shulker_box",      "bed",             "conduit",           "barrel",
    "smoker",           "blast_furnace",   "lectern",           "bell",
    "jigsaw",           "campfire",        "beehive",           "sculk_sensor",
    "calibrated_sculk_sensor", "sculk_catalyst", "sculk_shrieker", "chiseled_bookshelf",
    "shelf",            "brushable_block", "decorated_pot",     "crafter",
    "trial_spawner",    "vault",           "test_block",        "test_instance_block",
    "copper_golem_statue",
};
constexpr std::uint32_t kNoBlockEntityTypeId = 0xFFFFFFFFu;
static_assert(sizeof(kBlockEntityTypeNames) / sizeof(kBlockEntityTypeNames[0]) == 49,
              "BLOCK_ENTITY_TYPE 注册表项数必须是 49（jar 反汇编实测）");

std::uint32_t block_entity_type_id(const char* id) noexcept {
    if (id == nullptr) {
        return kNoBlockEntityTypeId;
    }
    constexpr const char* kNamespace = "minecraft:";
    constexpr std::size_t kNamespaceLen = 10;
    const char* name = id;
    if (std::strncmp(id, kNamespace, kNamespaceLen) == 0) {
        name = id + kNamespaceLen;
    }
    for (std::size_t i = 0;
         i < sizeof(kBlockEntityTypeNames) / sizeof(kBlockEntityTypeNames[0]); ++i) {
        if (std::strcmp(name, kBlockEntityTypeNames[i]) == 0) {
            return static_cast<std::uint32_t>(i);
        }
    }
    return kNoBlockEntityTypeId;
}

// --------------------------------------------------------------- 一次性告警
// 侧数据缺失/异常只在 stderr 打一次（不刷屏、不改变正常路径字节）。
std::atomic<bool> g_warn_region{false};
std::atomic<bool> g_warn_chunk_nbt{false};
std::atomic<bool> g_warn_unknown_biome{false};
std::atomic<bool> g_warn_unknown_be{false};
std::atomic<bool> g_warn_be_nbt{false};

void warn_once(std::atomic<bool>& flag, const char* message) noexcept {
    if (message != nullptr && !flag.exchange(true, std::memory_order_relaxed)) {
        std::fprintf(stderr, "[chunk] %s\n", message);
    }
}

// ------------------------------------------------------------ 区块侧数据结构
struct BlockEntityWire {
    std::uint8_t packed_xz = 0;   // (x&15) << 4 | (z&15)
    std::int16_t y = 0;           // 世界 y
    std::uint32_t type_id = 0;    // BLOCK_ENTITY_TYPE 线缆 id
    std::vector<std::uint8_t> nbt; // 网络 any-tag（type + payload，无名字）
};

struct BiomeSectionCells {
    BiomeId cells[64]; // 段内索引 (y*4+z)*4+x 的线缆 biome id
};

struct ChunkSideData {
    std::uint32_t biome_sections = 0;
    BiomeSectionCells biomes[kSections];
    // Unknown datapack IDs render with the fallback palette but cannot satisfy
    // a plains filter. Allocate a mask only for chunks with unknown cells.
    std::vector<std::uint64_t> unknown_biomes;
    std::vector<BlockEntityWire> block_entities;
};

// sections[i] 名为 key 的 tag（兼容 1.18+ 顶层与旧 Level 包裹）。
mc_nbt_tag* find_root_or_level(mc_nbt_tag* root, const char* key) {
    mc_nbt_tag* tag = mc_nbt_find(root, key);
    if (tag != nullptr) {
        return tag;
    }
    mc_nbt_tag* level = mc_nbt_find(root, "Level");
    if (level != nullptr && mc_nbt_type(level) == MC_NBT_COMPOUND) {
        return mc_nbt_find(level, key);
    }
    return nullptr;
}

std::uint32_t bits_for_distinct(std::uint32_t count) noexcept {
    std::uint32_t bits = 0;
    while ((std::uint32_t{1} << bits) < count) {
        ++bits;
    }
    return bits;
}

bool decode_biome_section(mc_nbt_tag* biomes, int si, ChunkSideData& out) {
    bool unknown = false;
    auto* cells = out.biomes[si].cells;
    if (!mc::biomes::decode(biomes, cells, [&](const char* key) -> BiomeId {
        const int id = mc_worldgen_biome_wire_id(key);
        if (id >= 0 && id <= static_cast<int>(kBiomeIdMax)) return static_cast<BiomeId>(id);
        unknown = true;
        return 0xff;
    })) return false;
    if (unknown) {
        warn_once(g_warn_unknown_biome, "biome: unknown biome key in chunk NBT; falling back to plains(40)");
        if (out.unknown_biomes.empty()) out.unknown_biomes.resize(kSections);
        for (int i = 0; i < 64; ++i) {
            if (cells[i] == 0xff) {
                out.unknown_biomes[si] |= std::uint64_t{1} << i;
                cells[i] = kBiomePlains;
            }
        }
    }
    return true;
}

// 抽取区块方块实体 → 线缆条目（packed xz + y + VarInt type + 网络 NBT）。
bool extract_block_entities(mc_nbt_tag* root, int cx, int cz, ChunkSideData& out) {
    mc_nbt_tag* list = find_root_or_level(root, "block_entities");
    if (list == nullptr || mc_nbt_type(list) != MC_NBT_LIST) {
        list = find_root_or_level(root, "TileEntities"); // 旧字段名（≤1.17）
    }
    if (list == nullptr || mc_nbt_type(list) != MC_NBT_LIST) {
        return true; // 合法：本区块没有方块实体
    }
    const std::size_t count = mc_nbt_count(list);
    for (std::size_t i = 0; i < count; ++i) {
        mc_nbt_tag* tag = mc_nbt_at(list, i);
        if (tag == nullptr || mc_nbt_type(tag) != MC_NBT_COMPOUND) {
            continue;
        }
        const std::int64_t bx = mc_nbt_get_int(mc_nbt_find(tag, "x"), 0);
        const std::int64_t by = mc_nbt_get_int(mc_nbt_find(tag, "y"), 0);
        const std::int64_t bz = mc_nbt_get_int(mc_nbt_find(tag, "z"), 0);
        const int ix = static_cast<int>(bx);
        const int iy = static_cast<int>(by);
        const int iz = static_cast<int>(bz);
        // 只发属于**本区块**且在合法世界高度内的条目（防御跨区块/野数据）。
        if ((ix >> 4) != cx || (iz >> 4) != cz || iy < -64 || iy > 319) {
            continue;
        }
        const char* id = mc_nbt_get_string(mc_nbt_find(tag, "id"));
        if (id == nullptr) {
            continue; // 没有 id 无法确定线缆 type：不伪造，跳过
        }
        const std::uint32_t type_id = block_entity_type_id(id);
        // Always project beacons from the resident public document below.
        // A malformed or stale disk row must never reveal a lock or plugin data.
        if (type_id == mc::beacons::kType) continue;
        if (type_id == kNoBlockEntityTypeId) {
            warn_once(g_warn_unknown_be,
                      "block_entities: unknown entity id (not in BLOCK_ENTITY_TYPE); skipped");
            continue;
        }
        // Paper 的 BlockEntity.sanitizeSentNbt() 只删 PublicBukkitValues
        // （反汇编 net/minecraft/world/level/block/entity/BlockEntity.sanitizeSentNbt）。
        (void)mc_nbt_remove(tag, "PublicBukkitValues");
        std::vector<std::uint8_t> nbt;
        if (!mc_nbt::serialize_unnamed_to(tag, nbt)) {
            warn_once(g_warn_be_nbt,
                      "block_entities: network NBT serialization failed; entry skipped");
            continue;
        }
        BlockEntityWire row{};
        row.packed_xz = static_cast<std::uint8_t>(((ix & 15) << 4) | (iz & 15));
        row.y = static_cast<std::int16_t>(iy);
        row.type_id = type_id;
        row.nbt = std::move(nbt);
        out.block_entities.push_back(std::move(row));
    }
    return true;
}

// 解析整个区块的侧数据（biomes + block_entities）。失败时保持空值（调用方回退）。
void load_chunk_side(mc_nbt_tag* root, int cx, int cz, ChunkSideData& out) {
    if (root == nullptr) {
        warn_once(g_warn_chunk_nbt,
                  "side data: chunk NBT not parseable; biomes fall back to plains(40), "
                  "block entities to 0");
        return;
    }
    struct NbtGuard {
        mc_nbt_tag* tree;
        ~NbtGuard() { mc_nbt_free(tree); }
    } guard{root};

    mc_nbt_tag* sections = find_root_or_level(root, "sections");
    if (sections != nullptr && mc_nbt_type(sections) == MC_NBT_LIST) {
        const std::size_t section_count = mc_nbt_count(sections);
        for (std::size_t i = 0; i < section_count; ++i) {
            mc_nbt_tag* section = mc_nbt_at(sections, i);
            if (section == nullptr || mc_nbt_type(section) != MC_NBT_COMPOUND) {
                continue;
            }
            mc_nbt_tag* y_tag = mc_nbt_find(section, "Y");
            if (y_tag == nullptr) {
                continue;
            }
            const int si = static_cast<int>(mc_nbt_get_int(y_tag, 0)) + 4; // Y + 4
            if (si < 0 || si >= kSections) {
                continue;
            }
            mc_nbt_tag* biomes = mc_nbt_find(section, "biomes");
            if (biomes != nullptr && decode_biome_section(biomes, si, out)) {
                out.biome_sections |= std::uint32_t{1} << si;
            }
        }
    }
    (void)extract_block_entities(root, cx, cz, out);
}

std::uint64_t chunk_side_key(int cx, int cz) noexcept {
    return (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cx)) << 32) |
           static_cast<std::uint32_t>(cz);
}

// Account for retained capacity, including the sparse unknown-biome mask.
// Returning false leaves oversized records usable just for the current packet.
bool charge_side_vectors(const ChunkSideData& data, std::size_t& left) noexcept {
    if (data.unknown_biomes.capacity() > left / sizeof(std::uint64_t)) return false;
    left -= data.unknown_biomes.capacity() * sizeof(std::uint64_t);
    if (data.block_entities.capacity() > left / sizeof(BlockEntityWire)) return false;
    left -= data.block_entities.capacity() * sizeof(BlockEntityWire);
    for (const auto& entity : data.block_entities) {
        if (entity.nbt.capacity() > left) return false;
        left -= entity.nbt.capacity();
    }
    return true;
}

using RegionImage = std::vector<std::uint8_t>;
using SideSnapshot = std::shared_ptr<const ChunkSideData>;

// Only decoded biomes and block entities from the immutable region image
// are shared. A new file revision has a different image, and a weak owner
// lets Anvil reclaim those bytes independently. Each encoder pins its own
// snapshot while applying live overlays, even across concurrent evictions.
class RegionSides {
    struct Entry {
        std::weak_ptr<const RegionImage> image;
        SideSnapshot side;
        std::uint64_t key{};
    };
    static constexpr std::size_t kWays = 8;
    static constexpr std::size_t kSlotBytes = 4096;
    static_assert(sizeof(Entry) + sizeof(ChunkSideData) < kSlotBytes);
    std::mutex mutex_;
    std::array<Entry, kWays> entries_;
    std::size_t cursor_{};

public:
    SideSnapshot read(const std::shared_ptr<const RegionImage>& image, int cx, int cz) {
        const auto key = chunk_side_key(cx, cz);
        std::lock_guard lock(mutex_);
        for (const auto& entry : entries_)
            if (entry.key == key && entry.image.lock() == image) return entry.side;
        // Decode once for simultaneous requests for this coordinate. No file
        // reads, connection locks or dynamic world updates occur in this scope.
        auto side = std::make_shared<ChunkSideData>();
        auto* root = mc::anvil::parse_chunk_nbt(*image, cx, cz);
        load_chunk_side(root, cx, cz, *side);
        std::size_t left = kSlotBytes - sizeof(Entry) - sizeof(ChunkSideData);
        if (charge_side_vectors(*side, left)) {
            entries_[cursor_] = {image, side, key};
            cursor_ = (cursor_ + 1) % kWays;
        }
        return side;
    }
};

RegionSides& region_sides(int cx, int cz) {
    // 256 independent sets x 8 snapshots. The 8 MiB data budget is shared
    // by all encoders instead of up to 2048 chunk entries per connection.
    static std::array<RegionSides, 256> sets;
    const auto mixed = static_cast<std::uint32_t>(cx) * 0x9e3779b1u ^
                       static_cast<std::uint32_t>(cz) * 0x85ebca77u;
    return sets[mixed >> 24];
}

struct OversizedChunkSideEntry {
    std::uint64_t key;
    mc::anvil::RegionFileVersion version;
    std::size_t bytes;
    ChunkSideData data;
};

// One budget per encoder thread, including the index, fixed biome arrays,
// and retained vector capacities. Only immutable parsed side data is cached.
class OversizedSideCache {
    static constexpr std::size_t kBudget = 64U * 1024U;
    static constexpr std::size_t kSlots = kBudget / sizeof(OversizedChunkSideEntry);
    static_assert(kSlots > 1);

public:
    std::size_t find(std::uint64_t key) const noexcept {
        for (std::size_t i = 0; i < size_; ++i) {
            if (slots_[i]->key == key) return i;
        }
        return size_;
    }

    const mc::anvil::RegionFileVersion* version(std::size_t slot) const noexcept {
        return slot < size_ ? &slots_[slot]->version : nullptr;
    }

    const ChunkSideData* touch(std::size_t slot) noexcept {
        if (slot != 0) {
            auto hit = std::move(slots_[slot]);
            open_front(slot);
            slots_[0] = std::move(hit);
        }
        return &slots_[0]->data;
    }

    void erase(std::size_t slot) noexcept {
        retained_ -= slots_[slot]->bytes;
        for (std::size_t i = slot + 1; i < size_; ++i) {
            slots_[i - 1] = std::move(slots_[i]);
        }
        slots_[--size_].reset();
    }

    void clear() noexcept {
        while (size_ != 0) erase(size_ - 1);
    }

    const ChunkSideData* remember(std::uint64_t key, const mc::anvil::RegionFileVersion& version,
                                  ChunkSideData& data) {
        static_assert(kBudget > sizeof(OversizedSideCache) + sizeof(OversizedChunkSideEntry));
        constexpr auto limit = kBudget - sizeof(OversizedSideCache);
        auto left = limit - sizeof(OversizedChunkSideEntry);
        if (!charge_side_vectors(data, left)) return &data;
        const auto bytes = limit - left;
        while (size_ == kSlots || retained_ > limit - bytes) erase(size_ - 1);
        auto entry = std::make_unique<OversizedChunkSideEntry>(
            OversizedChunkSideEntry{key, version, bytes, std::move(data)});
        open_front(size_);
        slots_[0] = std::move(entry);
        ++size_;
        retained_ += bytes;
        return &slots_[0]->data;
    }

private:
    // The slot at end is empty (or just detached). Shift the prefix by one.
    void open_front(std::size_t end) noexcept {
        for (; end != 0; --end) slots_[end] = std::move(slots_[end - 1]);
    }

    std::array<std::unique_ptr<OversizedChunkSideEntry>, kSlots> slots_{};
    std::size_t size_ = 0;
    std::size_t retained_ = 0;
};

struct ChunkSideCache {
    std::string source_dir;
    OversizedSideCache oversized;
};

ChunkSideCache& chunk_side_cache() noexcept {
    static thread_local ChunkSideCache cache;
    return cache;
}

// Oversized records keep their separately budgeted per-thread version cache.
const ChunkSideData* chunk_side(const mc_chunk_store* s, int cx, int cz, ChunkSideData& scratch,
                                SideSnapshot& pin) {
    ChunkSideCache& cache = chunk_side_cache();
    const char* dir = mc_store_source_dir(s);
    if (dir == nullptr) dir = "";
    if (cache.source_dir != dir) {
        cache.oversized.clear();
        cache.source_dir = dir;
    }
    const auto key = chunk_side_key(cx, cz);
    const auto slot = cache.oversized.find(key);
    const auto* known = cache.oversized.version(slot);
    mc::anvil::ChunkRecordSource source;
    if (!cache.source_dir.empty()) {
        char path[520];
        const char last = cache.source_dir.back();
        const char* separator = (last == '/' || last == '\\') ? "" : "/";
        const int len = std::snprintf(path, sizeof(path), "%s%sr.%d.%d.mca", dir,
                                      separator, cx >> 5, cz >> 5);
        if (len >= 0 && static_cast<std::size_t>(len) < sizeof(path)) {
            source = mc::anvil::read_chunk_record_source(path, cx, cz, known);
        }
    }

    if (known != nullptr) {
        if (source.unchanged) return cache.oversized.touch(slot);
        cache.oversized.erase(slot);
    }
    if (source.oversized && source.error == nullptr) {
        auto* root = mc::anvil::parse_chunk_record(source.record.data(), source.record.size());
        const bool parsed = root != nullptr;
        // Cache insertion moves the entire fixed-size biome array, including
        // sections absent from this record. Initialize those cells too.
        if (parsed) std::memset(scratch.biomes, 0, sizeof(scratch.biomes));
        load_chunk_side(root, cx, cz, scratch);
        return parsed && source.cacheable ? cache.oversized.remember(key, source.version, scratch)
                                          : &scratch;
    }
    const auto& region = source.region;
    if (!region || region->empty()) {
        warn_once(g_warn_region,
                  "side data: region file not readable; biomes fall back to plains(40), "
                  "block entities to 0");
        return nullptr;
    }
    pin = region_sides(cx, cz).read(region, cx, cz);
    return pin.get();
}

// ------------------------------------------------------- P0：生成区块群系钩子
// worldgen 生成区块没有 region NBT 侧数据；群系由 worldgen 直接给出（24×64 线缆
// biome cells，与 NBT 解码后的 ChunkSideData 同布局）。仅当该区块是本 store 中
// 由 worldgen 生成的区块时返回 true；存档区块（含 fixture）/空区块不经过此分支，
// 线缆字节与接线前完全一致。
bool fill_worldgen_side(const mc_chunk_store* s, int cx, int cz, ChunkSideData& out) {
    static_assert(mc::worldgen::kSections == kSections, "worldgen/chunk_packet section count");
    std::uint8_t cells[mc::worldgen::kSections * 64];
    if (mc_worldgen_store_chunk_biomes(s, cx, cz, cells) == 0) return false;
    for (int si = 0; si < kSections; ++si) {
        std::memcpy(out.biomes[si].cells, cells + static_cast<std::size_t>(si) * 64u,
                    sizeof(out.biomes[si].cells));
    }
    out.biome_sections = (std::uint32_t{1} << kSections) - 1u;
    return true;
}

// ------------------------------------------------------------ biome 段编码
// 线缆格式（PalettedContainer + Strategy$2 / Data.write 反汇编）：
//   palette 1 值 -> bits=0 + VarInt(全局 id)
//   2..8 值      -> bits=ceil(log2(n)) + VarInt(n) + palette + 定长 longs（无前缀）
//   >8 值        -> Global：bits=7 + 直接全局 id（无 palette）+ 定长 longs
//   定长 longs 个数 = ceil(64 / (64/bits))，不跨 long 边界，BE 写 long。
struct BiomePalette {
    std::uint32_t ids[64];
    std::uint32_t count = 0;
};

void build_biome_palette(const BiomeId cells[64], BiomePalette& palette) noexcept {
    palette.count = 0;
    for (int i = 0; i < 64; ++i) {
        const std::uint32_t id = cells[i];
        bool found = false;
        for (std::uint32_t j = 0; j < palette.count; ++j) {
            if (palette.ids[j] == id) {
                found = true;
                break;
            }
        }
        if (!found && palette.count < 64u) {
            palette.ids[palette.count++] = id;
        }
    }
}

std::uint32_t biome_bits_for(const BiomePalette& palette) noexcept {
    if (palette.count <= 1u) {
        return 0;
    }
    if (palette.count <= 8u) {
        return bits_for_distinct(palette.count); // 1..3
    }
    return 7; // Global 配置（bitsInMemory = ceillog2(biome 注册表 65) = 7）
}

std::size_t biome_long_count(std::uint32_t bits) noexcept {
    if (bits == 0) {
        return 0;
    }
    const std::uint32_t per_long = 64u / bits;
    return (64u + per_long - 1u) / per_long;
}

std::size_t biome_section_bytes(const BiomePalette& palette) noexcept {
    if (palette.count <= 1u) {
        return 1 + varint_size(palette.ids[0]); // bits=0 + VarInt(单一 id)
    }
    std::size_t n = 1; // bits (u8)
    if (palette.count <= 8u) {
        n += varint_size(palette.count);
        for (std::uint32_t j = 0; j < palette.count; ++j) {
            n += varint_size(palette.ids[j]);
        }
    }
    n += biome_long_count(biome_bits_for(palette)) * 8u;
    return n;
}

// 调用方已 ensure(biome_section_bytes(palette))。
void write_biome_section_palette(Writer& w, const BiomeId cells[64],
                                 const BiomePalette& palette) noexcept {
    if (palette.count <= 1u) {
        w.u8(0);
        w.varint(palette.ids[0]);
        return;
    }
    const std::uint32_t bits = biome_bits_for(palette);
    w.u8(static_cast<std::uint8_t>(bits));
    const bool global = palette.count > 8u;
    if (!global) {
        w.varint(palette.count);
        for (std::uint32_t j = 0; j < palette.count; ++j) {
            w.varint(palette.ids[j]);
        }
    }
    const std::uint32_t per_long = 64u / bits;
    const std::size_t words = biome_long_count(bits);
    for (std::size_t word = 0; word < words; ++word) {
        std::uint64_t acc = 0;
        for (std::uint32_t k = 0; k < per_long; ++k) {
            const std::size_t idx =
                word * static_cast<std::size_t>(per_long) + static_cast<std::size_t>(k);
            if (idx >= 64u) {
                break; // 尾部 padding 位恒 0
            }
            std::uint32_t value = cells[idx];
            if (!global) {
                value = 0;
                for (std::uint32_t j = 0; j < palette.count; ++j) {
                    if (palette.ids[j] == cells[idx]) {
                        value = j;
                        break;
                    }
                }
            }
            acc |= static_cast<std::uint64_t>(value)
                   << static_cast<std::uint64_t>(k * bits);
        }
        w.be64(acc);
    }
}

// ---------------------------------------------------------- 方块实体线缆编码
std::size_t block_entities_wire_bytes(const std::vector<BlockEntityWire>& list) noexcept {
    std::size_t n = varint_size(static_cast<std::uint32_t>(list.size()));
    for (const BlockEntityWire& be : list) {
        // packed xz (u8) + y (i16 BE) + VarInt(type id) + 网络 NBT
        n += 1 + 2 + varint_size(be.type_id) + be.nbt.size();
    }
    return n;
}

void write_block_entities(Writer& w, const std::vector<BlockEntityWire>& list) noexcept {
    w.varint(static_cast<std::uint32_t>(list.size()));
    for (const BlockEntityWire& be : list) {
        w.u8(be.packed_xz);
        w.be16(static_cast<std::uint16_t>(be.y));
        w.varint(be.type_id);
        w.put(be.nbt.data(), be.nbt.size());
    }
}

// 编码进独立暂存缓冲（payload 预检需要精确字节数；成功路径字节与直接写一致）。
void build_block_entity_wire(const std::vector<BlockEntityWire>& list,
                             std::vector<std::uint8_t>& out) {
    const std::size_t total = block_entities_wire_bytes(list);
    out.resize(total);
    Writer w(out.data(), out.size());
    write_block_entities(w, list);
    // 长度由上面同一公式推出，正常路径恒成立；不一致则清空（调用方按 0 条写）。
    if (w.size() != total) {
        out.assign(1, 0u); // VarInt(0)：宁可诚实发 0 也不发错位数据
    }
}

// Immutable side data can predate a newly placed, edited or removed gateway.
// Overlay only chunks containing one, leaving the region cache shareable.
bool build_gateway_overlay(const mc_chunk_store* s, int cx, int cz, const ChunkSideData* side,
                           std::vector<std::uint8_t>& out) {
    mc::chunkdata::Snapshot snapshot;
    if (!mc::chunkdata::read(s, cx, cz, snapshot)) return false;
    const auto& rows = snapshot.gateways;
    if (!rows && !snapshot.spawners && !snapshot.signs && !snapshot.beacons && mc_store_dimension(s) != 2) return false;
    std::vector<BlockEntityWire> merged;
    bool active = false;
    auto put = [&](mc::gateways::Pos p, const mc::chunkdata::Bytes& bytes) {
        if ((p.x >> 4) != cx || (p.z >> 4) != cz) return;
        if (!active && side) merged = side->block_entities;
        active = true;
        const auto xz = static_cast<std::uint8_t>(((p.x & 15) << 4) | (p.z & 15));
        std::erase_if(merged, [=](const auto& entry) {
            return entry.packed_xz == xz && entry.y == p.y && entry.type_id == mc::gateways::kType;
        });
        if (!bytes.empty() && mc_store_get(s, p.x, p.y, p.z) == mc::gateways::state()) {
            auto wire = mc::gateways::wire(bytes);
            if (!wire.empty()) merged.push_back({xz, static_cast<std::int16_t>(p.y),
                                                 mc::gateways::kType, std::move(wire)});
        }
    };
    if (rows && !snapshot.invalid_gateways) {
        for (const auto& row : *rows) put({row.x, row.y, row.z}, row.nbt);
    }
    if (!snapshot.invalid_spawners && snapshot.spawners) {
        for (const auto& row : *snapshot.spawners) {
            if ((row.x >> 4) != cx || (row.z >> 4) != cz || (!row.changed && row.delay < -1)) continue;
            if (!active && side) merged = side->block_entities;
            active = true;
            const auto xz = static_cast<std::uint8_t>(((row.x & 15) << 4) | (row.z & 15));
            std::erase_if(merged,[&](const auto& entry) {
                return entry.packed_xz == xz && entry.y == row.y && entry.type_id == mc::spawners::kType;
            });
            if (!row.data || mc_store_get(s,row.x,row.y,row.z) != mc::spawners::state()) continue;
            auto wire = mc::spawners::wire(row);
            if (!wire.empty()) merged.push_back({xz, static_cast<std::int16_t>(row.y),
                                                 mc::spawners::kType, std::move(wire)});
        }
    }
    if (!snapshot.invalid_beacons && snapshot.beacons) {
        for (const auto& row : *snapshot.beacons) {
            if ((row.x >> 4)!=cx || (row.z >> 4)!=cz || !row.display ||
                mc_store_get(s,row.x,row.y,row.z)!=mc::beacons::state()) continue;
            if (!active && side) merged=side->block_entities;
            active=true;
            const auto xz=static_cast<std::uint8_t>(((row.x&15)<<4)|(row.z&15));
            merged.push_back({xz,static_cast<std::int16_t>(row.y),mc::beacons::kType,*row.display});
        }
    }
    if (!snapshot.invalid_signs && snapshot.signs) {
        for (const auto& row : *snapshot.signs) {
            if ((row.x >> 4) != cx || (row.z >> 4) != cz || (row.data && !row.display)) continue;
            if (!active && side) merged = side->block_entities;
            active = true;
            const auto xz = static_cast<std::uint8_t>(((row.x & 15) << 4) | (row.z & 15));
            std::erase_if(merged, [&](const auto& entry) {
                return entry.packed_xz == xz && entry.y == row.y && entry.type_id == mc::signs::kType;
            });
            if (row.display && mc::signs::ordinary(mc_store_get(s, row.x, row.y, row.z))) {
                merged.push_back({xz, static_cast<std::int16_t>(row.y), mc::signs::kType, *row.display});
            }
        }
    }
    if (!snapshot.invalid_gateways && mc_store_dimension(s) == 2) {
        for (int i = 0; i < 20; ++i) {
            for (auto p : {mc::end_layout::gateway(i), mc::end_layout::outer_gateway(i)}) {
                if ((p.x >> 4) != cx || (p.z >> 4) != cz ||
                    (rows && mc::gateways::locate(*rows, p) != rows->end()) ||
                    mc_store_get(s, p.x, p.y, p.z) != mc::gateways::state()) continue;
                mc::chunkdata::Bytes bytes;
                if (mc::gateways::initial(2, p, bytes)) put(p, bytes);
            }
        }
    }
    if (active) build_block_entity_wire(merged, out);
    return active;
}

std::vector<std::uint8_t>& block_entity_scratch() noexcept {
    static thread_local std::vector<std::uint8_t> buffer;
    return buffer;
}

// ------------------------------------------------ 定长块：旧路径光照（R4 常量）
// 旧路径（light == NULL / 无数据）的掩码与 26 个 sky light 数组都是常量：
//   20 字节 4 个 BitSet + VarInt(26) + 26 × (VarInt(2048) + 2048×0xFF) + VarInt(0)
// 编译期生成 2050 字节的"单数组线缆块"，运行期 26 次 memcpy（一次写一段）。
struct LightArrayWire {
    std::uint8_t bytes[kLightArrayWireBytes];
};

constexpr LightArrayWire make_full_light_wire() noexcept {
    LightArrayWire w{};
    w.bytes[0] = 0x80; // VarInt(2048) 第 1 字节
    w.bytes[1] = 0x10; // VarInt(2048) 第 2 字节
    for (std::size_t i = 2; i < kLightArrayWireBytes; ++i) {
        w.bytes[i] = 0xFF; // sky light 全 15
    }
    return w;
}

constexpr LightArrayWire kFullLightWire = make_full_light_wire();
static_assert(kFullLightWire.bytes[0] == 0x80 && kFullLightWire.bytes[1] == 0x10,
              "VarInt(2048) 必须是 0x80 0x10（长度随数组走的编码依赖它）");
static_assert(kFullLightWire.bytes[2] == 0xFF &&
                  kFullLightWire.bytes[kLightArrayWireBytes - 1] == 0xFF,
              "sky light 数组必须是 2048 字节全 0xFF");

// 旧路径 4 个 BitSet 的线缆字节（sky 掩码 = 26 位全 1；block 掩码空；
// Empty Sky 空；Empty Block = 26 位全 1）。合计 20 字节。
constexpr std::size_t kOldLightBitsetBytes = 20;
constexpr std::uint8_t kOldLightMasks[kOldLightBitsetBytes] = {
    0x01,                                    // Sky Light Mask: 1 个 long
    0x00, 0x00, 0x00, 0x00, 0x03, 0xFF, 0xFF, 0xFF, //   0x3FFFFFF（bit0..25）
    0x00,                                    // Block Light Mask: 空
    0x00,                                    // Empty Sky Light Mask: 空
    0x01,                                    // Empty Block Light Mask: 1 个 long
    0x00, 0x00, 0x00, 0x00, 0x03, 0xFF, 0xFF, 0xFF, //   0x3FFFFFF（bit0..25）
};
static_assert(kOldLightBitsetBytes ==
                  bitset_bytes(kLightMaskAll) + bitset_bytes(0u) +
                      bitset_bytes(0u) + bitset_bytes(kLightMaskAll),
              "旧路径 4 个 BitSet 的字节数推导必须与 payload_size 一致");
// 旧路径光照固定总长：4 个 BitSet + 2 个数组个数 VarInt + 26 个数组。
constexpr std::size_t kOldLightBytes =
    kOldLightBitsetBytes + 1 /* VarInt(26) */ +
    static_cast<std::size_t>(kLightSections) * kLightArrayWireBytes +
    1 /* VarInt(0) block light 数组个数 */;
static_assert(kOldLightBytes == 20 + 1 + 53300 + 1, "旧路径光照段长度必须是 53322 字节");

// ------------------------------------------------------- 统一段（R4 快路径）
// 段内 4096 格全等于同一个 state 时的方块部分字节数：
//   i16 block count + u8 bits(0) + VarInt(state)
// biomes 段长度由该段真实 biome palette 决定（见 biome_section_bytes），单独算。
// 注意：774 起 PalettedContainer 的 long 数组是**定长**写入（
//   FriendlyByteBuf.writeFixedSizeLongArray / readFixedSizeLongArray，无长度前缀；
//   客户端按 bits+entryCount 推出个数再用 readFixedSizeLongArray 读）。
//   bits == 0（单值 palette）时数组为空 -> 0 字节，**不再写 VarInt(0) 长度**。
constexpr std::size_t uniform_section_block_bytes(std::size_t state_varint_len) noexcept {
    return 2 + 1 + state_varint_len;
}

// 统一段（palette_len == 1）的方块部分：与通用路径 palette_len==1 分支逐字节一致。
inline void write_uniform_section_block(Writer& w, std::uint16_t state) noexcept {
    w.be16(state == static_cast<std::uint16_t>(kAirState)
               ? 0
               : static_cast<std::uint16_t>(kSectionVolume)); // Block count
    w.u8(0);                                              // bits = 0
    w.varint(state);                                      // 单一 palette 值
}

// 取一段的 biome cells：有真实值用真实值；否则用 fallback 回退（overworld 保持
// 既有 nullptr → encode_section 的 plains 回退，字节不变；nether/end 传维度默认群系）。
const BiomeId* biome_cells_for(const ChunkSideData* side, int si, BiomeId fallback,
                               BiomeId* fallback_buf) noexcept {
    if (side != nullptr && (side->biome_sections & (std::uint32_t{1} << si)) != 0) {
        return side->biomes[si].cells;
    }
    if (fallback == kBiomePlains) {
        return nullptr;
    }
    for (int i = 0; i < 64; ++i) fallback_buf[i] = fallback;
    return fallback_buf;
}

// 段内 4096 格是否全等于 v（全 air / 全同方块快路径；非常见情况第 2 格即返回）。
inline bool section_all_equal(const std::uint16_t* s, std::uint16_t v) noexcept {
    for (int i = 0; i < kSectionVolume; ++i) {
        if (s[i] != v) {
            return false;
        }
    }
    return true;
}

// ------------------------------------------------------- Paletted Container
// 间接调色板位宽：max(4, ceil(log2(palette_len)))，palette_len ∈ [2,256] -> [4,8]。
std::uint32_t indirect_bits(int palette_len) noexcept {
    std::uint32_t bits = 4;
    while ((std::uint32_t{1} << bits) < static_cast<std::uint32_t>(palette_len)) {
        ++bits;
    }
    return bits;
}

// 线程局部"stateId -> 本段 palette 下标"槽表（R4）：
//   旧实现对每一格线性搜索 palette（O(4096 × palette_len)）；改成本表后每格 O(1)，
//   每段结束只清除本段用过的那 palette_len 项（通常几个，最多 256）。
//   表项用 0xFFFF 表示"本段未登记"；跨段复用前必须清空（见 encode_section）。
constexpr std::uint16_t kNoPaletteSlot = 0xFFFFu;
constexpr std::size_t kPaletteSlotCount = 65536; // u16 stateId 全域

struct PaletteSlots {
    std::uint16_t slot[kPaletteSlotCount];
    bool ready = false;
};

PaletteSlots& palette_slots() noexcept {
    static thread_local PaletteSlots slots;
    if (!slots.ready) {
        std::memset(slots.slot, 0xFF, sizeof(slots.slot)); // 全 0xFFFF = 未登记
        slots.ready = true;
    }
    return slots;
}

// 编码一个 section：block count + block states + biomes。
//   src 为 nullptr：该段未分配（全 air）。
//   biome_cells 为 nullptr：该段群系不可用 -> 回退 plains(40)（不伪造其它群系）。
// 返回 false = stateId 超出可编码范围（绝不截断）。
bool encode_section(const std::uint16_t* src, const BiomeId* biome_cells, Writer& w) {
    // 本段的 biome 线缆字节先算出来（真实 palette 或 plains 回退）。
    BiomeId fallback_cells[64];
    if (biome_cells == nullptr) {
        for (int i = 0; i < 64; ++i) {
            fallback_cells[i] = kBiomePlains; // 40 = plains（见文件头注册表说明）
        }
        biome_cells = fallback_cells;
    }
    BiomePalette biome_palette;
    build_biome_palette(biome_cells, biome_palette);
    const std::size_t biome_bytes = biome_section_bytes(biome_palette);

    // 未分配段 == 全 air（store 保证空段不分配）：方块部分 4 字节统一段
    // （i16 count=0 + u8 bits=0 + VarInt(air=0)），biomes 照真实段写。
    if (src == nullptr) {
        const std::size_t block_bytes =
            uniform_section_block_bytes(varint_size(kAirState));
        if (!w.ensure(block_bytes + biome_bytes)) {
            return false;
        }
        write_uniform_section_block(w, static_cast<std::uint16_t>(kAirState));
        write_biome_section_palette(w, biome_cells, biome_palette);
        return true;
    }

    // 快照一次，避免编码途中 store 被其它线程写导致 block count 与索引不一致。
    std::uint16_t states[kSectionVolume];
    std::memcpy(states, src, sizeof(states));

    // 统一段快路径：全 air / 全同方块（占真实存档绝大多数段）不需要 4096 次调色板扫描。
    const std::uint16_t first = states[0];
    if (section_all_equal(states, first)) {
        if (first > kMaxWireState) {
            // 与通用循环一致：越界 state 明确报错（不截断）；统一段即下标 0。
            std::fprintf(stderr,
                         "[chunk] encode: state 0x%04X (%u) at section index %d exceeds 15-bit wire limit\n",
                         static_cast<unsigned>(first), static_cast<unsigned>(first), 0);
            return false;
        }
        const std::size_t block_bytes = uniform_section_block_bytes(varint_size(first));
        if (!w.ensure(block_bytes + biome_bytes)) {
            return false;
        }
        write_uniform_section_block(w, first);
        write_biome_section_palette(w, biome_cells, biome_palette);
        return true;
    }

    // 通用段：一趟扫描同时得到 block count + 调色板（O(1) 查表）或直接调色板判定。
    std::uint16_t palette[256];
    std::uint16_t indices[kSectionVolume] = {};
    PaletteSlots& slots = palette_slots();
    std::uint16_t* const slot = slots.slot;
    int palette_len = 0;
    int block_count = 0;
    bool direct = false;

    for (int i = 0; i < kSectionVolume; ++i) {
        const std::uint32_t state = states[i];
        if (state != kAirState) {
            ++block_count;
        }
        if (state > kMaxWireState) {
            // 诊断：把越界的 state 与位置打到 stderr，便于定位写入源（不伪造、不截断）。
            // 先把本段已登记的表项清掉，避免污染同一线程的下一次编码。
            for (int j = 0; j < palette_len; ++j) {
                slot[palette[j]] = kNoPaletteSlot;
            }
            std::fprintf(stderr,
                         "[chunk] encode: state 0x%04X (%u) at section index %d exceeds 15-bit wire limit\n",
                         static_cast<unsigned>(state), static_cast<unsigned>(state), i);
            return false; // 15-bit 直接调色板放不下，绝不截断
        }
        if (direct) {
            continue;
        }
        const std::uint16_t cached = slot[state];
        if (cached != kNoPaletteSlot) {
            indices[i] = cached;
        } else if (palette_len < 256) {
            palette[palette_len] = static_cast<std::uint16_t>(state);
            slot[state] = static_cast<std::uint16_t>(palette_len);
            indices[i] = static_cast<std::uint16_t>(palette_len);
            ++palette_len;
        } else {
            direct = true; // palette 超过 256：改用全局直接调色板
        }
    }
    // 清除本段登记过的表项（直接调色板时 palette_len == 256）。
    for (int j = 0; j < palette_len; ++j) {
        slot[palette[j]] = kNoPaletteSlot;
    }

    // 先精确算出本段线缆字节数（与下面写出顺序逐项对应），再一次 ensure。
    const std::uint32_t bits = direct ? 15u : indirect_bits(palette_len);
    const std::uint32_t per_long = 64u / bits;
    const std::size_t long_count =
        (static_cast<std::size_t>(kSectionVolume) + per_long - 1) / per_long;
    std::size_t section_bytes = 2 + 1; // block count (i16) + bits (u8)
    if (!direct) {
        section_bytes += varint_size(static_cast<std::uint32_t>(palette_len));
        for (int j = 0; j < palette_len; ++j) {
            section_bytes += varint_size(palette[j]);
        }
    }
    section_bytes += long_count * 8; // LongArray 数据（定长，无长度前缀）
    if (!w.ensure(section_bytes + biome_bytes)) {
        return false;
    }

    // Block count (i16 BE)
    w.be16(static_cast<std::uint16_t>(block_count));
    w.u8(static_cast<std::uint8_t>(bits));
    if (!direct) {
        w.varint(static_cast<std::uint32_t>(palette_len));
        for (int j = 0; j < palette_len; ++j) {
            w.varint(palette[j]);
        }
    }
    // Data (LongArray)：**定长** longs（774 起无长度前缀，客户端按 bits 推个数），
    // 不跨 long 边界，尾部补 0。
    for (std::size_t word = 0; word < long_count; ++word) {
        std::uint64_t acc = 0;
        for (std::uint32_t k = 0; k < per_long; ++k) {
            const std::size_t entry = word * per_long + k;
            if (entry >= static_cast<std::size_t>(kSectionVolume)) {
                break; // 尾部 padding 位保持 0
            }
            const std::uint64_t value = direct
                ? static_cast<std::uint64_t>(states[entry])
                : static_cast<std::uint64_t>(indices[entry]);
            // k < per_long = 64/bits => k*bits < 64，移位量恒 < 64（无 UB）。
            acc |= value << (k * bits);
        }
        w.be64(acc);
    }

    // Biomes：本段真实群系 palette（bits=0 时为 VarInt 单值；否则 palette + 定长 longs）。
    // 注意：旧注释写的 "id 1 = plains" 是**错的**（1 = bamboo_jungle）：
    //   biomes 注册表按 vanilla 字典序 = tags_data 生成顺序，
    //   0=badlands … 1=bamboo_jungle … 40=plains（65 项，已与 Paper 抓包核对）。
    write_biome_section_palette(w, biome_cells, biome_palette);

    return w.ok();
}

// ------------------------------------------------------- 总长预估
// 除 Data 段外其余字段都是定长（或由 data_len 决定的 VarInt 长度），据此在写之前
// 精确算出所需 cap —— 这样调用方可以"先查大小再精确分配"。
//
// 光照段长度**由掩码决定**（数据相关）：
//   4 个 BitSet（sky/block/empty-sky/empty-block；每个 0 置位 = 1 字节，
//                    否则 VarInt(1)+8 字节 = 9 字节）
// + 2 个数组个数 VarInt（各 1 字节，最多 26 个数组）
// + popcount(sky_mask)×2050 + popcount(block_mask)×2050
// 数据掩码与 Empty 掩码分别传入，存档中不存在的区段不设置位。
// 旧路径（sky_mask 全 1 / block_mask 0）代进去是 20+2+26×2050 = 53322，
// 全 air payload = 8+895+(2+144)+1+53322 = 54372 字节。
// block_entity_bytes 是**已编码的**方块实体段字节数（含 VarInt 条目数）；
// 无方块实体时恒为 1（= VarInt(0)），与旧实现逐字节相同。
constexpr std::size_t payload_size(std::size_t data_len, std::size_t block_entity_bytes,
                                   std::uint32_t sky_mask, std::uint32_t block_mask,
                                   std::uint32_t sky_empty_mask, std::uint32_t block_empty_mask) noexcept {
    static_assert(varint_size(kLightArrayBytes) == 2,
                  "每元素 VarInt(2048) 必须恒为 2 字节（光照段长度估算依赖）");
    std::size_t n = 0;
    n += 4 + 4;                                    // Chunk X / Chunk Z
    n += kHeightmapsMapBytes;                      // Heightmaps（774 map 格式，895 字节）
    n += varint_size(static_cast<std::uint32_t>(data_len)) + data_len; // Data
    n += block_entity_bytes;                       // Block Entities（真实条目；空 = VarInt(0)=1）
    // 光照 4 个 BitSet（顺序：Sky / Block / Empty Sky / Empty Block）
    n += bitset_bytes(sky_mask);
    n += bitset_bytes(block_mask);
    n += bitset_bytes(sky_empty_mask);
    n += bitset_bytes(block_empty_mask);
    n += 1;                                        // Sky Light 数组个数 VarInt
    n += 1;                                        // Block Light 数组个数 VarInt
    n += light_arrays_bytes(sky_mask);
    n += light_arrays_bytes(block_mask);
    return n;
}

// 最坏情况（24 段全部 15-bit 直存 + sky/block 两套 26 个段全满 + 0 方块实体）
// 必须在 MAX_BYTES 内；方块实体 NBT 是数据相关的（最多用掉余量 393216-304329 ≈ 88KB，
// 超过时编码器返回 MC_CHUNK_ENCODE_ERR_BUFFER，**绝不静默丢方块实体**）。
static_assert(payload_size(kSectionDataMaxBytes, 1, kLightMaskAll, kLightMaskAll, 0, 0) <=
                  MC_NET_CHUNK_DATA_MAX_BYTES,
              "MC_NET_CHUNK_DATA_MAX_BYTES 必须覆盖最坏情况 payload（含两套光照数组）");
// 精确最坏值：8+895+3+196800+1+20+2+106600 = 304329（两套掩码全满：4 个 BitSet = 20B）。
// 掩码"全满"就是每层最坏（2050×26=53300 的数组远大于 Empty 掩码省下的 8 字节）；
// 空段压缩只会让 mask 更稀疏（数组更少、BitSet 最多各 9B），不会超过该上界。
static_assert(payload_size(kSectionDataMaxBytes, 1, kLightMaskAll, kLightMaskAll, 0, 0) == 304329,
              "最坏情况 payload 长度推导与注释不一致");

// 全 air 区块（24 段 × 6 字节 = 144 字节 Data）的 payload 总长锁死。
// play_state.cpp 的空区块现在也走本编码器（store == nullptr），所以这个值
// 不再有第二份硬编码实现；这里断言只是防止 Heightmaps/光照段长被改错。
// 旧路径（light == NULL）的字节必须恒等于接线光照引擎前后的 54372。
// 774 起 PalettedContainer 的 long 数组无长度前缀：单值 palette（bits=0）段
// = 2(count) + 1(bits) + 1(VarInt state) + 1(bits biome) + 1(VarInt biome) = 6 字节
// （旧格式每段多 2 个 VarInt(0) 数据长度 = 8 字节，正是真实客户端
//   "Failed to decode packet clientbound/minecraft:level_chunk_with_light" 的根因）。
// 空区块的 biomes 走 plains 回退（每段 2 字节），所以仍是 144 字节 Data。
constexpr std::size_t kAllAirSectionBytes = 2 + 1 + 1 + 1 + 1; // 6
constexpr std::size_t kAllAirDataBytes =
    static_cast<std::size_t>(kSections) * kAllAirSectionBytes; // 144
static_assert(kAllAirDataBytes == 144, "全 air section 编码长度必须为 6 字节");
static_assert(payload_size(kAllAirDataBytes, 1, kLightMaskAll, 0, 0, kLightMaskAll) == 54372,
              "全 air 区块 payload 总长必须是 54372 字节（54372 = 8+895+2+144+1+20+2+53300）");
static_assert(uniform_section_block_bytes(varint_size(kAirState)) + 1 + 1 ==
                  kAllAirSectionBytes,
              "统一 air 段（方块部分 4 + plains biomes 2）必须等于 6 字节");

// 复用的线程局部 Data 暂存区：先编出 Data 段才知道它的长度前缀，再整体写入
// 调用方缓冲；这样对 cap 的要求是**精确**的（不会因预留长度前缀而多要 1~2 字节）。
std::vector<std::uint8_t>& data_scratch() {
    static thread_local std::vector<std::uint8_t> buf;
    return buf;
}

// 写一个 BitSet（BitSet = VarInt long 数 + i64[]）；26 位只需 1 个 long。
void write_bitset(Writer& w, std::uint32_t mask) noexcept {
    if (mask == 0u) {
        w.varint(0); // 空 BitSet
        return;
    }
    w.varint(1); // 1 个 long
    w.be64(static_cast<std::uint64_t>(mask));
}

// ------------------------------------------------------- 空段扫描诊断计数器
// 真实光照路径每个区块都会扫 26×2 段 × 2048 字节判断全 0（Empty Mask 优化）。
// 这些计数器只做观测（relaxed 原子累加），不改变编码字节；验收时用来量化扫描成本。
std::atomic<std::uint64_t> g_scan_encodes{0};
std::atomic<std::uint64_t> g_scan_arrays{0};
std::atomic<std::uint64_t> g_scan_bytes{0};
std::atomic<std::uint64_t> g_scan_zero_sections{0};
std::atomic<std::uint64_t> g_scan_zero_sky{0};
std::atomic<std::uint64_t> g_scan_zero_block{0};
std::atomic<std::uint64_t> g_scan_ns{0};

std::uint64_t now_ns() noexcept {
    return static_cast<std::uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch())
            .count());
}

// ------------------------------------------------------- 编码分段剖析计数器
// 只在 MCCHAJIAN_CHUNK_ENCODE_PROFILE=1 时计时（关闭时仅一次 bool 判断）。
struct EncodeProfileCounters {
    std::atomic<std::uint64_t> encodes{0};
    std::atomic<std::uint64_t> total_ns{0};
    std::atomic<std::uint64_t> side_ns{0};
    std::atomic<std::uint64_t> be_ns{0};
    std::atomic<std::uint64_t> heightmap_ns{0};
    std::atomic<std::uint64_t> data_ns{0};
    std::atomic<std::uint64_t> light_scan_ns{0};
    std::atomic<std::uint64_t> write_ns{0};
};
EncodeProfileCounters g_encode_profile;

bool encode_profile_enabled() noexcept {
    static const bool enabled = [] {
        const char* const v = std::getenv("MCCHAJIAN_CHUNK_ENCODE_PROFILE");
        return (v != nullptr) && (v[0] != '\0') && (std::strcmp(v, "0") != 0);
    }();
    return enabled;
}

inline void profile_add(std::atomic<std::uint64_t>& counter,
                        std::uint64_t begin_ns) noexcept {
    counter.fetch_add(now_ns() - begin_ns, std::memory_order_relaxed);
}

} // namespace

// Use the same source cells for filters, lookups and the network encoder.
// Missing saved sections stay unknown, even when clients see a default palette.
std::uint32_t mc::biomeoverrides::read_base(const mc_chunk_store* store, int cx, int cz,
                                           std::uint8_t* cells) {
    if (!store || !cells) return 0;
    const int source = mc_store_chunk_source(store, cx, cz);
    if (source == 2) {
        return mc_worldgen_store_chunk_biomes(store, cx, cz, cells) ? (1u << kSections) - 1u : 0;
    }
    if (source != 1) return 0;
    ChunkSideData scratch;
    SideSnapshot pin;
    const auto* side = chunk_side(store, cx, cz, scratch, pin);
    if (!side) return 0;
    for (int si = 0; si < kSections; ++si) {
        if (side->biome_sections & (1u << si)) {
            auto* dst = cells + si * kCellsPerSection;
            std::memcpy(dst, side->biomes[si].cells, kCellsPerSection);
            if (!side->unknown_biomes.empty()) {
                auto mask = side->unknown_biomes[si];
                while (mask) {
                    dst[std::countr_zero(mask)] = 0xff;
                    mask &= mask - 1;
                }
            }
        }
    }
    return side->biome_sections;
}

// BLOCK_ENTITY_TYPE 线缆 id 的对外入口（0x06 tile_entity_data 复用本表）：
// 必须在匿名 namespace 外定义，符号才能给 play_state.cpp 用；内部仍走同一张
// kBlockEntityTypeNames 表 + 同一个 block_entity_type_id 查找，无第二份 id。
const std::uint8_t* mc_chunk_height_flags() noexcept {
    return block_kind_flags();
}

std::uint32_t mc_block_entity_type_wire_id(const char* id) noexcept {
    return block_entity_type_id(id);
}

// ------------------------------------------------------------------ 对外接口
// s == nullptr 是**合法输入**：编码"全 air 区块"（未装载区块的线缆形态）。
// 这样 play_state 的空区块与真实区块共用同一个编码器，本文件是 Heightmaps/
// Data/光照布局的唯一实现，杜绝两处硬编码漂移（774 Heightmaps 曾经的 bug）。
//
// 光照两级：
//   light == nullptr 或 mc_light_has_data(light)==0  -> 旧路径（逐字节冻结：
//       sky 掩码 26 位全 1 + 26 个 0xFF；block 掩码空 + Empty Block 掩码全 1）；
//   否则 -> 真实逐区块光照 + 空段压缩：sky/block 数据掩码 = 引擎掩码剔除"真全 0"
//       的段（这些段进 Empty 掩码、不发数组），数组按段索引（bit）升序写。
namespace {

// B2：维度布局 —— overworld 24 段（y -64..319，有天空光）；nether/end 16 段
// （世界 y 0..255 位于 store 段 4..19；无天空光；光照掩码 18 位）。
int encode_chunk_impl(struct mc_chunk_store* s, struct mc_light_chunk* light, int cx,
                      int cz, int dim_override, uint8_t* out, size_t cap,
                      size_t* out_len) {
    if (out_len != nullptr) {
        *out_len = 0;
    }
    if (out_len == nullptr) {
        return MC_CHUNK_ENCODE_ERR_ARG;
    }
    const bool all_air_chunk = (s == nullptr);
    if (!all_air_chunk && mc_store_has_chunk(s, cx, cz) == 0) {
        return MC_CHUNK_ENCODE_ERR_NOT_LOADED;
    }
    int dim = dim_override;
    if (dim < 0) {
        dim = (s != nullptr) ? mc_store_dimension(s) : 0;
    }
    if (dim < 0 || dim > 2) dim = 0;
    const bool dim_side = dim == 1 || dim == 2 || mc::classic754::enabled(s);
    const int sec_base = dim_side ? 4 : 0;
    const int sec_count = dim_side ? 16 : kSections;
    const bool has_sky = dim != 1;
    const std::uint32_t full_mask =
        (1u << static_cast<unsigned>(sec_count + 2)) - 1u;
    // nether_wastes = 34 / the_end = 56（真实 biome 线缆顺序）；失败回退 34/56。
    BiomeId dim_default_biome = kBiomePlains;
    if (dim == 1) {
        static const int id = mc_worldgen_biome_wire_id("minecraft:nether_wastes");
        dim_default_biome = static_cast<BiomeId>(id >= 0 ? id : 34);
    } else if (dim == 2) {
        static const int id = mc_worldgen_biome_wire_id("minecraft:the_end");
        dim_default_biome = static_cast<BiomeId>(id >= 0 ? id : 56);
    }

    // 分段剖析（chunk_packet.h「编码分段剖析」；关闭时只有一次 bool 判断）。
    const bool prof = encode_profile_enabled();
    const std::uint64_t prof_total_begin = prof ? now_ns() : 0;
    std::uint64_t prof_t0 = prof ? now_ns() : 0;

    // The End has skylight in the backend dimension registry even though
    // its visual sky light factor is zero. Only the Nether omits sky arrays.
    const bool use_light = (light != nullptr) && (mc_light_has_data(light) != 0);
    std::uint32_t sky_mask = has_sky ? full_mask : 0u;
    std::uint32_t block_mask = 0u;
    std::uint32_t sky_empty_mask = has_sky ? 0u : full_mask;
    std::uint32_t block_empty_mask = full_mask;
    if (use_light) {
        const std::uint32_t raw_sky = mc_light_sky_mask(light);
        const std::uint32_t raw_block = mc_light_block_mask(light);
        // 引擎必须只置 26 位；越界位是引擎 bug，明确报 INTERNAL（不静默截断/伪造）。
        if (((raw_sky | raw_block) & ~kLightMaskAll) != 0u) {
            return MC_CHUNK_ENCODE_ERR_INTERNAL;
        }
        // has_data() 非 0 却两类掩码都空：引擎自相矛盾，不伪造 -> INTERNAL。
        if ((raw_sky | raw_block) == 0u) {
            return MC_CHUNK_ENCODE_ERR_INTERNAL;
        }
        // 已知全 0 的区段进入 Empty 掩码，其他已知区段保留数组。
        // 存档中未提供的区段保留为未指定，客户端可保留或推导它的光照。
        // The shared light domain starts at section -5 (one border below
        // the store). A 0..255 dimension starts at -1 and has 18 slices.
        std::uint32_t sky_data = has_sky ? (raw_sky >> sec_base) & full_mask : 0u;
        std::uint32_t block_data = (raw_block >> sec_base) & full_mask;
        const std::uint64_t scan_t0 = now_ns();
        std::uint64_t scanned_arrays = 0;
        std::uint32_t zero_sky = 0;
        std::uint32_t zero_block = 0;
        for (int i = 0; i < sec_count + 2; ++i) {
            const std::uint32_t bit = std::uint32_t{1} << static_cast<unsigned>(i);
            if ((sky_data & bit) != 0u) {
                const std::uint8_t* arr = mc_light_sky(light, i + sec_base);
                if (arr == nullptr) {
                    return MC_CHUNK_ENCODE_ERR_INTERNAL;
                }
                ++scanned_arrays;
                if (light_array_all_zero(arr)) {
                    sky_data &= ~bit; // 真全 0 -> 进 Empty Sky Light Mask
                    zero_sky |= bit;
                }
            }
            if ((block_data & bit) != 0u) {
                const std::uint8_t* arr = mc_light_block(light, i + sec_base);
                if (arr == nullptr) {
                    return MC_CHUNK_ENCODE_ERR_INTERNAL;
                }
                ++scanned_arrays;
                if (light_array_all_zero(arr)) {
                    block_data &= ~bit; // 真全 0 -> 进 Empty Block Light Mask
                    zero_block |= bit;
                }
            }
        }
        const std::uint64_t scan_ns = now_ns() - scan_t0;
        g_scan_encodes.fetch_add(1, std::memory_order_relaxed);
        g_scan_arrays.fetch_add(scanned_arrays, std::memory_order_relaxed);
        g_scan_bytes.fetch_add(scanned_arrays * kLightArrayBytes,
                               std::memory_order_relaxed);
        g_scan_zero_sections.fetch_add(
            static_cast<std::uint64_t>(light_popcount(zero_sky)) +
                static_cast<std::uint64_t>(light_popcount(zero_block)),
            std::memory_order_relaxed);
        g_scan_zero_sky.fetch_add(light_popcount(zero_sky), std::memory_order_relaxed);
        g_scan_zero_block.fetch_add(light_popcount(zero_block), std::memory_order_relaxed);
        g_scan_ns.fetch_add(scan_ns, std::memory_order_relaxed);
        if (prof) {
            g_encode_profile.light_scan_ns.fetch_add(scan_ns,
                                                      std::memory_order_relaxed);
            prof_t0 = now_ns();
        }
        sky_mask = sky_data;
        block_mask = block_data;
        sky_empty_mask = has_sky ? zero_sky : full_mask;
        block_empty_mask = dim_side ? (full_mask & ~block_data) : zero_block;
    }

    // 0b) 区块侧数据（biomes + block_entities）：store 只保方块状态，这两类只能
    //     读区块 NBT（region 文件）。未装载的空区块不需要；读不到时回退
    //     plains(40) + 0 方块实体（stderr 一次性告警，见 chunk_side()）。
    if (prof) {
        prof_t0 = now_ns();
    }
    ChunkSideData side_scratch;
    SideSnapshot side_pin;
    const ChunkSideData* side = nullptr;
    if (!all_air_chunk) {
        // 生成区块优先取 worldgen 群系（无 region NBT）；存档区块仍走既有侧数据读取。
        if (fill_worldgen_side(s, cx, cz, side_scratch)) {
            side = &side_scratch;
        } else {
            side = chunk_side(s, cx, cz, side_scratch, side_pin);
        }
    }
    // Cache the immutable region image. Overlay only touched sections, leaving
    // the immutable parsed block entities and other chunks untouched.
    static_assert(sizeof(side_scratch.biomes) == mc::biomeoverrides::kCellsPerChunk);
    std::uint8_t overrides[mc::biomeoverrides::kCellsPerChunk];
    const auto overlay = mc::biomeoverrides::apply_chunk(s, cx, cz, overrides,
        side ? reinterpret_cast<const std::uint8_t*>(&side->biomes) : nullptr,
        side ? side->biome_sections : 0, dim_default_biome);
    if (prof) {
        profile_add(g_encode_profile.side_ns, prof_t0);
        prof_t0 = now_ns();
    }

    // 0c) 3 类 heightmaps：从 store 的 24 段逐列算（空区块 = 全 0，与"无方块重算"一致）。
    HeightColumns hm_surface{};
    HeightColumns hm_motion{};
    HeightColumns hm_no_leaves{};
    if (!all_air_chunk) {
        compute_heightmaps(s, cx, cz, hm_surface, hm_motion, hm_no_leaves, sec_base,
                           sec_count);
    }
    if (prof) {
        profile_add(g_encode_profile.heightmap_ns, prof_t0);
        prof_t0 = now_ns();
    }

    // 0d) 方块实体段（VarInt 条目数 + 每条 packed xz/y/type/NBT）。空 = VarInt(0)=1B。
    std::vector<std::uint8_t>& be_wire = block_entity_scratch();
    be_wire.assign(1, 0u);
    if ((all_air_chunk || !build_gateway_overlay(s, cx, cz, side, be_wire)) &&
        side != nullptr && !side->block_entities.empty()) {
        build_block_entity_wire(side->block_entities, be_wire);
    }
    if (prof) {
        profile_add(g_encode_profile.be_ns, prof_t0);
        prof_t0 = now_ns();
    }

    // 1) 先把 Data 段编进暂存缓冲（24 个 section，biomes 用侧数据真实 palette）。
    std::vector<std::uint8_t>& scratch = data_scratch();
    if (scratch.size() < kSectionDataMaxBytes) {
        scratch.resize(kSectionDataMaxBytes);
    }
    Writer sw(scratch.data(), scratch.size());
    for (int j = 0; j < sec_count; ++j) {
        const int si = sec_base + j;
        const std::uint16_t* sec =
            all_air_chunk ? nullptr : mc_store_section_ptr(s, cx, cz, si);
        BiomeId dim_fallback[64];
        const BiomeId* bc = (overlay & (1u << si))
            ? overrides + si * mc::biomeoverrides::kCellsPerSection
            : biome_cells_for(side, si, dim_default_biome, dim_fallback);
        if (!encode_section(sec, bc, sw)) {
            return MC_CHUNK_ENCODE_ERR_STATE;
        }
    }
    if (prof) {
        profile_add(g_encode_profile.data_ns, prof_t0);
    }

    if (!sw.ok()) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL; // 暂存区按上界分配，不应发生
    }
    const std::size_t data_len = sw.size();

    // 2) 精确总长预检（光照段/方块实体段长度都由数据决定）：cap 不足时写所需大小，返回 -3。
    const std::size_t required =
        payload_size(data_len, be_wire.size(), sky_mask, block_mask, sky_empty_mask, block_empty_mask);
    if (out == nullptr || cap < required) {
        *out_len = required;
        return MC_CHUNK_ENCODE_ERR_BUFFER;
    }

    // 3) 顺序写整个 payload（R4：cap 已按 required 精确预检，组件级 ensure +
    //    段内无检查写；每段字节数都由与 payload_size 相同的公式算出）。
    if (prof) {
        prof_t0 = now_ns();
    }
    Writer w(out, cap);
    // 3.1 Chunk X / Chunk Z
    if (!w.ensure(4 + 4)) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL;
    }
    w.be32(static_cast<std::uint32_t>(cx));
    w.be32(static_cast<std::uint32_t>(cz));
    // 3.2 Heightmaps（3 类真实列高：从 store 方块数据逐列重算，9bit/7per long/BE）
    if (!w.ensure(kHeightmapsMapBytes)) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL;
    }
    const std::size_t hm_begin = w.size();
    write_heightmaps(w, hm_surface, hm_no_leaves, hm_motion);
    // 运行期锁死段长：算错会让后面所有字段整体错位（客户端拒绝整包）。
    if (w.size() - hm_begin != kHeightmapsMapBytes) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL;
    }
    // 3.3 Data (ByteArray)
    if (!w.ensure(varint_size(static_cast<std::uint32_t>(data_len)) + data_len)) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL;
    }
    w.varint(static_cast<std::uint32_t>(data_len));
    w.put(scratch.data(), data_len);
    // 3.4 Block Entities（真实条目：VarInt 数 + 每条 packed xz/i16 y/VarInt type/NBT；
    //     本区块没有方块实体时是 VarInt(0)，合法且可区分于"未接线恒 0"）。
    if (!w.ensure(be_wire.size())) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL;
    }
    w.put(be_wire.data(), be_wire.size());

    if (!use_light && dim == 0) {
        // 3.5 旧路径光照（**逐字节冻结**：接线光照引擎之前就是这些字节）。
        // 全部是常量：4 个 BitSet（20B）+ VarInt(26) + 26 × 2050B 数组 + VarInt(0)。
        if (!w.ensure(kOldLightBytes)) {
            return MC_CHUNK_ENCODE_ERR_INTERNAL;
        }
        w.put(kOldLightMasks, kOldLightBitsetBytes);
        w.varint(static_cast<std::uint32_t>(kLightSections)); // 26 个 sky light 数组
        for (int i = 0; i < sec_count + 2; ++i) {
            w.put(kFullLightWire.bytes, kLightArrayWireBytes);
        }
        w.varint(0); // Block Light 数组：0 个
    } else {
        // 3.5 真实光照掩码（4 个 BitSet），分别保留数据区段和确定为全 0 的区段。
        const std::size_t mask_bytes = bitset_bytes(sky_mask) + bitset_bytes(block_mask) +
                                       bitset_bytes(sky_empty_mask) + bitset_bytes(block_empty_mask);
        if (!w.ensure(mask_bytes)) {
            return MC_CHUNK_ENCODE_ERR_INTERNAL;
        }
        write_bitset(w, sky_mask);
        write_bitset(w, block_mask);
        write_bitset(w, sky_empty_mask);
        write_bitset(w, block_empty_mask);
        // 3.6 Sky Light 数组：按段索引（bit）升序，只发掩码置位的段。
        const std::size_t sky_arrays = light_popcount(sky_mask);
        if (!w.ensure(1 + sky_arrays * kLightArrayWireBytes)) {
            return MC_CHUNK_ENCODE_ERR_INTERNAL;
        }
        w.varint(static_cast<std::uint32_t>(sky_arrays));
        for (int i = 0; i < sec_count + 2; ++i) {
            if ((sky_mask & (std::uint32_t{1} << static_cast<unsigned>(i))) == 0u) {
                continue;
            }
            if (!use_light) {
                // Empty, unstored End chunk. Its 18 slices use the same full
                // nibble value as the overworld but different wire masks.
                w.put(kFullLightWire.bytes, kLightArrayWireBytes);
                continue;
            }
            const std::uint8_t* arr = mc_light_sky(light, i + sec_base); // 步骤 0 已校验非空
            w.varint(kLightArrayBytes);
            w.put(arr, kLightArrayBytes);
        }
        // 3.7 Block Light 数组：同样按段索引升序。
        const std::size_t block_arrays = light_popcount(block_mask);
        if (!w.ensure(1 + block_arrays * kLightArrayWireBytes)) {
            return MC_CHUNK_ENCODE_ERR_INTERNAL;
        }
        w.varint(static_cast<std::uint32_t>(block_arrays));
        for (int i = 0; i < sec_count + 2; ++i) {
            if ((block_mask & (std::uint32_t{1} << static_cast<unsigned>(i))) == 0u) {
                continue;
            }
            const std::uint8_t* arr = mc_light_block(light, i + sec_base); // 步骤 0 已校验非空
            w.varint(kLightArrayBytes);
            w.put(arr, kLightArrayBytes);
        }
    }

    if (!w.ok()) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL; // 预检已保证 cap 足够，不应发生
    }
    // 写出字节数必须与预检完全一致（不一致说明上面某段长度推导漏了 -> 报内部错误，
    // 不向上层输出错误长度；正常路径恒成立）。
    if (w.size() != required) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL;
    }
    *out_len = w.size();
    if (prof) {
        profile_add(g_encode_profile.write_ns, prof_t0);
        g_encode_profile.total_ns.fetch_add(now_ns() - prof_total_begin,
                                            std::memory_order_relaxed);
        g_encode_profile.encodes.fetch_add(1, std::memory_order_relaxed);
    }
    return MC_CHUNK_ENCODE_OK;
}

}  // namespace

extern "C" int mc_net_encode_chunk_data_light(struct mc_chunk_store* s,
                                              struct mc_light_chunk* light, int cx,
                                              int cz, uint8_t* out, size_t cap,
                                              size_t* out_len) {
    return encode_chunk_impl(s, light, cx, cz, -1, out, cap, out_len);
}

extern "C" int mc_net_encode_chunk_data_dim(struct mc_chunk_store* s, int cx, int cz,
                                            int dimension, uint8_t* out, size_t cap,
                                            size_t* out_len) {
    return encode_chunk_impl(s, nullptr, cx, cz, dimension, out, cap, out_len);
}

static int encode_light_update(int base, struct mc_light_chunk* light, int cx, int cz,
                                            std::uint32_t sky_sections,
                                            std::uint32_t block_sections,
                                            std::uint8_t* out, std::size_t cap,
                                            std::size_t* out_len) {
    if (out_len == nullptr) {
        return MC_CHUNK_ENCODE_ERR_ARG;
    }
    *out_len = 0;
    const auto valid = base ? (1u << 18) - 1u : kLightMaskAll;
    if (light == nullptr || ((sky_sections | block_sections) & ~valid) != 0u) {
        return MC_CHUNK_ENCODE_ERR_ARG;
    }

    struct Layer {
        std::uint32_t data = 0;
        std::uint32_t empty = 0;
        const std::uint8_t* arrays[kLightSections];
        std::size_t count = 0;
    };
    const auto select = [&](Layer& layer, std::uint32_t mask, auto read) {
        for (int i = 0; mask != 0u; ++i, mask >>= 1) {
            if ((mask & 1u) == 0u) {
                continue;
            }
            const auto* arr = read(light, base + i);
            if (arr == nullptr) {
                return false;
            }
            const auto bit = std::uint32_t{1} << i;
            if (light_array_all_zero(arr)) {
                layer.empty |= bit;
            } else {
                layer.data |= bit;
                layer.arrays[layer.count++] = arr;
            }
        }
        return true;
    };
    Layer sky, block;
    if (!select(sky, sky_sections, mc_light_sky) ||
        !select(block, block_sections, mc_light_block)) {
        return MC_CHUNK_ENCODE_ERR_INTERNAL;
    }

    // ClientboundLightUpdatePacket.write: two VarInts, then the same light data
    // layout as level_chunk_with_light. Lists and their byte arrays are length prefixed.
    const auto x = static_cast<std::uint32_t>(cx);
    const auto z = static_cast<std::uint32_t>(cz);
    static_assert(10 + 4 * 9 + 2 + 2 * kLightSections * kLightArrayWireBytes <=
                  MC_NET_LIGHT_UPDATE_MAX_BYTES);
    const std::size_t required = varint_size(x) + varint_size(z) +
                                 bitset_bytes(sky.data) + bitset_bytes(block.data) +
                                 bitset_bytes(sky.empty) + bitset_bytes(block.empty) +
                                 2 + (sky.count + block.count) * kLightArrayWireBytes;
    *out_len = required;
    if (out == nullptr || cap < required) {
        return MC_CHUNK_ENCODE_ERR_BUFFER;
    }
    Writer w(out, cap);
    w.varint(x);
    w.varint(z);
    write_bitset(w, sky.data);
    write_bitset(w, block.data);
    write_bitset(w, sky.empty);
    write_bitset(w, block.empty);
    const auto write_arrays = [&](const Layer& layer) {
        w.varint(static_cast<std::uint32_t>(layer.count));
        for (std::size_t i = 0; i < layer.count; ++i) {
            w.varint(kLightArrayBytes);
            w.put(layer.arrays[i], kLightArrayBytes);
        }
    };
    write_arrays(sky);
    write_arrays(block);
    return w.size() == required ? MC_CHUNK_ENCODE_OK : MC_CHUNK_ENCODE_ERR_INTERNAL;
}

// 旧路径入口：**保留为 _light(s, NULL, ...) 的包装**（逐字节不变）。
extern "C" int mc_net_encode_light_update(struct mc_light_chunk* light, int cx, int cz,
                                            std::uint32_t sky_sections,
                                            std::uint32_t block_sections,
                                            std::uint8_t* out, std::size_t cap,
                                            std::size_t* out_len) {
    return encode_light_update(0, light, cx, cz, sky_sections, block_sections, out, cap, out_len);
}

int mc_net_encode_side_light_update(mc_light_chunk* light, int cx, int cz,
                                    std::uint32_t sky, std::uint32_t block, std::uint8_t* out,
                                    std::size_t cap, std::size_t* out_len) {
    return encode_light_update(4, light, cx, cz, sky, block, out, cap, out_len);
}

extern "C" int mc_net_encode_chunk_data(struct mc_chunk_store* s, int cx, int cz,
                                        uint8_t* out, size_t cap, size_t* out_len) {
    return mc_net_encode_chunk_data_light(s, nullptr, cx, cz, out, cap, out_len);
}

// ------------------------------------------------------- 空段扫描诊断（观测用）
// 只读累计计数器，不影响编码结果；见 chunk_packet.h 注释。
extern "C" void mc_net_chunk_encode_light_scan_stats_get(
    struct mc_chunk_encode_light_scan_stats* out) {
    if (out == nullptr) {
        return;
    }
    out->encodes = g_scan_encodes.load(std::memory_order_relaxed);
    out->scanned_arrays = g_scan_arrays.load(std::memory_order_relaxed);
    out->scanned_bytes = g_scan_bytes.load(std::memory_order_relaxed);
    out->zero_sections = g_scan_zero_sections.load(std::memory_order_relaxed);
    out->zero_sky = g_scan_zero_sky.load(std::memory_order_relaxed);
    out->zero_block = g_scan_zero_block.load(std::memory_order_relaxed);
    out->scan_ns = g_scan_ns.load(std::memory_order_relaxed);
}

extern "C" void mc_net_chunk_encode_light_scan_stats_reset(void) {
    g_scan_encodes.store(0, std::memory_order_relaxed);
    g_scan_arrays.store(0, std::memory_order_relaxed);
    g_scan_bytes.store(0, std::memory_order_relaxed);
    g_scan_zero_sections.store(0, std::memory_order_relaxed);
    g_scan_zero_sky.store(0, std::memory_order_relaxed);
    g_scan_zero_block.store(0, std::memory_order_relaxed);
    g_scan_ns.store(0, std::memory_order_relaxed);
}

// ------------------------------------------------------- 编码分段剖析（诊断）
extern "C" int mc_net_chunk_encode_profile_enabled(void) {
    return encode_profile_enabled() ? 1 : 0;
}

extern "C" void mc_net_chunk_encode_profile_get(
    struct mc_chunk_encode_profile* out) {
    if (out == nullptr) {
        return;
    }
    out->encodes = g_encode_profile.encodes.load(std::memory_order_relaxed);
    out->total_ns = g_encode_profile.total_ns.load(std::memory_order_relaxed);
    out->side_ns = g_encode_profile.side_ns.load(std::memory_order_relaxed);
    out->be_ns = g_encode_profile.be_ns.load(std::memory_order_relaxed);
    out->heightmap_ns =
        g_encode_profile.heightmap_ns.load(std::memory_order_relaxed);
    out->data_ns = g_encode_profile.data_ns.load(std::memory_order_relaxed);
    out->light_scan_ns =
        g_encode_profile.light_scan_ns.load(std::memory_order_relaxed);
    out->write_ns = g_encode_profile.write_ns.load(std::memory_order_relaxed);
}

extern "C" void mc_net_chunk_encode_profile_reset(void) {
    g_encode_profile.encodes.store(0, std::memory_order_relaxed);
    g_encode_profile.total_ns.store(0, std::memory_order_relaxed);
    g_encode_profile.side_ns.store(0, std::memory_order_relaxed);
    g_encode_profile.be_ns.store(0, std::memory_order_relaxed);
    g_encode_profile.heightmap_ns.store(0, std::memory_order_relaxed);
    g_encode_profile.data_ns.store(0, std::memory_order_relaxed);
    g_encode_profile.light_scan_ns.store(0, std::memory_order_relaxed);
    g_encode_profile.write_ns.store(0, std::memory_order_relaxed);
}
