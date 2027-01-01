// ============================================================================
//  native/src/net/config_state.h —— CONFIGURATION 状态（协议 774 = MC 1.21.11）
//
//  1.20.2+ 的连接流程（服务端视角）：
//    LOGIN   : S→C Login Success(0x02)  →  C→S Login Acknowledged(0x03)
//    CONFIG  : S→C Update Enabled Features(0x0C)
//              S→C Select Known Packs(0x0E)          ← 服务端声明自己有哪些内置包
//              C→S Select Known Packs(0x07)          ← 客户端回交集
//              S→C Registry Data(0x07) × N           ← 客户端没有的 entry 才带 NBT
//              S→C Update Tags(0x0D)                 ← tag id → 注册表 id 绑定（**必须**！）
//              S→C Finish Configuration(0x03)
//              C→S Finish Configuration(0x03)
//    PLAY    : S→C Join Game / ...（N3 负责）
//
//  **为什么 Update Tags 必须发**：真实 1.21.11 客户端在 Finish Configuration 时会
//  校验「注册表 entry 数据里引用的 TagKey 是否都已绑定」。缺 Update Tags 时直接抛
//    IllegalStateException: Failed to load registries due to errors
//      >> Unbound tags in registry minecraft:enchantment: [exclusive_set/...]
//      >> Unbound tags in registry minecraft:timeline: [in_end, ...]
//  纯格式解码的测试客户端发现不了（它不做 tag 绑定完整性校验），必须真实客户端验证。
//
//  Update Tags 线缆格式（反汇编 ClientboundUpdateTagsPacket，Mojang 映射，见
//  tags_data.h 文件头）：
//    VarInt 注册表数 → 每个：Identifier 注册表 key + VarInt tag 数 →
//    每个 tag：Identifier tag 名 + VarInt entry 数 + VarInt[] entry id
//  entry id 是**该注册表线缆 id 空间**的下标（= Registry Data 的 entry 发送顺序），
//  所以 Registry Data 表与 Update Tags 的 id 空间必须同源 —— 本项目两者都由
//  tools/codegen/gen-tags 从同一份 JSON 生成（native/src/net/tags_data.{h,cpp}）。
//
//  包 ID 来源（不是猜的）：`_testserver/versions/1.21.11/paper-1.21.11.jar`
//  是 Mojang 映射的原版服务端，反汇编
//    net.minecraft.network.protocol.configuration.ConfigurationProtocols.<clinit>
//  的 ProtocolInfoBuilder.addPacket() 注册顺序即 ID：
//    clientbound: CookieRequest 0x00 / CustomPayload 0x01 / Disconnect 0x02 /
//                 FinishConfiguration 0x03 / KeepAlive 0x04 / Ping 0x05 /
//                 ResetChat 0x06 / RegistryData 0x07 / ResourcePackPop 0x08 /
//                 ResourcePackPush 0x09 / StoreCookie 0x0A / Transfer 0x0B /
//                 UpdateEnabledFeatures 0x0C / UpdateTags 0x0D /
//                 SelectKnownPacks 0x0E / CustomReportDetails 0x0F /
//                 ServerLinks 0x10 / ClearDialog 0x11 / ShowDialog 0x12 /
//                 CodeOfConduct 0x13
//    serverbound: ClientInformation 0x00 / CookieResponse 0x01 / CustomPayload 0x02 /
//                 FinishConfiguration 0x03 / KeepAlive 0x04 / Pong 0x05 /
//                 ResourcePack 0x06 / SelectKnownPacks 0x07 /
//                 CustomClickAction 0x08 / AcceptCodeOfConduct 0x09
//
//  Registry Data 线缆格式（同样来自反汇编 ClientboundRegistryDataPacket /
//  RegistrySynchronization$PackedRegistryEntry / ByteBufCodecs.TAG）：
//    Registry ID  : Identifier（VarInt 字节长 + UTF-8）
//    Entry Count  : VarInt
//    每项         : Entry ID(Identifier)
//                   Has Data : Bool(1 字节)
//                   Data     : 仅当 Has Data 时，NBT "any tag" 无名根格式
//                              （1 字节 tag id + payload；Compound 直接接
//                               子项直到 TAG_End，**没有**根名字）
//
//  Registry Data 的两种发法（与 vanilla SynchronizeRegistriesTask 一致）：
//    A. 客户端在 C→S Select Known Packs 里声明拥有 minecraft:core:<版本>
//       → entry 的 Has Data=0，客户端用内置 core pack 的数据补齐（线上最小，
//         也是原版客户端连接原版服务端时的实际形态）。
//    B. 客户端未选择完全匹配的 core pack
//       → 仍发送同样的注册表与 entry 顺序。每项的 Has Data=1，NBT 由 Mojang
//         1.21.11 的网络 codec 从官方内置 datapack 离线生成。两条路径共用同一 Update Tags 帧。
//
//  本文件不依赖 acceptor；纯编码 + 解析，便于独立工程单测。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "buffer.h"
#include "packet.h"

namespace mc::net {

// ---------------------------------------------------------------------------
//  LOGIN 状态用到的包 ID（1.21.11 = 774）
// ---------------------------------------------------------------------------
inline constexpr std::int32_t kPacketIdLoginAcknowledged = 0x03;  // C→S

// ---------------------------------------------------------------------------
//  CONFIGURATION 状态包 ID（774，权威来源见文件头）
// ---------------------------------------------------------------------------
// S→C
inline constexpr std::int32_t kConfigClientboundFinishConfiguration = 0x03;
inline constexpr std::int32_t kConfigClientboundRegistryData = 0x07;
inline constexpr std::int32_t kConfigClientboundUpdateEnabledFeatures = 0x0C;
inline constexpr std::int32_t kConfigClientboundUpdateTags = 0x0D;
inline constexpr std::int32_t kConfigClientboundSelectKnownPacks = 0x0E;
// C→S
inline constexpr std::int32_t kConfigServerboundClientInformation = 0x00;
inline constexpr std::int32_t kConfigServerboundCookieResponse = 0x01;
inline constexpr std::int32_t kConfigServerboundCustomPayload = 0x02;
inline constexpr std::int32_t kConfigServerboundFinishConfiguration = 0x03;
inline constexpr std::int32_t kConfigServerboundKeepAlive = 0x04;
inline constexpr std::int32_t kConfigServerboundPong = 0x05;
inline constexpr std::int32_t kConfigServerboundResourcePack = 0x06;
inline constexpr std::int32_t kConfigServerboundSelectKnownPacks = 0x07;
inline constexpr std::int32_t kConfigServerboundCustomClickAction = 0x08;
inline constexpr std::int32_t kConfigServerboundAcceptCodeOfConduct = 0x09;

// 服务端内置（Known Packs 机制里声明的）数据包版本：minecraft:core:1.21.11
inline constexpr const char* kConfigCorePackNamespace = "minecraft";
inline constexpr const char* kConfigCorePackId = "core";
inline constexpr const char* kConfigCorePackVersion = "1.21.11";

// 注册表数据线缆格式上限（防御恶意输入）：registry 数 / 单 registry entry 数 /
// 单个 Identifier 的字节上限。真实 vanilla 1.21.11 共 23 个 registry、最多 65 entry，
// 这里留足余量但拒绝明显异常的值。
inline constexpr std::size_t kMaxConfigRegistries = 128;
inline constexpr std::size_t kMaxConfigRegistryEntries = 4096;
inline constexpr std::size_t kMaxConfigIdentifierBytes = 256;
inline constexpr std::size_t kMaxConfigKnownPacks = 64;

// 客户端在 C→S Select Known Packs(0x07) 里声明拥有的一个内置包。
struct KnownPackInfo {
    std::string name_space;
    std::string id;
    std::string version;
};

// 解析 C→S Select Known Packs(0x07) payload：
//   Count(VarInt) + [Namespace(String) + Id(String) + Version(String)] × Count
// 成功返回 true（out 覆盖写入）；失败填 err，不抛异常。
// 恶意输入防护：Count ≤ kMaxConfigKnownPacks、字符串 ≤ kMaxConfigIdentifierBytes、
// 必须精确消费完 payload。
bool config_known_packs_parse(const PacketView& packet, std::vector<KnownPackInfo>& out,
                              std::string& err);

// 客户端声明拥有 minecraft:core:1.21.11 吗？（决定 Registry Data 用 ID 还是带 NBT）
bool config_known_packs_has_core(const std::vector<KnownPackInfo>& packs) noexcept;

// 追加 S→C Update Enabled Features(0x0C)：Set<Identifier> = VarInt 1 + "minecraft:vanilla"。
void append_config_feature_flags(WriteBuffer& out);

// 追加 S→C Select Known Packs(0x0E)：服务端内置包列表（1 个 core 包）。
void append_config_select_known_packs(WriteBuffer& out);

// 追加 S→C Registry Data(0x07)（按 vanilla 1.21.11 的顺序与 entry 顺序）：
//   client_has_core == true  → 23 个 registry 全部 entry 只发 ID（Has Data=0）
//   client_has_core == false → 相同注册表和 entry，全部带完整 Mojang NBT（Has Data=1）
// 注册表/entry 表来自 tags_data 生成物（与 Update Tags 的 id 空间同源）。
void append_config_registry_data(WriteBuffer& out, bool client_has_core);

// 追加 S→C Update Tags(0x0D)（Registry Data 之后、Finish Configuration 之前必须发）：
// 两条路径的 entry id 空间一致，因此共用完整帧（8 个动态注册表 + 6 个静态注册表）。
// 帧在构建期已完整序列化（连 VarInt 包长 + 包 ID 一起），运行期只有一次 memcpy；
// 具体注册表/tag/entry id 数量与字节数见 tags_data.h 或 config_update_tags_stats。
void append_config_update_tags(WriteBuffer& out, bool client_has_core);

// Pin a single runtime snapshot for both packet types during login.
void append_config_registries_and_tags(WriteBuffer& out, bool client_has_core);

// Update Tags 生成期统计（日志/自测用；缺失 entry 是「跳过并统计」而不是伪造）。
struct ConfigUpdateTagsStats {
    std::size_t registry_count = 0;
    std::size_t tag_count = 0;
    std::size_t entry_ref_count = 0;
    std::size_t body_bytes = 0;   // 不含包长/包 ID
    std::size_t frame_bytes = 0;  // 含 VarInt 包长 + VarInt 包 ID 的完整帧
    std::size_t skipped_required = 0;        // 引用了目标 id 空间不存在的 required entry
    std::size_t skipped_optional = 0;        // 同上，required=false
    std::size_t skipped_missing_nested = 0;  // 引用了未定义嵌套 tag
};
ConfigUpdateTagsStats config_update_tags_stats(bool client_has_core) noexcept;

// 运行时 Update Tags 统计（第 32 轮：模组命名空间标签合并）。
struct TagsRuntimeStats {
    bool built = false;
    std::size_t mod_registries = 0;   // 有模组标签的注册表数
    std::size_t mod_tags = 0;         // 合并的模组标签数
    std::size_t skipped_entries = 0;  // 名称无法解析的条目（如静态注册表里的模组条目）
    std::size_t skipped_tags = 0;     // 未找到嵌套 tag / 不支持的注册表
    std::size_t frame_bytes = 0;
};
// 构建/追加含模组标签的 Update Tags 帧；无模组标签返回 false（调用方用原版帧）。
bool tags_runtime_append_update_tags(WriteBuffer& out, bool client_has_core);
TagsRuntimeStats tags_runtime_stats() noexcept;

// 追加 S→C Finish Configuration(0x03)（无字段）。
void append_config_finish(WriteBuffer& out);

// 统计（日志/自测）：两条路径均发送 23 个注册表 / 371 个 entry。
std::size_t config_registry_count(bool client_has_core = true) noexcept;
std::size_t config_registry_entry_count(bool client_has_core = true) noexcept;

// 单个 registry 的名字与 entry 列表（只读，自测/日志用；顺序即线缆顺序）。
struct ConfigRegistryView {
    const char* const* entries = nullptr;
    std::size_t entry_count = 0;
};
std::size_t config_known_pack_registry_count() noexcept;
const char* config_known_pack_registry_name(std::size_t registry_index) noexcept;
ConfigRegistryView config_known_pack_registry_entries(std::size_t registry_index) noexcept;

}  // namespace mc::net
