#pragma once

#include <array>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <span>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "packet.h"

namespace mc::net::protocol_compat {

struct Format {
    int protocol;
    std::string_view option;
    const char* core;
    const char* display;
    int registries, entries;
    std::uint8_t chunk_packet;
    constexpr bool full_tables() const noexcept { return protocol != 773; }
    constexpr bool fixed_velocity() const noexcept { return protocol <= 772; }
    constexpr bool modern() const noexcept { return protocol >= 775; }
    constexpr bool session_id() const noexcept { return protocol >= 776; }
    constexpr bool since_26_3() const noexcept { return protocol >= 777; }
    constexpr bool block_biomes() const noexcept { return protocol == 778; }
    constexpr bool deferred_compression() const noexcept { return protocol == 778; }
};

inline constexpr std::array formats{
    Format{770, "--compat-770", "1.21.5", "1.21.5", 20, 357, 0x27},
    Format{771, "--compat-771", "1.21.6", "1.21.6", 21, 361, 0x27},
    Format{772, "--compat-772", "1.21.8", "1.21.7/1.21.8", 21, 363, 0x27},
    Format{773, "--compat-773", "1.21.10", "1.21.9/1.21.10", 21, 363, 0x2c},
    Format{775, "--compat-775", "26.1.2", "26.1/26.1.1/26.1.2", 28, 382, 0x2d},
    Format{776, "--compat-776", "26.2", "26.2", 29, 397, 0x2d},
    Format{777, "--compat-777", "26.3", "26.3", 32, 432, 0x2e},
    Format{778, "--compat-778", "26.4", "26.4", 34, 601, 0x2f},
};
static_assert([] {
    for (const auto& f : formats) if (f.chunk_packet >= 0x80) return false;
    return true;
}(), "the chunk compressor requires a one-byte packet ID");

constexpr const Format* find_option(std::string_view name) noexcept {
    for (const auto& f : formats) if (name == f.option) return &f;
    return nullptr;
}

// The regular world, gameplay, player storage, menus and plugin API use
// 774 IDs. Only this connection's wire view speaks a different protocol.
enum class Registry : unsigned {
    item, entity, sound, component, stat, effect, damage, enchantment,
    block, state, block_entity, menu, attribute, particle, slot_display, argument, biome,
    clientbound, serverbound, count
};

class Tables {
public:
    static std::shared_ptr<const Tables> open(int version, const std::filesystem::path& directory,
                                              std::string& why);
    const Format& format() const noexcept { return format_; }
    int protocol() const noexcept { return format_.protocol; }
    const char* core() const noexcept { return format_.core; }
    void append_known_packs(WriteBuffer& frames) const;
    void append_configuration(WriteBuffer& frames, bool matching_pack) const;
    // A negative result is unrepresentable. In particular, 1.21.11-only
    // items are never mapped to air or to another player's property.
    int backend(Registry key, std::int32_t id) const;
    int client(Registry key, std::int32_t id) const;
    int flags(int client_state) const noexcept {
        const auto index = static_cast<std::size_t>(client_state);
        return index < flags_.size() ? flags_[index] : -1;
    }
    bool append_chunk_sections(Reader& input, WriteBuffer& output) const;
    bool append_biomes(Reader& input, WriteBuffer& output) const;

private:
    struct Table {
        std::vector<int> backend;
        std::vector<int> client;
    };
    std::array<Table, static_cast<unsigned>(Registry::count)> tables_;
    std::vector<std::uint8_t> full_, matching_, tags_, flags_;
    Format format_{};
};

class Client {
public:
    explicit Client(std::shared_ptr<const Tables> tables) : tables_(std::move(tables)) {}
    int protocol() const noexcept { return tables_->protocol(); }
    std::uint8_t chunk_packet() const noexcept { return tables_->format().chunk_packet; }

    // Assigned before PLAY is published. The owner thread uses incoming()
    // and the ordered socket writer uses outgoing(), with separate storage.
    bool incoming(PacketView& packet, std::string& why);
    bool outgoing(const std::uint8_t*& data, std::size_t& length, std::string& why);

private:
    std::shared_ptr<const Tables> tables_;
    WriteBuffer incoming_, outgoing_, payload_;
};

}  // namespace mc::net::protocol_compat
