// ============================================================================
//  native/src/net/join_game.cpp —— Join Game / Synchronize Player Position 编码器
//
//  实现要点：
//    1. 先按协议 774（1.21.11）字段表（Clientbound Login(play) +
//       CommonPlayerSpawnInfo，含 1.21.11 新增的 Sea Level）精确算出所需字节
//       数（VarInt 长度用 varint_size 算），cap 不足直接返回 -2 且不写任何
//       字节，避免"半个包"污染缓冲；
//    2. 写入阶段每个字段都经 Writer 的 cap 边界检查（ensure），即使预检逻辑
//       有朝一日改错也不会越界写；
//    3. 大端序严格：i32/i64/f64/f32 一律取二进制位模式后按高字节在前写出；
//    4. VarInt 复用 native/src/net/varint.h（varint_size / varint_write），
//       不重复实现；
//    5. 不支持的维度数（<1 或 >3）明确返回 -3，字段越界返回 -4，绝不悄悄
//       填 0 假装成功。
//
//  字段顺序/含义见 join_game.h 文件头（已按本地 Paper 1.21.11 jar 字节码核对）。
// ============================================================================
#include "join_game.h"
#include "sha256_bytes.h"

#include <cmath>
#include <cstring>

#include "varint.h"

namespace {

// ---------------------------------------------------------------------------
//  固定维度名表（协议 Identifier = VarInt 字节长度 + UTF-8；不含 '\0'）
// ---------------------------------------------------------------------------
constexpr char kOverworldName[] = "minecraft:overworld";
constexpr char kNetherName[] = "minecraft:the_nether";
constexpr char kEndName[] = "minecraft:the_end";

struct DimensionName {
    const char* data;
    std::size_t length;
};

constexpr DimensionName kDimensionNames[MC_NET_JOIN_GAME_MAX_DIMENSIONS] = {
    {kOverworldName, sizeof(kOverworldName) - 1U},
    {kNetherName, sizeof(kNetherName) - 1U},
    {kEndName, sizeof(kEndName) - 1U},
};

static_assert(kDimensionNames[0].length == 19U, "\"minecraft:overworld\" 必须是 19 字节");
static_assert(kDimensionNames[1].length == 20U, "\"minecraft:the_nether\" 必须是 20 字节");
static_assert(kDimensionNames[2].length == 17U, "\"minecraft:the_end\" 必须是 17 字节");
static_assert(sizeof(float) == 4U, "协议 f32 需要 4 字节 IEEE-754 float");
static_assert(sizeof(double) == 8U, "协议 f64 需要 8 字节 IEEE-754 double");

// 当前维度默认 overworld：Dimension Type registry id = 0，Dimension Name 见上。
constexpr std::uint32_t kOverworldDimensionTypeId = 0U;

// B2：当前维度名（0=overworld / 1=the_nether / 2=the_end）；越界回退 overworld。
const DimensionName& current_dimension_name(const mc_join_game_params& p) noexcept {
    const int index = (p.dimension_index >= 0 && p.dimension_index <= 2)
                          ? p.dimension_index : 0;
    return kDimensionNames[static_cast<std::size_t>(index)];
}

constexpr std::size_t kCurrentDimensionMaxNameLength = 20U;  // the_nether

// 最坏情况下 Join Game payload 的精确字节数（用于 static_assert 锁死上界宏）：
//   4(Entity ID) + 1(Hardcore) + 1(Dimension Count ≤ 3)
//   + (1+19) + (1+20) + (1+17)（3 个固定维度名）
//   + 3×5（max/view/sim 取 INT32_MAX）
//   + 3（Reduced/Respawn/Limited Crafting）
//   + 1（Dimension Type = 0）
//   + (1+19)（当前维度名 overworld）
//   + 8（Hashed Seed）
//   + 1 + 1（Game Mode / Previous Game Mode）
//   + 3（Is Debug / Is Flat / Has Death Location）
//   + 1（Portal Cooldown = 0）
//   + 5（Sea Level 取 INT32_MAX）
//   + 1（Enforces Secure Chat）
constexpr std::size_t kJoinGameWorstBytes =
    4U + 1U + 1U
    + (1U + kDimensionNames[0].length) + (1U + kDimensionNames[1].length) +
    (1U + kDimensionNames[2].length)
    + 3U * 5U
    + 3U
    + 1U
    + (1U + kCurrentDimensionMaxNameLength)
    + 8U
    + 2U
    + 3U
    + 1U
    + 5U
    + 1U;

static_assert(kJoinGameWorstBytes == 125U, "Join Game 最坏字节数应为 125（3 维度平坦默认 113）");
// Four spare bytes each for dimension type ID and cooldown, plus the largest
// supported GlobalPos (one-byte string length, dimension key and packed xyz).
static_assert(kJoinGameWorstBytes + 8U + 1U + kCurrentDimensionMaxNameLength + 8U <=
              mc::net::kJoinGameWithDeathMaxBytes);
static_assert(kJoinGameWorstBytes <= static_cast<std::size_t>(MC_NET_JOIN_GAME_MAX_BYTES),
              "MC_NET_JOIN_GAME_MAX_BYTES 必须覆盖最坏情况 payload");

// Synchronize Player Position（协议 774）最坏字节数：
//   VarInt teleport_id(INT32_MAX = 5) + Position(24) + DeltaMovement(24) +
//   yRot/xRot(8) + relatives(4) = 65。
constexpr std::size_t kSyncPositionWorstBytes = 5U + 60U;
static_assert(kSyncPositionWorstBytes <= static_cast<std::size_t>(MC_NET_SYNC_POSITION_MAX_BYTES),
              "MC_NET_SYNC_POSITION_MAX_BYTES 必须覆盖最坏情况 payload");

// ---------------------------------------------------------------------------
//  带边界检查的大端序写入器
// ---------------------------------------------------------------------------
class Writer {
public:
    Writer(std::uint8_t* out, std::size_t cap) noexcept : out_(out), cap_(cap) {}

    bool ok() const noexcept { return ok_; }
    std::size_t size() const noexcept { return pos_; }

    void u8(std::uint8_t value) noexcept {
        if (!ensure(1U)) {
            return;
        }
        out_[pos_++] = value;
    }

    void bytes(const void* data, std::size_t length) noexcept {
        if (!ensure(length)) {
            return;
        }
        if (length != 0U) {
            std::memcpy(out_ + pos_, data, length);
        }
        pos_ += length;
    }

    // i32 (BE)：按无符号位模式写，负数 = 其补码（协议 Int 就是补码大端）。
    void be32(std::uint32_t value) noexcept {
        if (!ensure(4U)) {
            return;
        }
        out_[pos_++] = static_cast<std::uint8_t>((value >> 24U) & 0xFFU);
        out_[pos_++] = static_cast<std::uint8_t>((value >> 16U) & 0xFFU);
        out_[pos_++] = static_cast<std::uint8_t>((value >> 8U) & 0xFFU);
        out_[pos_++] = static_cast<std::uint8_t>(value & 0xFFU);
    }

    void be64(std::uint64_t value) noexcept {
        if (!ensure(8U)) {
            return;
        }
        for (unsigned shift = 56U;; shift -= 8U) {
            out_[pos_++] = static_cast<std::uint8_t>((value >> shift) & 0xFFU);
            if (shift == 0U) {
                break;
            }
        }
    }

    // f32 / f64：取 IEEE-754 位模式后按 BE 写出（不经过中间浮点运算，逐位保真）。
    void f32(float value) noexcept {
        std::uint32_t bits = 0;
        std::memcpy(&bits, &value, sizeof(bits));
        be32(bits);
    }

    void f64(double value) noexcept {
        std::uint64_t bits = 0;
        std::memcpy(&bits, &value, sizeof(bits));
        be64(bits);
    }

    // VarInt：复用 varint.h 的编码（补码语义无符号 32 位）。
    void varint(std::uint32_t value) noexcept {
        const std::size_t needed = mc::net::varint_size(value);
        if (!ensure(needed)) {
            return;
        }
        const std::size_t written = mc::net::varint_write(value, out_ + pos_, cap_ - pos_);
        if (written != needed) {  // 理论上不可达：ensure 已按 varint_size 预检
            ok_ = false;
            return;
        }
        pos_ += written;
    }

private:
    bool ensure(std::size_t length) noexcept {
        if (out_ == nullptr || length > cap_ - pos_) {
            ok_ = false;
            return false;
        }
        return true;
    }

    std::uint8_t* out_ = nullptr;
    std::size_t cap_ = 0;
    std::size_t pos_ = 0;
    bool ok_ = true;
};

// 布尔字段按 C 语义归一化为 0/1（协议 Boolean 只允许 0/1）。
constexpr std::uint8_t bool_byte(std::int8_t value) noexcept {
    return value != 0 ? static_cast<std::uint8_t>(1U) : static_cast<std::uint8_t>(0U);
}

// ---------------------------------------------------------------------------
//  vanilla SpawnInfo.hashedSeed = BiomeManager.obfuscateSeed(levelSeed)
//
//  Paper 1.21.11 反汇编：BiomeManager.obfuscateSeed ->
//    Guava Hashing.sha256().hashLong(seed).asLong()。
//  实测核对的 Guava 语义：
//    · hashLong(seed)：seed 按 8 字节**小端**写入 SHA-256 输入；
//    · asLong()：摘要**前 8 字节按小端**读成 int64。
//  真实 Paper 抓包核对：levelSeed=1234567890 -> hashedSeed=7304622306158335831
//  （Join Game 里按 i64 BE 写成 65 5f 3b 49 30 f6 57 57，与抓包字节一致）。
//  注意：这不是 vanilla 世界种子的直接值，也不是 CRC/xxhash；必须是 SHA-256。
// ---------------------------------------------------------------------------
constexpr std::uint32_t kSha256RoundConstants[64] = {
    0x428a2f98U, 0x71374491U, 0xb5c0fbcfU, 0xe9b5dba5U, 0x3956c25bU, 0x59f111f1U,
    0x923f82a4U, 0xab1c5ed5U, 0xd807aa98U, 0x12835b01U, 0x243185beU, 0x550c7dc3U,
    0x72be5d74U, 0x80deb1feU, 0x9bdc06a7U, 0xc19bf174U, 0xe49b69c1U, 0xefbe4786U,
    0x0fc19dc6U, 0x240ca1ccU, 0x2de92c6fU, 0x4a7484aaU, 0x5cb0a9dcU, 0x76f988daU,
    0x983e5152U, 0xa831c66dU, 0xb00327c8U, 0xbf597fc7U, 0xc6e00bf3U, 0xd5a79147U,
    0x06ca6351U, 0x14292967U, 0x27b70a85U, 0x2e1b2138U, 0x4d2c6dfcU, 0x53380d13U,
    0x650a7354U, 0x766a0abbU, 0x81c2c92eU, 0x92722c85U, 0xa2bfe8a1U, 0xa81a664bU,
    0xc24b8b70U, 0xc76c51a3U, 0xd192e819U, 0xd6990624U, 0xf40e3585U, 0x106aa070U,
    0x19a4c116U, 0x1e376c08U, 0x2748774cU, 0x34b0bcb5U, 0x391c0cb3U, 0x4ed8aa4aU,
    0x5b9cca4fU, 0x682e6ff3U, 0x748f82eeU, 0x78a5636fU, 0x84c87814U, 0x8cc70208U,
    0x90befffaU, 0xa4506cebU, 0xbef9a3f7U, 0xc67178f2U,
};

inline std::uint32_t rotr32(std::uint32_t value, unsigned count) noexcept {
    return (value >> count) | (value << (32U - count));
}

void sha256_compress(std::uint32_t state[8], const std::uint8_t block[64]) noexcept {
    std::uint32_t w[64];
    for (unsigned i = 0; i < 16U; ++i) {
        w[i] = (static_cast<std::uint32_t>(block[i * 4U]) << 24U) |
               (static_cast<std::uint32_t>(block[i * 4U + 1U]) << 16U) |
               (static_cast<std::uint32_t>(block[i * 4U + 2U]) << 8U) |
               static_cast<std::uint32_t>(block[i * 4U + 3U]);
    }
    for (unsigned i = 16U; i < 64U; ++i) {
        const std::uint32_t s0 =
            rotr32(w[i - 15U], 7U) ^ rotr32(w[i - 15U], 18U) ^ (w[i - 15U] >> 3U);
        const std::uint32_t s1 =
            rotr32(w[i - 2U], 17U) ^ rotr32(w[i - 2U], 19U) ^ (w[i - 2U] >> 10U);
        w[i] = w[i - 16U] + s0 + w[i - 7U] + s1;
    }
    std::uint32_t a = state[0];
    std::uint32_t b = state[1];
    std::uint32_t c = state[2];
    std::uint32_t d = state[3];
    std::uint32_t e = state[4];
    std::uint32_t f = state[5];
    std::uint32_t g = state[6];
    std::uint32_t h = state[7];
    for (unsigned i = 0; i < 64U; ++i) {
        const std::uint32_t s1 = rotr32(e, 6U) ^ rotr32(e, 11U) ^ rotr32(e, 25U);
        const std::uint32_t ch = (e & f) ^ (~e & g);
        const std::uint32_t temp1 = h + s1 + ch + kSha256RoundConstants[i] + w[i];
        const std::uint32_t s0 = rotr32(a, 2U) ^ rotr32(a, 13U) ^ rotr32(a, 22U);
        const std::uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
        const std::uint32_t temp2 = s0 + maj;
        h = g;
        g = f;
        f = e;
        e = d + temp1;
        d = c;
        c = b;
        b = a;
        a = temp1 + temp2;
    }
    state[0] += a;
    state[1] += b;
    state[2] += c;
    state[3] += d;
    state[4] += e;
    state[5] += f;
    state[6] += g;
    state[7] += h;
}

void sha256(const std::uint8_t* data, std::size_t length, std::uint8_t out[32]) noexcept {
    std::uint32_t state[8] = {
        0x6a09e667U, 0xbb67ae85U, 0x3c6ef372U, 0xa54ff53aU,
        0x510e527fU, 0x9b05688cU, 0x1f83d9abU, 0x5be0cd19U,
    };
    std::size_t offset = 0;
    while (length - offset >= 64U) {
        sha256_compress(state, data + offset);
        offset += 64U;
    }
    // 尾部填充：1 个 0x80 字节 + 0 padding + 64 位大端比特长度。
    // rest <= 55 时总尾块 64 字节，否则 128 字节（长度字段落在第二个块末尾）。
    std::uint8_t tail[128] = {};
    const std::size_t rest = length - offset;
    if (rest != 0U) {
        std::memcpy(tail, data + offset, rest);
    }
    tail[rest] = 0x80U;
    const std::size_t padded = (rest + 1U <= 56U) ? 64U : 128U;
    const std::uint64_t bit_length = static_cast<std::uint64_t>(length) * 8U;
    for (unsigned i = 0; i < 8U; ++i) {
        tail[padded - 1U - static_cast<std::size_t>(i)] =
            static_cast<std::uint8_t>((bit_length >> (8U * i)) & 0xFFU);
    }
    sha256_compress(state, tail);
    if (padded == 128U) {
        sha256_compress(state, tail + 64U);
    }
    for (unsigned i = 0; i < 8U; ++i) {
        out[i * 4U] = static_cast<std::uint8_t>((state[i] >> 24U) & 0xFFU);
        out[i * 4U + 1U] = static_cast<std::uint8_t>((state[i] >> 16U) & 0xFFU);
        out[i * 4U + 2U] = static_cast<std::uint8_t>((state[i] >> 8U) & 0xFFU);
        out[i * 4U + 3U] = static_cast<std::uint8_t>(state[i] & 0xFFU);
    }
}

// vanilla BiomeManager.obfuscateSeed(levelSeed)（Guava hashLong/asLong 语义）。
std::int64_t obfuscate_seed(std::int64_t level_seed) noexcept {
    std::uint8_t input[8];
    const std::uint64_t seed_bits = static_cast<std::uint64_t>(level_seed);
    for (unsigned i = 0; i < 8U; ++i) {  // seed 按小端写入散列输入
        input[i] = static_cast<std::uint8_t>((seed_bits >> (8U * i)) & 0xFFU);
    }
    std::uint8_t digest[32] = {};
    sha256(input, sizeof(input), digest);
    std::uint64_t value = 0;
    for (unsigned i = 0; i < 8U; ++i) {  // 摘要前 8 字节按小端读成 long
        value |= static_cast<std::uint64_t>(digest[i]) << (8U * i);
    }
    return static_cast<std::int64_t>(value);
}

// ---------------------------------------------------------------------------
//  Join Game
// ---------------------------------------------------------------------------
int validate_join_game(const mc_join_game_params& p) noexcept {
    // vanilla 实体 ID 为正；0/负值没有合法语义，直接拒绝而不是编码出去。
    if (p.entity_id <= 0) {
        return MC_JOIN_GAME_ERR_INVALID;
    }
    // 维度名来自固定表：只支持 1..MC_NET_JOIN_GAME_MAX_DIMENSIONS 个。
    if (p.dimension_count < 1 ||
        p.dimension_count > static_cast<std::int32_t>(MC_NET_JOIN_GAME_MAX_DIMENSIONS)) {
        return MC_JOIN_GAME_ERR_UNSUPPORTED;
    }
    // Game Mode：0..3；Previous Game Mode：-1 表示无，其余 0..3。
    if (p.gamemode > 3) {  // uint8_t → int 提升后比较
        return MC_JOIN_GAME_ERR_INVALID;
    }
    if (p.previous_gamemode < -1 || p.previous_gamemode > 3) {
        return MC_JOIN_GAME_ERR_INVALID;
    }
    // 这三个字段是 VarInt，负值会编码成 5 字节的巨量无符号数，必须拒绝。
    if (p.max_players < 0 || p.view_distance < 0 || p.simulation_distance < 0) {
        return MC_JOIN_GAME_ERR_INVALID;
    }
    if (p.dimension_type_id < 0 || p.dimension_index < 0 || p.dimension_index > 2) {
        return MC_JOIN_GAME_ERR_INVALID;
    }
    return MC_JOIN_GAME_OK;
}

std::size_t join_game_size(const mc_join_game_params& p) noexcept {
    const auto dimension_count = static_cast<std::size_t>(p.dimension_count);
    std::size_t n = 0;
    n += 4U;  // 1.  Entity ID (i32)
    n += 1U;  // 2.  Is Hardcore (bool)
    n += mc::net::varint_size(static_cast<std::uint32_t>(p.dimension_count));  // 3.
    for (std::size_t i = 0; i < dimension_count; ++i) {  // 4. Dimension Names[]
        n += mc::net::varint_size(static_cast<std::uint32_t>(kDimensionNames[i].length));
        n += kDimensionNames[i].length;
    }
    n += mc::net::varint_size(static_cast<std::uint32_t>(p.max_players));           // 5.
    n += mc::net::varint_size(static_cast<std::uint32_t>(p.view_distance));         // 6.
    n += mc::net::varint_size(static_cast<std::uint32_t>(p.simulation_distance));   // 7.
    n += 1U;  // 8.  Reduced Debug Info (bool)
    n += 1U;  // 9.  Enable Respawn Screen (bool)
    n += 1U;  // 10. Do Limited Crafting (bool)
    const std::uint32_t dimension_type = p.dimension_type_id >= 0
        ? static_cast<std::uint32_t>(p.dimension_type_id) : kOverworldDimensionTypeId;
    const DimensionName& current_dim = current_dimension_name(p);
    n += mc::net::varint_size(dimension_type);  // 11. Dimension Type
    n += mc::net::varint_size(static_cast<std::uint32_t>(current_dim.length));  // 12.
    n += current_dim.length;
    n += 8U;  // 13. Hashed Seed (i64)
    n += 1U;  // 14. Game Mode (u8)
    n += 1U;  // 15. Previous Game Mode (i8)
    n += 1U;  // 16. Is Debug (bool)
    n += 1U;  // 17. Is Flat (bool)
    n += 1U;  // 18. Has Death Location (optional payload sized by the caller)
    n += mc::net::varint_size(0U);  // 19. Portal Cooldown (VarInt = 0)
    n += mc::net::varint_size(static_cast<std::uint32_t>(p.sea_level));  // 20. Sea Level
    n += 1U;  // 21. Enforces Secure Chat (bool)
    return n;
}

// ---------------------------------------------------------------------------
//  Synchronize Player Position
// ---------------------------------------------------------------------------
int validate_sync_position(double x, double y, double z, float yaw, float pitch,
                           std::int32_t teleport_id) noexcept {
    // NaN/Inf 不是合法坐标/角度（客户端会直接判包非法）。
    if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z) ||
        !std::isfinite(yaw) || !std::isfinite(pitch)) {
        return MC_JOIN_GAME_ERR_INVALID;
    }
    // Teleport ID 是 VarInt，且语义上非负（客户端原样回传）。
    if (teleport_id < 0) {
        return MC_JOIN_GAME_ERR_INVALID;
    }
    return MC_JOIN_GAME_OK;
}

std::size_t sync_position_size(std::int32_t teleport_id) noexcept {
    std::size_t n = 0;
    n += mc::net::varint_size(static_cast<std::uint32_t>(teleport_id));  // Teleport ID
    n += 3U * 8U;  // Position (Vec3: x, y, z；f64)
    n += 3U * 8U;  // Delta Movement (Vec3: dx, dy, dz；f64，本实现固定 0)
    n += 2U * 4U;  // yRot, xRot (f32)
    n += 4U;       // Relatives 位掩码（i32 BE；0 = 全部绝对坐标）
    return n;
}

}  // namespace

std::array<std::uint8_t, 32> mc::net::sha256_bytes(std::span<const std::uint8_t> bytes) noexcept {
    std::array<std::uint8_t, 32> digest{};
    sha256(bytes.data(), bytes.size(), digest.data());
    return digest;
}

// ===========================================================================
//  对外接口
// ===========================================================================
extern "C" int mc_net_encode_join_game(const mc_join_game_params* p, uint8_t* out,
                                       size_t cap, size_t* out_len) {
    return mc::net::encode_join_game_with_death(p, -1, 0, out, cap, out_len);
}

int mc::net::encode_join_game_with_death(const mc_join_game_params* p, int death_dimension,
                                         int64_t death_position, uint8_t* out,
                                         size_t cap, size_t* out_len, int32_t portal_cooldown) {
    if (out_len == nullptr) {
        return MC_JOIN_GAME_ERR_ARG;
    }
    *out_len = 0;
    if (p == nullptr) {
        return MC_JOIN_GAME_ERR_ARG;
    }

    const int status = validate_join_game(*p);
    if (status != MC_JOIN_GAME_OK) {
        return status;
    }

    // 1) 精确预检总长；cap 不足（或只查询大小）时一个字节都不写。
    if (death_dimension < -1 || death_dimension > 2 || portal_cooldown < 0) return MC_JOIN_GAME_ERR_INVALID;
    const auto* death = death_dimension < 0 ? nullptr : &kDimensionNames[death_dimension];
    const std::size_t required = join_game_size(*p) - 1U +
        mc::net::varint_size(static_cast<uint32_t>(portal_cooldown)) + (death ? 1U + death->length + 8U : 0U);
    if (out == nullptr || cap < required) {
        *out_len = required;
        return MC_JOIN_GAME_ERR_BUFFER;
    }

    // 2) 顺序写 payload（字段表见 join_game.h，协议 774）。
    Writer w(out, cap);
    // 1. Entity ID (i32 BE)
    w.be32(static_cast<std::uint32_t>(p->entity_id));
    // 2. Is Hardcore (bool)
    w.u8(bool_byte(p->hardcore));
    // 3. Dimension Count (VarInt)
    w.varint(static_cast<std::uint32_t>(p->dimension_count));
    // 4. Dimension Names (Identifier[])：固定表，数量 == dimension_count
    for (std::int32_t i = 0; i < p->dimension_count; ++i) {
        const DimensionName& name = kDimensionNames[static_cast<std::size_t>(i)];
        w.varint(static_cast<std::uint32_t>(name.length));
        w.bytes(name.data, name.length);
    }
    // 5. Max Players (VarInt)
    w.varint(static_cast<std::uint32_t>(p->max_players));
    // 6. View Distance (VarInt)
    w.varint(static_cast<std::uint32_t>(p->view_distance));
    // 7. Simulation Distance (VarInt)
    w.varint(static_cast<std::uint32_t>(p->simulation_distance));
    // 8. Reduced Debug Info (bool)
    w.u8(bool_byte(p->reduced_debug));
    // 9. Enable Respawn Screen (bool)
    w.u8(bool_byte(p->enable_respawn_screen));
    // 10. Do Limited Crafting (bool)
    w.u8(bool_byte(p->do_limited_crafting));
    // 11. Dimension Type (VarInt registry id；B2 支持 overworld/nether/end)
    w.varint(p->dimension_type_id >= 0
                 ? static_cast<std::uint32_t>(p->dimension_type_id)
                 : kOverworldDimensionTypeId);
    // 12. Dimension Name (Identifier)
    {
        const DimensionName& current_dim = current_dimension_name(*p);
        w.varint(static_cast<std::uint32_t>(current_dim.length));
        w.bytes(current_dim.data, current_dim.length);
    }
    // 13. Hashed Seed (i64 BE)
    w.be64(static_cast<std::uint64_t>(p->hashed_seed));
    // 14. Game Mode (u8)
    w.u8(p->gamemode);
    // 15. Previous Game Mode (i8)：-1 就是 0xFF（一个字节，不是 VarInt）
    w.u8(static_cast<std::uint8_t>(p->previous_gamemode));
    // 16. Is Debug (bool)
    w.u8(bool_byte(p->is_debug));
    // 17. Is Flat (bool)
    w.u8(bool_byte(p->is_flat));
    // 18. Optional GlobalPos identifying the last death, independent of spawn dimension.
    w.u8(death ? 1U : 0U);
    if (death) {
        w.varint(static_cast<std::uint32_t>(death->length));
        w.bytes(death->data, death->length);
        w.be64(static_cast<std::uint64_t>(death_position));
    }
    // 19. Remaining portal cooldown
    w.varint(static_cast<uint32_t>(portal_cooldown));
    // 20. Sea Level (VarInt)：1.21.11/774 新增；普通世界 63，平坦世界 -63
    //     （FlatLevelSource.getSeaLevel() 反汇编 = bipush -63；负值 5 字节补码）。
    w.varint(static_cast<std::uint32_t>(p->sea_level));
    // 21. Enforces Secure Chat (bool)
    w.u8(bool_byte(p->enforces_secure_chat));

    if (!w.ok()) {
        // 预检已保证不会走到这里；保守起见按缓冲不足处理且不报告"成功"。
        *out_len = required;
        return MC_JOIN_GAME_ERR_BUFFER;
    }
    if (w.size() != required) {
        *out_len = 0;
        return MC_JOIN_GAME_ERR_INTERNAL;
    }
    *out_len = w.size();
    return MC_JOIN_GAME_OK;
}

extern "C" int mc_net_encode_sync_position(double x, double y, double z, float yaw,
                                           float pitch, int32_t teleport_id,
                                           uint8_t* out, size_t cap, size_t* out_len) {
    return mc::net::encode_sync_position_velocity(x, y, z, yaw, pitch, teleport_id, 0, out, cap, out_len);
}

int mc::net::encode_sync_position_velocity(double x, double y, double z, float yaw, float pitch,
                                           int32_t teleport_id, uint32_t relatives,
                                           uint8_t* out, size_t cap, size_t* out_len) {
    if (out_len == nullptr) {
        return MC_JOIN_GAME_ERR_ARG;
    }
    *out_len = 0;

    if ((relatives & ~kVelocityRelatives) != 0) return MC_JOIN_GAME_ERR_ARG;
    const int status = validate_sync_position(x, y, z, yaw, pitch, teleport_id);
    if (status != MC_JOIN_GAME_OK) {
        return status;
    }

    const std::size_t required = sync_position_size(teleport_id);
    if (out == nullptr || cap < required) {
        *out_len = required;
        return MC_JOIN_GAME_ERR_BUFFER;
    }

    Writer w(out, cap);
    // ---- 协议 774 的 ClientboundPlayerPositionPacket 字段（反汇编确认）----
    //   1. Teleport ID              VarInt（客户端回 Teleport Confirm 必须原样带回）
    //   2. PositionMoveRotation.position      Vec3 (f64 x, y, z)
    //   3. PositionMoveRotation.deltaMovement Vec3 (f64 dx, dy, dz)
    //   4. PositionMoveRotation.yRot / xRot   f32
    //   5. relatives                i32 BE 位掩码（Relative.SET_STREAM_CODEC；
    //                                         0 = 全部绝对坐标，无相对位移/旋转）
    // 注意：与 1.21.1（767）旧格式不同 —— 旧格式是
    //   x,y,z(f64) + yaw,pitch(f32) + flags(u8) + teleport_id(VarInt) + dismount(bool)，
    //   774 把 flags 变成 relatives 位掩码、加入 deltaMovement，并去掉 dismount。
    w.varint(static_cast<std::uint32_t>(teleport_id));
    w.f64(x);
    w.f64(y);
    w.f64(z);
    // A component marked relative adds zero to the old velocity, retaining it.
    w.f64(0.0);
    w.f64(0.0);
    w.f64(0.0);
    w.f32(yaw);
    w.f32(pitch);
    w.be32(relatives);

    if (!w.ok()) {
        *out_len = required;
        return MC_JOIN_GAME_ERR_BUFFER;
    }
    if (w.size() != required) {
        *out_len = 0;
        return MC_JOIN_GAME_ERR_INTERNAL;
    }
    *out_len = w.size();
    return MC_JOIN_GAME_OK;
}

extern "C" int64_t mc_net_join_game_hashed_seed(int64_t level_seed) {
    return obfuscate_seed(level_seed);
}
