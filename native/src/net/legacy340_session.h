#pragma once

#include <chrono>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <optional>
#include <string>

#include "legacy340.h"
#include "legacy_preview_cache.h"

namespace mc::net::legacy340 {

struct Spawn {
    double x, y, z;
    float yaw = 0;
    float pitch = 0;
};

struct SessionConfig {
    std::filesystem::path world_directory;
    // Without an override, use the physical surface at the saved Overworld spawn.
    std::optional<Spawn> spawn;
    int view_distance = 4;  // Chebyshev chunk radius, 1 through 8.
    std::int32_t protocol = 340;  // Primary version, also used for unknown STATUS handshakes.
    std::uint32_t cache_mib = 8;  // Encoded chunk frames only. Zero disables retention.
    std::filesystem::path build_directory;  // Empty keeps the existing read-only spectator path.
    std::uint8_t max_sessions = 1;
    bool mixed = false;  // Explicitly share a frozen flat projection across supported protocols.
    bool show_players = false;  // Participant visibility is opt-in even in a shared build.
    int build_radius = 1;  // Frozen build extent. Values 2..6 enable moving 3x3 windows.
};

class World;

constexpr const char* version_name(std::int32_t protocol) noexcept {
    return protocol_profile(protocol).version;
}

std::int32_t world_protocol(const World& world) noexcept;
std::shared_ptr<const World> for_protocol(const std::shared_ptr<const World>& primary,
                                          std::int32_t protocol) noexcept;
CacheStats world_cache_stats(const World& world);

// Validates the spawn and encodes the nine required saved startup chunks.
// The result can be shared by connection threads. The source must remain read-only.
std::shared_ptr<const World> open_world(const SessionConfig& config, std::string& why);

class Session {
public:
    using Clock = std::chrono::steady_clock;

    explicit Session(std::shared_ptr<const World> world, std::int32_t entity_id = 1);
    ~Session();
    Session(const Session&) = delete;
    Session& operator=(const Session&) = delete;

    // Call on one connection thread. Output is concatenated uncompressed frames.
    // On false, flush the appended disconnect (if any) and close. After a true
    // login, route packets directly to handle and call tick on idle and active
    // iterations (ideally every 100 ms) for timeouts and surrounding chunks.
    // 1.20.2+ remains in this session for Login Acknowledged and Configuration.
    bool login(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
               std::string& why, bool compressed = false);
    bool handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                std::string& why);
    bool tick(WriteBuffer& out, Clock::time_point now, std::string& why);
    int read_wait_ms(Clock::time_point now, int idle_ms) const noexcept;
    bool playing() const noexcept;

private:
    bool enter_play(WriteBuffer& out, Clock::time_point now, std::string& why);
    class State;
    std::unique_ptr<State> state_;
};

}  // namespace mc::net::legacy340
