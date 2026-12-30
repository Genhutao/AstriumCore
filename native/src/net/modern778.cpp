#include "modern778.h"

#include <algorithm>
#include <cstddef>
#include <utility>

namespace mc::net::modern778 {
namespace {

// Utf8String uses Java String.length(), which counts UTF-16 code units.
constexpr std::size_t kPlayerNameUnits = 16;
constexpr std::size_t kServerIdUnits = 20;
constexpr std::size_t kMaxProperties = 16;
constexpr std::size_t kPropertyNameUnits = 64;
constexpr std::size_t kPropertyValueUnits = 32767;
constexpr std::size_t kPropertySignatureUnits = 1024;
// ByteBufCodecs.x590PublicKeyCodec adds 256 bytes to its XDH argument of 128.
constexpr std::size_t kMaxEncodedKeyBytes = 384;

bool within_utf16_limit(const std::string& value, std::size_t max_units) noexcept {
    // For valid UTF-8, each leading byte starts one code point. Supplementary
    // code points start with a four-byte sequence and occupy two UTF-16 units.
    std::size_t units = 0;
    for (const unsigned char byte : value) {
        if ((byte & 0xC0U) != 0x80U) {
            units += byte >= 0xF0U ? 2U : 1U;
        }
    }
    return units <= max_units;
}

bool valid_string(const std::string& value, std::size_t max_units) noexcept {
    const auto* bytes = reinterpret_cast<const std::uint8_t*>(value.data());
    return value.size() <= max_units * 3U && is_valid_utf8(bytes, value.size()) &&
           within_utf16_limit(value, max_units);
}

CodecError parse_empty_payload(const PacketView& packet, std::int32_t id) noexcept {
    return packet.id == id && packet.length == 0 ? CodecError::none : CodecError::invalid;
}

}  // namespace

CodecError parse_login_start(const PacketView& packet, LoginStart& start) {
    if (packet.id != kServerboundLoginStart || (packet.length != 0 && packet.payload == nullptr)) {
        return CodecError::invalid;
    }

    Reader reader(packet.payload, packet.length);
    LoginStart decoded;
    if (const auto err = reader.read_string(decoded.name, kPlayerNameUnits * 3U);
        err != CodecError::none) {
        return err;
    }
    if (!within_utf16_limit(decoded.name, kPlayerNameUnits)) {
        return CodecError::invalid;
    }

    const std::uint8_t* profile_id = nullptr;
    if (const auto err = reader.read_bytes(decoded.profile_id.size(), profile_id);
        err != CodecError::none) {
        return err;
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }
    std::copy_n(profile_id, decoded.profile_id.size(), decoded.profile_id.begin());
    start = std::move(decoded);
    return CodecError::none;
}

bool append_key_request(WriteBuffer& out, const KeyRequest& request) {
    if (!valid_string(request.server_id, kServerIdUnits) || request.public_key.empty() ||
        request.public_key.size() > kMaxEncodedKeyBytes) {
        return false;
    }

    WriteBuffer payload;
    payload.append_i64(request.salt);
    payload.append_string(request.server_id);
    payload.append_varint(static_cast<std::int32_t>(request.public_key.size()));
    payload.append(request.public_key.data(), request.public_key.size());
    payload.append_u8(request.should_authenticate ? 1 : 0);
    packet_append(out, kClientboundKeyRequest, payload.raw());
    return true;
}

bool append_login_success(WriteBuffer& out, const LoginSuccess& success, Release release) {
    if (release == Release::v263 && success.options.flags) return false;
    const auto& profile = success.game_profile;
    if (!valid_string(profile.name, kPlayerNameUnits) || profile.properties.size() > kMaxProperties) {
        return false;
    }

    WriteBuffer payload;
    payload.append(profile.id.data(), profile.id.size());
    payload.append_string(profile.name);
    payload.append_varint(static_cast<std::int32_t>(profile.properties.size()));
    for (const auto& property : profile.properties) {
        if (!valid_string(property.name, kPropertyNameUnits) ||
            !valid_string(property.value, kPropertyValueUnits) ||
            (property.signature && !valid_string(*property.signature, kPropertySignatureUnits))) {
            return false;
        }
        payload.append_string(property.name);
        payload.append_string(property.value);
        payload.append_u8(property.signature ? 1 : 0);
        if (property.signature) {
            payload.append_string(*property.signature);
        }
    }
    payload.append(success.session_id.data(), success.session_id.size());
    if (release == Release::v264) payload.append_u8(success.options.flags);
    packet_append(out, kClientboundLoginSuccess, payload.raw());
    return true;
}

void append_set_compression(WriteBuffer& out, std::int32_t threshold) {
    WriteBuffer payload;
    payload.append_varint(threshold);
    packet_append(out, kClientboundSetCompression, payload.raw());
}

void append_apply_options(WriteBuffer& out, ConnectionOptions options) {
    packet_append(out, kClientboundApplyOptions, &options.flags, 1);
}

CodecError parse_options_applied(const PacketView& packet) noexcept {
    return parse_empty_payload(packet, kServerboundOptionsApplied);
}

CodecError parse_login_acknowledged(const PacketView& packet) noexcept {
    return parse_empty_payload(packet, kServerboundLoginAcknowledged);
}

}  // namespace mc::net::modern778
