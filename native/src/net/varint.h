// ============================================================================
//  native/src/net/varint.h —— Minecraft Java 协议 VarInt / VarLong 编解码
//
//  协议定义（https://wiki.vg/Protocol）：
//    VarInt  = 7 bit/字节，低位在前，最高位 = "后续还有字节"，最多 5 字节（32 位）
//    VarLong = 同上，最多 10 字节（64 位）
//  协议里的 VarInt 在语义上是**无符号 32 位补码**（-1 == 0xFFFFFFFF，编码 5 字节）。
//
//  安全约定（恶意输入不能崩）：
//    - 所有解码都做边界检查，不读越界内存（无 UB）；
//    - 输入不够 → CodecError::truncated（调用方应"再读一些数据"）；
//    - 超过 5/10 字节、或最后一字节高位越界 → CodecError::too_long；
//    - 返回 0 一律表示失败，错误原因由可选的 out 参数给出。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>

namespace mc::net {

enum class CodecError : std::uint8_t {
    none = 0,   // 成功
    truncated,  // 输入字节不足（需要更多数据；不属于恶意输入）
    too_long,   // 超过 VarInt(5)/VarLong(10) 字节上限，或值越界
    invalid,    // 内容非法（UTF-8 错误 / 长度非法 / 包格式非法）
};

constexpr std::size_t kVarIntMaxBytes = 5;
constexpr std::size_t kVarLongMaxBytes = 10;

// 编码后占用的字节数（1..5 / 1..10）
std::size_t varint_size(std::uint32_t value) noexcept;
std::size_t varlong_size(std::uint64_t value) noexcept;

// 编码到 dst（最多 cap 字节）。成功返回写入字节数；cap 不足返回 0（不写）。
std::size_t varint_write(std::uint32_t value, std::uint8_t* dst, std::size_t cap) noexcept;
std::size_t varlong_write(std::uint64_t value, std::uint8_t* dst, std::size_t cap) noexcept;

// 解码 src[0..len)。成功返回消费的字节数并写 out；失败返回 0，err（可为 null）给出原因。
// truncated 时保证不读越界，且不会修改 out。
std::size_t varint_read(const std::uint8_t* src, std::size_t len, std::uint32_t& out,
                        CodecError* err = nullptr) noexcept;
std::size_t varlong_read(const std::uint8_t* src, std::size_t len, std::uint64_t& out,
                         CodecError* err = nullptr) noexcept;

// 供日志使用
const char* codec_error_name(CodecError err) noexcept;

}  // namespace mc::net
