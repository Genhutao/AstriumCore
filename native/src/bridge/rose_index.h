#pragma once

#include <atomic>
#include <bit>
#include <cstdint>
#include <mutex>
#include <new>
#include <unordered_map>

// Lookups run on the simulation thread. Decoder and block-edit threads publish
// section bits, never pointers to individual cells. Empty chunks allocate no map.
namespace mc::roses {

template<typename Chunk>
class Index {
    std::mutex lock_;
    std::atomic<std::uint64_t> sections_{};
    std::atomic<bool> pending_{};
    std::unordered_map<Chunk*, std::uint32_t> changed_;

    void enable(Chunk& chunk, std::uint32_t bits) noexcept {
        const auto before = chunk.rose_sections.fetch_or(bits, std::memory_order_release);
        if (const auto added = bits & ~before)
            sections_.fetch_add(std::popcount(added), std::memory_order_release);
    }

    static bool contains(Chunk& chunk, int si, std::uint16_t rose) noexcept {
        const auto* data = chunk.sections[si].load(std::memory_order_acquire);
        if (!data) return false;
        for (int i=0; i<4096; ++i)
            if (std::atomic_ref<const std::uint16_t>(data[i]).load(std::memory_order_relaxed)==rose)
                return true;
        return false;
    }

public:
    void loaded(Chunk& chunk, std::uint32_t bits) noexcept {
        // For use before publication. The lazy-load path can fail up to the
        // last allocation, so it calls this only once publication is certain.
        enable(chunk,bits);
    }

    void clear() noexcept {
        // Store teardown is quiescent. Forget raw chunk pointers before free.
        changed_.clear();
        sections_.store(0,std::memory_order_relaxed);
        pending_.store(false,std::memory_order_relaxed);
    }

    void update(Chunk& chunk, int si, int offset, std::uint16_t rose) {
        std::lock_guard guard(lock_);
        const auto bit = std::uint32_t{1} << si;
        // A later edit can complete before an earlier notification. Recheck
        // the actual cell, including direct writes through the Java store view.
        const auto* data = chunk.sections[si].load(std::memory_order_acquire);
        if (data && std::atomic_ref<const std::uint16_t>(data[offset]).load(std::memory_order_relaxed)==rose) {
            enable(chunk,bit);
        } else if (chunk.rose_sections.load(std::memory_order_relaxed) & bit) {
            // A bulk fill can remove thousands in one section. Scan at most
            // once when the host next asks for contacts in this dimension.
            try {
                changed_[&chunk] |= bit;
                pending_.store(true,std::memory_order_release);
            } catch (const std::bad_alloc&) {
                // The residual bit is safe. Collision still tests actual cells.
            }
        }
    }

    bool active(std::uint16_t rose) {
        if (pending_.load(std::memory_order_acquire)) {
            std::lock_guard guard(lock_);
            for (auto [chunk,dirty] : changed_) {
                while (dirty) {
                    const int si = std::countr_zero(dirty);
                    const auto bit = std::uint32_t{1} << si;
                    dirty &= dirty-1;
                    if (contains(*chunk,si,rose)) continue;
                    if (chunk->rose_sections.fetch_and(~bit,std::memory_order_release) & bit)
                        sections_.fetch_sub(1,std::memory_order_release);
                }
            }
            changed_.clear();
            pending_.store(false,std::memory_order_release);
        }
        return sections_.load(std::memory_order_acquire)!=0;
    }
};
} // namespace mc::roses
