// ============================================================================
//  native/src/net/tags_data.h —— 网络注册表 id 空间 + Update Tags(0x0D) 预序列化帧
//
//  **本文件由生成器自动生成，禁止手工修改。**
//  生成器：tools/codegen/gen-tags/gen_tags.py
//  输入  ：tools/codegen/gen-tags/data/registries_774.json（注册表 id 空间权威表）
//          build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar（原版 core datapack 的 602 个 tag JSON）
//  重新生成：
//    python tools/codegen/gen-tags/gen_tags.py
//
//  为什么要预序列化
//  ----------------
//  Update Tags 是配置期一次性包：14 个注册表 / 602 个 tag /
//  7264 个 entry id，body 29649 字节（完整帧 29653 字节）。
//  生成期就把「VarInt 包长 + VarInt 包 ID 0x0D + VarInt/Identifier 编码的 tag 表」
//  全部展开成字节块，运行期 append_config_update_tags() 只做一次 memcpy，没有
//  VarInt/字符串/tag 遍历开销 —— 理论下限就是这段字节的 memcpy 时间。
//
//  线缆格式（反汇编 net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket，
//  配置期 ID 0x0D；来源 `_testserver/versions/1.21.11/paper-1.21.11.jar`）：
//    VarInt 注册表数
//      每个：Identifier 注册表 key + VarInt tag 数
//        每个 tag：Identifier tag 名 + VarInt entry 数 + VarInt[] entry id
//  entry id 是 **该注册表线缆 id 空间的下标**（Registry.getId），不是 Holder/Identifier。
//
//  包里有两类注册表（1.21.11 的 RegistrySynchronization.networkSafeRegistries =
//  STATIC 层 registries + 动态（networked）注册表；空 payload 的注册表不发）：
//    1) 动态注册表：由 S→C Registry Data 下发，entry id = 我方发送的 entry 顺序；
//       本项目 core 路径 8 个带 tag（biome/damage_type/banner_pattern/enchantment/
//       instrument/dialog/timeline/painting_variant），minimal 路径 2 个（biome/damage_type）。
//    2) 静态注册表：客户端内置（不走 Registry Data），entry id = vanilla 内置注册表 id。
//       本项目覆盖 6 个带 tag 的静态注册表：
//       block / item / entity_type / fluid / game_event / point_of_interest_type。
//       **必须发**：客户端解析 enchantment 等动态注册表数据时会用 TagKey 查 item/block/
//       entity_type 的 tag，缺了会报 `Missing tag: 'minecraft:enchantable/...' in 'minecraft:item'`。
//
//  注册表 id 空间
//  --------------
//  动态注册表的 id 由 Registry Data 的发送顺序决定。为了让「Registry Data 的 entry id」
//  与「Update Tags 的 entry id」永远一致，两张表由同一次生成、同一个 JSON 权威表产出
//  （tools/codegen/gen-tags/data/registries_774.json）：
//    core    动态注册表 id 空间：23 个注册表 / 371 个 entry（客户端声明 minecraft:core 时发 Registry Data）
//    minimal 动态注册表 id 空间：3 个注册表 / 69 个 entry（客户端无 core 包时的最小 NBT 集）
//  静态注册表 id 空间来自 vanilla 1.21.11 真实数据（生成期校验 0 缺失）：
//    block / item：reference/mcdata/blocks.json、items.json（与真实服务端 BuiltInRegistries 逐条一致）
//    entity_type / fluid / game_event / point_of_interest_type：
//      data/static_registries_774.json（data/DumpStaticRegistries.java 在真实服务端 Bootstrap 导出）
//  Update Tags 覆盖（含 static）：
//    core    ：14 个注册表（8 dynamic + 6 static）/ 602 tag / 7264 entry id
//    minimal ：8 个注册表（2 dynamic + 6 static）/ 559 tag / 6651 entry id
//  注意：biome 的线缆顺序 = vanilla 字典序（badlands … wooded_badlands，plains = 40），
//  与 native/src/net/chunk_packet.cpp 的 kBiomePlains = 40 严格一致（改一侧必须同步另一侧）。
//
//  不伪造
//  ------
//  生成期统计（见 TagsGeneratedStats）：
//    core    ：required 缺失 0 次 / optional 缺失 0 次 / 未定义嵌套 tag 0 次
//    minimal ：required 缺失 152 次 / optional 缺失 0 次 / 未定义嵌套 tag 0 次
//  （minimal 的缺失只来自 damage_type 的 1 个 entry id 空间，预期且安全）
//  缺失项一律 **跳过**，不编造 id。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>

namespace mc::net {

// 最小注册表集里每个 entry 需要写哪种最小 NBT（字段见 config_state.cpp 的
// write_dimension_type_nbt / write_biome_nbt / write_damage_type_nbt）。
enum class GeneratedNbtKind : std::uint8_t {
    none = 0,  // core 路径：Registry Data 只发 Identifier（Has Data=0，客户端 core pack 补数据）
    dimension_overworld = 1,
    dimension_nether = 2,
    dimension_end = 3,
    biome_the_void = 4,
    biome_plains = 5,
    biome_the_nether = 6,
    biome_the_end = 7,
    damage_type_generic = 8,
    biome = 9,        // 通用群系最小 NBT（minimal 65 群系表里除精确变体外的其余 62 个）
};

// 一个网络注册表的 id 空间（entries 的顺序 == Registry Data 线缆顺序 == tag id 下标）。
struct GeneratedRegistry {
    const char* key;                       // 注册表 key（Identifier）
    const char* const* entries;            // entry identifier（线缆顺序）
    std::size_t entry_count;
    const GeneratedNbtKind* nbt_kinds;     // nullptr = ID-only（core 路径）
};

// 生成期统计（运行期日志 / 自测用）。
struct TagsGeneratedStats {
    std::size_t registry_count;   // Update Tags 里的注册表总数（dynamic + static）
    std::size_t tag_count;
    std::size_t entry_ref_count;
    std::size_t body_bytes;       // 不含包长/包 ID
    std::size_t frame_bytes;      // 含 VarInt 包长 + VarInt 包 ID 的完整帧
    std::size_t skip_required;    // 引用了目标 id 空间不存在的 required entry 的次数（跳过）
    std::size_t skip_optional;    // 同上，但 required=false
    std::size_t skip_missing_nested;  // 引用了未定义嵌套 tag 的次数（跳过）
};

// ---- core 路径（客户端声明 minecraft:core:1.21.11）----
std::size_t tags_generated_core_registry_count() noexcept;
const GeneratedRegistry* tags_generated_core_registries() noexcept;
std::size_t tags_generated_core_registry_entry_count() noexcept;
const TagsGeneratedStats& tags_generated_core_stats() noexcept;

// ---- minimal 路径（客户端无 core 包，最小 NBT 注册表集）----
std::size_t tags_generated_minimal_registry_count() noexcept;
const GeneratedRegistry* tags_generated_minimal_registries() noexcept;
std::size_t tags_generated_minimal_registry_entry_count() noexcept;
const TagsGeneratedStats& tags_generated_minimal_stats() noexcept;

// 完整 Update Tags 包帧（VarInt 包长 + VarInt 包 ID 0x0D + body）。
// 返回值指向只读静态字节块；size 写完整帧字节数。运行期一次 append 即可发出。
const std::uint8_t* tags_generated_update_tags_frame(bool client_has_core,
                                                     std::size_t& size) noexcept;

}  // namespace mc::net
