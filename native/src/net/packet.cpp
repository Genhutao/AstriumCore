// ============================================================================
//  native/src/net/packet.cpp —— 包帧编解码实现
// ============================================================================
#include "packet.h"

namespace mc::net {
namespace {

void set_error(CodecError* err, CodecError value) noexcept {
    if (err != nullptr) {
        *err = value;
    }
}

}  // namespace

std::size_t packet_frame_size(std::int32_t id, std::size_t payload_len) noexcept {
    const std::size_t body = varint_size(static_cast<std::uint32_t>(id)) + payload_len;
    return varint_size(static_cast<std::uint32_t>(body)) + body;
}

void packet_append(WriteBuffer& out, std::int32_t id, const std::uint8_t* payload, std::size_t len) {
    const std::size_t body = varint_size(static_cast<std::uint32_t>(id)) + len;
    std::uint8_t tmp[kVarIntMaxBytes] = {};
    std::size_t written = varint_write(static_cast<std::uint32_t>(body), tmp, sizeof(tmp));
    out.append(tmp, written);
    written = varint_write(static_cast<std::uint32_t>(id), tmp, sizeof(tmp));
    out.append(tmp, written);
    if (payload != nullptr && len > 0) {
        out.append(payload, len);
    }
}

void packet_append(WriteBuffer& out, std::int32_t id, const std::vector<std::uint8_t>& payload) {
    packet_append(out, id, payload.data(), payload.size());
}

FrameStatus packet_next(Reader& reader, PacketView& out, CodecError* err) noexcept {
    out.id = -1;
    out.payload = nullptr;
    out.length = 0;

    const std::uint8_t* cursor = reader.current();
    const std::size_t available = reader.remaining();

    std::uint32_t declared = 0;
    CodecError decode_err = CodecError::none;
    const std::size_t length_bytes = varint_read(cursor, available, declared, &decode_err);
    if (length_bytes == 0) {
        // 长度字段本身不完整 → 等更多数据；其它错误 → 非法帧
        if (decode_err == CodecError::truncated) {
            return FrameStatus::need_more;
        }
        set_error(err, decode_err);
        return FrameStatus::error;
    }
    if (declared == 0) {
        set_error(err, CodecError::invalid);  // 至少要有包 ID
        return FrameStatus::error;
    }
    if (declared > kMaxPacketLength) {
        set_error(err, CodecError::too_long);
        return FrameStatus::error;
    }

    const auto frame_len = static_cast<std::size_t>(declared);
    if (available - length_bytes < frame_len) {
        return FrameStatus::need_more;  // reader 不前进，调用方补数据后重试
    }

    // 包 ID：必须完整落在已声明的帧长度内
    std::uint32_t id = 0;
    const std::size_t id_bytes = varint_read(cursor + length_bytes, frame_len, id, &decode_err);
    if (id_bytes == 0 || id_bytes > frame_len) {
        set_error(err, CodecError::invalid);
        return FrameStatus::error;
    }

    if (!reader.advance(length_bytes + frame_len)) {
        set_error(err, CodecError::truncated);
        return FrameStatus::error;
    }
    out.id = static_cast<std::int32_t>(id);
    out.payload = cursor + length_bytes + id_bytes;
    out.length = frame_len - id_bytes;
    set_error(err, CodecError::none);
    return FrameStatus::ok;
}

FrameStatus packet_read(Reader& reader, Packet& out, CodecError* err) {
    PacketView view;
    const FrameStatus status = packet_next(reader, view, err);
    if (status != FrameStatus::ok) {
        return status;
    }
    out.id = view.id;
    out.payload.assign(view.payload, view.payload + view.length);
    return FrameStatus::ok;
}

}  // namespace mc::net
