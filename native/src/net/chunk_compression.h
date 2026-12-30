#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <list>
#include <memory>
#include <mutex>
#include <new>
#include <vector>

namespace mc::net {

// The PLAY encoder invokes this only for a single protocol's large chunk bodies
// at the fixed fast level. Entries never contain framing, connection state or
// encrypted bytes. Coordinates select a shard, not a validity test. A change in
// any byte (including light, biomes and block entities) forces recompression.
class ChunkCompressionCache {
    struct Entry {
        std::uint64_t key;
        std::size_t raw_size;
        std::size_t size;
        std::unique_ptr<std::uint8_t[]> bytes;
    };
    struct Shard {
        std::mutex mutex;
        std::list<Entry> entries;
        std::size_t used = 0;
    };
    static constexpr std::size_t kShards = 32;
    std::array<Shard, kShards> shards_;
    const std::size_t limit_;

public:
    explicit ChunkCompressionCache(std::size_t bytes) : limit_(bytes / kShards) {}

    template <class Compress>
    bool encode(const std::uint8_t* body, std::size_t length, std::vector<std::uint8_t>& out,
                bool& hit, Compress&& compress) {
        hit = false;
        if (length < 9 || length >= limit_ || length > 256U * 1024U) return compress();
        // A one-byte packet id precedes the two big-endian chunk coordinates.
        std::uint64_t key;
        std::memcpy(&key, body + 1, sizeof(key));
        const auto mixed = (key ^ (key >> 32)) * 0x9e3779b97f4a7c15ULL;
        Shard& shard = shards_[mixed >> 59];
        // Serialize misses in this shard so simultaneous joins share one
        // deflate. No connection locks or I/O inside the cache.
        std::lock_guard<std::mutex> guard(shard.mutex);
        auto& entries = shard.entries;
        for (auto it = entries.begin(); it != entries.end(); ++it) {
            if (it->key != key) continue;
            if (it->raw_size == length && std::memcmp(it->bytes.get(), body, length) == 0) {
                out.assign(it->bytes.get() + length, it->bytes.get() + it->size);
                entries.splice(entries.begin(), entries, it);
                hit = true;
                return true;
            }
            // Keep at most one image of a coordinate, even across dimensions.
            shard.used -= it->size;
            entries.erase(it);
            break;
        }
        if (!compress()) return false;
        if (out.size() > limit_ - length) return true;
        const auto size = length + out.size();
        while (shard.used > limit_ - size) {
            shard.used -= entries.back().size;
            entries.pop_back();
        }
        // Caching is optional. If space is tight, still deliver the encoded frame.
        try {
            auto bytes = std::unique_ptr<std::uint8_t[]>(new std::uint8_t[size]);
            std::memcpy(bytes.get(), body, length);
            std::memcpy(bytes.get() + length, out.data(), out.size());
            entries.push_front({key, length, size, std::move(bytes)});
            shard.used += size;
        } catch (const std::bad_alloc&) {
            return true;
        }
        return true;
    }
};

}  // namespace mc::net
