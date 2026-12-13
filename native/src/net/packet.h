// ============================================================================
//  native/src/net/packet.h —— MC 包帧：VarInt(长度) + VarInt(包ID) + payload
//
//  关键语义："不完整包 → need-more"
//    packet_next() 在输入不足以构成一个完整帧时返回 FrameStatus::need_more，
//    且**不移动** Reader 游标；调用方追加更多字节后可以原样重试。
//    （这样才能一边收 TCP 分片一边解包，且不会把半个包丢掉）
//
//  安全：包长上限 kMaxPacketLength（2 MiB），超出立即报错，避免恶意长度造成
//        大内存分配；包长 0 或包 ID 越界同样报错。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

#include "buffer.h"
#include "varint.h"

namespace mc::net {

// 单个包帧最大长度（payload + 包 ID）。SLP 包只有几十字节；
// 2 MiB 足够后续区块包演进，同时限制恶意输入的内存放大。
constexpr std::size_t kMaxPacketLength = 2U * 1024U * 1024U;

enum class FrameStatus : std::uint8_t {
    ok = 0,     // 成功解出一个包，reader 已移动到帧尾
    need_more,  // 数据不完整；reader 未移动
    error,      // 非法帧；调用方应断开连接
};

// 零拷贝包视图（指向 reader 背后的缓冲区，生命周期由调用方保证）
struct PacketView {
    std::int32_t id = -1;
    const std::uint8_t* payload = nullptr;
    std::size_t length = 0;  // payload 字节数（不含包 ID）
};

// 拷贝版（自测/需要跨缓冲区保留时使用）
struct Packet {
    std::int32_t id = -1;
    std::vector<std::uint8_t> payload;
};

// 追加一个完整帧到 out。payload 可为 null（len==0）。
void packet_append(WriteBuffer& out, std::int32_t id, const std::uint8_t* payload, std::size_t len);
void packet_append(WriteBuffer& out, std::int32_t id, const std::vector<std::uint8_t>& payload);

// 从 reader 当前游标解一个帧（零拷贝）。
FrameStatus packet_next(Reader& reader, PacketView& out, CodecError* err = nullptr) noexcept;

// 从 reader 当前游标解一个帧（payload 拷贝）。
FrameStatus packet_read(Reader& reader, Packet& out, CodecError* err = nullptr);

// 计算一个帧的编码长度（用于预估/自测）
std::size_t packet_frame_size(std::int32_t id, std::size_t payload_len) noexcept;

}  // namespace mc::net
