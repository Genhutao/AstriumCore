// Regression tests for the actual 774 frame encoder, including simultaneous joins.
// Run via native/tests/play_stream_verify.py with a configured C++ toolchain.
#include "chunk_compression.h"
#include "compress.h"

#include <atomic>
#include <barrier>
#include <cstdio>
#include <stdexcept>
#include <thread>

namespace {
using namespace mc::net;
using Bytes = std::vector<std::uint8_t>;
constexpr std::uint8_t kId = 0x2C;

void check(bool pass, const char* what) {
    if (!pass) throw std::runtime_error(what);
}

Bytes make_chunk(std::size_t bytes = 53965) {
    Bytes body(bytes, 0);
    body[0] = kId;
    body[4] = 0xff;
    body[8] = 0x7f;
    return body;
}

Bytes frame(const Bytes& body) {
    Bytes data(kVarIntMaxBytes);
    data.resize(varint_write(static_cast<std::uint32_t>(body.size()), data.data(), data.size()));
    data.insert(data.end(), body.begin(), body.end());
    return data;
}

Bytes send(PacketCompressor& codec, const Bytes& body, bool verify = true) {
    const auto raw = frame(body);
    Bytes encoded;
    std::string error;
    check(codec.encode(raw.data(), raw.size(), encoded, error), "encode");
    if (verify) {
        Reader reader(encoded);
        PacketView view{};
        ZlibDecompressor inflater;
        Bytes scratch;
        check(packet_next_compressed(reader, view, inflater, scratch, codec.threshold()) ==
                  FrameStatus::ok && reader.remaining() == 0, "decode");
        check(view.id == body.front() && view.length == body.size() - 1 &&
              std::memcmp(view.payload, body.data() + 1, view.length) == 0, "stale body");
    }
    return encoded;
}

void tiny_frames() {
    for (const auto threshold : {0, 1, 9, 10, 11, 126, 127, 128, 256, 65535}) {
        PacketCompressor codec;
        codec.set_threshold(256);
        codec.enable_after_next_frame(threshold);
        Bytes batch = frame({3, 42});  // Login negotiation remains uncompressed.
        Bytes encoded;
        std::vector<Bytes> bodies;
        std::string error;
        std::size_t raw = 2, compressed = 0;
        for (std::size_t len = 1; len <= 130; ++len) {
            Bytes body(len, static_cast<std::uint8_t>(len));
            body[0] = 0x33;
            const auto part = frame(body);
            batch.insert(batch.end(), part.begin(), part.end());
            bodies.push_back(std::move(body));
            raw += len;
            if (len >= static_cast<unsigned>(threshold)) ++compressed;
        }
        check(codec.encode(batch.data(), batch.size(), encoded, error), "short frame batch");
        check(encoded.size() > 3 && encoded[0] == 2 && encoded[1] == 3 && encoded[2] == 42,
              "negotiation bytes");
        check(codec.stats().frames == 131 && codec.stats().raw_bytes == raw &&
              codec.stats().compressed_frames == compressed, "short frame counters");
        Reader reader(encoded.data() + 3, encoded.size() - 3);
        ZlibDecompressor inflater;
        Bytes scratch;
        for (const auto& body : bodies) {
            PacketView view{};
            check(packet_next_compressed(reader, view, inflater, scratch, threshold) == FrameStatus::ok,
                  "short frame parse");
            check(view.id == 0x33 && view.length == body.size() - 1 &&
                  (!view.length || std::memcmp(view.payload, body.data() + 1, view.length) == 0),
                  "short frame bytes");
        }
        check(reader.empty(), "batch trailing bytes");
        for (const Bytes& bad : {Bytes{0}, Bytes{1}, Bytes{11, 0x33, 1}, Bytes{1, 3, 2, 3}, Bytes{128}})
            check(!codec.encode(bad.data(), bad.size(), encoded, error), "truncated short frame");
    }
    std::puts("PASS 1300 mixed frames at ten thresholds, pending negotiation and truncation");
}

void contents() {
    const auto cache = std::make_shared<ChunkCompressionCache>(16U << 20);
    PacketCompressor a, b, plain;
    a.set_threshold(0);
    b.set_threshold(256);
    b.set_level(9);  // Large chunks use the same fast level.
    plain.set_threshold(256);
    a.set_chunk_cache(cache, kId);
    b.set_chunk_cache(cache, kId);
    auto body = make_chunk();
    const auto reference = send(plain, body);
    check(send(a, body) == reference && send(b, body) == reference, "wire parity");
    check(a.stats().chunk_misses == 1 && b.stats().chunk_hits == 1, "cross connection");
    for (auto offset : {9U, 1024U, 23519U, 53964U}) {
        body[offset] ^= 1U;
        check(send(b, body) == send(plain, body), "body invalidation");
        check(send(a, body) == send(plain, body), "post-invalid hit");
    }
    body.push_back(0);
    send(a, body);
    check(a.stats().chunk_misses == 2 && a.stats().chunk_hits == 4 &&
          b.stats().chunk_misses == 4, "length invalidation");
    body[0] = 0x2f;
    send(a, body);
    send(a, make_chunk(512));
    a.set_threshold(65535);
    send(a, make_chunk());
    a.enable_after_next_frame(256);
    const auto chunk = make_chunk();
    check(send(a, chunk, false) == frame(chunk), "negotiation frame");
    check(a.stats().chunk_misses == 2 && a.stats().chunk_hits == 4, "bypass");
    auto two = frame(body);
    const auto second = frame(chunk);
    two.insert(two.end(), second.begin(), second.end());
    Bytes encoded, direct;
    std::string error;
    check(a.encode(two.data(), two.size(), encoded, error) &&
          plain.encode(two.data(), two.size(), direct, error) && encoded == direct,
          "mixed multiframe");
    check(a.stats().chunk_misses == 3, "multi miss");
    const auto small_cache = std::make_shared<ChunkCompressionCache>(1U << 20);
    a.set_chunk_cache(small_cache, kId);
    send(a, chunk);
    send(a, chunk);
    check(a.stats().chunk_misses == 5 && a.stats().chunk_hits == 4, "oversize bypass");
    for (std::uint16_t i = 0; i < 1024; ++i) {
        auto part = make_chunk(kLargeFrameFastLevelBytes);
        part[3] = static_cast<std::uint8_t>(i >> 8);
        part[4] = static_cast<std::uint8_t>(i);
        send(a, part);
        send(a, part);
    }
    check(a.stats().chunk_hits == 1028, "bounded eviction");
}

void parallel() {
    constexpr unsigned count = 12;
    const auto cache = std::make_shared<ChunkCompressionCache>(16U << 20);
    std::atomic<unsigned> hits{0}, misses{0}, failures{0};
    std::barrier ready(count);
    std::vector<std::thread> threads;
    const auto chunk = make_chunk();
    for (unsigned i = 0; i < count; ++i) {
        threads.emplace_back([&, i] {
            PacketCompressor client;
            client.set_threshold(256);
            client.set_chunk_cache(cache, kId);
            ready.arrive_and_wait();
            try {
                send(client, chunk);
                hits += static_cast<unsigned>(client.stats().chunk_hits);
                misses += static_cast<unsigned>(client.stats().chunk_misses);
            } catch (...) {
                ++failures;
            }
            ready.arrive_and_wait();
            try {
                auto changed = chunk;
                for (unsigned j = 0; j < 40; ++j) {
                    changed[300 + i] = static_cast<std::uint8_t>(j);
                    send(client, changed);
                }
            } catch (...) {
                ++failures;
            }
        });
    }
    for (auto& thread : threads) thread.join();
    check(!failures && hits == count - 1 && misses == 1, "concurrent codec round trip");
}
}  // namespace

int main() {
    try {
        tiny_frames();
        contents();
        parallel();
        std::puts("PASS chunk compression parity, invalidation, bypass, eviction and 12 clients");
        return 0;
    } catch (const std::exception& error) {
        std::fprintf(stderr, "FAIL chunk compression: %s\n", error.what());
        return 1;
    }
}
