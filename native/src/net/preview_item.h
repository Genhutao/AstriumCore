#pragma once

#include <array>
#include <chrono>
#include <cstdint>

#include "buffer.h"

namespace mc::net::preview {

// Canonical material IDs 1..7 represent stone and its six plain variants.
// Only the 1.12.2 wire still splits them into a base item and damage value.
struct Stack {
    std::uint8_t item = 0, count = 0;
    bool operator==(const Stack&) const = default;
};

enum class Hand : std::uint8_t { main, off };
using Hands = std::array<Stack, 2>;

struct Equipment {
    Hands held{};
    std::uint32_t swing = 0;
    Hand hand = Hand::main;
    std::chrono::steady_clock::time_point started{};
};

inline void write_stack(WriteBuffer& out, std::int32_t protocol, Stack stack) {
    if (protocol >= 766) {
        out.append_varint(stack.count);
        if (stack.count) {
            out.append_varint(stack.item);
            out.append_u16(0);  // no added or removed components
        }
        return;
    }
    if (protocol <= 401) {
        out.append_u16(!stack.item ? 0xffff : protocol == 340 ? 1 : stack.item);
    } else {
        out.append_u8(stack.item ? 1 : 0);
        if (stack.item) out.append_varint(stack.item);
    }
    if (!stack.item) return;
    out.append_u8(stack.count);
    if (protocol == 340) out.append_u16(static_cast<std::uint16_t>(stack.item - 1));
    out.append_u8(0);  // no NBT
}

}  // namespace mc::net::preview
