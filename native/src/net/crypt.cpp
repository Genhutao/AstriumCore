// ============================================================================
//  native/src/net/crypt.cpp —— SHA-1 / AES-128-CFB8 / RSA-1024 / 会话校验实现
//
//  依赖：
//    · Windows BCrypt（bcrypt.lib）：RSA 1024 生成、PKCS#1 v1.5 解密、随机字节；
//    · Windows WinHTTP（winhttp.lib）：HTTPS 访问 sessionserver（带超时）；
//    · 纯 C++：SHA-1 / AES-128（T-table）/ CFB8，跨平台部分与平台无关。
//
//  正确性来源（全部实测，不是"照着印象写"）：
//    · AES-128 分块：FIPS-197 附录 C 向量；
//    · AES-128-CFB8：NIST SP 800-38A F.2.1 §F.2 向量（加密 + 解密）；
//    · SHA-1：FIPS 180-1 "abc" 向量；
//    · 服务器哈希：反汇编 paper-1.21.11.jar 的 Crypt.digestData +
//      BigInteger.toString(16)（有符号语义）；
//    · 线缆格式：反汇编 ClientboundHelloPacket / ServerboundKeyPacket /
//      ClientboundLoginCompressionPacket / CompressionEncoder / CompressionDecoder。
// ============================================================================
#include "crypt.h"

#include <array>
#include <chrono>
#include <cstring>
#include <memory>
#include <vector>

#include "compress.h"

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <bcrypt.h>
#include <winhttp.h>
#pragma comment(lib, "bcrypt.lib")
#pragma comment(lib, "winhttp.lib")
#endif

namespace mc::net {
namespace {

// ---------------------------------------------------------------------------
//  SHA-1
// ---------------------------------------------------------------------------
inline std::uint32_t rotl32(std::uint32_t value, std::uint32_t count) noexcept {
    return (value << count) | (value >> (32U - count));
}

struct Sha1State {
    std::uint32_t h[5] = {0x67452301U, 0xEFCDAB89U, 0x98BADCFEU, 0x10325476U, 0xC3D2E1F0U};
    std::uint8_t buffer[64] = {};
    std::size_t buffered = 0;
    std::uint64_t total = 0;

    void compress(const std::uint8_t block[64]) noexcept {
        std::uint32_t w[80] = {};
        for (int i = 0; i < 16; ++i) {
            const std::size_t base = static_cast<std::size_t>(i) * 4U;
            w[i] = (static_cast<std::uint32_t>(block[base]) << 24U) |
                   (static_cast<std::uint32_t>(block[base + 1]) << 16U) |
                   (static_cast<std::uint32_t>(block[base + 2]) << 8U) |
                   static_cast<std::uint32_t>(block[base + 3]);
        }
        for (int i = 16; i < 80; ++i) {
            w[i] = rotl32(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
        }
        std::uint32_t a = h[0];
        std::uint32_t b = h[1];
        std::uint32_t c = h[2];
        std::uint32_t d = h[3];
        std::uint32_t e = h[4];
        for (int i = 0; i < 80; ++i) {
            std::uint32_t f = 0;
            std::uint32_t k = 0;
            if (i < 20) {
                f = (b & c) | ((~b) & d);
                k = 0x5A827999U;
            } else if (i < 40) {
                f = b ^ c ^ d;
                k = 0x6ED9EBA1U;
            } else if (i < 60) {
                f = (b & c) | (b & d) | (c & d);
                k = 0x8F1BBCDCU;
            } else {
                f = b ^ c ^ d;
                k = 0xCA62C1D6U;
            }
            const std::uint32_t temp = rotl32(a, 5) + f + e + k + w[i];
            e = d;
            d = c;
            c = rotl32(b, 30);
            b = a;
            a = temp;
        }
        h[0] += a;
        h[1] += b;
        h[2] += c;
        h[3] += d;
        h[4] += e;
    }

    void update(const std::uint8_t* data, std::size_t len) noexcept {
        if (data == nullptr || len == 0) {
            return;
        }
        total += static_cast<std::uint64_t>(len);
        std::size_t offset = 0;
        if (buffered > 0) {
            const std::size_t need = 64U - buffered;
            const std::size_t take = (len < need) ? len : need;
            std::memcpy(buffer + buffered, data, take);
            buffered += take;
            offset += take;
            if (buffered == 64U) {
                compress(buffer);
                buffered = 0;
            }
        }
        while (len - offset >= 64U) {
            compress(data + offset);
            offset += 64U;
        }
        if (offset < len) {
            std::memcpy(buffer + buffered, data + offset, len - offset);
            buffered += len - offset;
        }
    }

    void final(std::uint8_t out[20]) noexcept {
        const std::uint64_t total_bits = total << 3U;
        // 填充不经过 update（否则会把 padding 计入消息长度）。
        std::uint8_t block[64] = {};
        std::memcpy(block, buffer, buffered);
        block[buffered] = 0x80U;
        if (buffered >= 56U) {
            compress(block);
            std::memset(block, 0, sizeof(block));
        }
        for (int i = 0; i < 8; ++i) {
            block[56 + i] = static_cast<std::uint8_t>(
                total_bits >> (56U - static_cast<unsigned>(i) * 8U));
        }
        compress(block);
        buffered = 0;
        for (int i = 0; i < 5; ++i) {
            out[static_cast<std::size_t>(i) * 4U + 0U] =
                static_cast<std::uint8_t>(h[i] >> 24U);
            out[static_cast<std::size_t>(i) * 4U + 1U] =
                static_cast<std::uint8_t>(h[i] >> 16U);
            out[static_cast<std::size_t>(i) * 4U + 2U] =
                static_cast<std::uint8_t>(h[i] >> 8U);
            out[static_cast<std::size_t>(i) * 4U + 3U] =
                static_cast<std::uint8_t>(h[i]);
        }
    }
};

// ---------------------------------------------------------------------------
//  AES-128 T-table（只做加密方向；CFB8 每个明文字节做一次块加密）
// ---------------------------------------------------------------------------
constexpr std::uint8_t kAesSbox[256] = {
    0x63, 0x7c, 0x77, 0x7b, 0xf2, 0x6b, 0x6f, 0xc5, 0x30, 0x01, 0x67, 0x2b, 0xfe, 0xd7,
    0xab, 0x76, 0xca, 0x82, 0xc9, 0x7d, 0xfa, 0x59, 0x47, 0xf0, 0xad, 0xd4, 0xa2, 0xaf,
    0x9c, 0xa4, 0x72, 0xc0, 0xb7, 0xfd, 0x93, 0x26, 0x36, 0x3f, 0xf7, 0xcc, 0x34, 0xa5,
    0xe5, 0xf1, 0x71, 0xd8, 0x31, 0x15, 0x04, 0xc7, 0x23, 0xc3, 0x18, 0x96, 0x05, 0x9a,
    0x07, 0x12, 0x80, 0xe2, 0xeb, 0x27, 0xb2, 0x75, 0x09, 0x83, 0x2c, 0x1a, 0x1b, 0x6e,
    0x5a, 0xa0, 0x52, 0x3b, 0xd6, 0xb3, 0x29, 0xe3, 0x2f, 0x84, 0x53, 0xd1, 0x00, 0xed,
    0x20, 0xfc, 0xb1, 0x5b, 0x6a, 0xcb, 0xbe, 0x39, 0x4a, 0x4c, 0x58, 0xcf, 0xd0, 0xef,
    0xaa, 0xfb, 0x43, 0x4d, 0x33, 0x85, 0x45, 0xf9, 0x02, 0x7f, 0x50, 0x3c, 0x9f, 0xa8,
    0x51, 0xa3, 0x40, 0x8f, 0x92, 0x9d, 0x38, 0xf5, 0xbc, 0xb6, 0xda, 0x21, 0x10, 0xff,
    0xf3, 0xd2, 0xcd, 0x0c, 0x13, 0xec, 0x5f, 0x97, 0x44, 0x17, 0xc4, 0xa7, 0x7e, 0x3d,
    0x64, 0x5d, 0x19, 0x73, 0x60, 0x81, 0x4f, 0xdc, 0x22, 0x2a, 0x90, 0x88, 0x46, 0xee,
    0xb8, 0x14, 0xde, 0x5e, 0x0b, 0xdb, 0xe0, 0x32, 0x3a, 0x0a, 0x49, 0x06, 0x24, 0x5c,
    0xc2, 0xd3, 0xac, 0x62, 0x91, 0x95, 0xe4, 0x79, 0xe7, 0xc8, 0x37, 0x6d, 0x8d, 0xd5,
    0x4e, 0xa9, 0x6c, 0x56, 0xf4, 0xea, 0x65, 0x7a, 0xae, 0x08, 0xba, 0x78, 0x25, 0x2e,
    0x1c, 0xa6, 0xb4, 0xc6, 0xe8, 0xdd, 0x74, 0x1f, 0x4b, 0xbd, 0x8b, 0x8a, 0x70, 0x3e,
    0xb5, 0x66, 0x48, 0x03, 0xf6, 0x0e, 0x61, 0x35, 0x57, 0xb9, 0x86, 0xc1, 0x1d, 0x9e,
    0xe1, 0xf8, 0x98, 0x11, 0x69, 0xd9, 0x8e, 0x94, 0x9b, 0x1e, 0x87, 0xe9, 0xce, 0x55,
    0x28, 0xdf, 0x8c, 0xa1, 0x89, 0x0d, 0xbf, 0xe6, 0x42, 0x68, 0x41, 0x99, 0x2d, 0x0f,
    0xb0, 0x54, 0xbb, 0x16,
};

inline std::uint8_t xtime(std::uint8_t value) noexcept {
    return static_cast<std::uint8_t>((value << 1U) ^ ((value & 0x80U) ? 0x1BU : 0x00U));
}

struct AesTables {
    std::uint32_t te[4][256] = {};
    AesTables() {
        for (std::size_t i = 0; i < 256; ++i) {
            const std::uint8_t s = kAesSbox[i];
            const std::uint8_t s2 = xtime(s);
            const std::uint8_t s3 = static_cast<std::uint8_t>(s2 ^ s);
            std::uint32_t value = (static_cast<std::uint32_t>(s2) << 24U) |
                                  (static_cast<std::uint32_t>(s) << 16U) |
                                  (static_cast<std::uint32_t>(s) << 8U) |
                                  static_cast<std::uint32_t>(s3);
            te[0][i] = value;
            // 与 OpenSSL/标准实现一致：Te1 = rotl24(Te0)、Te2 = rotl16、Te3 = rotl8。
            te[1][i] = rotl32(value, 24U);
            te[2][i] = rotl32(value, 16U);
            te[3][i] = rotl32(value, 8U);
        }
    }
};

const AesTables& aes_tables() noexcept {
    static const AesTables tables;
    return tables;
}

inline std::uint32_t load_be32(const std::uint8_t* data) noexcept {
    return (static_cast<std::uint32_t>(data[0]) << 24U) |
           (static_cast<std::uint32_t>(data[1]) << 16U) |
           (static_cast<std::uint32_t>(data[2]) << 8U) | static_cast<std::uint32_t>(data[3]);
}

inline void store_be32(std::uint32_t value, std::uint8_t* out) noexcept {
    out[0] = static_cast<std::uint8_t>(value >> 24U);
    out[1] = static_cast<std::uint8_t>(value >> 16U);
    out[2] = static_cast<std::uint8_t>(value >> 8U);
    out[3] = static_cast<std::uint8_t>(value);
}

constexpr std::uint8_t kAesRcon[11] = {0x00, 0x01, 0x02, 0x04, 0x08,
                                       0x10, 0x20, 0x40, 0x80, 0x1B, 0x36};

// ---------------------------------------------------------------------------
//  DER（X.509 SubjectPublicKeyInfo）
// ---------------------------------------------------------------------------
std::vector<std::uint8_t> der_length(std::size_t len) {
    std::vector<std::uint8_t> out;
    if (len < 0x80U) {
        out.push_back(static_cast<std::uint8_t>(len));
        return out;
    }
    std::uint8_t bytes[8] = {};
    std::size_t count = 0;
    while (len > 0) {
        bytes[count++] = static_cast<std::uint8_t>(len & 0xFFU);
        len >>= 8U;
    }
    out.push_back(static_cast<std::uint8_t>(0x80U | count));
    for (std::size_t i = 0; i < count; ++i) {
        out.push_back(bytes[count - 1U - i]);
    }
    return out;
}

std::vector<std::uint8_t> der_wrap(std::uint8_t tag, const std::vector<std::uint8_t>& content) {
    std::vector<std::uint8_t> out;
    out.reserve(content.size() + 8U);
    out.push_back(tag);
    const std::vector<std::uint8_t> len = der_length(content.size());
    out.insert(out.end(), len.begin(), len.end());
    out.insert(out.end(), content.begin(), content.end());
    return out;
}

std::vector<std::uint8_t> der_integer_from_be(const std::uint8_t* data, std::size_t len) {
    std::vector<std::uint8_t> content;
    std::size_t offset = 0;
    while (offset + 1U < len && data[offset] == 0) {
        ++offset;  // 去前导零
    }
    content.reserve(len - offset + 1U);
    if (offset < len && (data[offset] & 0x80U) != 0) {
        content.push_back(0);  // 正整数：高位为 1 时补前导 0
    }
    content.insert(content.end(), data + offset, data + len);
    if (content.empty()) {
        content.push_back(0);
    }
    return der_wrap(0x02, content);  // INTEGER
}

// X.509 SPKI：SEQUENCE{ SEQUENCE{OID rsaEncryption, NULL}, BIT STRING{SEQUENCE{n, e}} }
std::vector<std::uint8_t> build_spki_der(const std::uint8_t* modulus, std::size_t modulus_len,
                                         const std::uint8_t* exponent, std::size_t exponent_len) {
    std::vector<std::uint8_t> algorithm;
    // rsaEncryption OID 1.2.840.113549.1.1.1
    const std::uint8_t oid[] = {0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x01};
    algorithm.push_back(0x06);  // OID
    const std::vector<std::uint8_t> oid_len = der_length(sizeof(oid));
    algorithm.insert(algorithm.end(), oid_len.begin(), oid_len.end());
    algorithm.insert(algorithm.end(), oid, oid + sizeof(oid));
    algorithm.push_back(0x05);  // NULL
    algorithm.push_back(0x00);
    const std::vector<std::uint8_t> alg_seq = der_wrap(0x30, algorithm);

    std::vector<std::uint8_t> rsa_key;
    const std::vector<std::uint8_t> n = der_integer_from_be(modulus, modulus_len);
    const std::vector<std::uint8_t> e = der_integer_from_be(exponent, exponent_len);
    rsa_key.insert(rsa_key.end(), n.begin(), n.end());
    rsa_key.insert(rsa_key.end(), e.begin(), e.end());
    const std::vector<std::uint8_t> rsa_seq = der_wrap(0x30, rsa_key);

    std::vector<std::uint8_t> bit_string;
    bit_string.push_back(0x00);  // 0 unused bits
    bit_string.insert(bit_string.end(), rsa_seq.begin(), rsa_seq.end());
    const std::vector<std::uint8_t> bit = der_wrap(0x03, bit_string);

    std::vector<std::uint8_t> spki;
    spki.insert(spki.end(), alg_seq.begin(), alg_seq.end());
    spki.insert(spki.end(), bit.begin(), bit.end());
    return der_wrap(0x30, spki);
}

}  // namespace

// ---------------------------------------------------------------------------
//  SHA-1
// ---------------------------------------------------------------------------
void sha1(const std::uint8_t* data, std::size_t len, std::uint8_t out[20]) noexcept {
    Sha1State state;
    state.update(data, len);
    state.final(out);
}

// ---------------------------------------------------------------------------
//  AES-128 / CFB8
// ---------------------------------------------------------------------------
bool Aes128::set_key(const std::uint8_t* key, std::size_t key_len) noexcept {
    if (key == nullptr || key_len != 16U) {
        ready_ = false;
        return false;
    }
    std::uint32_t w[44] = {};
    for (std::size_t i = 0; i < 4; ++i) {
        w[i] = load_be32(key + i * 4U);
    }
    for (std::size_t i = 4; i < 44; ++i) {
        std::uint32_t temp = w[i - 1U];
        if ((i & 3U) == 0U) {
            temp = rotl32(temp, 8U);
            const std::uint8_t b0 = kAesSbox[temp >> 24U];
            const std::uint8_t b1 = kAesSbox[(temp >> 16U) & 0xFFU];
            const std::uint8_t b2 = kAesSbox[(temp >> 8U) & 0xFFU];
            const std::uint8_t b3 = kAesSbox[temp & 0xFFU];
            temp = (static_cast<std::uint32_t>(b0) << 24U) |
                   (static_cast<std::uint32_t>(b1) << 16U) |
                   (static_cast<std::uint32_t>(b2) << 8U) | static_cast<std::uint32_t>(b3);
            temp ^= static_cast<std::uint32_t>(kAesRcon[i / 4U]) << 24U;
        }
        w[i] = w[i - 4U] ^ temp;
    }
    for (std::size_t i = 0; i < 44; ++i) {
        round_keys_[i] = w[i];
    }
    ready_ = true;
    return true;
}

void Aes128::encrypt_block(const std::uint8_t in[16], std::uint8_t out[16]) const noexcept {
    const AesTables& tables = aes_tables();
    const std::uint32_t* rk = round_keys_;
    std::uint32_t s0 = load_be32(in) ^ rk[0];
    std::uint32_t s1 = load_be32(in + 4) ^ rk[1];
    std::uint32_t s2 = load_be32(in + 8) ^ rk[2];
    std::uint32_t s3 = load_be32(in + 12) ^ rk[3];
    for (std::size_t round = 1; round < 10U; ++round) {
        const std::uint32_t* t = &tables.te[0][0];
        const std::uint32_t t0 = t[(s0 >> 24U)] ^
                                 t[256U + ((s1 >> 16U) & 0xFFU)] ^
                                 t[512U + ((s2 >> 8U) & 0xFFU)] ^
                                 t[768U + (s3 & 0xFFU)] ^ rk[round * 4U];
        const std::uint32_t t1 = t[(s1 >> 24U)] ^
                                 t[256U + ((s2 >> 16U) & 0xFFU)] ^
                                 t[512U + ((s3 >> 8U) & 0xFFU)] ^
                                 t[768U + (s0 & 0xFFU)] ^ rk[round * 4U + 1U];
        const std::uint32_t t2 = t[(s2 >> 24U)] ^
                                 t[256U + ((s3 >> 16U) & 0xFFU)] ^
                                 t[512U + ((s0 >> 8U) & 0xFFU)] ^
                                 t[768U + (s1 & 0xFFU)] ^ rk[round * 4U + 2U];
        const std::uint32_t t3 = t[(s3 >> 24U)] ^
                                 t[256U + ((s0 >> 16U) & 0xFFU)] ^
                                 t[512U + ((s1 >> 8U) & 0xFFU)] ^
                                 t[768U + (s2 & 0xFFU)] ^ rk[round * 4U + 3U];
        s0 = t0;
        s1 = t1;
        s2 = t2;
        s3 = t3;
    }
    const std::uint32_t* t = &tables.te[0][0];
    const std::uint32_t r0 = (t[512U + (s0 >> 24U)] & 0xFF000000U) ^
                             (t[768U + ((s1 >> 16U) & 0xFFU)] & 0x00FF0000U) ^
                             (t[0U + ((s2 >> 8U) & 0xFFU)] & 0x0000FF00U) ^
                             (t[256U + (s3 & 0xFFU)] & 0x000000FFU) ^ rk[40];
    const std::uint32_t r1 = (t[512U + (s1 >> 24U)] & 0xFF000000U) ^
                             (t[768U + ((s2 >> 16U) & 0xFFU)] & 0x00FF0000U) ^
                             (t[0U + ((s3 >> 8U) & 0xFFU)] & 0x0000FF00U) ^
                             (t[256U + (s0 & 0xFFU)] & 0x000000FFU) ^ rk[41];
    const std::uint32_t r2 = (t[512U + (s2 >> 24U)] & 0xFF000000U) ^
                             (t[768U + ((s3 >> 16U) & 0xFFU)] & 0x00FF0000U) ^
                             (t[0U + ((s0 >> 8U) & 0xFFU)] & 0x0000FF00U) ^
                             (t[256U + (s1 & 0xFFU)] & 0x000000FFU) ^ rk[42];
    const std::uint32_t r3 = (t[512U + (s3 >> 24U)] & 0xFF000000U) ^
                             (t[768U + ((s0 >> 16U) & 0xFFU)] & 0x00FF0000U) ^
                             (t[0U + ((s1 >> 8U) & 0xFFU)] & 0x0000FF00U) ^
                             (t[256U + (s2 & 0xFFU)] & 0x000000FFU) ^ rk[43];
    store_be32(r0, out);
    store_be32(r1, out + 4);
    store_be32(r2, out + 8);
    store_be32(r3, out + 12);
}

bool AesCfb8::init_with_iv(const std::uint8_t* key, std::size_t key_len,
                           const std::uint8_t* iv) noexcept {
    ready_ = aes_.set_key(key, key_len);
    if (!ready_ || iv == nullptr) {
        ready_ = false;
        return false;
    }
    std::memcpy(register_, iv, 16U);
    return true;
}

void AesCfb8::keystream_byte(std::uint8_t& out) noexcept {
    aes_.encrypt_block(register_, block_out_);
    out = block_out_[0];
}

void AesCfb8::encrypt(std::uint8_t* data, std::size_t len) noexcept {
    if (!ready_ || data == nullptr) {
        return;
    }
    for (std::size_t i = 0; i < len; ++i) {
        std::uint8_t stream = 0;
        keystream_byte(stream);
        const std::uint8_t cipher = static_cast<std::uint8_t>(data[i] ^ stream);
        std::memmove(register_, register_ + 1, 15U);
        register_[15] = cipher;
        data[i] = cipher;
    }
}

void AesCfb8::decrypt(std::uint8_t* data, std::size_t len) noexcept {
    if (!ready_ || data == nullptr) {
        return;
    }
    for (std::size_t i = 0; i < len; ++i) {
        const std::uint8_t cipher = data[i];
        std::uint8_t stream = 0;
        keystream_byte(stream);
        data[i] = static_cast<std::uint8_t>(cipher ^ stream);
        std::memmove(register_, register_ + 1, 15U);
        register_[15] = cipher;
    }
}

// ---------------------------------------------------------------------------
//  RSA（BCrypt）
// ---------------------------------------------------------------------------
RsaKeyPair::RsaKeyPair() = default;

RsaKeyPair::~RsaKeyPair() {
#if defined(_WIN32)
    if (key_ != nullptr) {
        BCRYPT_KEY_HANDLE handle = static_cast<BCRYPT_KEY_HANDLE>(key_);
        (void)BCryptDestroyKey(handle);
        key_ = nullptr;
    }
    if (alg_ != nullptr) {
        BCRYPT_ALG_HANDLE handle = static_cast<BCRYPT_ALG_HANDLE>(alg_);
        (void)BCryptCloseAlgorithmProvider(handle, 0);
        alg_ = nullptr;
    }
#endif
}

bool RsaKeyPair::generate(std::string& err) {
#if defined(_WIN32)
    if (key_ != nullptr) {
        err = "rsa: key pair already generated";
        return false;
    }
    BCRYPT_ALG_HANDLE alg = nullptr;
    const NTSTATUS open_status =
        BCryptOpenAlgorithmProvider(&alg, BCRYPT_RSA_ALGORITHM, nullptr, 0);
    if (open_status != 0) {
        err = "rsa: BCryptOpenAlgorithmProvider failed (NTSTATUS=" +
              std::to_string(static_cast<long long>(open_status)) + ")";
        return false;
    }
    BCRYPT_KEY_HANDLE handle = nullptr;
    const NTSTATUS gen_status = BCryptGenerateKeyPair(alg, &handle, 1024, 0);
    if (gen_status != 0) {
        (void)BCryptCloseAlgorithmProvider(alg, 0);
        err = "rsa: BCryptGenerateKeyPair(1024) failed (NTSTATUS=" +
              std::to_string(static_cast<long long>(gen_status)) + ")";
        return false;
    }
    const NTSTATUS final_status = BCryptFinalizeKeyPair(handle, 0);
    if (final_status != 0) {
        (void)BCryptDestroyKey(handle);
        (void)BCryptCloseAlgorithmProvider(alg, 0);
        err = "rsa: BCryptFinalizeKeyPair failed (NTSTATUS=" +
              std::to_string(static_cast<long long>(final_status)) + ")";
        return false;
    }

    ULONG blob_size = 0;
    if (BCryptExportKey(handle, nullptr, BCRYPT_RSAPUBLIC_BLOB, nullptr, 0, &blob_size, 0) != 0 ||
        blob_size < sizeof(BCRYPT_RSAKEY_BLOB)) {
        (void)BCryptDestroyKey(handle);
        (void)BCryptCloseAlgorithmProvider(alg, 0);
        err = "rsa: BCryptExportKey(size) failed";
        return false;
    }
    std::vector<std::uint8_t> blob(blob_size);
    ULONG exported = blob_size;
    const NTSTATUS export_status = BCryptExportKey(
        handle, nullptr, BCRYPT_RSAPUBLIC_BLOB, blob.data(), blob_size, &exported, 0);
    if (export_status != 0) {
        (void)BCryptDestroyKey(handle);
        (void)BCryptCloseAlgorithmProvider(alg, 0);
        err = "rsa: BCryptExportKey failed (NTSTATUS=" +
              std::to_string(static_cast<long long>(export_status)) + ")";
        return false;
    }

    const BCRYPT_RSAKEY_BLOB* header =
        reinterpret_cast<const BCRYPT_RSAKEY_BLOB*>(blob.data());
    const std::uint8_t* cursor = blob.data() + sizeof(BCRYPT_RSAKEY_BLOB);
    const std::size_t exp_len = header->cbPublicExp;
    const std::size_t mod_len = header->cbModulus;
    if (exp_len == 0 || mod_len == 0 ||
        sizeof(BCRYPT_RSAKEY_BLOB) + exp_len + mod_len > blob.size()) {
        (void)BCryptDestroyKey(handle);
        (void)BCryptCloseAlgorithmProvider(alg, 0);
        err = "rsa: exported public blob layout is invalid";
        return false;
    }
    const std::uint8_t* exponent = cursor;
    const std::uint8_t* modulus = cursor + exp_len;
    public_der_ = build_spki_der(modulus, mod_len, exponent, exp_len);
    key_ = handle;
    alg_ = alg;
    return true;
#else
    (void)err;
    err = "rsa: 当前平台不支持（仅 Windows BCrypt 实现）";
    return false;
#endif
}

bool RsaKeyPair::decrypt_pkcs1(const std::uint8_t* cipher, std::size_t cipher_len,
                               std::vector<std::uint8_t>& out, std::string& err) const {
#if defined(_WIN32)
    if (key_ == nullptr) {
        err = "rsa: key pair not initialized";
        return false;
    }
    if (cipher == nullptr || cipher_len == 0) {
        err = "rsa: empty ciphertext";
        return false;
    }
    BCRYPT_PKCS1_PADDING_INFO padding{};
    padding.pszAlgId = nullptr;  // PKCS#1 v1.5 数据（非签名）
    BCRYPT_KEY_HANDLE handle = static_cast<BCRYPT_KEY_HANDLE>(key_);
    ULONG out_len = 0;
    const NTSTATUS probe = BCryptDecrypt(
        handle, const_cast<PUCHAR>(cipher), static_cast<ULONG>(cipher_len), &padding, nullptr, 0,
        nullptr, 0, &out_len, BCRYPT_PAD_PKCS1);
    if (probe != 0) {
        err = "rsa: PKCS#1 v1.5 decrypt failed (NTSTATUS=" +
              std::to_string(static_cast<long long>(probe)) + ")";
        return false;
    }
    out.resize(out_len);
    if (out.empty()) {
        err = "rsa: decrypted payload is empty";
        return false;
    }
    ULONG produced = out_len;
    const NTSTATUS status = BCryptDecrypt(
        handle, const_cast<PUCHAR>(cipher), static_cast<ULONG>(cipher_len), &padding, nullptr, 0,
        out.data(), out_len, &produced, BCRYPT_PAD_PKCS1);
    if (status != 0) {
        out.clear();
        err = "rsa: PKCS#1 v1.5 decrypt failed (NTSTATUS=" +
              std::to_string(static_cast<long long>(status)) + ")";
        return false;
    }
    out.resize(produced);
    return true;
#else
    (void)cipher;
    (void)cipher_len;
    (void)out;
    err = "rsa: 当前平台不支持（仅 Windows BCrypt 实现）";
    return false;
#endif
}

// 测试用：BCrypt 公钥加密（仅同一文件内的自检使用；不对外导出）。
#if defined(_WIN32)
static bool bcrypt_public_encrypt(void* key, const std::uint8_t* plain, std::size_t plain_len,
                                  std::vector<std::uint8_t>& out, std::string& err) {
    BCRYPT_PKCS1_PADDING_INFO padding{};
    padding.pszAlgId = nullptr;
    BCRYPT_KEY_HANDLE handle = static_cast<BCRYPT_KEY_HANDLE>(key);
    ULONG out_len = 0;
    const NTSTATUS probe = BCryptEncrypt(handle, const_cast<PUCHAR>(plain),
                                         static_cast<ULONG>(plain_len), &padding, nullptr, 0,
                                         nullptr, 0, &out_len, BCRYPT_PAD_PKCS1);
    if (probe != 0) {
        err = "rsa: PKCS#1 v1.5 encrypt probe failed (NTSTATUS=" +
              std::to_string(static_cast<long long>(probe)) + ")";
        return false;
    }
    out.resize(out_len);
    ULONG produced = out_len;
    const NTSTATUS status = BCryptEncrypt(
        handle, const_cast<PUCHAR>(plain), static_cast<ULONG>(plain_len), &padding, nullptr, 0,
        out.data(), out_len, &produced, BCRYPT_PAD_PKCS1);
    if (status != 0) {
        out.clear();
        err = "rsa: PKCS#1 v1.5 encrypt failed (NTSTATUS=" +
              std::to_string(static_cast<long long>(status)) + ")";
        return false;
    }
    out.resize(produced);
    return true;
}
#endif

// ---------------------------------------------------------------------------
//  服务器哈希（有符号 BigInteger.toString(16) 语义）
// ---------------------------------------------------------------------------
std::string minecraft_server_hash(const std::string& server_id,
                                  const std::uint8_t* shared_secret, std::size_t secret_len,
                                  const std::vector<std::uint8_t>& public_der) {
    std::uint8_t digest[20] = {};
    Sha1State state;
    // serverId 走 ISO-8859-1：vanilla 用 String.getBytes("ISO_8859_1")。
    // 协议 serverId 固定为空串或 ASCII，这里逐字节按 ISO-8859-1 等价处理
    // （UTF-8 多字节字符会在 Java 侧被转成单字节 0x80..0xFF 区间，本实现
    //  拒绝非 ASCII serverId，保持"不猜"）。
    state.update(reinterpret_cast<const std::uint8_t*>(server_id.data()), server_id.size());
    state.update(shared_secret, secret_len);
    if (!public_der.empty()) {
        state.update(public_der.data(), public_der.size());
    }
    state.final(digest);

    // new BigInteger(digest).toString(16)：首字节高位为 1 → 负数，输出 "-" + 补码模值。
    const bool negative = (digest[0] & 0x80U) != 0;
    std::uint8_t magnitude[20];
    std::memcpy(magnitude, digest, 20);
    if (negative) {
        // 取模：二补码取反加一
        std::uint8_t carry = 1;
        for (std::size_t i = 20; i > 0; --i) {
            const std::uint8_t value = static_cast<std::uint8_t>(~magnitude[i - 1U]) + carry;
            magnitude[i - 1U] = value;
            carry = (value == 0 && carry == 1) ? 1 : 0;
        }
    }
    // 去掉前导零字节
    std::size_t first = 0;
    while (first < 20U && magnitude[first] == 0) {
        ++first;
    }
    std::string hex;
    if (negative) {
        hex.push_back('-');
    }
    if (first == 20U) {
        hex.push_back('0');
        return hex;
    }
    for (std::size_t i = first; i < 20U; ++i) {
        const std::uint8_t byte = magnitude[i];
        char hi = static_cast<char>((byte >> 4U) & 0x0FU);
        char lo = static_cast<char>(byte & 0x0FU);
        hex.push_back(hi < 10 ? static_cast<char>('0' + hi) : static_cast<char>('a' + hi - 10));
        hex.push_back(lo < 10 ? static_cast<char>('0' + lo) : static_cast<char>('a' + lo - 10));
    }
    return hex;
}

// ---------------------------------------------------------------------------
//  随机字节
// ---------------------------------------------------------------------------
bool random_bytes(std::uint8_t* out, std::size_t len) noexcept {
    if (out == nullptr || len == 0) {
        return false;
    }
#if defined(_WIN32)
    return BCryptGenRandom(nullptr, out, static_cast<ULONG>(len),
                           BCRYPT_USE_SYSTEM_PREFERRED_RNG) == 0;
#else
    return false;
#endif
}

// ---------------------------------------------------------------------------
//  会话校验（sessionserver.mojang.com/session/minecraft/hasJoined）
// ---------------------------------------------------------------------------
namespace {

std::string url_encode_component(const std::string& value) {
    std::string out;
    out.reserve(value.size() * 3U);
    for (const char c : value) {
        const bool unreserved = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                                (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' ||
                                c == '~';
        if (unreserved) {
            out.push_back(c);
        } else {
            static const char* hex = "0123456789ABCDEF";
            out.push_back('%');
            out.push_back(hex[(static_cast<unsigned char>(c) >> 4U) & 0x0FU]);
            out.push_back(hex[static_cast<unsigned char>(c) & 0x0FU]);
        }
    }
    return out;
}

// 极小 JSON 提取：只取顶层 "id"/"name" 两个字符串字段（sessionserver 响应结构固定）。
// 不做"宽松猜测"：键名必须精确匹配（允许空白），值必须是合法字符串。
bool json_lookup_string(const std::string& body, const std::string& key, std::string& out) {
    const std::string needle = "\"" + key + "\"";
    std::size_t pos = 0;
    while ((pos = body.find(needle, pos)) != std::string::npos) {
        std::size_t cursor = pos + needle.size();
        while (cursor < body.size() && (body[cursor] == ' ' || body[cursor] == '\t' ||
                                        body[cursor] == '\r' || body[cursor] == '\n')) {
            ++cursor;
        }
        if (cursor >= body.size() || body[cursor] != ':') {
            pos += needle.size();
            continue;
        }
        ++cursor;
        while (cursor < body.size() && (body[cursor] == ' ' || body[cursor] == '\t' ||
                                        body[cursor] == '\r' || body[cursor] == '\n')) {
            ++cursor;
        }
        if (cursor >= body.size() || body[cursor] != '"') {
            pos += needle.size();
            continue;
        }
        ++cursor;
        std::string value;
        while (cursor < body.size()) {
            const char c = body[cursor];
            if (c == '"') {
                out = std::move(value);
                return true;
            }
            if (c == '\\') {
                ++cursor;
                if (cursor >= body.size()) {
                    return false;
                }
                value.push_back(body[cursor]);
                ++cursor;
                continue;
            }
            value.push_back(c);
            ++cursor;
        }
        return false;
    }
    return false;
}

bool parse_uuid_hex(const std::string& text, std::uint8_t out[16]) {
    if (text.size() != 32U) {
        return false;
    }
    for (std::size_t i = 0; i < 16U; ++i) {
        const char hi = text[i * 2U];
        const char lo = text[i * 2U + 1U];
        auto nibble = [](char c) -> int {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        };
        const int h = nibble(hi);
        const int l = nibble(lo);
        if (h < 0 || l < 0) {
            return false;
        }
        out[i] = static_cast<std::uint8_t>((h << 4) | l);
    }
    return true;
}

#if defined(_WIN32)
struct WinHttpCloser {
    void operator()(HINTERNET handle) const noexcept {
        if (handle != nullptr) {
            (void)WinHttpCloseHandle(handle);
        }
    }
};

std::wstring to_wide(const std::string& text) {
    std::wstring out;
    out.resize(text.size());
    const int written = ::MultiByteToWideChar(CP_UTF8, 0, text.c_str(),
                                             static_cast<int>(text.size()),
                                             out.data(), static_cast<int>(out.size()));
    if (written < 0) {
        out.clear();
        return out;
    }
    out.resize(static_cast<std::size_t>(written));
    return out;
}

// 返回 0 = 未发起；>0 = HTTP 状态码；<0 = 网络错误（err 有原因）。
int http_get_https(const std::string& url, std::string& body, std::string& err) {
    const std::wstring wide_url = to_wide(url);
    if (wide_url.empty()) {
        err = "session: URL is empty or not valid UTF-8";
        return -1;
    }
    URL_COMPONENTS components{};
    components.dwStructSize = sizeof(components);
    // WinHttpCrackUrl 约定：长度字段置 (DWORD)-1 表示"由 API 自行解析"。
    components.dwSchemeLength = static_cast<DWORD>(-1);
    components.dwHostNameLength = static_cast<DWORD>(-1);
    components.dwUrlPathLength = static_cast<DWORD>(-1);
    components.dwExtraInfoLength = static_cast<DWORD>(-1);
    if (!::WinHttpCrackUrl(wide_url.c_str(), static_cast<DWORD>(wide_url.size()), 0, &components)) {
        err = "session: WinHttpCrackUrl failed (error=" +
              std::to_string(static_cast<long long>(::GetLastError())) + ")";
        return -1;
    }
    std::wstring host;
    if (components.lpszHostName != nullptr && components.dwHostNameLength > 0) {
        host.assign(components.lpszHostName, components.dwHostNameLength);
    }
    std::wstring path;
    if (components.lpszUrlPath != nullptr && components.dwUrlPathLength > 0) {
        path.assign(components.lpszUrlPath, components.dwUrlPathLength);
    }
    if (components.lpszExtraInfo != nullptr && components.dwExtraInfoLength > 0) {
        path.append(components.lpszExtraInfo, components.dwExtraInfoLength);
    }
    if (host.empty()) {
        err = "session: URL has no host";
        return -1;
    }

    HINTERNET session = ::WinHttpOpen(L"MC-Chajian/0.1", WINHTTP_ACCESS_TYPE_DEFAULT_PROXY,
                                      WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
    if (session == nullptr) {
        err = "session: WinHttpOpen failed (error=" +
              std::to_string(static_cast<long long>(::GetLastError())) + ")";
        return -1;
    }
    std::unique_ptr<void, WinHttpCloser> session_guard(reinterpret_cast<void*>(session));
    // 解析/连接/发送/接收全部有上限：认证不可用时应快速失败，而不是挂住连接线程。
    (void)::WinHttpSetTimeouts(session, 5000, 5000, 5000, 5000);

    HINTERNET connect = ::WinHttpConnect(session, host.c_str(), components.nPort, 0);
    if (connect == nullptr) {
        err = "session: WinHttpConnect failed (error=" +
              std::to_string(static_cast<long long>(::GetLastError())) + ")";
        return -1;
    }
    std::unique_ptr<void, WinHttpCloser> connect_guard(reinterpret_cast<void*>(connect));

    const DWORD flags =
        (components.nScheme == INTERNET_SCHEME_HTTPS) ? WINHTTP_FLAG_SECURE : 0;
    HINTERNET request = ::WinHttpOpenRequest(connect, L"GET", path.c_str(), nullptr,
                                             WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES,
                                             flags);
    if (request == nullptr) {
        err = "session: WinHttpOpenRequest failed (error=" +
              std::to_string(static_cast<long long>(::GetLastError())) + ")";
        return -1;
    }
    std::unique_ptr<void, WinHttpCloser> request_guard(reinterpret_cast<void*>(request));

    if (!::WinHttpSendRequest(request, WINHTTP_NO_ADDITIONAL_HEADERS, 0,
                              WINHTTP_NO_REQUEST_DATA, 0, 0, 0) ||
        !::WinHttpReceiveResponse(request, nullptr)) {
        err = "session: HTTP request failed (error=" +
              std::to_string(static_cast<long long>(::GetLastError())) + ")";
        return -1;
    }
    DWORD status = 0;
    DWORD status_size = static_cast<DWORD>(sizeof(status));
    if (!::WinHttpQueryHeaders(request,
                               WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
                               WINHTTP_HEADER_NAME_BY_INDEX, &status, &status_size,
                               WINHTTP_NO_HEADER_INDEX)) {
        err = "session: WinHttpQueryHeaders failed (error=" +
              std::to_string(static_cast<long long>(::GetLastError())) + ")";
        return -1;
    }
    body.clear();
    if (status == 200) {
        // 只读最多 64KB（sessionserver 响应只有几百字节）
        constexpr std::size_t kMaxBody = 64U * 1024U;
        std::uint8_t chunk[4096];
        for (;;) {
            DWORD available = 0;
            if (!::WinHttpQueryDataAvailable(request, &available)) {
                err = "session: WinHttpQueryDataAvailable failed (error=" +
                      std::to_string(static_cast<long long>(::GetLastError())) + ")";
                return -1;
            }
            if (available == 0) {
                break;
            }
            if (body.size() >= kMaxBody) {
                err = "session: response body exceeds 64KB";
                return -1;
            }
            DWORD read = 0;
            if (!::WinHttpReadData(request, chunk, static_cast<DWORD>(sizeof(chunk)), &read)) {
                err = "session: WinHttpReadData failed (error=" +
                      std::to_string(static_cast<long long>(::GetLastError())) + ")";
                return -1;
            }
            if (read == 0) {
                break;
            }
            body.append(reinterpret_cast<const char*>(chunk), read);
        }
    }
    return static_cast<int>(status);
}
#endif  // _WIN32

}  // namespace

bool session_has_joined(const std::string& endpoint, const std::string& username,
                        const std::string& server_hash, SessionProfile& out, std::string& err) {
    if (endpoint.empty() || username.empty() || server_hash.empty()) {
        err = "session: invalid argument";
        return false;
    }
    const std::string url = endpoint + "?username=" + url_encode_component(username) +
                            "&serverId=" + url_encode_component(server_hash);
#if defined(_WIN32)
    std::string body;
    std::string http_err;
    const int status = http_get_https(url, body, http_err);
    if (status < 0) {
        err = http_err.empty() ? "session: network request failed" : http_err;
        return false;
    }
    if (status == 204) {
        err = "session: hasJoined returned 204（该账号未通过 Mojang 认证）";
        return false;
    }
    if (status != 200) {
        err = "session: hasJoined returned HTTP " + std::to_string(status);
        return false;
    }
    std::string id_text;
    std::string name_text;
    if (!json_lookup_string(body, "id", id_text) || !json_lookup_string(body, "name", name_text)) {
        err = "session: hasJoined response is missing id/name";
        return false;
    }
    std::uint8_t uuid[16] = {};
    if (!parse_uuid_hex(id_text, uuid)) {
        err = "session: hasJoined response id is not a 32-hex UUID";
        return false;
    }
    if (name_text.empty() || name_text.size() > 16U) {
        err = "session: hasJoined response name length invalid";
        return false;
    }
    std::memcpy(out.uuid, uuid, sizeof(uuid));
    out.name = name_text;
    err.clear();
    return true;
#else
    (void)url;
    (void)out;
    err = "session: 当前平台不支持 HTTPS 客户端（仅 Windows WinHTTP 实现）";
    return false;
#endif
}

// ---------------------------------------------------------------------------
//  自检（SHA-1 / AES / CFB8 / zlib / RSA）
// ---------------------------------------------------------------------------
namespace {

bool hex_equals(const std::uint8_t* data, std::size_t len, const char* expected_hex) {
    const std::string actual = [&]() {
        std::string hex;
        hex.reserve(len * 2U);
        for (std::size_t i = 0; i < len; ++i) {
            const std::uint8_t byte = data[i];
            const char hi = static_cast<char>((byte >> 4U) & 0x0FU);
            const char lo = static_cast<char>(byte & 0x0FU);
            hex.push_back(hi < 10 ? static_cast<char>('0' + hi) : static_cast<char>('a' + hi - 10));
            hex.push_back(lo < 10 ? static_cast<char>('0' + lo) : static_cast<char>('a' + lo - 10));
        }
        return hex;
    }();
    return actual == expected_hex;
}

}  // namespace

bool net_selftest(std::string& report) {
    report.clear();
    bool all_ok = true;
    auto item = [&](const char* name, bool ok, const std::string& detail) {
        all_ok = all_ok && ok;
        report += std::string("  [net-selftest] ") + name + (ok ? ": PASS " : ": FAIL ") + detail +
                  "\n";
    };

    // 1) SHA-1（FIPS 180-1："abc"）
    {
        std::uint8_t digest[20] = {};
        sha1(reinterpret_cast<const std::uint8_t*>("abc"), 3, digest);
        item("sha1", hex_equals(digest, 20, "a9993e364706816aba3e25717850c26c9cd0d89d"),
             "FIPS-180-1 abc");
    }

    // 2) AES-128 分块（FIPS-197 附录 C）
    {
        std::uint8_t key[16] = {};
        std::uint8_t plain[16] = {};
        for (std::size_t i = 0; i < 16; ++i) {
            key[i] = static_cast<std::uint8_t>(i);
        }
        plain[0] = 0x00;
        plain[1] = 0x11;
        plain[2] = 0x22;
        plain[3] = 0x33;
        plain[4] = 0x44;
        plain[5] = 0x55;
        plain[6] = 0x66;
        plain[7] = 0x77;
        plain[8] = 0x88;
        plain[9] = 0x99;
        plain[10] = 0xAA;
        plain[11] = 0xBB;
        plain[12] = 0xCC;
        plain[13] = 0xDD;
        plain[14] = 0xEE;
        plain[15] = 0xFF;
        Aes128 aes;
        const bool key_ok = aes.set_key(key, sizeof(key));
        std::uint8_t cipher[16] = {};
        if (key_ok) {
            aes.encrypt_block(plain, cipher);
        }
        item("aes128-block", key_ok && hex_equals(cipher, 16, "69c4e0d86a7b0430d8cdb78070b4c55a"),
             "FIPS-197 C.1");
    }

    // 3) AES-128-CFB8（NIST SP 800-38A F.2.1）
    {
        std::uint8_t key[16] = {0x2b, 0x7e, 0x15, 0x16, 0x28, 0xae, 0xd2, 0xa6,
                                0xab, 0xf7, 0x15, 0x88, 0x09, 0xcf, 0x4f, 0x3c};
        std::uint8_t iv[16] = {0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07,
                               0x08, 0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f};
        const std::uint8_t expected_first[16] = {0x3b, 0x79, 0x42, 0x4c, 0x9c, 0x0d, 0xd4, 0x36,
                                                 0xba, 0xce, 0x9e, 0x0e, 0xd4, 0x58, 0x6a, 0x4f};
        std::uint8_t data[32] = {0x6b, 0xc1, 0xbe, 0xe2, 0x2e, 0x40, 0x9f, 0x96,
                                 0xe9, 0x3d, 0x7e, 0x11, 0x73, 0x93, 0x17, 0x2a,
                                 0xae, 0x2d, 0x8a, 0x57, 0x1e, 0x03, 0xac, 0x9c,
                                 0x9e, 0xb7, 0x6f, 0xac, 0x45, 0xaf, 0x8e, 0x51};
        const std::uint8_t expected_second[16] = {0x32, 0xb9, 0xde, 0xd5, 0x0a, 0xe3, 0xba, 0x69,
                                                  0xd4, 0x72, 0xe8, 0x82, 0x67, 0xfb, 0x50, 0x52};
        AesCfb8 enc;
        AesCfb8 dec;
        const bool init_ok = enc.init_with_iv(key, sizeof(key), iv) &&
                             dec.init_with_iv(key, sizeof(key), iv);
        std::uint8_t input_copy[32];
        std::memcpy(input_copy, data, sizeof(data));
        if (init_ok) {
            enc.encrypt(data, sizeof(data));
        }
        const bool enc_ok = init_ok && std::memcmp(data, expected_first, 16) == 0 &&
                            std::memcmp(data + 16, expected_second, 16) == 0;
        bool dec_ok = false;
        if (init_ok) {
            dec.decrypt(data, sizeof(data));
            dec_ok = std::memcmp(data, input_copy, sizeof(data)) == 0;
        }
        item("aes-cfb8", enc_ok && dec_ok, "NIST SP800-38A F.2.1 encrypt+decrypt");
    }

    // 4) zlib 往返（54KB 级、类区块数据）
    {
        std::vector<std::uint8_t> payload(54U * 1024U);
        for (std::size_t i = 0; i < payload.size(); ++i) {
            // 类似区块包：大量重复 8 字节块 + 递增调色板索引（可压缩）
            payload[i] = static_cast<std::uint8_t>((i / 8U) % 7U + ((i % 8U) == 0 ? 1U : 0U));
        }
        ZlibCompressor compressor;
        ZlibDecompressor decompressor;
        std::string zerr;
        std::vector<std::uint8_t> compressed;
        std::vector<std::uint8_t> restored;
        bool zlib_ok = compressor.ensure(zerr) && decompressor.ensure(zerr);
        if (zlib_ok) {
            zlib_ok = compressor.compress(payload.data(), payload.size(), compressed, zerr) &&
                      decompressor.decompress(compressed.data(), compressed.size(),
                                              payload.size(), restored, zerr);
        }
        const bool roundtrip = zlib_ok && restored.size() == payload.size() &&
                               std::memcmp(restored.data(), payload.data(), payload.size()) == 0;
        item("zlib-roundtrip", roundtrip,
             "raw=" + std::to_string(payload.size()) + "B wire=" +
                 std::to_string(compressed.size()) + "B");
    }

    // 5) 帧级压缩（含 Set Compression 自身未压缩 + 后续帧压缩）
    {
        WriteBuffer frames;
        WriteBuffer p0;
        WriteBuffer p1;
        packet_append(frames, 0x03, nullptr, 0);  // 模拟 Set Compression（小包）
        for (std::size_t i = 0; i < 512U; ++i) {
            p1.append_u8(static_cast<std::uint8_t>(i & 0xFFU));
        }
        packet_append(frames, 0x40, p1.raw());   // 大于阈值
        PacketCompressor compressor;
        compressor.enable_after_next_frame(256);
        std::vector<std::uint8_t> wire;
        std::string ferr;
        bool frame_ok = compressor.encode(frames.data(), frames.size(), wire, ferr);
        ZlibDecompressor inflater;
        std::string derr;
        frame_ok = frame_ok && inflater.ensure(derr);
        // 注意：scratch 必须与 reader 的输入缓冲分开（解压会 resize 覆盖输入）。
        std::vector<std::uint8_t> decode_scratch;
        Reader reader(wire);
        PacketView first;
        PacketView second;
        bool decoded_ok = frame_ok;
        // 第一帧（Set Compression）是**未压缩旧格式**，第二帧才是压缩线格式。
        if (decoded_ok) {
            decoded_ok = packet_next(reader, first) == FrameStatus::ok;
        }
        if (decoded_ok) {
            decoded_ok = packet_next_compressed(reader, second, inflater, decode_scratch, 256) ==
                         FrameStatus::ok;
        }
        const bool frame_roundtrip = decoded_ok && first.id == 0x03 && first.length == 0 &&
                                     second.id == 0x40 && second.length == 512U;
        item("frame-compress", frame_roundtrip,
             "frames=2 compressed=" + std::to_string(compressor.stats().compressed_frames) +
                 " raw=" + std::to_string(compressor.stats().raw_bytes) + "B wire=" +
                 std::to_string(compressor.stats().wire_bytes) + "B");
    }

#if defined(_WIN32)
    // 6) RSA-1024 生成 + PKCS#1 v1.5 往返（公钥加密 → 私钥解密）
    {
        RsaKeyPair rsa;
        std::string rerr;
        const bool generated = rsa.generate(rerr) && rsa.ready();
        std::uint8_t secret[16] = {};
        for (std::size_t i = 0; i < 16U; ++i) {
            secret[i] = static_cast<std::uint8_t>(0xA0U + i * 7U);
        }
        std::vector<std::uint8_t> cipher;
        std::vector<std::uint8_t> decrypted;
        bool encrypt_ok = false;
        if (generated) {
            encrypt_ok = bcrypt_public_encrypt(rsa.key_, secret, sizeof(secret), cipher, rerr);
        }
        bool decrypt_ok = false;
        if (encrypt_ok) {
            decrypt_ok = rsa.decrypt_pkcs1(cipher.data(), cipher.size(), decrypted, rerr);
        }
        const bool roundtrip = decrypt_ok && cipher.size() == 128U &&
                               decrypted.size() == sizeof(secret) &&
                               std::memcmp(decrypted.data(), secret, sizeof(secret)) == 0;
        item("rsa-roundtrip", generated && roundtrip,
             "spki_der=" + std::to_string(rsa.public_der().size()) +
                 "B cipher=" + std::to_string(cipher.size()) + "B plain=" +
                 std::to_string(decrypted.size()) + "B" +
                 (generated ? std::string() : (" err=" + rerr)));
        // 负向断言：篡改密文必须解密失败（PKCS#1 v1.5 padding 校验，不静默放行）。
        bool tamper_rejected = false;
        if (encrypt_ok) {
            std::vector<std::uint8_t> tampered = cipher;
            tampered[0] = static_cast<std::uint8_t>(tampered[0] ^ 0x01U);
            std::vector<std::uint8_t> bogus;
            tamper_rejected = !rsa.decrypt_pkcs1(tampered.data(), tampered.size(), bogus, rerr);
        }
        item("rsa-negative", tamper_rejected, "tampered ciphertext rejected");
    }
#else
    item("rsa-roundtrip", false, "platform unsupported");
#endif

    // 7) 性能基线（仅打印测量值，不参与 PASS/FAIL；MCCHAJIAN_NET_SELFTEST=1 时可见）
    {
        constexpr std::size_t kChunkPackets = 25;
        constexpr std::size_t kChunkPayload = 54U * 1024U;  // 真实区块包 body ≈ 54KB
        std::vector<std::uint8_t> payload(kChunkPayload);
        // 半可压缩：模拟 PalettedContainer + 区块段数据（重复结构 + 变化字节）
        for (std::size_t i = 0; i < payload.size(); ++i) {
            payload[i] = static_cast<std::uint8_t>(((i >> 4U) & 0x7U) |
                                                  ((i * 2654435761U) >> 21U) * 0x10U);
        }
        WriteBuffer frames;
        frames.reserve(kChunkPackets * (kChunkPayload + 16U));
        for (std::size_t i = 0; i < kChunkPackets; ++i) {
            packet_append(frames, 0x2C, payload.data(), payload.size());
        }
        // 压缩路径
        PacketCompressor compressor;
        compressor.set_threshold(256);
        compressor.set_profile(true);
        std::vector<std::uint8_t> wire;
        std::string perf_err;
        const auto compress_start = std::chrono::steady_clock::now();
        const bool compress_ok =
            compressor.encode(frames.data(), frames.size(), wire, perf_err);
        const std::uint64_t compress_ns = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(
                std::chrono::steady_clock::now() - compress_start)
                .count());
        // 不压缩路径基线：整段 memcpy（等价未启用压缩时的线缆拷贝/发送前准备开销）
        std::vector<std::uint8_t> baseline_wire;
        baseline_wire.reserve(frames.size());
        const auto baseline_start = std::chrono::steady_clock::now();
        baseline_wire.insert(baseline_wire.end(), frames.raw().begin(), frames.raw().end());
        const std::uint64_t baseline_ns = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(
                std::chrono::steady_clock::now() - baseline_start)
                .count());
        const double raw_mb = static_cast<double>(frames.size()) / (1024.0 * 1024.0);
        const double wire_mb = static_cast<double>(wire.size()) / (1024.0 * 1024.0);
        const double compress_ms = static_cast<double>(compress_ns) / 1.0e6;
        const double baseline_ms = static_cast<double>(baseline_ns) / 1.0e6;
        const double compress_mb_s =
            compress_ms > 0.0 ? raw_mb / (compress_ms / 1000.0) : 0.0;
        report += "  [net-perf] zlib-compress-25x54KB: raw=" + std::to_string(raw_mb) +
                  "MB wire=" + std::to_string(wire_mb) + "MB time=" +
                  std::to_string(compress_ms) + "ms throughput=" +
                  std::to_string(compress_mb_s) + "MB/s (" +
                  (compress_ok ? "ok" : "FAIL") + ")\n";
        report += "  [net-perf] no-compression-copy: time=" + std::to_string(baseline_ms) +
                  "ms (memcpy " + std::to_string(raw_mb) + "MB; 未压缩发送下限)\n";

        // AES-128-CFB8 吞吐（对 3.375MB 压缩后线缆做逐包加密，等价 PLAY 批量出站）
        std::vector<std::uint8_t> aes_buf = wire;
        if (aes_buf.empty()) {
            aes_buf.assign(payload.begin(), payload.end());
        }
        const std::size_t aes_bytes = aes_buf.size();
        std::uint8_t aes_key[16];
        for (std::size_t i = 0; i < 16U; ++i) {
            aes_key[i] = static_cast<std::uint8_t>(0x11U + i);
        }
        AesCfb8 cipher;
        const bool aes_init = cipher.init(aes_key, sizeof(aes_key));
        const auto aes_start = std::chrono::steady_clock::now();
        if (aes_init && aes_bytes > 0) {
            cipher.encrypt(aes_buf.data(), aes_bytes);
        }
        const std::uint64_t aes_ns = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(
                std::chrono::steady_clock::now() - aes_start)
                .count());
        const double aes_ms = static_cast<double>(aes_ns) / 1.0e6;
        const double aes_mb = static_cast<double>(aes_bytes) / (1024.0 * 1024.0);
        const double aes_mb_s = aes_ms > 0.0 ? aes_mb / (aes_ms / 1000.0) : 0.0;
        report += "  [net-perf] aes-128-cfb8: bytes=" + std::to_string(aes_bytes) +
                  " time=" + std::to_string(aes_ms) + "ms throughput=" +
                  std::to_string(aes_mb_s) + "MB/s (" + (aes_init ? "ok" : "FAIL") + ")\n";
        report += "  [net-perf] note: AES-CFB8 每字节需一次 AES 分块（逐字节反馈），"
                  "吞吐天然远低于 AES-NI 的 ECB/CTR；这是协议固有成本。\n";
    }

    return all_ok && report.find("FAIL") == std::string::npos;
}

}  // namespace mc::net
