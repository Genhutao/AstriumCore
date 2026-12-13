// ============================================================================
//  native/src/net/handshake.h —— 连接状态机 + Handshake 包解析
//
//  MC 客户端连接生命周期（服务端视角）：
//    HANDSHAKING --Handshake(next_state=1)--> STATUS --Status Request/Ping/Pong
//                --Handshake(next_state=2)--> LOGIN  --Login Start / ...
//  本层先实现 HANDSHAKING → STATUS | LOGIN 与 STATUS 全流程。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

#include "packet.h"

namespace mc::net {

// 协议固定版本：1.21.11 = 774（本地参考资产：mojang_1.21.11.jar version.json
// protocol_version=774、paper-api-1.21.11、_testserver 1.21.11；见 docs/真实可用服务端-四柱计划.md）
inline constexpr std::int32_t kProtocolVersion = 774;

// 连接状态机（协议 774 / 1.20.2+ 起 PLAY 前有 CONFIGURATION 阶段）：
//   handshaking → status | login
//   login --Login Success--> login_acknowledged --C→S Login Acknowledged(0x03)-->
//   configuration --S→C Feature Flags/Known Packs/Registry Data/Finish--> 
//   configuration_await_finish --C→S Finish Configuration(0x03)--> play
// 数值含义（uint8_t 线缆无关，仅进程内状态）：
//   play = 4（N3 起在本枚举正式定义；login.h 的 N1/N2 占位常量已删除）。
enum class ConnectionState : std::uint8_t {
    handshaking = 0,
    status = 1,
    login = 2,
    closed = 3,
    play = 4,
    // N2.5：Login Success 已发，等待客户端 Login Acknowledged(0x03，serverbound LOGIN)
    login_acknowledged = 5,
    // CONFIGURATION：已发 Feature Flags + Known Packs，等待客户端 Select Known Packs(0x07)
    configuration = 6,
    // CONFIGURATION：已发 Registry Data + Finish Configuration，等待客户端 Finish(0x03)
    configuration_await_finish = 7,
    legacy_play = 8,
};

// 包 ID（仅本层用到的那些；1.21.11 对应 protocol=774）
inline constexpr std::int32_t kPacketIdHandshake = 0x00;        // 双向
inline constexpr std::int32_t kPacketIdStatusRequest = 0x00;    // C→S
inline constexpr std::int32_t kPacketIdStatusResponse = 0x00;   // S→C
inline constexpr std::int32_t kPacketIdPing = 0x01;             // C→S
inline constexpr std::int32_t kPacketIdPong = 0x01;             // S→C
inline constexpr std::int32_t kPacketIdLoginStart = 0x00;       // C→S
inline constexpr std::int32_t kPacketIdLoginDisconnect = 0x00;  // S→C
inline constexpr std::int32_t kPacketIdLoginSuccess = 0x02;     // S→C（N2 用）

struct HandshakeInfo {
    std::int32_t protocol_version = 0;
    std::string server_address;   // 客户端想连的地址（可为域名/含 FML 后缀）
    std::uint16_t server_port = 0;  // 客户端想连的端口（服务端可忽略）
    std::int32_t next_state = 0;    // 1 = STATUS，2 = LOGIN
};

// 解析 Handshake 包。成功返回 true；失败填 err（含 packet id 校验失败 / 缺字段 /
// 非法 next_state），不抛异常。
bool handshake_parse(const PacketView& packet, HandshakeInfo& out, std::string& err);

// 只解析 payload（不含包 ID），便于独立自测。
bool handshake_parse_payload(const std::uint8_t* payload, std::size_t length, HandshakeInfo& out,
                             std::string& err);

// next_state → 状态机目标（1→status，2→login；其它 → closed）
ConnectionState connection_state_from_next_state(std::int32_t next_state) noexcept;

}  // namespace mc::net
