// ============================================================================
//  native/src/net/login.h —— LOGIN 状态编解码 + 玩家注册表
//
//  LOGIN 状态交互（协议 774 / 1.21.11）：
//    C→S  0x00 Login Start   Name(String) + UUID(16B，767 新增；老格式无此字段)
//    S→C  0x00 Login Disconnect  JSON 聊天组件（原因）
//    S→C  0x01 Encryption Request（online-mode=true）
//         String serverId + byte[] publicKey(X.509 SPKI RSA-1024)
//         + byte[] verifyToken + Bool shouldAuthenticate（774 新字段，实测 1）
//    C→S  0x01 Encryption Response
//         byte[] encryptedSecret + byte[] encryptedChallenge（RSA/PKCS#1 v1.5）
//    S→C  0x03 Set Compression  VarInt threshold（负数 = 禁用）
//    S→C  0x02 Login Success     UUID(16B) + Username(String)
//                                + Number Of Properties(VarInt) + properties
//    C→S  0x03 Login Acknowledged
//
//  离线模式（online-mode=false）不做加密（不发 Encryption Request）；
//  正版模式（online-mode=true）走上面完整流程，会话校验见 crypt.h。
//  Set Compression 在两种模式下都发（vanilla 默认 network-compression-threshold=256），
//  它**自身**必须按未压缩帧发送，之后所有包（两个方向）才走压缩线格式（见 compress.h）。
//
//  离线 UUID 与 Java 的 UUID.nameUUIDFromBytes("OfflinePlayer:"+name) 逐字节一致：
//    md5 = MD5(UTF-8("OfflinePlayer:" + name))
//    md5[6] = (md5[6] & 0x0F) | 0x30   // 版本位 = 3（name-based，RFC 4122 §4.3）
//    md5[8] = (md5[8] & 0x3F) | 0x80   // 变体位 = RFC 4122
//
//  玩家注册表：进程内、线程安全（std::mutex）、上限 64（与实体池一致）。
//  返回值约定：0 = ok，-1 = 重名/不存在，-2 = 满，-3 = 非法参数/非法名字。
//
//  安全：解析不信任长度字段 —— 名字长度有硬上限、UUID 只接受 0 或 16 字节、
//        任何越界/截断/坏 UTF-8 都返回错误而不是读越界内存或崩溃。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "buffer.h"
#include "handshake.h"
#include "packet.h"

namespace mc::net {

// Java 版用户名限制：1..16 字符，字符集 [A-Za-z0-9_]
inline constexpr std::size_t kMaxPlayerNameLength = 16;
// 玩家注册表上限（与实体池一致）
inline constexpr std::size_t kMaxRegisteredPlayers = 512;
// Login Start 里 Name 字段允许的线缆（UTF-8 字节）长度上限。
// 故意略大于 16，让 17 字符这类"结构合法但名字非法"的输入走名字校验分支，
// 从而能回带具体原因的 Login Disconnect；再长的直接按格式错误处理。
inline constexpr std::size_t kMaxLoginNameWireBytes = 64;

// PLAY 状态：N3 已在 handshake.h 的 ConnectionState 正式定义 play = 4；N1/N2
// 时期用过的占位常量已删除（原值与枚举 play 重复、0 引用）。

// Login Start（0x00）解析结果。
struct LoginStartInfo {
    std::string name;                          // 客户端声明的用户名
    bool has_client_uuid = false;              // 767 客户端会带 UUID 字段
    std::uint8_t client_uuid[16] = {};        // 仅当 has_client_uuid 时有效
};

// 用户名合法性：1..16 个字节，且每个字节 ∈ [A-Za-z0-9_]（ASCII）。
// 空 / nullptr / 超长 / 含其它字符（包括非 ASCII 多字节）一律 false。
bool login_name_valid(const char* name) noexcept;
bool login_name_valid(const std::string& name) noexcept;

// 离线 UUID（必须与 Java 逐字节一致）。
// 返回 0 成功；-1 out == nullptr；-2 名字非法（nullptr/空/超长/非法字符）。
int mc_net_offline_uuid(const char* name, std::uint8_t out[16]);

// 解析 Login Start 包（packet.id 必须为 0x00）。
//   - Name(String)：VarInt 字节长度 + UTF-8；长度上限 kMaxLoginNameWireBytes；
//   - 之后若恰好剩 16 字节 → 视为 767 格式，读取客户端 UUID；
//     若恰好剩 0 字节 → 老格式（无 UUID）兼容；
//     其它剩余长度（1..15 截断、>16 多余）→ 格式错误。
// 成功返回 true；失败返回 false 并填 error（调用方回 Login Disconnect）。
bool login_start_parse(const PacketView& packet, LoginStartInfo& out, std::string& error);

// 追加 Login Success（0x02）完整帧：
//   UUID(16B) + Username(String) + Number Of Properties(VarInt = 0)。
void append_login_success(WriteBuffer& out, const std::uint8_t uuid[16],
                          const std::string& name);

// ---------------------------------------------------------------------------
//  LOGIN 状态的加密 / 压缩包（协议 774）
// ---------------------------------------------------------------------------
// 774 S→C 包 ID（反汇编 paper-1.21.11.jar 的 LoginProtocols.addPacket 顺序确认）：
//   0x00 Disconnect / 0x01 Hello(Encryption Request) / 0x02 Login Finished
//   0x03 Set Compression / 0x04 Custom Query / 0x05 Cookie Request
inline constexpr std::int32_t kPacketIdLoginEncryptionRequest = 0x01;   // S→C
inline constexpr std::int32_t kPacketIdLoginEncryptionResponse = 0x01;  // C→S
inline constexpr std::int32_t kPacketIdLoginSetCompression = 0x03;      // S→C

// S→C Encryption Request(0x01)：
//   String serverId + byte[] publicKey + byte[] verifyToken + Bool shouldAuthenticate
void append_login_encryption_request(WriteBuffer& out, const std::string& server_id,
                                     const std::uint8_t* public_key, std::size_t public_key_len,
                                     const std::uint8_t* verify_token,
                                     std::size_t verify_token_len, bool should_authenticate);

// S→C Set Compression(0x03)：VarInt threshold（>=0 启用，<0 禁用）。
void append_login_set_compression(WriteBuffer& out, std::int32_t threshold);

// C→S Encryption Response(0x01) 解析结果。
struct LoginEncryptionResponse {
    std::vector<std::uint8_t> encrypted_secret;
    std::vector<std::uint8_t> encrypted_challenge;
};

// 解析 Encryption Response(0x01)：byte[] encryptedSecret + byte[] encryptedChallenge。
// 两个字节数组上限 256（RSA-1024 密文恰好 128 字节）；尾部多余字节视为格式错误。
// 成功返回 true；失败填 error，不抛异常、不越界。
bool login_encryption_response_parse(const PacketView& packet, LoginEncryptionResponse& out,
                                     std::string& error);

// ---------------------------------------------------------------------------
//  玩家注册表（进程内、线程安全）
// ---------------------------------------------------------------------------
// 返回 0 = ok；-1 = 重名；-2 = 满（kMaxRegisteredPlayers）；-3 = 非法（nullptr /
// 名字非法 / uuid 为 nullptr）。注册成功后名字与 UUID 被拷贝保存。
int mc_net_player_register(const char* name, const std::uint8_t uuid[16]);

// The configured limit is checked under the registry lock. -1 disables that limit;
// zero rejects every login. Returns -4 if the configured limit was reached.
int mc_net_player_register_limited(const char* name, const std::uint8_t uuid[16],
                                   std::int32_t max_players);

// 注销：0 = ok；-1 = 不存在；-3 = 非法参数。
int mc_net_player_unregister(const char* name);

// 当前注册人数（快照）。
int mc_net_player_count(void);

}  // namespace mc::net
