// ============================================================================
//  native/src/net/crypt.h —— MC 1.21.11 / 协议 774 连接加密 + 正版会话校验
//
//  加密握手（vanilla 逐字节一致，反汇编 paper-1.21.11.jar 确认）：
//
//    S→C  Encryption Request(LOGIN 0x01)
//           serverId(String, 本服务器="" 空串)
//           publicKey(byte[]：X.509 SubjectPublicKeyInfo DER，RSA-1024)
//           verifyToken(byte[]：随机 4 字节 challenge)
//           shouldAuthenticate(bool：1=要求客户端做 Mojang 会话认证)
//    C→S  Encryption Response(LOGIN 0x01)
//           encryptedSecret(byte[]：RSA/PKCS#1 v1.5(sharedSecret 16B))
//           encryptedChallenge(byte[]：RSA/PKCS#1 v1.5(verifyToken))
//    → 服务端 RSA 私钥解密：校验 challenge 与 verifyToken 一致，取 sharedSecret(AES-128)
//    → 之后**所有**包：AES-128-CFB8/NoPadding，IV = sharedSecret 本身，块 128 位、
//      每字节反馈（vanilla `AES/CFB8/NoPadding`，Velocity native cipher 同等语义）。
//
//  正版校验（online-mode=true）：
//    serverHash = new BigInteger(SHA1(serverId(ISO-8859-1) + sharedSecret + publicKeyDER))
//                 .toString(16)                     ← **有符号** BigInteger 语义（可能带 '-'）
//    GET https://sessionserver.mojang.com/session/minecraft/hasJoined
//        ?username=<name>&serverId=<serverHash>
//      200 → 认证资料；204 → 未认证；其它 → 明确失败（绝不静默放行）。
//
//  RSA 由 Windows BCrypt 提供（1024-bit 生成 / PKCS#1 v1.5 解密），公钥在这里
//  编码成 Java `PublicKey.getEncoded()` 的 X.509 SPKI DER（客户端会用它加密）。
//  会话校验走 WinHTTP（HTTPS、连接/收发超时）；失败一律返回 false + 原因。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace mc::net {

// ---------------------------------------------------------------------------
//  SHA-1（RFC 3174，20 字节输出）
// ---------------------------------------------------------------------------
void sha1(const std::uint8_t* data, std::size_t len, std::uint8_t out[20]) noexcept;

// ---------------------------------------------------------------------------
//  AES-128（FIPS-197，仅加密方向：CFB8 不需要解密块）
// ---------------------------------------------------------------------------
class Aes128 {
public:
    // key 必须 16 字节；返回 false 表示参数非法（不抛异常）。
    bool set_key(const std::uint8_t* key, std::size_t key_len) noexcept;
    void encrypt_block(const std::uint8_t in[16], std::uint8_t out[16]) const noexcept;

private:
    std::uint32_t round_keys_[44] = {};  // 11 × 4 字
    bool ready_ = false;
};

// ---------------------------------------------------------------------------
//  AES-128-CFB8 流密码（MC 连接加密）
//    init(key)：寄存器 = key（vanilla IV = sharedSecret）
//    encrypt/decrypt：原地、逐字节、跨调用保持连续状态（同一方向一个实例）
//    两个方向各自一个实例（加密与解密的反馈寄存器不同，绝不能共用）。
// ---------------------------------------------------------------------------
class AesCfb8 {
public:
    // MC 连接加密语义：寄存器 = sharedSecret（vanilla IV = key 本身）。
    bool init(const std::uint8_t* key, std::size_t key_len) noexcept {
        return init_with_iv(key, key_len, key);
    }
    // 通用形式（NIST 向量/自检用）：key 与 IV 可不同。
    bool init_with_iv(const std::uint8_t* key, std::size_t key_len,
                      const std::uint8_t* iv) noexcept;
    void encrypt(std::uint8_t* data, std::size_t len) noexcept;
    void decrypt(std::uint8_t* data, std::size_t len) noexcept;

private:
    void keystream_byte(std::uint8_t& out) noexcept;
    Aes128 aes_;
    std::uint8_t register_[16] = {};
    std::uint8_t block_out_[16] = {};
    bool ready_ = false;
};

// ---------------------------------------------------------------------------
//  RSA-1024 服务器密钥对（BCrypt；公钥 = X.509 SPKI DER）
// ---------------------------------------------------------------------------
class RsaKeyPair {
public:
    RsaKeyPair();
    ~RsaKeyPair();
    RsaKeyPair(const RsaKeyPair&) = delete;
    RsaKeyPair& operator=(const RsaKeyPair&) = delete;

    // 生成 1024-bit 密钥对并导出 SPKI DER 公钥。失败返回 false 并填 err。
    bool generate(std::string& err);
    bool ready() const noexcept { return key_ != nullptr && !public_der_.empty(); }
    const std::vector<std::uint8_t>& public_der() const noexcept { return public_der_; }

    // PKCS#1 v1.5 解密（客户端用本公钥加密的 sharedSecret / verifyToken）。
    // 成功返回 true，out 为明文（已去 padding）。
    bool decrypt_pkcs1(const std::uint8_t* cipher, std::size_t cipher_len,
                       std::vector<std::uint8_t>& out, std::string& err) const;

private:
    friend bool net_selftest(std::string& report);  // 自检需要"公钥加密"往返

    void* alg_ = nullptr;  // BCRYPT_ALG_HANDLE（密钥句柄的生命周期依赖它）
    void* key_ = nullptr;  // BCRYPT_KEY_HANDLE（不透明持有）
    std::vector<std::uint8_t> public_der_;
};

// ---------------------------------------------------------------------------
//  MC 服务器哈希（有符号 BigInteger toString(16) 语义，与 Java 端逐字节一致）
// ---------------------------------------------------------------------------
std::string minecraft_server_hash(const std::string& server_id,
                                  const std::uint8_t* shared_secret, std::size_t secret_len,
                                  const std::vector<std::uint8_t>& public_der);

// ---------------------------------------------------------------------------
//  正版会话校验（sessionserver.mojang.com/session/minecraft/hasJoined）
// ---------------------------------------------------------------------------
struct SessionProfile {
    std::uint8_t uuid[16] = {};  // 去掉连字符的 16 字节 UUID
    std::string name;            // 服务端认证后的玩家名（权威）
};

// endpoint 可覆盖（默认 kDefaultSessionServer；测试/私有认证源用 env 覆盖）。
inline constexpr const char* kDefaultSessionServer =
    "https://sessionserver.mojang.com/session/minecraft/hasJoined";

// 200 + 合法资料 → true；204（未认证）/ 其它 HTTP 或网络错误 → false + err。
// username / server_hash 会做百分号编码；响应体解析严格校验 UUID(32 hex)。
bool session_has_joined(const std::string& endpoint, const std::string& username,
                        const std::string& server_hash, SessionProfile& out, std::string& err);

// 加密随机字节（BCryptGenRandom；失败返回 false，绝不返回"固定 token"）。
bool random_bytes(std::uint8_t* out, std::size_t len) noexcept;

// ---------------------------------------------------------------------------
//  进程内密码学/压缩自检（env MCCHAJIAN_NET_SELFTEST=1 时由 acceptor 启动时调用）
//    · SHA-1 已知向量；AES-128 分块 FIPS-197 向量；AES-CFB8 NIST 向量（加/解密）
//    · zlib 压缩→解压往返（含 54KB 级区块包规模）
//    · RSA 生成 + PKCS#1 v1.5 往返（自行加密→私钥解密）
//  返回 true = 全部通过；report 填逐项 PASS/FAIL 明细（多行）。
bool net_selftest(std::string& report);

}  // namespace mc::net
