// ============================================================================
//  native/src/net/buffer.h —— 可增长写缓冲 + 只读游标
//
//  - WriteBuffer：内部 std::vector<uint8_t>，提供 append/reserve 与
//    MC 协议基本类型写入（定长整数一律大端网络序）。
//  - Reader：零拷贝只读游标；每个 read_* 越界返回 CodecError，不抛异常。
//  - MC 字符串：VarInt 字节长度 + UTF-8，最大 32767 字节（本实现按字节上限）。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "varint.h"

namespace mc::net {

constexpr std::size_t kMaxStringBytes = 32767;  // 协议字符串上限（字符数，这里按字节数执行）

// ---------------------------------------------------------------------------
//  写缓冲
// ---------------------------------------------------------------------------
class WriteBuffer {
public:
    WriteBuffer() = default;

    void reserve(std::size_t bytes) { bytes_.reserve(bytes); }
    void clear() noexcept { bytes_.clear(); }

    void append(const void* data, std::size_t len);
    void append_u8(std::uint8_t value) { bytes_.push_back(value); }
    void append_u16(std::uint16_t value);   // 大端
    void append_i32(std::int32_t value);    // 大端
    void append_i64(std::int64_t value);    // 大端
    void append_varint(std::int32_t value); // 补码语义的无符号 VarInt
    void append_varlong(std::int64_t value);
    void append_string(const std::string& value);  // VarInt 长度 + UTF-8

    std::size_t size() const noexcept { return bytes_.size(); }
    bool empty() const noexcept { return bytes_.empty(); }
    const std::uint8_t* data() const noexcept { return bytes_.data(); }
    const std::vector<std::uint8_t>& raw() const noexcept { return bytes_; }
    std::vector<std::uint8_t>& raw() noexcept { return bytes_; }

private:
    std::vector<std::uint8_t> bytes_;
};

// ---------------------------------------------------------------------------
//  读游标
// ---------------------------------------------------------------------------
class Reader {
public:
    Reader(const std::uint8_t* data, std::size_t size) noexcept
        : data_(data), size_(size) {}
    explicit Reader(const std::vector<std::uint8_t>& bytes) noexcept
        : data_(bytes.data()), size_(bytes.size()) {}

    void reset(const std::uint8_t* data, std::size_t size) noexcept {
        data_ = data;
        size_ = size;
        pos_ = 0;
    }

    std::size_t position() const noexcept { return pos_; }
    std::size_t remaining() const noexcept { return size_ - pos_; }
    bool empty() const noexcept { return pos_ >= size_; }
    const std::uint8_t* current() const noexcept {
        return data_ != nullptr ? data_ + pos_ : nullptr;
    }

    // 成功返回 true 并前进；失败不前进。
    bool advance(std::size_t bytes) noexcept;

    CodecError read_u8(std::uint8_t& out) noexcept;
    CodecError read_u16(std::uint16_t& out) noexcept;  // 大端
    CodecError read_i32(std::int32_t& out) noexcept;   // 大端
    CodecError read_i64(std::int64_t& out) noexcept;   // 大端
    CodecError read_varint(std::int32_t& out) noexcept;
    CodecError read_varlong(std::int64_t& out) noexcept;
    // max_bytes：允许的最大字节长度（默认 32767；上限强制 ≤ kMaxStringBytes）
    CodecError read_string(std::string& out, std::size_t max_bytes = kMaxStringBytes) noexcept;
    // 零拷贝切片
    CodecError read_bytes(std::size_t count, const std::uint8_t*& out) noexcept;

private:
    CodecError require(std::size_t bytes) const noexcept;

    const std::uint8_t* data_ = nullptr;
    std::size_t size_ = 0;
    std::size_t pos_ = 0;
};

// UTF-8 校验（拒绝 overlong / 代理区 / >U+10FFFF / 孤立续字节）
bool is_valid_utf8(const std::uint8_t* data, std::size_t size) noexcept;

}  // namespace mc::net
