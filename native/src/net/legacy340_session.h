#pragma once

#include <chrono>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <optional>
#include <string>

#include "packet.h"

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
};

class World;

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
    bool login(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
               std::string& why);
    bool handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                std::string& why);
    bool tick(WriteBuffer& out, Clock::time_point now, std::string& why);

private:
    class State;
    std::unique_ptr<State> state_;
};

}  // namespace mc::net::legacy340
