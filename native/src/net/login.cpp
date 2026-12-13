// ============================================================================
//  native/src/net/login.cpp —— 离线登录 + 玩家注册表实现（纯 C++）
//
//  内容：
//    1. MD5（RFC 1321，一次哈希足够——输入是短用户名）；
//    2. 离线 UUID = MD5("OfflinePlayer:" + name) + 版本位/变体位修正；
//    3. Login Start 解析（名字 + 可选 16B UUID）与 Login Success 生成；
//    4. 进程内线程安全玩家注册表（std::mutex + 定长数组，上限 64）。
//
//  安全：所有读取都经过 Reader 的边界检查；不信任协议里的任何长度字段；
//        任何畸形输入都返回错误码/false，不抛异常、不越界。
// ============================================================================
#include "login.h"

#include <array>
#include <cstring>
#include <mutex>
#include <utility>

namespace mc::net {
namespace {

// ---------------------------------------------------------------------------
//  MD5（RFC 1321）
// ---------------------------------------------------------------------------
constexpr std::uint32_t kMd5Table[64] = {
    0xd76aa478U, 0xe8c7b756U, 0x242070dbU, 0xc1bdceeeU, 0xf57c0fafU, 0x4787c62aU,
    0xa8304613U, 0xfd469501U, 0x698098d8U, 0x8b44f7afU, 0xffff5bb1U, 0x895cd7beU,
    0x6b901122U, 0xfd987193U, 0xa679438eU, 0x49b40821U, 0xf61e2562U, 0xc040b340U,
    0x265e5a51U, 0xe9b6c7aaU, 0xd62f105dU, 0x02441453U, 0xd8a1e681U, 0xe7d3fbc8U,
    0x21e1cde6U, 0xc33707d6U, 0xf4d50d87U, 0x455a14edU, 0xa9e3e905U, 0xfcefa3f8U,
    0x676f02d9U, 0x8d2a4c8aU, 0xfffa3942U, 0x8771f681U, 0x6d9d6122U, 0xfde5380cU,
    0xa4beea44U, 0x4bdecfa9U, 0xf6bb4b60U, 0xbebfbc70U, 0x289b7ec6U, 0xeaa127faU,
    0xd4ef3085U, 0x04881d05U, 0xd9d4d039U, 0xe6db99e5U, 0x1fa27cf8U, 0xc4ac5665U,
    0xf4292244U, 0x432aff97U, 0xab9423a7U, 0xfc93a039U, 0x655b59c3U, 0x8f0ccc92U,
    0xffeff47dU, 0x85845dd1U, 0x6fa87e4fU, 0xfe2ce6e0U, 0xa3014314U, 0x4e0811a1U,
    0xf7537e82U, 0xbd3af235U, 0x2ad7d2bbU, 0xeb86d391U,
};

constexpr std::uint32_t kMd5Shift[64] = {
    7U, 12U, 17U, 22U, 7U, 12U, 17U, 22U, 7U, 12U, 17U, 22U, 7U, 12U, 17U, 22U,
    5U,  9U, 14U, 20U, 5U,  9U, 14U, 20U, 5U,  9U, 14U, 20U, 5U,  9U, 14U, 20U,
    4U, 11U, 16U, 23U, 4U, 11U, 16U, 23U, 4U, 11U, 16U, 23U, 4U, 11U, 16U, 23U,
    6U, 10U, 15U, 21U, 6U, 10U, 15U, 21U, 6U, 10U, 15U, 21U, 6U, 10U, 15U, 21U,
};

std::uint32_t rotl32(std::uint32_t value, std::uint32_t count) noexcept {
    return (value << count) | (value >> (32U - count));
}

void md5_block(std::uint32_t state[4], const std::uint8_t block[64]) noexcept {
    std::uint32_t words[16] = {};
    for (int i = 0; i < 16; ++i) {
        const std::size_t base = static_cast<std::size_t>(i) * 4U;
        words[i] = static_cast<std::uint32_t>(block[base]) |
                   (static_cast<std::uint32_t>(block[base + 1]) << 8U) |
                   (static_cast<std::uint32_t>(block[base + 2]) << 16U) |
                   (static_cast<std::uint32_t>(block[base + 3]) << 24U);
    }

    std::uint32_t a = state[0];
    std::uint32_t b = state[1];
    std::uint32_t c = state[2];
    std::uint32_t d = state[3];

    for (int i = 0; i < 64; ++i) {
        std::uint32_t f = 0;
        std::size_t g = 0;
        if (i < 16) {
            f = (b & c) | (~b & d);
            g = static_cast<std::size_t>(i);
        } else if (i < 32) {
            f = (d & b) | (~d & c);
            g = static_cast<std::size_t>((5 * i + 1) % 16);
        } else if (i < 48) {
            f = b ^ c ^ d;
            g = static_cast<std::size_t>((3 * i + 5) % 16);
        } else {
            f = c ^ (b | ~d);
            g = static_cast<std::size_t>((7 * i) % 16);
        }

        const std::uint32_t rotated = rotl32(
            a + f + kMd5Table[static_cast<std::size_t>(i)] + words[g],
            kMd5Shift[static_cast<std::size_t>(i)]);
        a = d;
        d = c;
        c = b;
        b += rotated;
    }

    state[0] += a;
    state[1] += b;
    state[2] += c;
    state[3] += d;
}

// 一次性 MD5：data[0..length) → out[0..16)（小端输出，与 RFC 1321 一致）。
void md5_hash(const std::uint8_t* data, std::size_t length, std::uint8_t out[16]) noexcept {
    std::uint32_t state[4] = {0x67452301U, 0xefcdab89U, 0x98badcfeU, 0x10325476U};

    std::size_t offset = 0;
    while (length - offset >= 64U) {
        md5_block(state, data + offset);
        offset += 64U;
    }

    // 尾部：原文剩余 + 0x80 + 0x00 填充 + 64 位小端比特长度
    std::uint8_t tail[128] = {};
    const std::size_t rest = length - offset;
    if (rest > 0) {
        std::memcpy(tail, data + offset, rest);
    }
    tail[rest] = 0x80U;
    const std::size_t padded = (rest + 1U + 8U <= 64U) ? 64U : 128U;
    const std::uint64_t bits = static_cast<std::uint64_t>(length) * 8U;
    for (std::size_t i = 0; i < 8U; ++i) {
        tail[padded - 8U + i] = static_cast<std::uint8_t>((bits >> (8U * i)) & 0xFFU);
    }
    md5_block(state, tail);
    if (padded == 128U) {
        md5_block(state, tail + 64U);
    }

    for (std::size_t i = 0; i < 4U; ++i) {
        for (std::size_t j = 0; j < 4U; ++j) {
            out[i * 4U + j] = static_cast<std::uint8_t>((state[i] >> (8U * j)) & 0xFFU);
        }
    }
}

// ---------------------------------------------------------------------------
//  离线 UUID
// ---------------------------------------------------------------------------
constexpr char kOfflinePrefix[] = "OfflinePlayer:";
constexpr std::size_t kOfflinePrefixLength = sizeof(kOfflinePrefix) - 1U;  // 不含 '\0'

// ---------------------------------------------------------------------------
//  字节数组编码（MC 线缆 byte[] = VarInt 长度 + 原始字节）
// ---------------------------------------------------------------------------
void append_byte_array(WriteBuffer& out, const std::uint8_t* data, std::size_t len) {
    out.append_varint(static_cast<std::int32_t>(len));
    if (data != nullptr && len > 0) {
        out.append(data, len);
    }
}

// Encryption Response 里单个字节数组的上限：RSA-1024 密文恰好 128 字节，
// 这里留到 256 仍能覆盖任何合法实现，同时挡住恶意超大分配。
constexpr std::size_t kMaxEncryptedPayloadBytes = 256U;

// ---------------------------------------------------------------------------
//  玩家注册表（进程内、线程安全）
// ---------------------------------------------------------------------------
struct PlayerEntry {
    std::string name;
    std::uint8_t uuid[16] = {};
};

struct PlayerRegistry {
    std::mutex mutex;
    std::array<PlayerEntry, kMaxRegisteredPlayers> entries{};
    std::size_t count = 0;  // 受 mutex 保护
};

PlayerRegistry& player_registry() {
    // 函数内 static：C++11 起初始化线程安全，且避免跨 TU 的静态初始化顺序问题。
    static PlayerRegistry registry;
    return registry;
}

}  // namespace

// ---------------------------------------------------------------------------
//  用户名 / 离线 UUID
// ---------------------------------------------------------------------------
bool login_name_valid(const char* name) noexcept {
    if (name == nullptr) {
        return false;
    }
    std::size_t length = 0;
    for (const char* cursor = name; *cursor != '\0'; ++cursor) {
        const char ch = *cursor;
        const bool allowed = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') ||
                             (ch >= '0' && ch <= '9') || ch == '_';
        if (!allowed) {
            return false;
        }
        if (++length > kMaxPlayerNameLength) {
            return false;
        }
    }
    return length > 0;
}

bool login_name_valid(const std::string& name) noexcept {
    // 注意：不能用 login_name_valid(name.c_str()) —— std::string 可以内嵌 '\0'，
    // 那样会漏掉 NUL 之后的字节。这里逐字节校验整个 string。
    if (name.empty() || name.size() > kMaxPlayerNameLength) {
        return false;
    }
    for (const char ch : name) {
        const bool allowed = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') ||
                             (ch >= '0' && ch <= '9') || ch == '_';
        if (!allowed) {
            return false;
        }
    }
    return true;
}

int mc_net_offline_uuid(const char* name, std::uint8_t out[16]) {
    if (out == nullptr) {
        return -1;
    }
    if (!login_name_valid(name)) {
        return -2;
    }
    const std::size_t name_length = std::strlen(name);
    // 14 + 16 = 30 字节，远小于 64，栈上定长缓冲足够。
    std::uint8_t message[kOfflinePrefixLength + kMaxPlayerNameLength] = {};
    std::memcpy(message, kOfflinePrefix, kOfflinePrefixLength);
    std::memcpy(message + kOfflinePrefixLength, name, name_length);

    md5_hash(message, kOfflinePrefixLength + name_length, out);
    // Java UUID.nameUUIDFromBytes：版本位 = 3，变体位 = RFC 4122（0b10xxxxxx）。
    out[6] = static_cast<std::uint8_t>((out[6] & 0x0FU) | 0x30U);
    out[8] = static_cast<std::uint8_t>((out[8] & 0x3FU) | 0x80U);
    return 0;
}

// ---------------------------------------------------------------------------
//  Login Start 解析 / Login Success 生成
// ---------------------------------------------------------------------------
bool login_start_parse(const PacketView& packet, LoginStartInfo& out, std::string& error) {
    if (packet.id != kPacketIdLoginStart) {
        error = "packet id 不是 Login Start(0x00)";
        return false;
    }
    Reader reader(packet.payload, packet.length);

    std::string name;
    const CodecError name_error = reader.read_string(name, kMaxLoginNameWireBytes);
    if (name_error != CodecError::none) {
        error = (name_error == CodecError::truncated)
                    ? "Name(String) 字段被截断"
                    : "Name(String) 字段非法（长度超上限或不是合法 UTF-8）";
        return false;
    }

    LoginStartInfo parsed;
    parsed.name = std::move(name);
    const std::size_t remaining = reader.remaining();
    if (remaining == 16U) {  // 767 格式：Name + UUID(16B)
        const std::uint8_t* uuid_bytes = nullptr;
        if (reader.read_bytes(16U, uuid_bytes) != CodecError::none || uuid_bytes == nullptr) {
            error = "UUID(16B) 字段被截断";
            return false;
        }
        std::memcpy(parsed.client_uuid, uuid_bytes, 16U);
        parsed.has_client_uuid = true;
    } else if (remaining != 0U) {
        // 1..15 = 截断的 UUID；>16 = 多余字节。两者都不接受：
        // 不做"猜测式"容错，避免把畸形输入当合法登录放行。
        error = "Login Start 尾部长度非法（期望 0 或 16 字节的 UUID 字段，实际 " +
                std::to_string(remaining) + " 字节）";
        return false;
    }
    out = std::move(parsed);
    return true;
}

void append_login_success(WriteBuffer& out, const std::uint8_t uuid[16],
                          const std::string& name) {
    WriteBuffer body;
    if (uuid != nullptr) {
        body.append(uuid, 16U);
    } else {
        const std::uint8_t zero_uuid[16] = {};
        body.append(zero_uuid, sizeof(zero_uuid));
    }
    body.append_string(name);
    body.append_varint(0);  // Number Of Properties（离线模式无皮肤属性）
    packet_append(out, kPacketIdLoginSuccess, body.raw());
}

// ---------------------------------------------------------------------------
//  LOGIN 加密 / 压缩包（协议 774）
// ---------------------------------------------------------------------------
void append_login_encryption_request(WriteBuffer& out, const std::string& server_id,
                                     const std::uint8_t* public_key, std::size_t public_key_len,
                                     const std::uint8_t* verify_token, std::size_t verify_token_len,
                                     bool should_authenticate) {
    WriteBuffer body;
    body.append_string(server_id);
    append_byte_array(body, public_key, public_key_len);
    append_byte_array(body, verify_token, verify_token_len);
    body.append_u8(should_authenticate ? 1U : 0U);  // 774：Bool shouldAuthenticate
    packet_append(out, kPacketIdLoginEncryptionRequest, body.raw());
}

void append_login_set_compression(WriteBuffer& out, std::int32_t threshold) {
    WriteBuffer body;
    body.append_varint(threshold);  // VarInt（负数 = 禁用）
    packet_append(out, kPacketIdLoginSetCompression, body.raw());
}

bool login_encryption_response_parse(const PacketView& packet, LoginEncryptionResponse& out,
                                     std::string& error) {
    if (packet.id != kPacketIdLoginEncryptionResponse) {
        error = "packet id 不是 Encryption Response(0x01)";
        return false;
    }
    Reader reader(packet.payload, packet.length);

    std::int32_t secret_len = 0;
    if (reader.read_varint(secret_len) != CodecError::none || secret_len <= 0 ||
        static_cast<std::size_t>(secret_len) > kMaxEncryptedPayloadBytes) {
        error = "encryptedSecret 长度非法";
        return false;
    }
    const std::uint8_t* secret = nullptr;
    if (reader.read_bytes(static_cast<std::size_t>(secret_len), secret) != CodecError::none ||
        secret == nullptr) {
        error = "encryptedSecret 字段被截断";
        return false;
    }

    std::int32_t challenge_len = 0;
    if (reader.read_varint(challenge_len) != CodecError::none || challenge_len <= 0 ||
        static_cast<std::size_t>(challenge_len) > kMaxEncryptedPayloadBytes) {
        error = "encryptedChallenge 长度非法";
        return false;
    }
    const std::uint8_t* challenge = nullptr;
    if (reader.read_bytes(static_cast<std::size_t>(challenge_len), challenge) != CodecError::none ||
        challenge == nullptr) {
        error = "encryptedChallenge 字段被截断";
        return false;
    }
    if (!reader.empty()) {
        error = "Encryption Response 尾部有多余字节";
        return false;
    }

    LoginEncryptionResponse parsed;
    parsed.encrypted_secret.assign(secret, secret + secret_len);
    parsed.encrypted_challenge.assign(challenge, challenge + challenge_len);
    out = std::move(parsed);
    return true;
}

// ---------------------------------------------------------------------------
//  玩家注册表 API
// ---------------------------------------------------------------------------
int mc_net_player_register(const char* name, const std::uint8_t uuid[16]) {
    return mc_net_player_register_limited(name, uuid, -1);
}

int mc_net_player_register_limited(const char* name, const std::uint8_t uuid[16],
                                   std::int32_t max_players) {
    if (name == nullptr || uuid == nullptr || !login_name_valid(name)) {
        return -3;
    }
    PlayerRegistry& registry = player_registry();
    std::lock_guard<std::mutex> guard(registry.mutex);
    for (std::size_t i = 0; i < registry.count; ++i) {
        if (registry.entries[i].name == name) {
            return -1;  // 重名（进程内在线的同名玩家）
        }
    }
    if (max_players >= 0 && registry.count >= static_cast<std::size_t>(max_players)) {
        return -4;
    }
    if (registry.count >= kMaxRegisteredPlayers) {
        return -2;  // 满
    }
    PlayerEntry& entry = registry.entries[registry.count];
    entry.name = name;
    std::memcpy(entry.uuid, uuid, 16U);
    ++registry.count;
    return 0;
}

int mc_net_player_unregister(const char* name) {
    if (name == nullptr || !login_name_valid(name)) {
        return -3;
    }
    PlayerRegistry& registry = player_registry();
    std::lock_guard<std::mutex> guard(registry.mutex);
    for (std::size_t i = 0; i < registry.count; ++i) {
        if (registry.entries[i].name != name) {
            continue;
        }
        // 后位前移，保持数组紧凑（上限 64，O(n) 可接受）
        for (std::size_t j = i + 1U; j < registry.count; ++j) {
            registry.entries[j - 1U] = std::move(registry.entries[j]);
        }
        registry.entries[registry.count - 1U] = PlayerEntry{};
        --registry.count;
        return 0;
    }
    return -1;
}

int mc_net_player_count(void) {
    PlayerRegistry& registry = player_registry();
    std::lock_guard<std::mutex> guard(registry.mutex);
    return static_cast<int>(registry.count);
}

}  // namespace mc::net
