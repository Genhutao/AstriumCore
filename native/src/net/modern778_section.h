#pragma once

#include <cstdint>
#include <vector>

#include "buffer.h"

namespace mc::net::modern778 {

// Retain palette IDs and spans into the existing immutable terrain cache,
// never a second 384-high array of blocks. These are the stock 26.4 section
// containers with two counters and no VarInt word count.
struct Section {
    static constexpr unsigned kCells = 4096;
    static constexpr int kMaxState = 37839;
    std::vector<std::uint16_t> palette;
    const std::uint8_t* words = nullptr;
    std::uint8_t width = 0;

    bool read(Reader& reader, bool blocks) {
        constexpr auto ok = CodecError::none;
        if (reader.read_u8(width) != ok || (width > 8 && (!blocks || width != 16))) return false;
        if (width <= 8) {
            std::int32_t size = 1;
            if (width && (reader.read_varint(size) != ok || size < 2 || size > (1 << width))) return false;
            for (int i = 0; i < size; ++i) {
                std::int32_t state = 0;
                if (reader.read_varint(state) != ok || state < 0 || state > (blocks ? kMaxState : 67)) return false;
                palette.push_back(static_cast<std::uint16_t>(state));
            }
        }
        if (width == 0) return true;
        const unsigned per_word = 64U / width;
        return reader.read_bytes(8U * ((kCells + per_word - 1U) / per_word), words) == ok;
    }

    int get(unsigned cell) const {
        if (!width) return palette.front();
        const unsigned per_word = 64U / width;
        Reader word(words + (cell / per_word) * 8U, 8);
        std::int64_t packed = 0;
        if (word.read_i64(packed) != CodecError::none) return -1;
        const auto index = (static_cast<std::uint64_t>(packed) >> ((cell % per_word) * width)) & ((1U << width) - 1U);
        if (palette.empty()) return index <= kMaxState ? static_cast<int>(index) : -1;
        return index < palette.size() ? palette[static_cast<std::size_t>(index)] : -1;
    }
};

}  // namespace mc::net::modern778
