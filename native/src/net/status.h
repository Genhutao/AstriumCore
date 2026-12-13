// ============================================================================
//  native/src/net/status.h —— Server List Ping（SLP）响应
//
//  STATUS 状态交互（协议 1.21.x / 767）：
//    C→S  0x00 Status Request（无 payload）
//    S→C  0x00 Status Response（String：JSON）
//    C→S  0x01 Ping（i64 payload）
//    S→C  0x01 Pong（i64，原样回显）
//  另外提供 LOGIN 状态的 Login Disconnect（N1 阶段登录未实现时干净断开）。
// ============================================================================
#pragma once

#include <cstdint>
#include <string>

#include "buffer.h"
#include "handshake.h"
#include "packet.h"

namespace mc::net {

// 状态列表可见字段（后续可热更新：人数/MOTD）
struct StatusConfig {
    std::string version_name = "AstriumCore 0.19";
    std::int32_t protocol = kProtocolVersion;  // 767
    std::int32_t max_players = 20;
    std::int32_t online_players = 0;
    std::string description = "AstriumCore";   // MOTD（text component 的 text 字段）
};

// 生成 Status Response 的 JSON（字段顺序固定、字符串做 JSON 转义）：
// {"version":{"name":"...","protocol":767},"players":{"max":20,"online":0},
//  "description":{"text":"..."}}
std::string build_status_json(const StatusConfig& config);

// 追加完整的 Status Response 帧到 out
void append_status_response(WriteBuffer& out, const StatusConfig& config);

// 解析 Ping 包 payload（恰好 8 字节大端 i64）；id 必须是 kPacketIdPing
bool parse_ping_payload(const PacketView& packet, std::int64_t& payload, CodecError& err) noexcept;

// 追加完整的 Pong 帧（payload 原样回显）
void append_pong(WriteBuffer& out, std::int64_t payload);

// 追加完整的 Login Disconnect 帧（reason 作为 {"text":...} 聊天组件发出）
void append_login_disconnect(WriteBuffer& out, const std::string& reason);

}  // namespace mc::net
