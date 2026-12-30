// Transport-free tests for ordering, backpressure, worker shutdown and fairness.
#include "play_outbox.h"

#include <algorithm>
#include <cstdio>
#include <stdexcept>
#include <string>
#include <utility>

namespace {
using namespace mc::net;
using namespace std::chrono_literals;
using Queue = PlayWriterPool::Queue;
struct Delivery {
    std::uintptr_t id;
    std::size_t size;
    bool encoded;
    std::uint8_t value;
};
std::mutex seen_mutex;
std::condition_variable waiting;
bool blocked = true;
std::vector<Delivery> seen;
std::vector<std::uint8_t> data;

void check(bool pass, const char* why) {
    if (!pass) throw std::runtime_error(why);
}

bool collect(PlayOutbox& client, const std::uint8_t* bytes, std::size_t size, bool encoded) {
    std::unique_lock<std::mutex> guard(seen_mutex);
    seen.push_back({client.socket_handle, size, encoded, bytes[0]});
    data.insert(data.end(), bytes, bytes + size);
    waiting.notify_all();
    if (!waiting.wait_for(guard, 5s, [] { return !blocked; })) return false;
    return client.socket_handle != 99;
}

bool submit(PlayWriterPool& pool, const Queue& client, std::uint8_t byte, std::size_t size = 1,
            bool encoded = false) {
    auto bytes = std::make_shared<const PlayOutbox::Bytes>(size, byte);
    bool start = false;
    {
        std::lock_guard<std::mutex> guard(client->outbox_mutex);
        if (!client->append_locked(nullptr, 0, encoded, bytes, start)) return false;
    }
    return !start || pool.schedule(client);
}

Queue make_queue(std::uintptr_t id) {
    auto client = std::make_shared<PlayOutbox>();
    client->socket_handle = id;
    return client;
}

void ordering() {
    PlayWriterPool pool(1, &collect);
    const auto a = make_queue(1), b = make_queue(2);
    check(submit(pool, a, 0), "first write");
    {
        std::unique_lock<std::mutex> guard(seen_mutex);
        check(waiting.wait_for(guard, 5s, [] { return !seen.empty(); }), "worker start");
    }
    for (unsigned i = 1; i <= 30; ++i)
        check(submit(pool, a, static_cast<std::uint8_t>(i)), "enqueue during blocked send");
    for (unsigned i = 31; i <= 55; ++i)
        check(submit(pool, a, static_cast<std::uint8_t>(i), 1, true), "pre-encoded send");
    check(submit(pool, b, 210), "other stream");
    a->close();
    check(!submit(pool, a, 42) && !a->drain(5ms), "close forbids enqueue, retains in-flight write");
    {
        std::lock_guard<std::mutex> guard(seen_mutex);
        blocked = false;
    }
    waiting.notify_all();
    check(a->drain(5s) && b->drain(5s), "graceful drain");
    check(!a->write_failed && !b->write_failed, "successful writer");
    pool.stop();
    check(seen.size() == 28 && seen[1].id == 1 && seen[1].size == 30 && !seen[1].encoded,
          "small-frame coalescing");
    check(seen[8].id == 2 && seen[8].value == 210 && !seen[8].encoded, "fair stream handoff");
    for (const auto& write : seen)
        if (write.id == 1 && write.value >= 31)
            check(write.encoded && write.size == 1, "encoded boundary");
    data.erase(std::find(data.begin(), data.end(), 210));
    for (unsigned i = 0; i < 56; ++i) check(data.at(i) == i, "preserve exact stream");
    auto late = make_queue(3);
    check(!submit(pool, late, 3) && late->write_failed && late->drain(10ms), "stopped listener");
}

void errors() {
    PlayWriterPool pool(2, &collect);
    auto failed = make_queue(99);
    check(submit(pool, failed, 8) && failed->drain(5s) && failed->write_failed,
          "send error wakes drain");
    check(!submit(pool, failed, 9), "failed stream closed");
    auto bounded = make_queue(4);
    std::uint8_t byte = 1;
    bool schedule = false;
    {
        std::lock_guard<std::mutex> guard(bounded->outbox_mutex);
        check(!bounded->append_locked(&byte, std::size_t(-1), false, nullptr, schedule) &&
              !schedule && bounded->write_failed, "overflow rejected before allocation");
    }
    auto other = make_queue(5);
    check(submit(pool, other, 5) && other->drain(5s) && !other->write_failed,
          "unrelated client still writable");
    auto canceled = make_queue(6);
    {
        std::lock_guard<std::mutex> write(canceled->write_mutex);
        check(submit(pool, canceled, 6), "cancel setup");
        canceled->close();
        canceled->cancel_locked();
    }
    pool.stop();
    check(canceled->drain(1ms) && canceled->write_failed, "cancel drain");
    for (const auto& write : seen) check(write.id != 6, "no delivery after handle retirement");
}

void contention() {
    PlayWriterPool pool(4, &collect);
    auto client = make_queue(7);
    std::atomic<bool> ok{true};
    const auto begin = data.size();
    std::vector<std::thread> producers;
    for (std::uint8_t owner = 0; owner < 8; ++owner) {
        producers.emplace_back([&, owner] {
            for (int k = 0; k < 2048; ++k) {
                std::uint8_t frame[] = {owner, static_cast<std::uint8_t>(k >> 8),
                                         static_cast<std::uint8_t>(k)};
                bool schedule = false;
                {
                    std::lock_guard<std::mutex> guard(client->outbox_mutex);
                    if (!client->append_locked(frame, sizeof(frame), false, nullptr, schedule))
                        ok.store(false);
                }
                if (schedule && !pool.schedule(client)) ok.store(false);
            }
        });
    }
    for (auto& thread : producers) thread.join();
    client->close();
    check(ok && client->drain(10s), "concurrent drain");
    pool.stop();
    check(data.size() == begin + 8 * 2048 * 3, "no dropped or duplicated writes");
    unsigned expected[8]{};
    for (auto i = begin; i < data.size(); i += 3) {
        const auto owner = data[i];
        const auto index = unsigned(data[i + 1]) * 256u + data[i + 2];
        check(owner < 8 && index == expected[owner]++, "per-producer order");
    }
    for (auto n : expected) check(n == 2048, "producer total");
}
}  // namespace

int main() {
    try {
        ordering();
        errors();
        contention();
        std::puts("PASS outbox ordering, batching, fairness, cancellation, failure and 16384 sends");
        return 0;
    } catch (const std::exception& error) {
        std::fprintf(stderr, "FAIL outbox: %s\n", error.what());
        return 1;
    }
}
