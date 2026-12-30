#pragma once

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <limits>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

namespace mc::net {

struct NetCodec;

// Producers only take outbox_mutex. The transport and its per-client codec
// are serialized separately. They may block on the network, never on tick.
struct PlayOutbox {
    using Bytes = std::vector<std::uint8_t>;
    using SharedBytes = std::shared_ptr<const Bytes>;

    std::uintptr_t socket_handle = std::numeric_limits<std::uintptr_t>::max();
    std::shared_ptr<NetCodec> codec;
    std::mutex write_mutex;
    std::mutex outbox_mutex;
    std::atomic<bool> closed{false};
    std::atomic<bool> write_failed{false};

    // Caller holds outbox_mutex, including when assigning a chat sequence.
    // Only the first enqueue hands ownership to a writer.
    bool append_locked(const std::uint8_t* data, std::size_t length, bool encoded,
                       SharedBytes shared, bool& schedule);
    void close();
    bool drain(std::chrono::milliseconds timeout);
    // Called under write_mutex, after an error or after shutdown wakes send().
    void cancel_locked();

private:
    friend class PlayWriterPool;
    struct Frame {
        SharedBytes bytes;
        bool encoded;
    };
    std::deque<Frame> pending_;
    std::size_t queued_bytes_ = 0;
    bool scheduled_ = false;
    std::condition_variable drained_;
};

// One pool per listener. A queue is owned by at most one worker at a time.
// Ownership can pass to a new worker only at complete frame boundaries.
class PlayWriterPool {
public:
    using Sender = bool (*)(PlayOutbox&, const std::uint8_t*, std::size_t, bool);
    using Queue = std::shared_ptr<PlayOutbox>;

    PlayWriterPool(unsigned count, Sender sender);
    ~PlayWriterPool();
    bool schedule(const Queue& client);
    void stop();

private:
    const unsigned count_;
    const Sender send_;
    std::mutex mutex_;
    std::condition_variable ready_;
    std::deque<Queue> clients_;
    std::vector<std::thread> workers_;
    bool stopping_ = false;
    void run();
    void flush(const Queue& client, PlayOutbox::Bytes& batch);
};

}  // namespace mc::net
