// ============================================================================
//  通用 NBT 树（P11-1）
//  契约：docs/contracts/anvil-write-v1.md §3.1
//
//  读：mc_nbt_parse() 把解压后的 chunk NBT 深拷贝成一棵树（root compound）；
//  写：mc_nbt_serialize() 把树按大端 NBT wire format 写回字节流。
//  全部 12 种 tag 类型完整保留（含 ByteArray/IntArray/LongArray 与
//  Float/Double 原始位模式），未使用/未识别的字段在 parse→serialize 后
//  逐字节不变 —— 这是"外科手术式写回"（只换 block_states，其余原样保留）
//  的前提。
//
//  约定：
//  - NBT 为大端；List 元素类型单一、Compound 子项各自带名字；
//  - mc_nbt_parse 失败返回 nullptr（root 不是 Compound 也算失败）；
//  - mc_nbt_serialize 返回写出的字节数；out 为空 / cap 不足 / 树非法 → 0；
//  - 整棵树由 mc_nbt_free() 一次性释放（子树随父树递归释放）；
//  - mc_nbt_at()/mc_nbt_find() 返回的指针在 append/set/remove 之后可能失效，
//    请即取即用。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// 不透明句柄；内部结构（kind + name + payload + children）定义在 nbt.cpp。
typedef struct mc_nbt_tag mc_nbt_tag;

// NBT tag 类型编号（与 wire format 一致；0 = End）
enum {
    MC_NBT_END        = 0,
    MC_NBT_BYTE       = 1,
    MC_NBT_SHORT      = 2,
    MC_NBT_INT        = 3,
    MC_NBT_LONG       = 4,
    MC_NBT_FLOAT      = 5,
    MC_NBT_DOUBLE     = 6,
    MC_NBT_BYTE_ARRAY = 7,
    MC_NBT_STRING     = 8,
    MC_NBT_LIST       = 9,
    MC_NBT_COMPOUND   = 10,
    MC_NBT_INT_ARRAY  = 11,
    MC_NBT_LONG_ARRAY = 12,
    // 内部扩展（**不是** wire 类型值）：预序列化的 Compound 载荷。
    // 只由 mc_nbt_new_raw_compound 产生，mc_nbt_parse 永远不会产出；
    // 序列化时按 MC_NBT_COMPOUND 写出，故线缆格式逐字节不变。
    MC_NBT_RAW_COMPOUND = 0x40
};

// ------------------------------------------------------------------ 契约 §3.1
// 解析：buf 为解压后的整段 NBT（含 root type/name）。成功返回新树，失败 nullptr。
mc_nbt_tag* mc_nbt_parse(const uint8_t* buf, size_t len);

// 序列化：写入 out（容量 cap），返回写出的字节数；任何失败返回 0。
size_t mc_nbt_serialize(const mc_nbt_tag* root, uint8_t* out, size_t cap);

// 释放整棵树（nullptr 安全）。
void mc_nbt_free(mc_nbt_tag* root);

// 在 Compound 里按名字找直接子项；parent 不是 Compound / 未命中 → nullptr。
mc_nbt_tag* mc_nbt_find(mc_nbt_tag* parent, const char* name);

// 从 Compound 里删除第一个同名直接子项；1=删了，0=未删（不存在/非 Compound）。
int mc_nbt_remove(mc_nbt_tag* parent, const char* name);

// ------------------------------------------------- 写回路径用的辅助 API（只读）
// 序列化所需字节数（不含写缓冲）；非法树返回 0。方便调用方一次性分配缓冲区。
size_t mc_nbt_serialized_size(const mc_nbt_tag* root);

// tag 类型（MC_NBT_*）；t 为空 → MC_NBT_END。
int mc_nbt_type(const mc_nbt_tag* t);

// 节点名（Compound 子项名）；List 元素/根未命名时返回 ""；t 为空 → nullptr。
const char* mc_nbt_name(const mc_nbt_tag* t);

// Compound 子项数 / List 元素数；其它类型（含 null）→ 0。
size_t mc_nbt_count(const mc_nbt_tag* t);

// 第 index 个直接子项（Compound 取子项，List 取元素）；越界/类型不符 → nullptr。
mc_nbt_tag* mc_nbt_at(mc_nbt_tag* parent, size_t index);

// 标量读取：Byte/Short/Int/Long → 符号扩展后的值；其它类型返回 fallback。
int64_t mc_nbt_get_int(const mc_nbt_tag* t, int64_t fallback);
// Float/Double → double；其它类型返回 fallback。
double mc_nbt_get_double(const mc_nbt_tag* t, double fallback);
// String → 内容指针（有效期为树存活期内）；非 String / null → nullptr。
const char* mc_nbt_get_string(const mc_nbt_tag* t);

// ByteArray / IntArray / LongArray 的元素数；其它类型 → 0。
size_t mc_nbt_array_len(const mc_nbt_tag* t);
// 数组第 index 个元素（ByteArray 零扩展到 int64）；越界/类型不符 → fallback。
int64_t mc_nbt_array_at(const mc_nbt_tag* t, size_t index, int64_t fallback);
// ByteArray 原始数据；非 ByteArray → nullptr。out_len 可为 nullptr。
const uint8_t* mc_nbt_byte_array_data(const mc_nbt_tag* t, size_t* out_len);

// --------------------------------------------- 写回路径用的辅助 API（构造/修改）
// 新建节点（返回新树，失败 nullptr）。名字可为 nullptr（匿名）。
// kind 由函数决定；返回值需由调用方 append/set 进父树，否则 mc_nbt_free。
mc_nbt_tag* mc_nbt_new_compound(const char* name);
// elem_type 取 MC_NBT_*；传 MC_NBT_END 表示暂未定，首次 append 时确定。
mc_nbt_tag* mc_nbt_new_list(const char* name, int elem_type);
mc_nbt_tag* mc_nbt_new_int(const char* name, int32_t value);
mc_nbt_tag* mc_nbt_new_string(const char* name, const char* value);
// 拷贝 count 个 int64 作为 LongArray 载荷（data 的 packed long 用）。
mc_nbt_tag* mc_nbt_new_long_array(const char* name, const int64_t* values, size_t count);

// --- 全类型构造（P11-1 起补齐；供 worldsave / playerdata / config_state 写路径委托用）
mc_nbt_tag* mc_nbt_new_byte(const char* name, int8_t value);
mc_nbt_tag* mc_nbt_new_short(const char* name, int16_t value);
mc_nbt_tag* mc_nbt_new_long(const char* name, int64_t value);
mc_nbt_tag* mc_nbt_new_float(const char* name, float value);
mc_nbt_tag* mc_nbt_new_double(const char* name, double value);
// 拷贝 count 个字节作为 ByteArray 载荷。
mc_nbt_tag* mc_nbt_new_byte_array(const char* name, const uint8_t* data, size_t count);
// 拷贝 count 个 int32 作为 IntArray 载荷。
mc_nbt_tag* mc_nbt_new_int_array(const char* name, const int32_t* values, size_t count);
// 按 kind（MC_NBT_BYTE/SHORT/INT/LONG）构造整数节点；值超出该类型范围 → nullptr。
mc_nbt_tag* mc_nbt_new_integer(const char* name, int kind, int64_t value);

// 写已有标量节点的值（保持节点类型）：成功 1；非 Byte/Short/Int/Long 或值越界 → 0
// （节点内容不变）。供"定点改写既有标签"使用（level.dat 的 Time/DayTime 等）。
int mc_nbt_set_int(mc_nbt_tag* t, int64_t value);

// P3-02 写回优化：挂入一棵**已预序列化**的 Compound 子树。
//   payload = 该 Compound 的 wire 载荷（各子项字节拼好后 + 结束字节 0x00），
//             不含 type/name 头（这两项由 mc_nbt_serialize 按 name 自动写）。
// 用途：高熵区块的 block_states 子树逐项构造 NBT 节点极贵（实测 1.17 µs/项）；
//       直接按字节拼装并复用不可变缓存可到 ~0.03 µs/项，线缆字节完全一致。
// 约束：该节点只存在于内存树；mc_nbt_parse 永不产生；不影响 wire 格式；
//       mc_nbt_count/at/find 对它返回 0/nullptr（它是叶子）。
mc_nbt_tag* mc_nbt_new_raw_compound(const char* name, const uint8_t* payload, size_t len);

// 追加子项并接管所有权：成功 1（child 已可视为释放，调用方不要再 free），
// 失败 0（child 仍归调用方，需自行释放）。Compound 按 child 自带名字追加；
// List 要求 child 类型与 elem_type 一致（elem_type==END 时自动确定）。
int mc_nbt_append(mc_nbt_tag* parent, mc_nbt_tag* child);

// 同名替换（不存在则追加），语义与所有权同 mc_nbt_append。
int mc_nbt_set(mc_nbt_tag* parent, mc_nbt_tag* child);

// ---------------------------------------------------------------- 所有权速查
//  - mc_nbt_parse 返回的树归调用方，用 mc_nbt_free 释放；
//  - mc_nbt_new_* 返回的树归调用方；append/set 成功后所有权转移给父树；
//  - 父树释放时自动递归释放全部子项，不要单独 free 子项。

#ifdef __cplusplus
}
#endif

// ============================================================================
//  C++ 辅助（声明在本头、实现在 nbt.cpp）：
//    - NBT 树 -> std::vector 序列化（worldsave/playerdata/config_state 写路径共用）
//    - NBT 载荷压缩/解压（gzip/zlib/none 的唯一权威实现；region chunk、level.dat、
//      player .dat 全部走这里，避免 gzip 头/保留位/CRC 校验在多处再次分叉）
// ============================================================================
#ifdef __cplusplus

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace mc_nbt {
// Caller owns the returned tree until a successful append/set.
mc_nbt_tag* clone(const mc_nbt_tag* source);

// Replace a list entry (taking ownership on success), or erase it if child is
// null. The child must be a separate owned tag, never a pointer into the list.
bool edit_list(mc_nbt_tag* list, std::size_t index, mc_nbt_tag* child) noexcept;

// 序列化整棵树到 out；失败返回 false（out 清空）。
bool serialize_to(const mc_nbt_tag* root, std::vector<std::uint8_t>& out);

// 网络 "any tag"（无名根）序列化：type + payload（**不写**根名的 u16 长度）。
// 用于 CONFIGURATION 的 Registry Data / Update Tags（FriendlyByteBuf.writeNbt /
// NbtIo.writeAnyTag 的线缆格式）。root 必须是 Compound 且名字为空。
bool serialize_unnamed_to(const mc_nbt_tag* root, std::vector<std::uint8_t>& out);

// --- 压缩/解压 ---------------------------------------------------------------
// 语义约定（对齐 RFC 1952 + Java GZIPInputStream）：
//  * FLG 的保留位（bit5-7）**接受并忽略**：RFC 1952 规定写侧置 0，读侧不应因保留位
//    拒绝（为未来扩展保留）；Java GZIPInputStream 也不检查。真实存档由原版 Java
//    写出，读侧构造可能带保留位，拒绝会让真实文件读不出。历史上 worldsave/
//    playerdata 拒绝、leveldat/anvil 接受（已分叉），现统一为接受。
//  * 完整 gzip 解压校验 CRC32 + ISIZE（损坏数据必须拒绝；与 level.dat/playerdata
//    既有口径一致，也是 Java GZIPInputStream 的行为）。
//  * region chunk 的 gzip 分支同样走完整校验（统一口径；zlib 由 miniz 校验 Adler32）。
bool gzip_body_offset(const std::uint8_t* src, std::size_t len, std::size_t& body,
                      std::string& err);
bool inflate_raw(const std::uint8_t* src, std::size_t len,
                 std::vector<std::uint8_t>& out, std::string& err);
bool inflate_zlib(const std::uint8_t* src, std::size_t len,
                  std::vector<std::uint8_t>& out, std::string& err);
bool gzip_decompress(const std::uint8_t* src, std::size_t len,
                     std::vector<std::uint8_t>& out, std::string& err);
// region chunk 载荷：comp 1=gzip 2=zlib 3=none；其它值失败。
bool decompress_payload(const std::uint8_t* src, std::size_t len, std::uint8_t comp,
                        std::vector<std::uint8_t>& out, std::string& err);
bool gzip_compress(const std::vector<std::uint8_t>& in,
                   std::vector<std::uint8_t>& out, std::string& err);
bool zlib_compress(const std::vector<std::uint8_t>& in, std::vector<std::uint8_t>& out,
                   std::string& err);

}  // namespace mc_nbt
#endif
