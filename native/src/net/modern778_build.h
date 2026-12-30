#pragma once

#include "modern778.h"
#include "modern778_play.h"
#include "preview_build.h"

namespace mc::net::modern778 {

using BuildRoom = preview::BuildRoom;
class Projection777;

// The frames are the same immutable, validated bytes sent to the clients.
// Their owner (Preview) must outlive the room and all sessions.
using TerrainFrame = std::span<const std::uint8_t>;
std::shared_ptr<BuildRoom> open_build_room(const std::filesystem::path& directory,
                                          std::span<const std::filesystem::path> inputs, std::int64_t seed,
                                          std::span<const TerrainFrame> chunks, std::string& why,
                                          std::shared_ptr<const Projection777> alternate = {});

class BuildSession {
public:
    using Result = preview::BuildSession::Result;
    using Clock = preview::BuildSession::Clock;

    BuildSession(BuildRoom& room, const Uuid& id, std::int32_t cx, std::int32_t cz,
                 Release release = Release::v264);
    bool join(const Position& spawn) { return session_.join({spawn.x, spawn.y, spawn.z}); }
    void move(const Position& position) { session_.move({position.x, position.y, position.z}); }
    void spawn(WriteBuffer& out) { session_.spawn(out); }
    bool open_chest(WriteBuffer& out, Clock::time_point now) { return session_.open_chest(out, now); }
    preview::Hands hands() const { return session_.hands(); }
    void shift(std::int32_t cx, std::int32_t cz) { session_.shift(cx, cz); }
    void sync(WriteBuffer& out) { session_.sync(out); }
    Result handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                  const Position& position, bool ready, std::optional<preview::Hand>* swing = nullptr) {
        return session_.handle(packet, out, now, {position.x, position.y, position.z}, ready, swing);
    }

private:
    preview::BuildSession session_;
};

}  // namespace mc::net::modern778
