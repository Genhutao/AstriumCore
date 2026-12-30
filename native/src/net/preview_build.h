#pragma once

#include <array>
#include <chrono>
#include <filesystem>
#include <memory>
#include <optional>
#include <span>

#include "packet.h"
#include "preview_build_wire.h"
#include "preview_chest.h"
#include "preview_item.h"
#include "preview_store.h"

namespace mc::net::preview {

// Adapters must own or retain immutable validated source data for the room's
// lifetime. Negative means unavailable, zero is air, positive IDs identify
// source blocks. A stored edit uses canonical material 1..7.
class BuildTerrain {
public:
    virtual ~BuildTerrain() = default;
    virtual int state(std::int32_t x, std::int32_t y, std::int32_t z) const noexcept = 0;
    virtual bool contains_y(std::int32_t y) const noexcept { return y >= 0 && y < 256; }
    virtual int display(int state, std::int32_t /*protocol*/) const noexcept { return state; }
    virtual bool supports(int state) const noexcept = 0;
};

struct BuildPosition {
    double x, y, z;
};
using BuildPlayer = std::array<std::uint8_t, 16>;
class BuildRoom;
struct BuildSnapshot;

std::shared_ptr<BuildRoom> open_build_room(const std::filesystem::path& directory,
                                          std::span<const std::filesystem::path> inputs,
                                          const Store::Fingerprint& fingerprint,
                                          std::unique_ptr<BuildTerrain> terrain, std::string& why);

class BuildSession {
public:
    enum class Result { unrelated, handled, malformed, save_failed };
    using Clock = std::chrono::steady_clock;

    BuildSession(BuildRoom& room, const BuildPlayer& id, std::int32_t protocol,
                 std::int32_t cx, std::int32_t cz, int radius);
    ~BuildSession();
    BuildSession(const BuildSession&) = delete;
    BuildSession& operator=(const BuildSession&) = delete;
    // The caller owns one connection. Keep its slot through configuration
    // and release on every exit, including a failed send or a passive reset.
    bool join(BuildPosition spawn);
    void move(BuildPosition position);
    void spawn(WriteBuffer& out);
    bool open_chest(WriteBuffer& out, Clock::time_point now);
    Hands hands() const;
    void shift(std::int32_t cx, std::int32_t cz);
    void sync(WriteBuffer& out);
    Result handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                  const BuildPosition& position, bool ready, std::optional<Hand>* swing = nullptr);

private:
    using Snapshot = std::shared_ptr<const BuildSnapshot>;
    struct Bounds {
        std::int32_t min_x, max_x, min_z, max_z;
        bool contains(std::uint64_t point) const;
    };

    bool visible(std::uint64_t point) const;
    void update(WriteBuffer& out, const Snapshot& current, std::uint64_t point) const;
    void sync(WriteBuffer& out, const Snapshot& current, std::optional<std::uint64_t> predicted);
    void menu(WriteBuffer& out, const Snapshot& current);
    void chest_contents(WriteBuffer& out, const Snapshot& current);
    void chest_cursor(WriteBuffer& out);
    void close_chest(WriteBuffer& out, bool expired);
    Result chest_action(const PacketView& packet, WriteBuffer& out, Clock::time_point now, bool ready);
    bool spend(Clock::time_point now);

    BuildRoom& room_;
    BuildPlayer id_;
    const std::int32_t protocol_;
    const BuildWire wire_;
    const int radius_;
    Bounds window_, retained_;
    Snapshot seen_;
    int seat_ = -1;
    Clock::time_point refill_{};
    std::int32_t menu_state_ = 0;
    std::int32_t chest_state_ = 0;
    std::uint64_t chest_revision_ = 0;
    chest::Selection cursor_;
    std::uint8_t chest_id_ = 0;
    bool chest_open_ = false;
    std::uint16_t next_transaction_ = 1;
    std::optional<std::uint16_t> rejected_transaction_;
    Clock::time_point chest_deadline_{};
    std::int32_t last_sequence_ = -1;
    unsigned budget_ = 16;
    std::uint16_t selected_ = 0;
    bool refresh_ = true;
};

}  // namespace mc::net::preview
