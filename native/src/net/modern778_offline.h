#pragma once

#include <chrono>
#include <cstdint>
#include <span>
#include <string>

#include "modern778.h"
#include "modern778_config.h"

namespace mc::net::modern778 {

// A non-owning view of the release-specific Registry Data + Update Tags bundles.
// Caller must verify both bundle digests and retain immutable storage for the session.
struct RegistryFrames {
    std::span<const std::uint8_t> matching_core;
    std::span<const std::uint8_t> full_nbt;
    Release release = Release::v264;
};

// Login and configuration for the explicit loopback offline preview only.
// No encryption, compression, transfer or authenticated identity is negotiated.
class OfflineConfigSession {
public:
    using Clock = std::chrono::steady_clock;
    enum class Phase { login_start, login_ack, known_packs, config_finish, ready, closed };

    OfflineConfigSession(RegistryFrames frames, Uuid server_session_id, Clock::time_point now);

    Phase phase() const noexcept { return phase_; }
    const GameProfile& profile() const noexcept { return profile_; }
    const ClientInformation* client_information() const noexcept {
        return has_information_ ? &information_ : nullptr;
    }

    // False means close after flushing any appended disconnect. At ready the
    // caller takes over PLAY before dispatching another inbound packet.
    bool handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                std::string& why);
    bool tick(WriteBuffer& out, Clock::time_point now, std::string& why);

private:
    bool fail(WriteBuffer& out, std::string& why, const char* reason);
    void advance(Phase next, Clock::time_point now) noexcept;

    RegistryFrames frames_;
    Uuid server_session_id_;
    Clock::time_point deadline_;
    Phase phase_;
    GameProfile profile_;
    ClientInformation information_;
    bool has_information_ = false;
};

}  // namespace mc::net::modern778
