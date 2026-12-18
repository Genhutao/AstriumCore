// ============================================================================
//  native/src/net/config_state.cpp —— CONFIGURATION 状态编码/解析（协议 774）
//
//  编码依据来自 Mojang 1.21.11 反汇编：
//    - ConfigurationProtocols.<clinit>              → 包 ID（注册顺序）
//    - ClientboundRegistryDataPacket.<clinit>        → Registry ID + List<PackedRegistryEntry>
//    - RegistrySynchronization$PackedRegistryEntry   → Identifier + Optional<Tag>
//    - ByteBufCodecs.TAG + FriendlyByteBuf.writeNbt
//                                                    → NBT "any tag" 无名根（tag id
//                                                      + payload，compound 无根名）
//    - ClientboundUpdateEnabledFeaturesPacket        → Set<Identifier>（VarInt 数量）
//    - ClientboundSelectKnownPacks                   → List<KnownPack>（3 × String）
//
//  ID-only 注册表顺序和标签数据与 Mojang 1.21.11 逐项核对。
//
//  两种 Registry Data 形态（见 config_state.h 文件头）：
//    A. client_has_core：entry 只发 ID（Has Data=0），数据由客户端的
//       minecraft:core:1.21.11 内置包补齐 —— 与 vanilla↔vanilla 完全一致；
//       注册表/entry 列表与顺序取自真实服务端抓包（23 个 registry / 371 entry）。
//    B. 无 core：相同的 23 个 registry / 371 entry，使用 Mojang 网络 codec 的完整 NBT。
// ============================================================================
#include "config_state.h"

#include "tags_data.h"

#include <string>
#include <utility>

namespace mc::net {
extern "C" {
std::uint32_t mc_reg_runtime_registry_count(const char* registry_id);
const char*   mc_reg_runtime_registry_entry(const char* registry_id, std::uint32_t index);
std::uint32_t mc_reg_runtime_extra_registry_count(void);
const char*   mc_reg_runtime_extra_registry_key(std::uint32_t index);
}

namespace {

#include "registry_774_data.inc"

// ---------------------------------------------------------------------------
//  Registry Data 帧写入辅助
// ---------------------------------------------------------------------------
void append_registry_data_frame(WriteBuffer& out, const char* registry_id,
                                const WriteBuffer& payload) {
    WriteBuffer body;
    body.append_string(registry_id);
    body.append(payload.data(), payload.size());
    packet_append(out, kConfigClientboundRegistryData, body.data(), body.size());
}

// 单个 registry 的 payload：Entry Count + [Entry ID + Has Data(=0)]（core 路径）
//
// 运行时条目（模组在 Java 注册表里登记的动态内容）必须在**同一帧内**追加：每个注册表在
// config 阶段只发一帧，同注册表发第二帧会让客户端覆盖前一帧。原版条目排在前，保持线缆
// 顺序不变（chunk_packet.cpp 的 kBiomePlains 等依赖这个顺序）；运行时条目排在后面。
void append_entries_without_data(WriteBuffer& payload, const GeneratedRegistry& registry) {
    const std::uint32_t runtime_count = mc_reg_runtime_registry_count(registry.key);
    payload.append_varint(static_cast<std::int32_t>(registry.entry_count + runtime_count));
    for (std::size_t i = 0; i < registry.entry_count; ++i) {
        payload.append_string(registry.entries[i]);
        payload.append_u8(0);  // Has Data = false：客户端用 core pack 的数据补齐
    }
    for (std::uint32_t i = 0; i < runtime_count; ++i) {
        const char* entry = mc_reg_runtime_registry_entry(registry.key, i);
        if (entry == nullptr) {
            continue;  // 并发 reset 等异常：跳过而不是写空 id（空 id 会让客户端解析失败）
        }
        payload.append_string(entry);
        payload.append_u8(0);
    }
}

// ---------------------------------------------------------------------------
//  A. 已知包路径：23 个 registry 的 Registry Data（ID-only）
//
//  注册表/entry 表来自生成器产物 native/src/net/tags_data.{h,cpp}：
//    tools/codegen/gen-tags/data/registries_774.json（权威 id 空间）
//      -> gen_tags.py（同时解析客户端 jar 的原版 tag）
//      -> tags_data.cpp（Registry Data 的 entry 顺序 + Update Tags 预序列化帧）
//  Registry Data 的 entry 顺序与 Update Tags 的 entry id **同源生成**，不可能失配。
//  biome 的线缆顺序 = vanilla 字典序（plains = 40），与 chunk_packet.cpp 的
//  kBiomePlains 一致（改一侧必须同步另一侧）。
// ---------------------------------------------------------------------------
void append_known_pack_registry_data(WriteBuffer& out) {
    const GeneratedRegistry* registries = tags_generated_core_registries();
    const std::size_t registry_count = tags_generated_core_registry_count();
    for (std::size_t i = 0; i < registry_count; ++i) {
        WriteBuffer payload;
        append_entries_without_data(payload, registries[i]);
        append_registry_data_frame(out, registries[i].key, payload);
    }
    // 第 32 轮：模组自定义同步动态注册表（不在 23 个原版注册表内，如 fish 变体）追加帧。
    // 每个注册表一帧、entry 只发 ID（core 路径；真实模组客户端已通过模组声明该注册表）。
    const std::uint32_t extra = mc_reg_runtime_extra_registry_count();
    for (std::uint32_t i = 0; i < extra; ++i) {
        const char* key = mc_reg_runtime_extra_registry_key(i);
        if (key == nullptr) {
            continue;
        }
        const std::uint32_t count = mc_reg_runtime_registry_count(key);
        WriteBuffer payload;
        payload.append_varint(static_cast<std::int32_t>(count));
        for (std::uint32_t j = 0; j < count; ++j) {
            const char* entry = mc_reg_runtime_registry_entry(key, j);
            if (entry == nullptr) {
                continue;
            }
            payload.append_string(entry);
            payload.append_u8(0);  // Has Data = false（ID-only）
        }
        append_registry_data_frame(out, key, payload);
    }
}

}  // namespace

// ---------------------------------------------------------------------------
//  公开接口
// ---------------------------------------------------------------------------
bool config_known_packs_parse(const PacketView& packet, std::vector<KnownPackInfo>& out,
                              std::string& err) {
    out.clear();
    if (packet.payload == nullptr && packet.length != 0) {
        err = "known packs: null payload";
        return false;
    }
    Reader reader(packet.payload, packet.length);
    std::int32_t count = 0;
    if (reader.read_varint(count) != CodecError::none) {
        err = "known packs: missing count";
        return false;
    }
    if (count < 0 || static_cast<std::size_t>(count) > kMaxConfigKnownPacks) {
        err = "known packs: bad count " + std::to_string(count);
        return false;
    }
    out.reserve(static_cast<std::size_t>(count));
    for (std::int32_t i = 0; i < count; ++i) {
        KnownPackInfo pack;
        if (reader.read_string(pack.name_space, kMaxConfigIdentifierBytes) != CodecError::none ||
            reader.read_string(pack.id, kMaxConfigIdentifierBytes) != CodecError::none ||
            reader.read_string(pack.version, kMaxConfigIdentifierBytes) != CodecError::none) {
            err = "known packs: truncated pack entry";
            out.clear();
            return false;
        }
        out.push_back(std::move(pack));
    }
    if (!reader.empty()) {
        err = "known packs: trailing bytes";
        out.clear();
        return false;
    }
    return true;
}

bool config_known_packs_has_core(const std::vector<KnownPackInfo>& packs) noexcept {
    for (const KnownPackInfo& pack : packs) {
        if (pack.name_space == kConfigCorePackNamespace && pack.id == kConfigCorePackId &&
            pack.version == kConfigCorePackVersion) {
            return true;
        }
    }
    return false;
}

void append_config_feature_flags(WriteBuffer& out) {
    WriteBuffer payload;
    payload.append_varint(1);  // Set<Identifier> 大小
    payload.append_string("minecraft:vanilla");
    packet_append(out, kConfigClientboundUpdateEnabledFeatures, payload.data(), payload.size());
}

void append_config_select_known_packs(WriteBuffer& out) {
    WriteBuffer payload;
    payload.append_varint(1);
    payload.append_string(kConfigCorePackNamespace);
    payload.append_string(kConfigCorePackId);
    payload.append_string(kConfigCorePackVersion);
    packet_append(out, kConfigClientboundSelectKnownPacks, payload.data(), payload.size());
}

void append_config_registry_data(WriteBuffer& out, bool client_has_core) {
    if (client_has_core) {
        append_known_pack_registry_data(out);
    } else {
        out.append(kFullRegistryData774, sizeof(kFullRegistryData774));
    }
}

void append_config_update_tags(WriteBuffer& out, bool client_has_core) {
    // 第 32 轮：有模组标签/动态注册表条目时由 tags_runtime 构建合并帧（缓存一次）；
    // 否则走原版预序列化帧（一次 memcpy，字节不变）。
    if (tags_runtime_append_update_tags(out, client_has_core)) {
        return;
    }
    std::size_t frame_size = 0;
    const std::uint8_t* frame = tags_generated_update_tags_frame(client_has_core, frame_size);
    out.append(frame, frame_size);
}

void append_config_finish(WriteBuffer& out) {
    packet_append(out, kConfigClientboundFinishConfiguration, nullptr, 0);
}

std::size_t config_registry_count(bool) noexcept {
    return tags_generated_core_registry_count();
}

std::size_t config_registry_entry_count(bool) noexcept {
    return tags_generated_core_registry_entry_count();
}

ConfigUpdateTagsStats config_update_tags_stats(bool) noexcept {
    const TagsGeneratedStats& source = tags_generated_core_stats();
    ConfigUpdateTagsStats stats;
    stats.registry_count = source.registry_count;
    stats.tag_count = source.tag_count;
    stats.entry_ref_count = source.entry_ref_count;
    stats.body_bytes = source.body_bytes;
    stats.frame_bytes = source.frame_bytes;
    stats.skipped_required = source.skip_required;
    stats.skipped_optional = source.skip_optional;
    stats.skipped_missing_nested = source.skip_missing_nested;
    return stats;
}

std::size_t config_known_pack_registry_count() noexcept {
    return tags_generated_core_registry_count();
}

const char* config_known_pack_registry_name(std::size_t registry_index) noexcept {
    if (registry_index >= tags_generated_core_registry_count()) {
        return nullptr;
    }
    return tags_generated_core_registries()[registry_index].key;
}

ConfigRegistryView config_known_pack_registry_entries(std::size_t registry_index) noexcept {
    ConfigRegistryView view;
    if (registry_index >= tags_generated_core_registry_count()) {
        return view;
    }
    view.entries = tags_generated_core_registries()[registry_index].entries;
    view.entry_count = tags_generated_core_registries()[registry_index].entry_count;
    return view;
}

}  // namespace mc::net
