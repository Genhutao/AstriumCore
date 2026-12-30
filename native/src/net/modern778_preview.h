#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <optional>
#include <span>
#include <string>
#include <vector>

#include "modern778_offline.h"
#include "modern778_play.h"
#include "modern778_world.h"
#include "preview_navigation.h"

namespace mc::net::preview { class BuildRoom; }

namespace mc::net::modern778 {

inline constexpr int kPreviewRadius = 2;
inline constexpr int kMaxRoamRadius = 5;
inline constexpr std::int32_t kMaxPreviewSessions = 4;
inline constexpr std::int32_t kPreviewChunkCount = (2 * kPreviewRadius + 1) * (2 * kPreviewRadius + 1);

class PresenceRoom;
class Presence;
using BuildRoom = preview::BuildRoom;
class BuildSession;

// After validation, all sessions share the same immutable frame bytes. The
// spawn batch owns its original 25 frames; only exterior chunks own new bytes.
// PLAY never reads or writes the save.
struct Preview {
    struct CachedChunk {
        std::unique_ptr<const std::uint8_t[]> exterior;
        std::size_t spawn_offset = 0;
        std::size_t length = 0;
    };

    SavedWorld world;
    Release release = Release::v264;
    std::int64_t biome_seed = 0;
    // The 26.3 view shares this owner's source spans, profiles and overlay.
    // Listeners alias the owner's shared_ptr when selecting the alternate.
    std::unique_ptr<Preview> alternate;
    std::vector<std::uint8_t> full_nbt;
    std::vector<std::uint8_t> matching_core;
    std::vector<std::uint8_t> spawn_batch;
    std::vector<CachedChunk> roam_chunks;
    mutable preview::Bookmarks bookmarks;
    std::shared_ptr<PresenceRoom> room;  // absent unless peer visibility was explicitly enabled
    std::shared_ptr<BuildRoom> build;   // private sidecar, never writes the underlying save
    std::size_t retained_terrain_bytes = 0;
    std::int32_t chunk_x = 0;
    std::int32_t chunk_z = 0;
    int roam_radius = 0;

    std::size_t chunk_index(std::int32_t cx, std::int32_t cz) const noexcept;
    std::span<const std::uint8_t> chunk_frame(std::int32_t cx, std::int32_t cz) const noexcept;
};

std::shared_ptr<const Preview> load_preview(const std::filesystem::path& world_directory,
                                            const std::filesystem::path& registry_directory,
                                            std::string& why, int roam_radius = 0);
std::shared_ptr<const Preview> load_preview(const std::filesystem::path& world_directory,
                                            const std::filesystem::path& registry_directory,
                                            std::string& why, int roam_radius, bool show_players);
std::shared_ptr<const Preview> load_preview(const std::filesystem::path& world_directory,
                                            const std::filesystem::path& registry_directory,
                                            std::string& why, int roam_radius, bool show_players,
                                            const std::filesystem::path& build_directory,
                                            const std::filesystem::path& registry_263 = {});

// Ordinary movement exposes at most two edges minus their corner. A jump
// to the saved spawn or a validated mark can replace the entire window.
// The listener writes the control frames in `out`, then these immutable frames,
// then Batch Finish. Frame references remain valid for the lifetime of Preview.
struct WindowUpdate {
    std::uint64_t batch = 0;
    std::int32_t cx = 0;
    std::int32_t cz = 0;
    std::array<std::span<const std::uint8_t>, kPreviewChunkCount> chunks{};
    std::size_t added = 0;
    std::size_t forgotten = 0;
};

void append_preview_batch_finish(WriteBuffer& out, std::int32_t count, Release release = Release::v264);

class Session {
public:
    using Clock = OfflineConfigSession::Clock;
    enum class Phase { configuration, play, closed };
    struct Progress {
        bool teleport_ack = false;
        bool player_loaded = false;
        std::uint64_t chunk_batches_acknowledged = 0;
        std::uint64_t keep_alive_replies = 0;
        std::uint64_t accepted_position_moves = 0;
    };

    // The listener sends Preview::spawn_batch once, immediately after flushing
    // the frames output on the configuration -> play transition.
    Session(std::shared_ptr<const Preview> preview, Uuid session_id, Clock::time_point now,
            std::int32_t max_sessions);
    ~Session();
    Phase phase() const noexcept { return phase_; }
    const GameProfile& profile() const noexcept { return config_.profile(); }
    const Progress& progress() const noexcept { return progress_; }
    const Position& position() const noexcept { return position_; }
    const WindowUpdate& window_update() const noexcept { return window_update_; }
    bool tick(WriteBuffer& out, Clock::time_point now, std::string& why);
    bool handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now, std::string& why);

private:
    struct Move {
        Position position;
        float yaw;
        float pitch;
    };

    bool start_play(WriteBuffer& out, Clock::time_point now, std::string& why);
    bool teleport(WriteBuffer& out, Clock::time_point now, std::string& why);
    bool navigate(const PacketView& packet, WriteBuffer& out, Clock::time_point now, std::string& why);
    bool apply_move(Move move, WriteBuffer& out, Clock::time_point now, std::string& why);
    bool apply_deferred_move(WriteBuffer& out, Clock::time_point now, std::string& why);
    bool shift_window(std::int32_t cx, std::int32_t cz, WriteBuffer& out, Clock::time_point now, std::string& why);
    bool fail(WriteBuffer& out, std::string& why, const char* reason);

    std::shared_ptr<const Preview> preview_;
    std::unique_ptr<Presence> presence_;
    std::unique_ptr<BuildSession> build_;
    OfflineConfigSession config_;
    const std::int32_t max_sessions_;
    Phase phase_ = Phase::configuration;
    Progress progress_;
    Position position_;
    float yaw_ = 0.0F;
    float pitch_ = 0.0F;
    std::int32_t window_cx_ = 0;
    std::int32_t window_cz_ = 0;
    WindowUpdate window_update_;
    std::optional<Move> deferred_move_;
    std::uint64_t sent_chunk_batches_ = 0;
    std::int32_t next_teleport_id_ = 1;
    std::int32_t pending_teleport_id_ = 0;
    std::int64_t keep_alive_id_ = 1;
    Clock::time_point next_keep_alive_{};
    Clock::time_point load_deadline_{};
    Clock::time_point batch_deadline_{};
    Clock::time_point teleport_deadline_{};
    bool awaiting_keep_alive_ = false;
};

}  // namespace mc::net::modern778
