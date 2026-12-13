// ============================================================================
//  native/src/net/status.cpp —— SLP JSON / Ping-Pong / Login Disconnect 实现
// ============================================================================
#include "status.h"

#include <cstdio>
#include <string>

namespace mc::net {
namespace {

// JSON 字符串转义（控制字符 → \u00XX；" 与 \ → 反斜杠转义）
std::string json_escape(const std::string& input) {
    static const char* kHex = "0123456789abcdef";
    std::string out;
    out.reserve(input.size() + 8);
    for (const char raw : input) {
        const auto byte = static_cast<unsigned char>(raw);
        switch (raw) {
            case '"':
                out += "\\\"";
                break;
            case '\\':
                out += "\\\\";
                break;
            case '\b':
                out += "\\b";
                break;
            case '\f':
                out += "\\f";
                break;
            case '\n':
                out += "\\n";
                break;
            case '\r':
                out += "\\r";
                break;
            case '\t':
                out += "\\t";
                break;
            default:
                if (byte < 0x20U) {
                    out += "\\u00";
                    out += kHex[(byte >> 4U) & 0x0FU];
                    out += kHex[byte & 0x0FU];
                } else {
                    out += raw;
                }
                break;
        }
    }
    return out;
}

}  // namespace

std::string build_status_json(const StatusConfig& config) {
    std::string json;
    json.reserve(192);
    json += "{\"version\":{\"name\":\"";
    json += json_escape(config.version_name);
    json += "\",\"protocol\":";
    json += std::to_string(config.protocol);
    json += "},\"players\":{\"max\":";
    json += std::to_string(config.max_players);
    json += ",\"online\":";
    json += std::to_string(config.online_players);
    json += "},\"description\":{\"text\":\"";
    json += json_escape(config.description);
    json += "\"}}";
    return json;
}

void append_status_response(WriteBuffer& out, const StatusConfig& config) {
    WriteBuffer payload;
    payload.append_string(build_status_json(config));
    packet_append(out, kPacketIdStatusResponse, payload.raw());
}

bool parse_ping_payload(const PacketView& packet, std::int64_t& payload, CodecError& err) noexcept {
    if (packet.id != kPacketIdPing) {
        err = CodecError::invalid;
        return false;
    }
    if (packet.payload == nullptr || packet.length < 8) {
        err = CodecError::truncated;
        return false;
    }
    if (packet.length > 8) {
        err = CodecError::invalid;
        return false;
    }
    std::uint64_t value = 0;
    for (std::size_t i = 0; i < 8; ++i) {
        value = (value << 8U) | static_cast<std::uint64_t>(packet.payload[i]);
    }
    payload = static_cast<std::int64_t>(value);
    err = CodecError::none;
    return true;
}

void append_pong(WriteBuffer& out, std::int64_t payload) {
    WriteBuffer body;
    body.append_i64(payload);
    packet_append(out, kPacketIdPong, body.raw());
}

void append_login_disconnect(WriteBuffer& out, const std::string& reason) {
    std::string json = "{\"text\":\"";
    json += json_escape(reason);
    json += "\"}";
    WriteBuffer body;
    body.append_string(json);
    packet_append(out, kPacketIdLoginDisconnect, body.raw());
}

}  // namespace mc::net
