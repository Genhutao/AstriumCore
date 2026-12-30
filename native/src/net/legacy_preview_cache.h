#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <map>
#include <memory>
#include <mutex>
#include <utility>
#include <vector>

namespace mc::net::legacy340 {

struct CacheStats {
    std::size_t limit = 0, bytes = 0, entries = 0;
    std::uint64_t hits = 0, misses = 0, stale = 0, evicted = 0;
};

// One bounded budget per world, including all its protocol projections. The
// source is either a freshly validated region lease or the frozen build image.
// A weak source never pins a region after eviction from the shared file cache.
class FrameCache {
public:
    using Position = std::pair<std::int32_t, std::int32_t>;
    using Bytes = std::vector<std::uint8_t>;
    using Lease = std::shared_ptr<const Bytes>;
    using Source = std::shared_ptr<const void>;
    static constexpr std::size_t max_entries = 256;

    explicit FrameCache(std::size_t budget) { stats_.limit = budget; }

    Lease find(Position pos, const Source& source, std::int32_t protocol = 0) {
        std::lock_guard lock(mutex_);
        if (auto it = entries_.find({protocol, pos}); it != entries_.end()) {
            if (source && it->second.source.lock() == source) {
                it->second.touched = ++sequence_;
                ++stats_.hits;
                return it->second.frame;
            }
            erase(it);
            ++stats_.stale;
        }
        ++stats_.misses;
        return {};
    }

    void put(Position pos, const Source& source, const Lease& frame, std::int32_t protocol = 0) {
        if (!source || !frame || frame->empty() || frame->capacity() > stats_.limit) return;
        std::lock_guard lock(mutex_);
        const auto key = std::pair{protocol, pos};
        if (auto old = entries_.find(key); old != entries_.end()) erase(old);
        while (entries_.size() >= max_entries || frame->capacity() > stats_.limit - stats_.bytes) {
            // Cold insertion is bounded. Hits never walk the entire cache.
            const auto oldest = std::min_element(entries_.begin(), entries_.end(),
                    [](const auto& a, const auto& b) { return a.second.touched < b.second.touched; });
            erase(oldest);
            ++stats_.evicted;
        }
        entries_.emplace(key, Entry{source, frame, ++sequence_});
        stats_.bytes += frame->capacity();
    }

    CacheStats stats() const {
        std::lock_guard lock(mutex_);
        auto snapshot = stats_;
        snapshot.entries = entries_.size();
        return snapshot;
    }

private:
    struct Entry {
        std::weak_ptr<const void> source;
        Lease frame;
        std::uint64_t touched;
    };
    using Entries = std::map<std::pair<std::int32_t, Position>, Entry>;

    void erase(Entries::iterator item) {
        stats_.bytes -= item->second.frame->capacity();
        entries_.erase(item);
    }

    mutable std::mutex mutex_;
    Entries entries_;
    CacheStats stats_;
    std::uint64_t sequence_ = 0;
};

}  // namespace mc::net::legacy340
