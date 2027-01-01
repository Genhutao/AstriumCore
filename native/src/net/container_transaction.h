#pragma once

#include "container_slots.h"

#include <array>
#include <cstdint>
#include <span>

namespace mc::net::container_transaction {

// Descriptor row: item ID, count, max count, components (0/1/2), identity, equipment | flags.
// Reliable empty rows are all zero. For an unreliable row, only the flags word is read.
inline constexpr int kDescriptorStride = 6;
// Edit row: source owner, original source index, item ID, count, component identity.
// Keep and Clear rows have zero payload fields.
inline constexpr int kEditStride = 5;
inline constexpr int kDescriptorInts = container_slots::kPlayerSlots * kDescriptorStride;
inline constexpr int kEditInts = container_slots::kPlayerSlots * kEditStride;

inline constexpr std::int32_t kStackable = 0x100;
inline constexpr std::int32_t kEmptyBucket = 0x200;
inline constexpr std::int32_t kCustomPickup = 0x400;
inline constexpr std::int32_t kBindingCurse = 0x800;
inline constexpr std::int32_t kUnreliableSlot = 0x1000;
// The Java stack has an explicit patch, even if its effective components equal a prototype.
// Java-only unless a verified lossless writer is installed for that menu.
inline constexpr std::int32_t kHasRawPatch = 0x2000;
inline constexpr std::int32_t kGrindable = 0x4000;

inline constexpr std::int32_t kKeep = -1;
inline constexpr std::int32_t kClear = 0;
inline constexpr std::int32_t kPlayer = 1;
inline constexpr std::int32_t kTop = 2;
inline constexpr std::int32_t kCursor = 3;

struct Options {
    int top_limit = 99;
    bool allow_top = false;     // Lossless native storage is available for changed top slots.
    bool allow_top_to_player_patch = false;  // Java validates the full disk payload before commit.
    bool allow_cursor = false;  // Native cursor writer is available for confirmed prototypes.
    bool allow_drop = false;    // Caller can deliver a confirmed prototype drop atomically.
    bool bypass_binding = false;
    bool creative = false;

    // Optional server-owned item classification for player QUICK_MOVE into furnace slots.
    const void* classification_context = nullptr;
    bool (*is_smeltable)(const void*, const container_slots::Stack&) noexcept = nullptr;
    bool (*is_fuel)(const void*, const container_slots::Stack&) noexcept = nullptr;
    bool allow_potion_payloads = false;  // Only when the caller can commit the validated potion payload.
    bool (*brewing_slot)(int slot, int item_id) noexcept = nullptr;
    // The Java inventory lock protects a full component round-trip for this menu.
    bool full_payloads = false;
};

struct PreparedClick {
    container_slots::Transaction transaction{};
    // Indexed by destination local player slot. A Player source refers to the original Java
    // snapshot, which the caller must retain until all edits have been applied atomically.
    std::array<std::int32_t, kEditInts> edits{};
};

// Server-owned snapshots only. native_snapshot supplies menu, top_count, top and cursor.
// Its player/selected_hotbar fields are ignored. descriptors must contain exactly 41x6 ints.
// The return value is true for applied/no-op. On false, transaction reports a rejection
// with zero changes, unchanged cursor, no drop, and every edit set to Keep.
// The caller validates the click against the active menu, then owns commit and side effects.
[[nodiscard]] bool prepare_click(const container_slots::Snapshot& native_snapshot,
                                 container_slots::Click click, int selected_hotbar,
                                 int player_limit, std::span<const std::int32_t> descriptors,
                                 const Options& options, PreparedClick& output) noexcept;

}  // namespace mc::net::container_transaction
