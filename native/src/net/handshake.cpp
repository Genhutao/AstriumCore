// ============================================================================
//  native/src/net/handshake.cpp —— Handshake 包解析实现
//  payload 布局：VarInt protocolVersion | String address(≤255) | u16 port | VarInt nextState
// ============================================================================
#include "handshake.h"

#include <utility>

#include "buffer.h"

namespace mc::net {
namespace {

std::string field_error(const char* field, CodecError err) {
    std::string text = "handshake: ";
    text += field;
    text += ": ";
    text += codec_error_name(err);
    return text;
}

}  // namespace

bool handshake_parse_payload(const std::uint8_t* payload, std::size_t length, HandshakeInfo& out,
                             std::string& err) {
    out = HandshakeInfo{};
    if (payload == nullptr && length != 0) {
        err = "handshake: null payload";
        return false;
    }
    Reader reader(payload, length);

    std::int32_t protocol_version = 0;
    CodecError code = reader.read_varint(protocol_version);
    if (code != CodecError::none) {
        err = field_error("protocol_version", code);
        return false;
    }

    std::string address;
    code = reader.read_string(address, 255);  // 协议规定 String(255)
    if (code != CodecError::none) {
        err = field_error("server_address", code);
        return false;
    }

    std::uint16_t port = 0;
    code = reader.read_u16(port);
    if (code != CodecError::none) {
        err = field_error("server_port", code);
        return false;
    }

    std::int32_t next_state = 0;
    code = reader.read_varint(next_state);
    if (code != CodecError::none) {
        err = field_error("next_state", code);
        return false;
    }
    if (next_state != 1 && next_state != 2) {
        err = "handshake: next_state must be 1 (status) or 2 (login)";
        return false;
    }

    out.protocol_version = protocol_version;
    out.server_address = std::move(address);
    out.server_port = port;
    out.next_state = next_state;
    err.clear();
    return true;
}

bool handshake_parse(const PacketView& packet, HandshakeInfo& out, std::string& err) {
    if (packet.id != kPacketIdHandshake) {
        err = "handshake: unexpected packet id";
        return false;
    }
    return handshake_parse_payload(packet.payload, packet.length, out, err);
}

ConnectionState connection_state_from_next_state(std::int32_t next_state) noexcept {
    switch (next_state) {
        case 1:
            return ConnectionState::status;
        case 2:
            return ConnectionState::login;
        default:
            return ConnectionState::closed;
    }
}

}  // namespace mc::net
