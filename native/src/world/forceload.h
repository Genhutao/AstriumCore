#pragma once

#include <cstddef>
#include <cstdint>
#include <mutex>
#include <set>
#include <string>
#include <utility>
#include <vector>

struct mc_chunk_store;

namespace mc::tickets {

using Chunk = std::pair<int, int>;

// State follows the store lifetime, not the process or the calling TLS view.
struct State {
    mutable std::mutex mutex;
    std::set<Chunk> forced;
    std::vector<std::uint8_t> source;
    bool initialized = false;
    bool available = true;
    bool dirty = false;

    void clear() noexcept {
        forced.clear();
        source.clear();
        initialized = false;
        available = true;
        dirty = false;
    }
};

State& state(mc_chunk_store* store) noexcept;
bool restore(mc_chunk_store* store, std::string& error);
bool flush(mc_chunk_store* store, std::string& error);
bool update(mc_chunk_store* store, int cx, int cz, bool force, std::string& error);
bool contains(mc_chunk_store* store, int cx, int cz);
bool snapshot(mc_chunk_store* store, std::vector<Chunk>& chunks);
} // namespace mc::tickets

extern "C" {
int mc_forceload_add(mc_chunk_store*, int cx, int cz, char* error, std::size_t size);
int mc_forceload_remove(int cx, int cz);
std::uint32_t mc_forceload_count(void);
int mc_forceload_at(std::uint32_t index, int* cx, int* cz);
void mc_forceload_reset(void);
}
