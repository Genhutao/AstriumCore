#pragma once

#include <cstddef>
#include <cstdint>
#include <span>
#include <string>
#include <string_view>
#include <vector>

#include "packet.h"

namespace mc::net::modern778 {

// Packet IDs follow the stock 26.4 ConfigurationProtocols registration order.
inline constexpr std::int32_t kConfigServerboundClientInformation = 0x00;
inline constexpr std::int32_t kConfigServerboundFinish = 0x03;
inline constexpr std::int32_t kConfigServerboundSelectKnownPacks = 0x07;
inline constexpr std::int32_t kConfigClientboundDisconnect = 0x02;
inline constexpr std::int32_t kConfigClientboundFinish = 0x03;
inline constexpr std::int32_t kConfigClientboundRegistryData = 0x07;
inline constexpr std::int32_t kConfigClientboundPostEffects = 0x0A;
inline constexpr std::int32_t kConfigClientboundFeatureFlags = 0x0D;
inline constexpr std::int32_t kConfigClientboundUpdateTags = 0x0E;
inline constexpr std::int32_t kConfigClientboundSelectKnownPacks = 0x0F;
inline constexpr std::int32_t kConfigClientboundCommands = 0x15;
inline constexpr std::size_t kMaxConfigServerboundKnownPacks = 64;

// The stock core pack's version is WorldVersion.id() from version.json.
inline constexpr std::string_view kConfigCorePackVersion = "26.4";

enum class ChatVisibility : std::uint8_t { full = 0, system = 1, hidden = 2 };
enum class MainHand : std::uint8_t { left = 0, right = 1 };
enum class ParticleStatus : std::uint8_t { all = 0, decreased = 1, minimal = 2 };

struct ClientInformation {
    std::string language;
    std::int8_t view_distance = 0;
    ChatVisibility chat_visibility = ChatVisibility::full;
    bool chat_colors = false;
    std::uint8_t model_customisation = 0;
    MainHand main_hand = MainHand::left;
    bool text_filtering_enabled = false;
    bool allows_listing = false;
    ParticleStatus particle_status = ParticleStatus::all;
};

struct KnownPack {
    std::string name_space;
    std::string id;
    std::string version;
};

// Parse complete, decoded PacketViews. On error, output is unchanged.
CodecError parse_config_client_information(const PacketView& packet, ClientInformation& out);
CodecError parse_config_known_packs(const PacketView& packet, std::vector<KnownPack>& out);
CodecError parse_config_finish_ack(const PacketView& packet) noexcept;

// Append complete uncompressed frames. Returning false leaves out unchanged.
// Known Pack fields are UTF-8 strings, independent of Identifier syntax.
// Feature flags take fully qualified Identifiers in wire order, without duplicates.
// Disconnect encodes a literal UTF-8 reason as an anonymous NBT TAG_String.
bool append_config_select_known_packs(WriteBuffer& out, std::span<const KnownPack> packs);
bool append_config_feature_flags(WriteBuffer& out, std::span<const std::string> flags);
void append_config_finish(WriteBuffer& out);
bool append_config_disconnect(WriteBuffer& out, std::string_view reason);

}  // namespace mc::net::modern778
