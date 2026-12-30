#include "modern778_offline.h"

#include <array>
#include <utility>

#include "login.h"
#include "status.h"

namespace mc::net::modern778 {
namespace {
constexpr auto kStageTimeout = std::chrono::seconds(15);
constexpr std::int32_t kConfigCustomPayload = 0x02;
constexpr std::size_t kMaxCustomPayload = 32767;

const std::array<KnownPack, 1> kCore264 = {{{"minecraft", "core", "26.4"}}};
const std::array<KnownPack, 1> kCore263 = {{{"minecraft", "core", "26.3"}}};
const std::array<std::string, 1> kFeatures = {"minecraft:vanilla"};

bool matches_core(const std::vector<KnownPack>& packs, const KnownPack& core) {
    return packs.size() == 1 && packs[0].name_space == core.name_space &&
           packs[0].id == core.id && packs[0].version == core.version;
}

bool valid_name(const std::string& name) {
    if (name.empty() || name.size() > 16) {
        return false;
    }
    for (const auto c : name) {
        if (!(c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
              (c >= '0' && c <= '9'))) {
            return false;
        }
    }
    return true;
}
}  // namespace

OfflineConfigSession::OfflineConfigSession(RegistryFrames frames, Uuid server_session_id,
                                           Clock::time_point now)
    : frames_(frames), server_session_id_(server_session_id), deadline_(now + kStageTimeout),
      phase_(Phase::login_start) {}

void OfflineConfigSession::advance(Phase next, Clock::time_point now) noexcept {
    phase_ = next;
    deadline_ = now + kStageTimeout;
}

bool OfflineConfigSession::fail(WriteBuffer& out, std::string& why, const char* reason) {
    why = release_message(frames_.release, reason);
    if (phase_ == Phase::login_start || phase_ == Phase::login_ack) {
        append_login_disconnect(out, why);
    } else if (phase_ == Phase::known_packs || phase_ == Phase::config_finish) {
        (void)append_config_disconnect(out, why);
    }
    phase_ = Phase::closed;
    return false;
}

bool OfflineConfigSession::tick(WriteBuffer& out, Clock::time_point now, std::string& why) {
    why.clear();
    if (phase_ == Phase::closed) {
        why = release_message(frames_.release, "26.4 preview session closed");
        return false;
    }
    if (phase_ != Phase::ready && now >= deadline_) {
        return fail(out, why, "Timed out during 26.4 login or configuration");
    }
    return true;
}

bool OfflineConfigSession::handle(const PacketView& packet, WriteBuffer& out,
                                  Clock::time_point now, std::string& why) {
    if (!tick(out, now, why)) {
        return false;
    }
    const auto& core = frames_.release == Release::v263 ? kCore263 : kCore264;
    if (phase_ == Phase::login_start) {
        LoginStart start;
        LoginSuccess success;
        if (parse_login_start(packet, start) != CodecError::none || !valid_name(start.name)) {
            return fail(out, why, "Invalid 26.4 preview username or Login Start");
        }
        if (frames_.full_nbt.empty() || frames_.matching_core.empty() ||
            mc_net_offline_uuid(start.name.c_str(), success.game_profile.id.data()) != 0) {
            return fail(out, why, "26.4 preview configuration unavailable");
        }
        success.game_profile.name = std::move(start.name);
        success.session_id = server_session_id_;
        if (!append_login_success(out, success, frames_.release)) {
            return fail(out, why, "Cannot encode 26.4 preview login");
        }
        profile_ = std::move(success.game_profile);
        advance(Phase::login_ack, now);
        return true;
    }
    if (phase_ == Phase::login_ack) {
        if (parse_login_acknowledged(packet) != CodecError::none) {
            return fail(out, why, "Expected 26.4 Login Acknowledged");
        }
        // The client has now switched its receive codec to CONFIGURATION.
        advance(Phase::known_packs, now);
        WriteBuffer frames;
        if (!append_config_feature_flags(frames, kFeatures) ||
            !append_config_select_known_packs(frames, core)) {
            return fail(out, why, "Cannot encode 26.4 configuration offer");
        }
        out.append(frames.data(), frames.size());
        return true;
    }
    if (phase_ == Phase::ready) {
        return fail(out, why, "PLAY must be dispatched separately from configuration");
    }
    if (packet.id == kConfigServerboundClientInformation) {
        if (parse_config_client_information(packet, information_) != CodecError::none) {
            return fail(out, why, "Invalid 26.4 Client Information");
        }
        has_information_ = true;
        return true;
    }
    // Vanilla sends its brand here. Ignore bounded plugin payloads rather than
    // loading any addon or forwarding unauthenticated data in the preview.
    if (packet.id == kConfigCustomPayload && packet.length > 0 &&
        packet.length <= kMaxCustomPayload) {
        return true;
    }
    if (phase_ == Phase::known_packs) {
        std::vector<KnownPack> packs;
        if (parse_config_known_packs(packet, packs) != CodecError::none) {
            return fail(out, why, "Expected 26.4 Select Known Packs");
        }
        const auto frames = matches_core(packs, core[0]) ? frames_.matching_core : frames_.full_nbt;
        out.append(frames.data(), frames.size());
        append_config_finish(out);
        advance(Phase::config_finish, now);
        return true;
    }
    if (parse_config_finish_ack(packet) != CodecError::none) {
        return fail(out, why, "Expected 26.4 Finish Configuration acknowledgement");
    }
    advance(Phase::ready, now);
    return true;
}

}  // namespace mc::net::modern778
