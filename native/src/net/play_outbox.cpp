#include "play_outbox.h"

#include <exception>
#include <utility>

namespace mc::net {
namespace {
constexpr std::size_t kMaxQueueBytes = 64u << 20;
constexpr std::size_t kMaxQueueFrames = 65536;
constexpr std::size_t kBatchBytes = 16u << 10;
constexpr std::size_t kBurstBytes = 256u << 10;
constexpr unsigned kBurstWrites = 8;
}  // namespace

bool PlayOutbox::append_locked(const std::uint8_t* data, std::size_t length, bool encoded,
                               SharedBytes shared, bool& schedule) {
    schedule = false;
    if (closed.load(std::memory_order_acquire) || write_failed.load(std::memory_order_acquire))
        return false;
    const auto bytes = shared ? shared->size() : length;
    if (!bytes) return true;
    if (!shared && !data) return false;
    if (bytes > kMaxQueueBytes - queued_bytes_ || pending_.size() >= kMaxQueueFrames) {
        // Don't let a client carry on with a gap in its authoritative packet stream.
        write_failed.store(true, std::memory_order_release);
        return false;
    }
    if (!shared) shared = std::make_shared<const Bytes>(data, data + length);
    pending_.push_back({std::move(shared), encoded});
    queued_bytes_ += bytes;
    if (!scheduled_) {
        scheduled_ = true;
        schedule = true;
    }
    return true;
}

void PlayOutbox::close() {
    std::lock_guard<std::mutex> guard(outbox_mutex);
    closed.store(true, std::memory_order_release);
}

bool PlayOutbox::drain(std::chrono::milliseconds timeout) {
    std::unique_lock<std::mutex> lock(outbox_mutex);
    return drained_.wait_for(lock, timeout, [&] { return pending_.empty() && !scheduled_; });
}

void PlayOutbox::cancel_locked() {
    write_failed.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(outbox_mutex);
    pending_.clear();
    queued_bytes_ = 0;
    scheduled_ = false;
    drained_.notify_all();
}

PlayWriterPool::PlayWriterPool(unsigned count, Sender sender)
    : count_(count ? count : 1), send_(sender) {}

PlayWriterPool::~PlayWriterPool() { stop(); }

void PlayWriterPool::stop() {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (stopping_) return;
        stopping_ = true;
    }
    ready_.notify_all();
    for (auto& worker : workers_) worker.join();
    workers_.clear();
}

bool PlayWriterPool::schedule(const Queue& client) {
    bool accepted = false;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!stopping_) {
            if (workers_.empty()) {
                // Allocate on first PLAY use. A partial pool can still deliver
                // every queued stream when system thread limits are reached.
                try {
                    workers_.reserve(count_);
                    for (unsigned i = 0; i < count_; ++i)
                        workers_.emplace_back(&PlayWriterPool::run, this);
                } catch (const std::exception&) {
                    // Failure to create even one worker fails the enqueue below.
                }
            }
            if (!workers_.empty()) {
                clients_.push_back(client);
                accepted = true;
            }
        }
    }
    if (accepted) {
        ready_.notify_one();
    } else {
        std::lock_guard<std::mutex> guard(client->write_mutex);
        client->cancel_locked();
    }
    return accepted;
}

void PlayWriterPool::run() {
    PlayOutbox::Bytes batch;
    for (;;) {
        Queue client;
        {
            std::unique_lock<std::mutex> lock(mutex_);
            ready_.wait(lock, [&] { return stopping_ || !clients_.empty(); });
            if (clients_.empty()) return;
            client = std::move(clients_.front());
            clients_.pop_front();
        }
        try {
            flush(client, batch);
        } catch (const std::exception&) {
            std::lock_guard<std::mutex> guard(client->write_mutex);
            client->cancel_locked();
        }
    }
}

void PlayWriterPool::flush(const Queue& client, PlayOutbox::Bytes& batch) {
    std::size_t remaining = kBurstBytes;
    for (unsigned writes = 0; ; ++writes) {
        PlayOutbox::Frame first;
        batch.clear();
        {
            std::lock_guard<std::mutex> lock(client->outbox_mutex);
            auto& queue = client->pending_;
            if (queue.empty()) {
                client->scheduled_ = false;
                client->drained_.notify_all();
                return;
            }
            if (writes == kBurstWrites || !remaining) break;
            first = std::move(queue.front());
            queue.pop_front();
            std::size_t size = first.bytes->size();
            // Coalesce only complete raw frames already queued, without waiting
            // for another packet. Encoded broadcasts bypass the codec unchanged.
            while (!first.encoded && !queue.empty() && !queue.front().encoded &&
                   size < kBatchBytes && queue.front().bytes->size() <= kBatchBytes - size) {
                if (batch.empty()) {
                    if (batch.capacity() < kBatchBytes) batch.reserve(kBatchBytes);
                    batch.insert(batch.end(), first.bytes->begin(), first.bytes->end());
                }
                const auto& next = *queue.front().bytes;
                batch.insert(batch.end(), next.begin(), next.end());
                size += next.size();
                queue.pop_front();
            }
            client->queued_bytes_ -= size;
        }
        std::lock_guard<std::mutex> write(client->write_mutex);
        const auto& bytes = batch.empty() ? *first.bytes : batch;
        if (client->write_failed.load(std::memory_order_acquire) ||
            !send_(*client, bytes.data(), bytes.size(), first.encoded)) {
            client->cancel_locked();
            return;
        }
        remaining = bytes.size() >= remaining ? 0 : remaining - bytes.size();
    }
    // Keep scheduled_ true across the handoff. A hot stream rejoins the tail
    // of the ready queue after a bounded slice instead of monopolizing a writer.
    schedule(client);
}

}  // namespace mc::net
