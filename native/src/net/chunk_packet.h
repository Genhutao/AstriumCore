// ============================================================================
//  native/src/net/chunk_packet.h —— 区块数据包（Chunk Data）编码器
//
//  把 mc_chunk_store 里的一个区块编码成协议 774（Minecraft 1.21.11）
//  的 Chunk Data 包 payload（**不含**包 ID 与包长前缀，由 packet_append 补）。
//
//  协议字段（wire 顺序，1.20.2+ 的 ClientboundLevelChunkWithLight）：
//    1. Chunk X (i32 BE)、Chunk Z (i32 BE)
//    2. Heightmaps（**774 = 1.21.11 起是 map<Heightmap.Types, long[]>，不是 NBT**）：
//       VarInt 条目数 + [ VarInt Types id, VarInt long 数, long 数 × i64 BE ] × N
//       条目固定 **3 组**（sendToClient()==true 的 Usage.CLIENT 类型，Heightmap$Types
//       <clinit> 反汇编确认只有这 3 个是 CLIENT）：
//         WORLD_SURFACE=1 / MOTION_BLOCKING=4 / MOTION_BLOCKING_NO_LEAVES=5；
//       本实现线缆顺序固定 {1,5,4}（= Paper R5 抓包顺序；map 的 entry 顺序语义无关，
//       且 Paper 每次 JVM 启动顺序随机，见下）。
//       每组 37 longs = ceil(256 / (64/9))，9 bit/列、不跨 long 边界（1.16+ 规则）：
//       long 内第 k 个值在 bit k*9（低位移先），long 上**线缆按大端 8 字节写**；
//       末 long 只装索引 252..255 的 4 个值。段长恒 895 字节 = 1 + 3 × (1+1+37×8)。
//       **值是真实列高**：编码时从 store 的 24 段方块逐列计算（谓词见
//       Heightmap$Types 三个 lambda：!isAir / blocksMotion()||fluid / 且非 LeavesBlock）；
//       空列（无满足谓词的方块）= 0。绝不再写死 0。
//       依据：1.21.11 服务端 jar 反汇编 ClientboundLevelChunkPacketData.<clinit>
//       / Heightmap$Types.<clinit> / Heightmap.<init>/update / ByteBufCodecs$29 /
//       FriendlyByteBuf.writeLongArray。Paper 抓包 0x0140A05028140A05（全 5）已逐字节反推。
//    3. Data (ByteArray = VarInt 长度 + 字节)：24 个 section（y=-64..319，自下而上），
//       每 section：
//         Block count (i16 BE)（非空气方块数）
//         Block states (Paletted Container)
//         Biomes (Paletted Container：**真实群系**，从区块 NBT 的 sections[].biomes
//                 解码；bits=0 时 VarInt 单值，多值用 palette+定长 longs；无数据长度)
//    4. Block Entities：VarInt 条目数 + 每条
//         packed xz (u8 = (x&15)<<4 | (z&15)) + y (i16 BE) + type (VarInt
//         BLOCK_ENTITY_TYPE 注册 id) + NBT（网络 any-tag：type 1 字节 + 无名 payload）
//       数据来自区块 NBT 的 block_entities；本区块没有时写 VarInt(0)。
//       （依据 BlockEntityInfo.read/write 与 FriendlyByteBuf.writeNbt →
//         NbtIo.writeAnyTag 反汇编确认。）
//    5. Sky Light Mask / Block Light Mask / Empty Sky Light Mask /
//       Empty Block Light Mask（BitSet = VarInt long 数 + i64[]）
//       掩码位数 = 世界段数 + 2 = 26：bit0 = 世界下方一段，bit1..24 = 24 个 section，
//       bit25 = 世界上方一段（1.18+ 光照数据固定带上下各一段）。
//    6. Sky Light / Block Light 数组（每元素 = VarInt 2048 + 2048 字节，
//       每半字节一个光照值；数组个数 == 对应掩码的置位数）
//
//  Paletted Container（Block states / Biomes 共用，1.21.11/774 格式）：
//    palette 大小 = 1        -> bits=0，VarInt 单一值，**无 long 数组数据**
//    palette 2..16           -> bits=4
//    palette 17..256         -> bits=5..8（取实际最小位宽，>=4）
//    palette > 256           -> bits=15 直接调色板（无 palette，Data 直接存 stateId）
//    Data = **定长** longs（无 VarInt 长度前缀）：客户端按 bits 与 entry 数推出
//           个数后用 readFixedSizeLongArray 读；valuesPerLong = 64/bits，
//           **不跨 long 边界**，尾部补 0；long 数 = ceil(4096 / valuesPerLong)。
//    ⚠ 旧协议（≤1.21.1）是 `VarInt(long 数) + longs`（writeLongArray），774 改成
//    `writeFixedSizeLongArray`（反汇编 PalettedContainer$Data.write /
//    FriendlyByteBuf.writeFixedSizeLongArray 确认）。按旧格式写会让真实客户端
//    `Failed to decode packet 'clientbound/minecraft:level_chunk_with_light'`。
//
//  ⚠ biome id 耦合（与 config_state.cpp / tags_data 必须保持一致，改一侧必须同步另一侧）：
//    - 本文件 Biomes 写**真实群系 palette**（来源 = 区块 NBT sections[].biomes；
//      读不到时回退 plains=40，stderr 一次性告警）。id = `minecraft:worldgen/biome`
//      注册表下标，由 chunk_packet.cpp 用 tags_data 生成表反查（不再写死常量）；
//    - config_state.cpp / tags_data 发 minecraft:worldgen/biome 注册表时按 **vanilla 字典序**
//      排列（0=badlands … **1=bamboo_jungle** … **40=plains** 65=wooded_badlands；
//      与 Paper 1.21.11 抓包一致）。⚠ 早期注释写的 "id 1 = plains" 是**错的**；
//    - 两者不一致时客户端会把区块 biome 解析成别的群系（错误的温度/降水/雾效），
//      而且**不会报协议错误** —— 属于静默错误。
//    若将来再改 biome 线缆顺序，必须同时改这里的 kBiomePlains 回退值与生成器 biome 表。
//
//  光照策略（两级）：
//    · 旧路径（**逐字节冻结**，默认行为）：`mc_net_encode_chunk_data(s, ...)` 保留为
//      `mc_net_encode_chunk_data_light(s, NULL, ...)` 的包装 —— sky light 全 15
//      （26 个 0xFF 数组），block light 全 0（Empty Block Light Mask）。
//      空区块 / 未接线路径 / `mc_light_has_data()==0` 的输出字节与接线前完全一致。
//    · 新路径（逐区块真实光照）：`mc_net_encode_chunk_data_light(s, lc, ...)`，lc 来自
//      native/src/world/light.h；按 light 引擎的 26 位段掩码写 4 个 BitSet
//      （sky/block/empty-sky/empty-block）+ 按 bit 升序的数组（每元素 VarInt(2048) +
//      2048 字节 4bit，低半字节 = 偶数格，与 light.h / anvil / 协议一致）。
//      **空段压缩（Empty Mask，vanilla 同款）**：引擎掩码置位的段若 2048 字节**真全 0**
//      （逐字节 memcmp 静态零页），就移入 Empty Sky/Block Light Mask 且**不发数组**
//      （省 2050 字节/段）；非全 0 段留在数据掩码照常发数组。缺失区段不进入任何掩码。
//      数据掩码与 Empty 掩码互斥，其并集只包含光照引擎提供的区段。
//      掩码置位但 `mc_light_sky/block(lc, i)` 返回 NULL → 明确返回
//      MC_CHUNK_ENCODE_ERR_INTERNAL（绝不写全 0 假造"该段是黑的"）。
//
//  安全约定：
//    - 所有写入都做 cap 边界检查，缓冲不足返回负值且**不越界写**；
//    - 位宽/移位量都 < 64，无 UB；stateId 超出 15-bit 直接调色板范围返回 -4
//      （绝不截断成别的方块，避免"假造数据"）。
//
//  错误码（负值）：
//    -1 参数非法（out_len 为空）
//    -2 该区块未装载（仅当 store != NULL；不凭空造全 air 区块）
//    -3 输出缓冲不足：*out_len 写**所需字节数**，调用方按此重试即可
//    -4 store 内 stateId > 32767（协议 774 直接调色板放不下）
//    -5 内部错误（理论上不可达）
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

// 单区块 payload 的最坏情况上界：Block states 15-bit 直存 24×~8197 字节 +
// Heightmaps 895 + 光照段 4 个 BitSet + **sky/block 各 26 个 2048 字节数组**
// （真实光照路径最坏两套全满 = 26×2050×2 = 106600 字节）。
//   8 + 895 + 3 + 196800 + 1 + (9+9+1+1) + 2 + 106600 = 304329
// 393216 覆盖最坏情况并留余量；262144 已经不够（新光照路径最坏 > 304 KB）。
// 空段压缩只会把段从数据掩码移到 Empty 掩码（数组变少、BitSet 每个最多 9B），
// 不会超过该上界。按此分配 out 即可保证不会因为尺寸收到 MC_CHUNK_ENCODE_ERR_BUFFER。
#define MC_NET_CHUNK_DATA_MAX_BYTES ((size_t)393216)

#define MC_CHUNK_ENCODE_OK 0
#define MC_CHUNK_ENCODE_ERR_ARG (-1)
#define MC_CHUNK_ENCODE_ERR_NOT_LOADED (-2)
#define MC_CHUNK_ENCODE_ERR_BUFFER (-3)
#define MC_CHUNK_ENCODE_ERR_STATE (-4)
#define MC_CHUNK_ENCODE_ERR_INTERNAL (-5)

#ifdef __cplusplus
extern "C" {
#endif

// light.h 的不透明类型（只在前向声明里出现；chunk_packet.cpp 才 include light.h，
// 这样本头文件仍可在不依赖世界层的翻译单元里使用）。
struct mc_light_chunk;

// 把一个区块编码成 Chunk Data 包 payload。
//   s != NULL：编码 store 里该已装载区块的真实方块数据（未装载返回 -2）；
//   s == NULL：编码"全 air 区块"（未装载区块的正确线缆形态）—— 与真实区块
//              共用同一编码器，play_state 的空区块也走这里（唯一实现）。
// 成功返回 0，*out_len 写写出字节数；失败返回负值（见上面的错误码）。
// out 可为 NULL（只查询所需大小）：此时返回 -3 且 *out_len = 所需字节数。
//
// **旧路径光照段逐字节兼容**：本函数等价于 mc_net_encode_chunk_data_light(s, NULL, ...)，
// 光照段字节与接线光照引擎之前完全一致（sky 26×0xFF + block 空掩码）。
// （Heightmaps/biomes/blockEntities 自 R2 修复起是**真实数据**，不再与修复前逐字节相同。）
int mc_net_encode_chunk_data(struct mc_chunk_store* s, int cx, int cz,
                             uint8_t* out, size_t cap, size_t* out_len);

// B2：维度版编码（0=overworld 24 段；1=nether / 2=end 16 段 y0..255，仅下界无天空光）。
// s == NULL 编码该维度的"全 air 区块"；s != NULL 编码 store 内已装载区块（维度由
// 显式 dimension 参数给定，须与 store 维度一致）。成功返回 0。
int mc_net_encode_chunk_data_dim(struct mc_chunk_store* s, int cx, int cz,
                                 int dimension, uint8_t* out, size_t cap,
                                 size_t* out_len);

// 带光照的 Chunk Data 编码：light == NULL 或 mc_light_has_data(light)==0 时
// **完全走旧路径**（字节不变）；否则按 light 的段掩码写真实 sky/block 光照数组。
//   light 由 native/src/world/light.h 提供（mc_light_load_region / mc_light_compute），
//   调用方负责生命周期；本函数只读，不修改 light。
// 额外错误：mask 置位但 mc_light_sky/block 返回 NULL -> MC_CHUNK_ENCODE_ERR_INTERNAL
// （绝不把"无数据"伪造成全 0 光照）。
int mc_net_encode_chunk_data_light(struct mc_chunk_store* s,
                                   struct mc_light_chunk* light,
                                   int cx, int cz, uint8_t* out, size_t cap,
                                   size_t* out_len);

// ClientboundLightUpdatePacket (774, 0x2F) payload. Coordinates use signed VarInts.
// Only sections in sky_sections/block_sections are included. Included zero arrays
// go into the corresponding Empty mask; omitted sections leave client data intact.
// Every selected section must have data. Buffer contract matches the chunk encoder.
#define MC_NET_LIGHT_UPDATE_MAX_BYTES ((size_t)106648)
int mc_net_encode_light_update(struct mc_light_chunk* light, int cx, int cz,
                               uint32_t sky_sections, uint32_t block_sections,
                               uint8_t* out, size_t cap, size_t* out_len);

// ---------------------------------------------------------------- 空段扫描诊断
// 真实光照路径每条区块都会把引擎掩码置位的段逐段做 2048 字节"真全 0"检查
// （Empty Mask 优化），这里暴露累计统计（原子累加，只读观测，不影响编码字节）：
//   encodes        执行了空段扫描的编码次数（即真实光照路径成功编码次数）
//   scanned_arrays 累计扫描的光照段个数（26×2 上界）
//   scanned_bytes  累计扫描字节数（= scanned_arrays × 2048）
//   zero_sections  累计判定为全 0（移入 Empty 掩码）的段数
//   zero_sky / zero_block  上述细分
//   scan_ns        累计扫描耗时（steady_clock，仅覆盖扫描循环，诊断用）
typedef struct mc_chunk_encode_light_scan_stats {
    uint64_t encodes;
    uint64_t scanned_arrays;
    uint64_t scanned_bytes;
    uint64_t zero_sections;
    uint64_t zero_sky;
    uint64_t zero_block;
    uint64_t scan_ns;
} mc_chunk_encode_light_scan_stats;

// out 为 NULL 时忽略；未做任何扫描时各字段为 0。
void mc_net_chunk_encode_light_scan_stats_get(struct mc_chunk_encode_light_scan_stats* out);
void mc_net_chunk_encode_light_scan_stats_reset(void);

// ---------------------------------------------------------------- 编码分段剖析（诊断）
// 环境变量 MCCHAJIAN_CHUNK_ENCODE_PROFILE=1 打开；关闭时热路径只多一次已初始化的
// bool 判断（可忽略）。各分段耗时用 steady_clock 累计，仅观测、不改变任何编码字节。
//   side_ns      区块侧数据取用（biomes / block_entities 缓存查找）
//   be_ns        方块实体线缆段构造（VarInt 数 + 每条 packed xz/i16 y/VarInt/NBT）
//   heightmap_ns 3 类 heightmaps 计算（本项是性能回归的怀疑热点）
//   data_ns      Data 段 24 个 section 的 palette/biome 编码
//   light_scan_ns 空段扫描（Empty Mask 优化；与既有 scan stats 同口径）
//   write_ns     payload 写出（Chunk X/Z、heightmaps、Data、BE、光照数组）
typedef struct mc_chunk_encode_profile {
    uint64_t encodes;     // 成功编码次数（= 各段计时的样本数）
    uint64_t total_ns;    // 成功编码总耗时（从入口到写出完成）
    uint64_t side_ns;
    uint64_t be_ns;
    uint64_t heightmap_ns;
    uint64_t data_ns;
    uint64_t light_scan_ns;
    uint64_t write_ns;
} mc_chunk_encode_profile;

// 1 = 当前进程已启用分段剖析（环境变量打开）；0 = 关闭（计数器全 0）。
int mc_net_chunk_encode_profile_enabled(void);
// out 为 NULL 时忽略。未启用 / 未编码时各字段为 0。
void mc_net_chunk_encode_profile_get(struct mc_chunk_encode_profile* out);
void mc_net_chunk_encode_profile_reset(void);

#ifdef __cplusplus
}
#endif

#ifdef __cplusplus
// BLOCK_ENTITY_TYPE 注册表线缆 id（BuiltInRegistries.BLOCK_ENTITY_TYPE 注册顺序，
// 0..48；未知/空指针返回 0xFFFFFFFF 表示"不在表内"）。
//
// 权威来源 = paper-1.21.11.jar 反汇编 BlockEntityType.<clinit> 的 register 顺序
// （表在 chunk_packet.cpp 的 kBlockEntityTypeNames，49 项 static_assert 锁死）。
// 本函数导出给 **0x06 tile_entity_data** 复用同一张表：该包的 action 字段就是
// BlockEntityType 的 VarInt 注册 id，绝不能在第二个地方再硬编码一份 id。
uint32_t mc_block_entity_type_wire_id(const char* id) noexcept;

// Immutable 65,536-entry registry table used by live heightmaps and snapshots.
// Bits 1 = non-air, 2 = motion or fluid, 4 = leaves, 8 = motion only.
const uint8_t* mc_chunk_height_flags() noexcept;

// Light update for 0..255 dimensions. Bit 0 is the lower border, bit 1
// is Y=0..15, bit 16 is Y=240..255 and bit 17 is the upper border.
int mc_net_encode_side_light_update(struct mc_light_chunk* light, int cx, int cz,
                                    uint32_t sky, uint32_t block, uint8_t* out,
                                    size_t cap, size_t* out_len);
#endif
