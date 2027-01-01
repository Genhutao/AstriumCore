#pragma once

#include "buffer.h"
#include "../bridge/blockentity.h"

#include <cstdint>
#include <span>
#include <string_view>
#include <utility>

// Private InventoryBridge records. A positive revision and stack limit prefix a
// sparse snapshot. An edit is just the records, with a zero count for erases.
// The component field is disk NBT, never an opaque client-supplied patch.
namespace mc::net::ender {
inline constexpr int kSlots = 27;
inline constexpr std::size_t kMaxPayload = 2 * 1024 * 1024;
inline constexpr std::size_t kMaxBytes = kMaxPayload + 4096;
static_assert(kSlots <= containers::kMaxSlots);
inline constexpr int kMenuSlots = 55; // double chest plus cursor
static_assert(kMenuSlots <= 64);

inline bool valid_key(std::string_view key) {
    if (key.empty() || key.size() > 65535) return false;
    bool path = false;
    for (const auto c : key) {
        if (c == ':' && !path) {
            path = true;
        } else if ((c < 'a' || c > 'z') && (c < '0' || c > '9') &&
                   c != '.' && c != '-' && c != '_' && !(path && c == '/')) {
            return false;
        }
    }
    return path && key.front() != ':' && key.back() != ':';
}

// Consume one private record. Edits can erase a slot, snapshots never do.
// Bound the allocation before reading any variable-length field.
inline bool read_entry(Reader& reader, int limit, bool allow_erase, std::uint64_t& seen,
                       containers::SlotEdit& edit) {
    std::uint8_t slot, count;
    if (reader.read_u8(slot) != CodecError::none || slot >= limit || slot >= kMenuSlots ||
        (seen & (std::uint64_t{1} << slot)) ||
        reader.read_u8(count) != CodecError::none || count > 99) return false;
    seen |= std::uint64_t{1} << slot;
    edit.slot = slot;
    auto& item = edit.after;
    item = {};
    if (count == 0) return allow_erase;
    std::uint16_t key_size;
    std::int32_t size;
    const std::uint8_t* id;
    const std::uint8_t* payload;
    if (reader.read_u16(key_size) != CodecError::none ||
        reader.read_bytes(key_size, id) != CodecError::none ||
        reader.read_i32(size) != CodecError::none || size < 0 ||
        static_cast<std::size_t>(size) > kMaxPayload ||
        reader.read_bytes(static_cast<std::size_t>(size), payload) != CodecError::none) return false;
    item.id.assign(reinterpret_cast<const char*>(id), key_size);
    if (!valid_key(item.id)) return false;
    item.count = count;
    item.payload.assign(payload, payload + size);
    return true;
}

inline bool decode(std::span<const std::uint8_t> input, containers::Snapshot& out, int& max_stack) {
    if (input.size() > kMaxBytes) return false;
    Reader reader(input.data(), input.size());
    std::int64_t revision;
    std::int32_t limit;
    if (reader.read_i64(revision) != CodecError::none || revision <= 0 ||
        reader.read_i32(limit) != CodecError::none || limit <= 0) return false;
    containers::Snapshot tmp;
    tmp.revision = static_cast<containers::Revision>(revision);
    tmp.slot_count = kSlots;
    std::uint64_t seen = 0;
    while (!reader.empty()) {
        containers::SlotEdit edit;
        if (!read_entry(reader, kSlots, false, seen, edit)) return false;
        tmp.slots[edit.slot] = std::move(edit.after);
    }
    out = std::move(tmp);
    max_stack = limit;
    return true;
}

inline bool encode(std::span<const containers::SlotEdit> edits, WriteBuffer& out, int limit = kSlots) {
    if (limit < 1 || limit > kMenuSlots) return false;
    WriteBuffer tmp;
    std::uint64_t seen = 0;
    for (const auto& [slot, item] : edits) {
        if (slot < 0 || slot >= limit || (seen & (std::uint64_t{1} << slot)) ||
            item.count < 0 || item.count > 99) return false;
        seen |= std::uint64_t{1} << slot;
        tmp.append_u8(static_cast<std::uint8_t>(slot));
        tmp.append_u8(static_cast<std::uint8_t>(item.count));
        if (!item.count) continue;
        if (!valid_key(item.id) || item.payload.size() > kMaxPayload ||
            tmp.size() + 6 + item.id.size() + item.payload.size() > kMaxBytes) return false;
        tmp.append_u16(static_cast<std::uint16_t>(item.id.size()));
        tmp.append(item.id.data(), item.id.size());
        tmp.append_i32(static_cast<std::int32_t>(item.payload.size()));
        if (!item.payload.empty()) tmp.append(item.payload.data(), item.payload.size());
    }
    if (tmp.size() > kMaxBytes) return false;
    out = std::move(tmp);
    return true;
}
}  // namespace mc::net::ender
