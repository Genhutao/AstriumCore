#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <filesystem>
#include <limits>
#include <memory>
#include <span>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

#include "packet.h"

namespace mc::net::protocol_compat {

constexpr bool classic_protocol(int protocol) noexcept {
    return protocol == 735 || protocol == 736 || protocol == 751 || protocol == 753 || protocol == 754;
}

struct Format {
    int protocol;
    std::string_view option;
    const char* core;
    const char* display;
    int registries, entries;
    std::uint8_t chunk_packet;
    constexpr bool full_tables() const noexcept { return protocol != 773; }
    constexpr bool classic_world() const noexcept { return classic_protocol(protocol); }
    constexpr bool early_1_16() const noexcept { return protocol == 735 || protocol == 736; }
    constexpr bool split_chunk_light() const noexcept { return protocol < 757; }
    constexpr bool menu_state() const noexcept { return protocol >= 756; }
    constexpr bool pre_1_19() const noexcept { return protocol < 759; }
    constexpr bool pre_1_19_3() const noexcept { return protocol < 761; }
    constexpr bool pre_1_19_4() const noexcept { return protocol < 762; }
    constexpr bool legacy_light_flags() const noexcept { return protocol < 763; }
    constexpr bool portal_cooldown() const noexcept { return protocol >= 763; }
    constexpr bool configuration() const noexcept { return protocol >= 764; }
    constexpr bool named_nbt() const noexcept { return protocol < 764; }
    constexpr bool legacy_effect_ids() const noexcept { return protocol < 764; }
    constexpr bool json_components() const noexcept { return protocol < 765; }
    constexpr bool known_packs() const noexcept { return protocol >= 766; }
    constexpr bool item_components() const noexcept { return protocol >= 766; }
    constexpr bool separate_orb_spawn() const noexcept { return protocol < 770; }
    constexpr bool strict_login_flag() const noexcept { return protocol == 766 || protocol == 767; }
    constexpr bool named_recipes() const noexcept { return protocol < 768; }
    constexpr bool pre_1_21_2() const noexcept { return protocol < 768; }
    constexpr bool counted_palettes() const noexcept { return protocol < 770; }
    constexpr unsigned direct_biome_bits() const noexcept { return split_chunk_light() ? 8U : protocol <= 768 ? 6U : 7U; }
    constexpr bool hashed_clicks() const noexcept { return protocol >= 770; }
    constexpr bool fixed_velocity() const noexcept { return protocol <= 772; }
    constexpr bool modern() const noexcept { return protocol >= 775; }
    constexpr bool session_id() const noexcept { return protocol >= 776; }
    constexpr bool since_26_3() const noexcept { return protocol >= 777; }
    constexpr bool block_biomes() const noexcept { return protocol == 778; }
    constexpr bool deferred_compression() const noexcept { return protocol == 778; }
};

inline constexpr std::array formats{
    Format{735, "--compat-735", "1.16", "1.16", 1, 4, 0x21},
    Format{736, "--compat-736", "1.16.1", "1.16.1", 1, 4, 0x21},
    Format{751, "--compat-751", "1.16.2", "1.16.2", 2, 83, 0x20},
    Format{753, "--compat-753", "1.16.3", "1.16.3", 2, 83, 0x20},
    Format{754, "--compat-754", "1.16.5", "1.16.4/1.16.5", 2, 83, 0x20},
    Format{755, "--compat-755", "1.17", "1.17", 2, 85, 0x22},
    Format{756, "--compat-756", "1.17.1", "1.17.1", 2, 85, 0x22},
    Format{757, "--compat-757", "1.18.1", "1.18/1.18.1", 2, 65, 0x22},
    Format{758, "--compat-758", "1.18.2", "1.18.2", 2, 65, 0x22},
    Format{759, "--compat-759", "1.19", "1.19", 3, 75, 0x1f},
    Format{760, "--compat-760", "1.19.2", "1.19.1/1.19.2", 3, 74, 0x21},
    Format{761, "--compat-761", "1.19.3", "1.19.3", 3, 74, 0x20},
    Format{762, "--compat-762", "1.19.4", "1.19.4", 6, 116, 0x24},
    Format{763, "--compat-763", "1.20.1", "1.20/1.20.1", 6, 145, 0x24},
    Format{764, "--compat-764", "1.20.2", "1.20.2", 6, 145, 0x25},
    Format{765, "--compat-765", "1.20.4", "1.20.3/1.20.4", 6, 145, 0x25},
    Format{766, "--compat-766", "1.20.6", "1.20.5/1.20.6", 8, 196, 0x27},
    Format{767, "--compat-767", "1.21.1", "1.21/1.21.1", 11, 313, 0x27},
    Format{768, "--compat-768", "1.21.3", "1.21.2/1.21.3", 12, 323, 0x28},
    Format{769, "--compat-769", "1.21.4", "1.21.4", 12, 325, 0x28},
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
    std::span<const std::uint8_t> dimension_holder(int type) const noexcept {
        if (type == 0) return holders_[0];
        if (type == 3) return holders_[1];
        if (type == 2) return holders_[2];
        return {};
    }
    bool living_spawn(int type) const noexcept {
        return static_cast<std::size_t>(type) < living_.size() && living_[static_cast<unsigned>(type)] != 0;
    }
    std::span<const std::uint8_t> join_registry() const noexcept {
        if (format_.configuration()) return {};
        return full_;
    }
    void append_join_features(WriteBuffer& frames) const;
    // A negative result is unrepresentable. In particular, 1.21.11-only
    // items are never mapped to air or to another player's property.
    int backend(Registry key, std::int32_t id) const;
    int client(Registry key, std::int32_t id) const;
    int flags(int client_state) const noexcept {
        const auto index = static_cast<std::size_t>(client_state);
        return index < flags_.size() ? flags_[index] : -1;
    }
    bool append_chunk_sections(Reader& input, WriteBuffer& output, unsigned* section_count = nullptr) const;
    bool append_biomes(Reader& input, WriteBuffer& output) const;
    std::string_view legacy_key(Registry key, std::int32_t backend_id) const noexcept;
    int legacy_item(std::string_view name) const noexcept;
    int legacy_effect(std::string_view name) const noexcept;
    bool damageable(std::int32_t old_id) const noexcept {
        const auto index = static_cast<std::size_t>(old_id);
        return index < damageable_.size() && damageable_[index] != 0;
    }
    std::span<const std::uint8_t> recipe_catalog() const noexcept { return recipe_catalog_; }
    const std::string& recipe_name(int display) const noexcept;
    int recipe_display(const std::string& name) const;

private:
    struct Table {
        std::vector<int> backend;
        std::vector<int> client;
        std::vector<std::string> names;
    };
    std::array<Table, static_cast<unsigned>(Registry::count)> tables_;
    std::vector<std::uint8_t> full_, matching_, tags_, flags_, damageable_;
    std::array<std::vector<std::uint8_t>, 3> holders_;
    std::vector<std::uint8_t> living_;
    std::vector<int> legacy_item_order_;
    std::vector<std::uint8_t> recipe_catalog_;
    std::vector<std::string> recipe_names_;
    std::unordered_map<std::string, int> recipe_displays_;
    Format format_{};
};

// 1.18 sends just a name. 1.19 has an optional key, 1.19.1/2 an optional key and UUID,
// and 1.19.3–1.20.1 an optional UUID. Pass only the name and any UUID
// on to the shared parser after checking the version-specific boundary.
bool optional_uuid_login(PacketView& login, WriteBuffer& scratch, std::string& error,
                         const Format& format);

// Internal queue message consumed by the 1.18 adapter. No protocol
// number is reserved on the network. It passes the final backend state
// through the same ordered mapper and compressor as Block Update.
inline constexpr int kInternalBreakResult = 0x100;
inline constexpr int kInternalContainerAck = 0x101;
inline constexpr int kInternalClassicRecipeSettings = 0x102;
void append_break_result(WriteBuffer& frames, int x, int y, int z, std::uint32_t state,
                         int action, bool accepted);

class Client {
public:
    explicit Client(std::shared_ptr<const Tables> tables) : tables_(std::move(tables)) {}
    int protocol() const noexcept { return tables_->protocol(); }
    bool classic_world() const noexcept { return tables_->format().classic_world(); }
    std::uint8_t chunk_packet() const noexcept { return tables_->format().chunk_packet; }

    // Assigned before PLAY is published. The owner thread uses incoming()
    // and the ordered socket writer uses outgoing(), with separate storage.
    bool incoming(PacketView& packet, std::string& why, int own_entity = -1,
                  float yaw = std::numeric_limits<float>::quiet_NaN(),
                  float pitch = std::numeric_limits<float>::quiet_NaN(),
                  bool* rejected_creative = nullptr);
    bool outgoing(const std::uint8_t*& data, std::size_t& length, std::string& why);
    // Called by the connection owner only after the authoritative click.
    void confirm_classic_click(WriteBuffer& frames, bool committed);

private:
    std::shared_ptr<const Tables> tables_;
    WriteBuffer incoming_, outgoing_, payload_;
    // Named recipe mutations include all eight settings.
    // Only the ordered writer accesses this copy.
    std::array<std::uint8_t, 8> book_settings_{};
    // 1.17 has no window revision on the wire. The ordered writer
    // publishes the last accepted snapshot for the player inventory and
    // the open menu. The owner consumes it once, after parsing a click.
    std::array<std::atomic<int>, 2> menu_117_{-1, -1};
    // Owner only. A rejected 1.16 action requires the matching receipt
    // before another transaction can spend a published menu revision.
    int action_754_ = -1;
    int rejected_754_ = -1;
    std::array<int, 2> previous_754_{-1, -1};
    // Only the ordered writer observes dimension changes. Until 1.21.9
    // the stock End dimension has no sky light engine.
    bool omit_end_sky_ = false;
    // Ordered writer only. Beacon properties share a packet with unrelated menus.
    int legacy_beacon_window_ = 0;
    // Old clients have a dedicated experience-orb spawn, no chicken
    // variants and, before 1.21.2, different arrow metadata.
    std::unordered_map<int, int> classic_entities_;
    bool classic_entity(const PacketView& frame, int& type);
    // Before 1.21.6 separate press/release commands also affect the
    // shift bit. Preserve the latest directional input for this peer only.
    std::uint8_t input_flags_ = 0;
};

}  // namespace mc::net::protocol_compat
