// ============================================================================
//  native/src/net/buffer.cpp —— 写缓冲 / 读游标实现
// ============================================================================
#include "buffer.h"

#include <cstring>

namespace mc::net {

// ---------------------------------------------------------------------------
//  WriteBuffer
// ---------------------------------------------------------------------------
void WriteBuffer::append(const void* data, std::size_t len) {
    if (data == nullptr || len == 0) {
        return;
    }
    const auto* first = static_cast<const std::uint8_t*>(data);
    bytes_.insert(bytes_.end(), first, first + len);
}

void WriteBuffer::append_u16(std::uint16_t value) {
    bytes_.push_back(static_cast<std::uint8_t>((value >> 8U) & 0xFFU));
    bytes_.push_back(static_cast<std::uint8_t>(value & 0xFFU));
}

void WriteBuffer::append_i32(std::int32_t value) {
    const std::uint32_t v = static_cast<std::uint32_t>(value);
    bytes_.push_back(static_cast<std::uint8_t>((v >> 24U) & 0xFFU));
    bytes_.push_back(static_cast<std::uint8_t>((v >> 16U) & 0xFFU));
    bytes_.push_back(static_cast<std::uint8_t>((v >> 8U) & 0xFFU));
    bytes_.push_back(static_cast<std::uint8_t>(v & 0xFFU));
}

void WriteBuffer::append_i64(std::int64_t value) {
    const std::uint64_t v = static_cast<std::uint64_t>(value);
    for (int shift = 56; shift >= 0; shift -= 8) {
        bytes_.push_back(static_cast<std::uint8_t>((v >> static_cast<unsigned>(shift)) & 0xFFU));
    }
}

void WriteBuffer::append_varint(std::int32_t value) {
    std::uint8_t tmp[kVarIntMaxBytes] = {};
    const std::size_t n = varint_write(static_cast<std::uint32_t>(value), tmp, sizeof(tmp));
    bytes_.insert(bytes_.end(), tmp, tmp + n);
}

void WriteBuffer::append_varlong(std::int64_t value) {
    std::uint8_t tmp[kVarLongMaxBytes] = {};
    const std::size_t n = varlong_write(static_cast<std::uint64_t>(value), tmp, sizeof(tmp));
    bytes_.insert(bytes_.end(), tmp, tmp + n);
}

void WriteBuffer::append_string(const std::string& value) {
    append_varint(static_cast<std::int32_t>(value.size()));
    append(value.data(), value.size());
}

// ---------------------------------------------------------------------------
//  Reader
// ---------------------------------------------------------------------------
CodecError Reader::require(std::size_t bytes) const noexcept {
    return remaining() >= bytes ? CodecError::none : CodecError::truncated;
}

bool Reader::advance(std::size_t bytes) noexcept {
    if (remaining() < bytes) {
        return false;
    }
    pos_ += bytes;
    return true;
}

CodecError Reader::read_u8(std::uint8_t& out) noexcept {
    if (require(1) != CodecError::none) {
        return CodecError::truncated;
    }
    out = data_[pos_++];
    return CodecError::none;
}

CodecError Reader::read_u16(std::uint16_t& out) noexcept {
    if (require(2) != CodecError::none) {
        return CodecError::truncated;
    }
    const std::uint16_t high = static_cast<std::uint16_t>(data_[pos_]) << 8U;
    const std::uint16_t low = static_cast<std::uint16_t>(data_[pos_ + 1]);
    out = static_cast<std::uint16_t>(high | low);
    pos_ += 2;
    return CodecError::none;
}

CodecError Reader::read_i32(std::int32_t& out) noexcept {
    if (require(4) != CodecError::none) {
        return CodecError::truncated;
    }
    std::uint32_t v = 0;
    for (std::size_t i = 0; i < 4; ++i) {
        v = (v << 8U) | static_cast<std::uint32_t>(data_[pos_ + i]);
    }
    pos_ += 4;
    out = static_cast<std::int32_t>(v);
    return CodecError::none;
}

CodecError Reader::read_i64(std::int64_t& out) noexcept {
    if (require(8) != CodecError::none) {
        return CodecError::truncated;
    }
    std::uint64_t v = 0;
    for (std::size_t i = 0; i < 8; ++i) {
        v = (v << 8U) | static_cast<std::uint64_t>(data_[pos_ + i]);
    }
    pos_ += 8;
    out = static_cast<std::int64_t>(v);
    return CodecError::none;
}

CodecError Reader::read_varint(std::int32_t& out) noexcept {
    std::uint32_t value = 0;
    CodecError err = CodecError::none;
    const std::size_t used = varint_read(current(), remaining(), value, &err);
    if (used == 0) {
        return err;
    }
    pos_ += used;
    out = static_cast<std::int32_t>(value);
    return CodecError::none;
}

CodecError Reader::read_varlong(std::int64_t& out) noexcept {
    std::uint64_t value = 0;
    CodecError err = CodecError::none;
    const std::size_t used = varlong_read(current(), remaining(), value, &err);
    if (used == 0) {
        return err;
    }
    pos_ += used;
    out = static_cast<std::int64_t>(value);
    return CodecError::none;
}

CodecError Reader::read_string(std::string& out, std::size_t max_bytes) noexcept {
    const std::size_t start = pos_;
    std::int32_t length = 0;
    CodecError err = read_varint(length);
    if (err != CodecError::none) {
        pos_ = start;
        return err;
    }
    if (length < 0) {
        pos_ = start;
        return CodecError::invalid;
    }
    const std::size_t limit = max_bytes < kMaxStringBytes ? max_bytes : kMaxStringBytes;
    const auto need = static_cast<std::size_t>(length);
    if (need > limit) {
        pos_ = start;
        return CodecError::invalid;
    }
    if (remaining() < need) {
        pos_ = start;
        return CodecError::truncated;
    }
    if (!is_valid_utf8(current(), need)) {
        pos_ = start;
        return CodecError::invalid;
    }
    out.assign(reinterpret_cast<const char*>(current()), need);
    pos_ += need;
    return CodecError::none;
}

CodecError Reader::read_bytes(std::size_t count, const std::uint8_t*& out) noexcept {
    if (remaining() < count) {
        return CodecError::truncated;
    }
    out = current();
    pos_ += count;
    return CodecError::none;
}

// ---------------------------------------------------------------------------
//  UTF-8 校验
// ---------------------------------------------------------------------------
bool is_valid_utf8(const std::uint8_t* data, std::size_t size) noexcept {
    if (data == nullptr) {
        return size == 0;
    }
    std::size_t i = 0;
    while (i < size) {
        const std::uint8_t c = data[i];
        if (c < 0x80U) {
            ++i;
            continue;
        }
        std::size_t continuation = 0;
        std::uint8_t second_min = 0x80U;
        std::uint8_t second_max = 0xBFU;
        if ((c & 0xE0U) == 0xC0U) {  // 2 字节
            if (c < 0xC2U) {
                return false;  // overlong
            }
            continuation = 1;
        } else if ((c & 0xF0U) == 0xE0U) {  // 3 字节
            continuation = 2;
            if (c == 0xE0U) {
                second_min = 0xA0U;
            } else if (c == 0xEDU) {
                second_max = 0x9FU;  // 拒绝 UTF-16 代理区
            }
        } else if ((c & 0xF8U) == 0xF0U) {  // 4 字节
            continuation = 3;
            if (c == 0xF0U) {
                second_min = 0x90U;
            } else if (c == 0xF4U) {
                second_max = 0x8FU;  // ≤ U+10FFFF
            } else if (c > 0xF4U) {
                return false;
            }
        } else {
            return false;  // 孤立的续字节 / 非法首字节
        }
        if (i + continuation >= size) {
            return false;
        }
        const std::uint8_t second = data[i + 1];
        if (second < second_min || second > second_max) {
            return false;
        }
        for (std::size_t k = 2; k <= continuation; ++k) {
            const std::uint8_t b = data[i + k];
            if ((b & 0xC0U) != 0x80U) {
                return false;
            }
        }
        i += continuation + 1;
    }
    return true;
}

}  // namespace mc::net
