// ============================================================================
//  native/src/net/varint.cpp —— VarInt / VarLong 编解码实现
// ============================================================================
#include "varint.h"

namespace mc::net {
namespace {

void set_error(CodecError* err, CodecError value) noexcept {
    if (err != nullptr) {
        *err = value;
    }
}

// 位宽 bits 的 varint 解码核心：
//   max_bytes  = 上限字节数（VarInt=5 / VarLong=10）
//   last_max   = 最后一字节允许的最大值（VarInt=0x0F / VarLong=0x01，其余位属于溢出）
template <typename UInt>
std::size_t read_var_impl(const std::uint8_t* src, std::size_t len, UInt& out, CodecError* err,
                          std::size_t max_bytes, std::uint8_t last_max) noexcept {
    if (src == nullptr || len == 0) {
        set_error(err, CodecError::truncated);
        return 0;
    }
    UInt value = 0;
    unsigned shift = 0;
    for (std::size_t i = 0; i < len; ++i) {
        if (i >= max_bytes) {  // 到达上限后仍有数据（调用方给了更长输入）→ 超长
            set_error(err, CodecError::too_long);
            return 0;
        }
        const std::uint8_t byte = src[i];
        if (i + 1 == max_bytes) {
            // 末字节只允许 last_max 的位；高位（含 continuation 位）都代表 32/64 位溢出。
            if (byte > last_max) {
                set_error(err, CodecError::too_long);
                return 0;
            }
        }
        value |= static_cast<UInt>(static_cast<UInt>(byte & 0x7FU) << shift);
        if ((byte & 0x80U) == 0U) {
            out = value;
            set_error(err, CodecError::none);
            return i + 1;
        }
        shift += 7U;
    }
    // 输入耗尽但仍有 continuation 位：输入不完整（不是错误输入）。
    set_error(err, CodecError::truncated);
    return 0;
}

template <typename UInt>
std::size_t var_size_impl(UInt value) noexcept {
    std::size_t size = 1;
    while (value >= 0x80U) {
        value = static_cast<UInt>(value >> 7U);
        ++size;
    }
    return size;
}

template <typename UInt>
std::size_t write_var_impl(UInt value, std::uint8_t* dst, std::size_t cap) noexcept {
    if (dst == nullptr) {
        return 0;
    }
    const std::size_t needed = var_size_impl(value);
    if (needed > cap) {
        return 0;
    }
    std::size_t written = 0;
    while (value >= 0x80U) {
        dst[written++] = static_cast<std::uint8_t>((value & 0x7FU) | 0x80U);
        value = static_cast<UInt>(value >> 7U);
    }
    dst[written++] = static_cast<std::uint8_t>(value);
    return written;
}

}  // namespace

std::size_t varint_size(std::uint32_t value) noexcept {
    return var_size_impl<std::uint32_t>(value);
}

std::size_t varlong_size(std::uint64_t value) noexcept {
    return var_size_impl<std::uint64_t>(value);
}

std::size_t varint_write(std::uint32_t value, std::uint8_t* dst, std::size_t cap) noexcept {
    return write_var_impl<std::uint32_t>(value, dst, cap);
}

std::size_t varlong_write(std::uint64_t value, std::uint8_t* dst, std::size_t cap) noexcept {
    return write_var_impl<std::uint64_t>(value, dst, cap);
}

std::size_t varint_read(const std::uint8_t* src, std::size_t len, std::uint32_t& out,
                        CodecError* err) noexcept {
    return read_var_impl<std::uint32_t>(src, len, out, err, kVarIntMaxBytes, 0x0FU);
}

std::size_t varlong_read(const std::uint8_t* src, std::size_t len, std::uint64_t& out,
                         CodecError* err) noexcept {
    return read_var_impl<std::uint64_t>(src, len, out, err, kVarLongMaxBytes, 0x01U);
}

const char* codec_error_name(CodecError err) noexcept {
    switch (err) {
        case CodecError::none:
            return "none";
        case CodecError::truncated:
            return "truncated";
        case CodecError::too_long:
            return "too_long";
        case CodecError::invalid:
            return "invalid";
        default:
            return "unknown";
    }
}

}  // namespace mc::net
