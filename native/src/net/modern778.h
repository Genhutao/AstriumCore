#pragma once

#include <array>
#include <cstdint>
#include <optional>
#include <span>
#include <string>
#include <vector>

#include "packet.h"

namespace mc::net::modern778 {

// Mojang 26.4 LOGIN registrations in LoginProtocols.
inline constexpr std::int32_t kProtocolVersion = 778;
enum class Release : std::int32_t { v263 = 777, v264 = kProtocolVersion };

// 26.4 inserted ADD_ENTITY_MOTION at 0x02. All later clientbound PLAY
// registrations shifted by one. Serverbound PLAY IDs did not change.
constexpr std::int32_t clientbound_play(Release release, std::int32_t id) noexcept {
    return release == Release::v263 && id > 2 ? id - 1 : id;
}

inline std::string release_message(Release release, std::string message) {
    if (release == Release::v263) {
        const auto pos = message.find("26.4");
        if (pos != std::string::npos) message[pos + 3] = '3';
    }
    return message;
}

inline constexpr std::int32_t kServerboundLoginStart = 0x00;
inline constexpr std::int32_t kServerboundLoginAcknowledged = 0x03;
inline constexpr std::int32_t kServerboundOptionsApplied = 0x05;
inline constexpr std::int32_t kClientboundKeyRequest = 0x01;
inline constexpr std::int32_t kClientboundLoginSuccess = 0x02;
inline constexpr std::int32_t kClientboundSetCompression = 0x03;
inline constexpr std::int32_t kClientboundApplyOptions = 0x06;

using Uuid = std::array<std::uint8_t, 16>;  // Network order, most significant half first.

struct LoginStart {
    std::string name;
    Uuid profile_id{};
};

struct KeyRequest {
    std::int64_t salt = 0;
    std::string server_id;
    // Caller supplies an encoded X.509 XDH public key. The codec checks its length.
    std::span<const std::uint8_t> public_key;
    bool should_authenticate = false;
};

struct ProfileProperty {
    std::string name;
    std::string value;
    std::optional<std::string> signature;
};

struct GameProfile {
    Uuid id{};
    std::string name;
    std::vector<ProfileProperty> properties;  // In wire order. Names may repeat.
};

struct ConnectionOptions {
    static constexpr std::uint8_t kEncryption = 0x01;
    static constexpr std::uint8_t kCompression = 0x02;

    std::uint8_t flags = 0;  // Preserve the entire wire byte.

    constexpr bool encryption() const noexcept { return (flags & kEncryption) != 0; }
    constexpr bool compression() const noexcept { return (flags & kCompression) != 0; }
};

struct LoginSuccess {
    GameProfile game_profile;
    Uuid session_id{};
    ConnectionOptions options;
};

// Parse complete, decoded PacketViews. On error, output is unchanged.
// Appenders write complete uncompressed frames. A false result leaves out unchanged.
// Authentication, key validation, and transport transforms are caller responsibilities.
// Login Start accepts well-formed UTF-8 up to the wire limit of 16 UTF-16 units.
CodecError parse_login_start(const PacketView& packet, LoginStart& start);
bool append_key_request(WriteBuffer& out, const KeyRequest& request);
bool append_login_success(WriteBuffer& out, const LoginSuccess& success, Release release = Release::v264);
void append_set_compression(WriteBuffer& out, std::int32_t threshold);
void append_apply_options(WriteBuffer& out, ConnectionOptions options);
CodecError parse_options_applied(const PacketView& packet) noexcept;
CodecError parse_login_acknowledged(const PacketView& packet) noexcept;

}  // namespace mc::net::modern778
