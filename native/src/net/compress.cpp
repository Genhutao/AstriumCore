// ============================================================================
//  native/src/net/compress.cpp —— 网络包压缩实现（miniz / zlib RFC1950）
//
//  热路径要点：
//    · zlib 流按连接复用（deflateInit 一次；每帧 deflateReset + deflate(FINISH)）；
//    · 输出 vector 容量跨帧复用，避免每帧 malloc（25 个 54KB 区块 ≈ 1.35MB/批）；
//    · 解压端严格按 data_length 预分配一次，输出长度必须精确匹配（防放大攻击）。
// ============================================================================
#include "compress.h"
#include "chunk_compression.h"

#include <chrono>
#include <new>

#include "miniz.h"

namespace mc::net {
namespace {

// 一帧内容（data_length 前缀 + 数据）的上限：body 最大 kMaxPacketLength，
// zlib 最坏情况只有极小膨胀，这里留 8 字节余量。
constexpr std::size_t kMaxCompressedFrameLength = kMaxPacketLength + 8U;

// 解析 frames 开头一帧的外层长度，返回 body 起始偏移与 body 长度。
// 失败（截断/非法长度）返回 false。
bool frame_peek_body(const std::uint8_t* frames, std::size_t frames_len, std::size_t& body_offset,
                     std::size_t& body_len) noexcept {
    body_offset = 0;
    body_len = 0;
    if (frames == nullptr || frames_len == 0) {
        return false;
    }
    std::uint32_t declared = 0;
    CodecError code = CodecError::none;
    const std::size_t length_bytes = varint_read(frames, frames_len, declared, &code);
    if (length_bytes == 0 || code != CodecError::none) {
        return false;
    }
    if (declared == 0 || declared > kMaxPacketLength) {
        return false;
    }
    body_offset = length_bytes;
    body_len = static_cast<std::size_t>(declared);
    return true;
}

}  // namespace

// P-perf4-H2：创建 deflate 流（level 见参数）。失败返回 nullptr（不静默）。
static void* create_deflate_stream(std::int32_t level) {
    auto* stream = new (std::nothrow) mz_stream{};
    if (stream == nullptr) {
        return nullptr;
    }
    if (mz_deflateInit(stream, level) != MZ_OK) {
        delete stream;
        return nullptr;
    }
    return stream;
}

static std::int32_t clamp_compression_level(std::int32_t level) noexcept {
    if (level < kMinCompressionLevel) {
        return kMinCompressionLevel;
    }
    if (level > kMaxCompressionLevel) {
        return kMaxCompressionLevel;
    }
    return level;
}

// ---------------------------------------------------------------------------
//  ZlibCompressor
// ---------------------------------------------------------------------------
ZlibCompressor::ZlibCompressor(std::int32_t level) : level_(clamp_compression_level(level)) {
    stream_ = create_deflate_stream(level_);
}

ZlibCompressor::~ZlibCompressor() {
    if (stream_ != nullptr) {
        mz_stream* stream = static_cast<mz_stream*>(stream_);
        (void)mz_deflateEnd(stream);
        delete stream;
    }
}

bool ZlibCompressor::ready() const noexcept { return stream_ != nullptr; }

bool ZlibCompressor::set_level(std::int32_t level, std::string& err) {
    const std::int32_t clamped = clamp_compression_level(level);
    if (stream_ != nullptr && clamped == level_) {
        return true;
    }
    if (stream_ != nullptr) {
        mz_stream* old = static_cast<mz_stream*>(stream_);
        (void)mz_deflateEnd(old);
        delete old;
        stream_ = nullptr;
    }
    level_ = clamped;
    stream_ = create_deflate_stream(level_);
    if (stream_ == nullptr) {
        err = "zlib compressor re-init failed (miniz mz_deflateInit level=" +
              std::to_string(level_) + ")";
        return false;
    }
    return true;
}

bool ZlibCompressor::ensure(std::string& err) {
    if (stream_ == nullptr) {
        err = "zlib compressor init failed (miniz mz_deflateInit)";
        return false;
    }
    return true;
}

bool ZlibCompressor::compress(const std::uint8_t* data, std::size_t len,
                              std::vector<std::uint8_t>& out, std::string& err) {
    if (stream_ == nullptr) {
        err = "zlib compressor not initialized";
        return false;
    }
    if (data == nullptr && len != 0) {
        err = "zlib compress: null input";
        return false;
    }
    mz_stream* stream = static_cast<mz_stream*>(stream_);

    // 复用容量：只在需要时扩容（mz_compressBound 对相同长度是稳定的）。
    const std::size_t bound =
        static_cast<std::size_t>(mz_compressBound(static_cast<mz_ulong>(len)));
    if (out.capacity() < bound) {
        out.reserve(bound);
    }
    out.resize(bound);

    stream->next_in = const_cast<unsigned char*>(data);
    stream->avail_in = static_cast<unsigned int>(len);
    stream->next_out = out.data();
    stream->avail_out = static_cast<unsigned int>(bound);

    const int rc = mz_deflate(stream, MZ_FINISH);
    const std::size_t produced = bound - static_cast<std::size_t>(stream->avail_out);
    // 必须复位才能复用同一流（deflateReset 不释放内部窗口）。
    (void)mz_deflateReset(stream);

    if (rc != MZ_STREAM_END) {
        err = "zlib compress failed (miniz rc=" + std::to_string(rc) + ")";
        return false;
    }
    out.resize(produced);
    return true;
}

// ---------------------------------------------------------------------------
//  ZlibDecompressor
// ---------------------------------------------------------------------------
ZlibDecompressor::ZlibDecompressor() {
    auto* stream = new (std::nothrow) mz_stream{};
    if (stream == nullptr) {
        return;
    }
    // 默认 window bits（15）：接受标准 zlib(RFC1950) 头；与 Java Deflater 输出一致。
    if (mz_inflateInit(stream) != MZ_OK) {
        delete stream;
        return;
    }
    stream_ = stream;
}

ZlibDecompressor::~ZlibDecompressor() {
    if (stream_ != nullptr) {
        mz_stream* stream = static_cast<mz_stream*>(stream_);
        (void)mz_inflateEnd(stream);
        delete stream;
    }
}

bool ZlibDecompressor::ready() const noexcept { return stream_ != nullptr; }

bool ZlibDecompressor::ensure(std::string& err) {
    if (stream_ == nullptr) {
        err = "zlib decompressor init failed (miniz mz_inflateInit)";
        return false;
    }
    return true;
}

bool ZlibDecompressor::decompress(const std::uint8_t* data, std::size_t len,
                                  std::size_t expected_len, std::vector<std::uint8_t>& out,
                                  std::string& err) {
    if (stream_ == nullptr) {
        err = "zlib decompressor not initialized";
        return false;
    }
    if ((data == nullptr && len != 0) || expected_len == 0) {
        err = "zlib decompress: invalid argument";
        return false;
    }
    if (expected_len > kMaxDecompressedPacketLength) {
        err = "zlib decompress: data_length exceeds limit";
        return false;
    }
    mz_stream* stream = static_cast<mz_stream*>(stream_);

    out.resize(expected_len);
    stream->next_in = const_cast<unsigned char*>(data);
    stream->avail_in = static_cast<unsigned int>(len);
    stream->next_out = out.data();
    stream->avail_out = static_cast<unsigned int>(expected_len);

    const int rc = mz_inflate(stream, MZ_FINISH);
    const std::size_t produced = expected_len - static_cast<std::size_t>(stream->avail_out);
    (void)mz_inflateReset(stream);

    if (rc != MZ_STREAM_END) {
        out.clear();
        err = "zlib decompress failed (miniz rc=" + std::to_string(rc) + ")";
        return false;
    }
    if (produced != expected_len) {
        out.clear();
        err = "zlib decompress: produced " + std::to_string(produced) + " bytes, expected " +
              std::to_string(expected_len);
        return false;
    }
    return true;
}

// ---------------------------------------------------------------------------
//  PacketCompressor::encode
// ---------------------------------------------------------------------------
bool PacketCompressor::encode(const std::uint8_t* frames, std::size_t frames_len,
                              std::vector<std::uint8_t>& out, std::string& err) {
    out.clear();
    if (frames == nullptr || frames_len == 0) {
        return true;  // 空帧无操作
    }
    if (!enabled()) {
        err = "PacketCompressor::encode called while compression disabled";
        return false;
    }
    if (!zlib_.ensure(err)) {
        return false;
    }

    std::size_t offset = 0;
    while (offset < frames_len) {
        // A batch of relative moves usually consists entirely of sub-threshold
        // frames with one-byte lengths. Both prefixes still fit in one byte
        // through 126. Login negotiation and malformed lengths take the normal path.
        const auto n = frames[offset];
        if (n && n < 127 && n < threshold_ && pending_ < 0 &&
            static_cast<std::size_t>(n) < frames_len - offset) {
            out.push_back(static_cast<std::uint8_t>(n + 1));
            out.push_back(0);
            out.insert(out.end(), frames + offset + 1, frames + offset + 1 + n);
            stats_.frames += 1;
            stats_.raw_bytes += n;
            stats_.wire_bytes += n + 1u;
            offset += n + 1u;
            continue;
        }
        std::size_t body_offset = 0;
        std::size_t body_len = 0;
        if (!frame_peek_body(frames + offset, frames_len - offset, body_offset, body_len) ||
            offset + body_offset + body_len > frames_len) {
            err = "PacketCompressor: malformed frame inside write buffer";
            return false;
        }
        const std::uint8_t* body = frames + offset + body_offset;

        // Set Compression 自身：**完全按未压缩（旧格式）帧发送** —— 此刻两端都还没启用
        // 压缩，若给它加 data_length 前缀，客户端会把它解码成 Login Disconnect(0x00)。
        // 之后从下一帧起才启用压缩（与 vanilla send(packet, thenRun(setThreshold)) 等价）。
        if (pending_ >= 0) {
            std::uint8_t legacy_prefix[kVarIntMaxBytes] = {};
            const std::size_t legacy_prefix_bytes = varint_write(
                static_cast<std::uint32_t>(body_len), legacy_prefix, kVarIntMaxBytes);
            if (legacy_prefix_bytes == 0) {
                err = "PacketCompressor: legacy frame length overflow";
                return false;
            }
            out.insert(out.end(), legacy_prefix, legacy_prefix + legacy_prefix_bytes);
            out.insert(out.end(), body, body + body_len);
            stats_.frames += 1;
            stats_.raw_bytes += body_len;
            stats_.wire_bytes += body_len;
            offset += body_offset + body_len;
            threshold_ = pending_;
            pending_ = -1;
            continue;
        }

        const bool compress_body =
            threshold_ >= 0 && body_len >= static_cast<std::size_t>(threshold_);

        std::uint8_t data_length_prefix[kVarIntMaxBytes] = {};
        std::uint8_t frame_length_prefix[kVarIntMaxBytes] = {};
        std::size_t data_prefix_bytes = 0;
        std::size_t payload_len = body_len;
        const std::uint8_t* payload = body;

        if (compress_body) {
            // P-perf4-H2：大帧（区块批 54KB/帧）自适应 level 1；小帧用配置级别。
            // 切换级别时重建 deflate 流（每批两次，成本可忽略；zlib 流本身仍每连接复用）。
            const std::int32_t want_level =
                body_len >= kLargeFrameFastLevelBytes ? kLargeFrameFastLevel : level_;
            if (zlib_.level() != want_level) {
                if (!zlib_.set_level(want_level, err)) {
                    return false;
                }
            }
            const auto compress = [&]() {
                if (!profile_) return zlib_.compress(body, body_len, scratch_, err);
                const auto start = std::chrono::steady_clock::now();
                const bool ok = zlib_.compress(body, body_len, scratch_, err);
                stats_.zlib_ns += static_cast<std::uint64_t>(
                    std::chrono::duration_cast<std::chrono::nanoseconds>(
                        std::chrono::steady_clock::now() - start).count());
                return ok;
            };
            if (chunk_cache_ && body_len >= kLargeFrameFastLevelBytes &&
                body[0] == chunk_packet_id_) {
                bool hit = false;
                if (!chunk_cache_->encode(body, body_len, scratch_, hit, compress)) return false;
                if (hit) ++stats_.chunk_hits;
                else ++stats_.chunk_misses;
            } else if (!compress()) {
                return false;
            }
            data_prefix_bytes = varint_write(static_cast<std::uint32_t>(body_len),
                                             data_length_prefix, kVarIntMaxBytes);
            payload = scratch_.data();
            payload_len = scratch_.size();
            stats_.compressed_frames += 1;
            stats_.compressed_raw_bytes += body_len;
        } else {
            data_prefix_bytes = varint_write(0, data_length_prefix, kVarIntMaxBytes);
        }

        const std::size_t frame_length = data_prefix_bytes + payload_len;
        const std::size_t frame_prefix_bytes = varint_write(
            static_cast<std::uint32_t>(frame_length), frame_length_prefix, kVarIntMaxBytes);
        if (frame_prefix_bytes == 0) {
            err = "PacketCompressor: frame length overflow";
            return false;
        }
        out.insert(out.end(), frame_length_prefix, frame_length_prefix + frame_prefix_bytes);
        out.insert(out.end(), data_length_prefix, data_length_prefix + data_prefix_bytes);
        out.insert(out.end(), payload, payload + payload_len);

        stats_.frames += 1;
        stats_.raw_bytes += body_len;
        stats_.wire_bytes += data_prefix_bytes + payload_len;
        if (compress_body) {
            stats_.compressed_wire_bytes += data_prefix_bytes + payload_len;
        }

        offset += body_offset + body_len;
    }
    return true;
}

// ---------------------------------------------------------------------------
//  入站解压：packet_next_compressed
// ---------------------------------------------------------------------------
FrameStatus packet_next_compressed(Reader& reader, PacketView& out, ZlibDecompressor& inflater,
                                   std::vector<std::uint8_t>& scratch, std::int32_t threshold,
                                   CodecError* err) noexcept {
    out.id = -1;
    out.payload = nullptr;
    out.length = 0;

    const std::uint8_t* cursor = reader.current();
    const std::size_t available = reader.remaining();
    std::uint32_t declared_frame = 0;
    CodecError code = CodecError::none;
    const std::size_t frame_prefix = varint_read(cursor, available, declared_frame, &code);
    if (frame_prefix == 0) {
        if (code == CodecError::truncated) {
            return FrameStatus::need_more;  // reader 不前进
        }
        if (err != nullptr) {
            *err = code;
        }
        return FrameStatus::error;
    }
    if (declared_frame == 0 || declared_frame > kMaxCompressedFrameLength) {
        if (err != nullptr) {
            *err = CodecError::invalid;
        }
        return FrameStatus::error;
    }
    const std::size_t frame_len = static_cast<std::size_t>(declared_frame);
    if (available - frame_prefix < frame_len) {
        return FrameStatus::need_more;  // reader 不前进
    }

    const std::uint8_t* body_start = cursor + frame_prefix;
    std::uint32_t data_length = 0;
    const std::size_t data_prefix = varint_read(body_start, frame_len, data_length, &code);
    if (data_prefix == 0 || data_prefix > frame_len) {
        if (err != nullptr) {
            *err = CodecError::invalid;
        }
        return FrameStatus::error;
    }
    if (data_length == 0) {
        // 未压缩：data_length(0) 之后就是 VarInt 包 ID + payload。
        std::uint32_t id = 0;
        const std::size_t id_bytes =
            varint_read(body_start + data_prefix, frame_len - data_prefix, id, &code);
        if (id_bytes == 0) {
            if (err != nullptr) {
                *err = CodecError::invalid;
            }
            return FrameStatus::error;
        }
        if (!reader.advance(frame_prefix + frame_len)) {
            if (err != nullptr) {
                *err = CodecError::truncated;
            }
            return FrameStatus::error;
        }
        out.id = static_cast<std::int32_t>(id);
        out.payload = body_start + data_prefix + id_bytes;
        out.length = frame_len - data_prefix - id_bytes;
        if (err != nullptr) {
            *err = CodecError::none;
        }
        return FrameStatus::ok;
    }

    // 压缩帧：data_length 是**解压后** body 长度；vanilla 会校验它 >= threshold。
    if (data_length > kMaxDecompressedPacketLength) {
        if (err != nullptr) {
            *err = CodecError::too_long;
        }
        return FrameStatus::error;
    }
    if (threshold >= 0 && data_length < static_cast<std::uint32_t>(threshold)) {
        if (err != nullptr) {
            *err = CodecError::invalid;
        }
        return FrameStatus::error;
    }
    const std::uint8_t* compressed = body_start + data_prefix;
    const std::size_t compressed_len = frame_len - data_prefix;
    if (compressed_len == 0) {
        if (err != nullptr) {
            *err = CodecError::invalid;
        }
        return FrameStatus::error;
    }
    std::string decode_err;
    if (!inflater.decompress(compressed, compressed_len, data_length, scratch, decode_err)) {
        if (err != nullptr) {
            *err = CodecError::invalid;
        }
        return FrameStatus::error;
    }

    std::uint32_t id = 0;
    const std::size_t id_bytes = varint_read(scratch.data(), scratch.size(), id, &code);
    if (id_bytes == 0) {
        if (err != nullptr) {
            *err = CodecError::invalid;
        }
        return FrameStatus::error;
    }
    if (!reader.advance(frame_prefix + frame_len)) {
        if (err != nullptr) {
            *err = CodecError::truncated;
        }
        return FrameStatus::error;
    }
    out.id = static_cast<std::int32_t>(id);
    out.payload = scratch.data() + id_bytes;
    out.length = scratch.size() - id_bytes;
    if (err != nullptr) {
        *err = CodecError::none;
    }
    return FrameStatus::ok;
}

}  // namespace mc::net
