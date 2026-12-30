// ============================================================================
//  native/src/net/compress.h —— 网络包压缩（MC 1.21.11 / 协议 774）
//
//  协议（Set Compression 之后**每个**包都带压缩字段，两个方向都一样）：
//
//      线缆帧 = VarInt frame_length          // 下面内容的字节数
//               VarInt data_length           // 解压后 body 的字节数；0 = 未压缩
//               data                         // data_length==0 时 = VarInt 包 ID + payload
//                                            // 否则 = zlib(RFC1950, 带 2 字节头) 压缩的 body
//
//  关键语义（与 vanilla 逐字节一致，反汇编 paper-1.21.11.jar 确认）：
//    · **not** "compressed_length" —— 这个 VarInt 是**解压后**（uncompressed）长度；
//      `Networking/CompressionDecoder` 用它在 zlib 输出里按定长校验；
//    · body 长度 < threshold → data_length = 0，body 原样发；
//    · body 长度 >= threshold → data_length = body.size()，body 走 zlib；
//      vanilla 即便压缩后更大也照压（解码端会校验 data_length >= threshold）；
//    · Set Compression 包**自身**不受压缩（它发出之后才开始生效）；
//    · 阈值 < 0 = 禁用压缩（vanilla `network-compression-threshold=-1`）。
//
//  性能设计（第一版即热路径可用）：
//    · zlib 流（miniz）**每个连接复用一个**：`mz_deflateInit` 一次，
//      每包 `mz_deflateReset` + `mz_deflate(MZ_FINISH)`，不每包 malloc；
//    · 输出缓冲按 `mz_compressBound` 预留容量，跨包复用；
//    · 统计信息（帧数/压缩帧数/字节数/耗时）由上层按需打开（profile）。
//
//  安全：解压严格按 data_length 预分配并校验输出长度；拒绝 data_length >
//        kMaxDecompressedPacketLength 的放大攻击；任何 zlib 错误 = 协议错误。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "packet.h"
#include "varint.h"

namespace mc::net {

class ChunkCompressionCache;

// server.properties `network-compression-threshold` 的 vanilla 默认值。
inline constexpr std::int32_t kDefaultCompressionThreshold = 256;
// P-perf4-H2：zlib 压缩级别（server.properties `network-compression-level`）。
// 默认 1：MC 的区块包是 54KB 级高重复结构，level 1 的 ratio 仍是 0.x% 量级，
// 但 CPU 从 13ms/25 区块批降到 3-5ms（level 6 的边际压缩收益在低熵地形上几乎为 0）。
inline constexpr std::int32_t kDefaultCompressionLevel = 1;
inline constexpr std::int32_t kMinCompressionLevel = 1;
inline constexpr std::int32_t kMaxCompressionLevel = 9;
// 大帧（区块批，通常 54KB/帧）自适应降级到 level 1 的门限。小帧保持配置级别
// （默认 1；若运维显式配 6/9，只对大帧走快路，ratio/兼容性都不变）。
inline constexpr std::size_t kLargeFrameFastLevelBytes = 16U * 1024U;
inline constexpr std::int32_t kLargeFrameFastLevel = 1;
// 单包解压后上限：与 packet.h 的 kMaxPacketLength 对齐（vanilla 解码器是 8 MiB；
// 本实现按自己的协议上限收紧，避免恶意 data_length 造成内存放大）。
inline constexpr std::size_t kMaxDecompressedPacketLength = kMaxPacketLength;

// ---------------------------------------------------------------------------
//  zlib 流封装（实现细节在 .cpp；公共头不暴露 miniz 类型）
// ---------------------------------------------------------------------------
class ZlibCompressor {
public:
    explicit ZlibCompressor(std::int32_t level = kDefaultCompressionLevel);
    ~ZlibCompressor();
    ZlibCompressor(const ZlibCompressor&) = delete;
    ZlibCompressor& operator=(const ZlibCompressor&) = delete;

    // 惰性初始化（level 见构造参数，默认 1）。成功返回 true。
    bool ensure(std::string& err);
    bool ready() const noexcept;
    std::int32_t level() const noexcept { return level_; }

    // 切换压缩级别：销毁并重建 deflate 流（调用方保证不在帧中途切换）。
    // 成功后 level() == level；失败返回 false + err（流已失效）。
    bool set_level(std::int32_t level, std::string& err);

    // 把 data[0..len) 压缩成 zlib 格式写入 out（out 覆盖，容量复用）。
    // 成功返回 true；out 为最终压缩字节（含 zlib 头/尾）。
    bool compress(const std::uint8_t* data, std::size_t len, std::vector<std::uint8_t>& out,
                  std::string& err);

private:
    void* stream_ = nullptr;  // mz_stream*（不透明持有，避免头文件依赖 miniz）
    std::int32_t level_ = kDefaultCompressionLevel;
};

class ZlibDecompressor {
public:
    ZlibDecompressor();
    ~ZlibDecompressor();
    ZlibDecompressor(const ZlibDecompressor&) = delete;
    ZlibDecompressor& operator=(const ZlibDecompressor&) = delete;

    bool ensure(std::string& err);
    bool ready() const noexcept;

    // 解压 data[0..len) 到 exactly expected_len 字节写入 out。
    // 成功返回 true；长度不符 / zlib 错误 / expected_len 超上限 → false + err。
    bool decompress(const std::uint8_t* data, std::size_t len, std::size_t expected_len,
                    std::vector<std::uint8_t>& out, std::string& err);

private:
    void* stream_ = nullptr;
};

// ---------------------------------------------------------------------------
//  每连接出站帧编码器（压缩状态 + 可复用缓冲 + 统计）
//
//  `set_threshold(t)`：立即启用（t>=0）或禁用（t<0）压缩。
//  `enable_after_next_frame(t)`：下一帧按未压缩编码（用于 Set Compression 自己），
//      从再下一帧起按 t 压缩 —— 与 vanilla `send(packet, thenRun(setCompression))`
//      的时序等价（Set Compression 包本身在任何压缩帧之前写出）。
// ---------------------------------------------------------------------------
class PacketCompressor {
public:
    struct Stats {
        std::uint64_t frames = 0;           // 编码过的帧数
        std::uint64_t compressed_frames = 0;  // 其中走了 zlib 的帧数
        std::uint64_t raw_bytes = 0;        // 帧 body 原始字节合计
        std::uint64_t wire_bytes = 0;       // 压缩线缆字节合计（不含外层长度前）
        std::uint64_t compressed_raw_bytes = 0;   // 压缩帧 body 原始字节
        std::uint64_t compressed_wire_bytes = 0;  // 压缩帧线缆字节（含 data_length 前缀）
        std::uint64_t chunk_hits = 0;
        std::uint64_t chunk_misses = 0;
        std::uint64_t zlib_ns = 0;          // zlib 压缩耗时（profile 打开时有效）
    };

    void set_threshold(std::int32_t threshold) noexcept {
        threshold_ = threshold;
        pending_ = -1;
    }
    void enable_after_next_frame(std::int32_t threshold) noexcept { pending_ = threshold; }
    // P-perf4-H2：压缩级别（server.properties `network-compression-level`，1-9）。
    // 大帧（>= kLargeFrameFastLevelBytes）在 encode 内自适应走 kLargeFrameFastLevel，
    // 小帧用这里的配置值。级别只影响 CPU/ratio，不影响 zlib 合法性。
    // 惰性生效：encode 发现当前 deflate 流级别不符时重建（调用方保证不在帧中途切换）。
    void set_level(std::int32_t level) noexcept { level_ = level; }
    std::int32_t level() const noexcept { return level_; }
    // profile：逐帧 clock 调用（约 20-40 ns/帧）。默认关闭，热路径零开销；
    // 由上层按 MCCHAJIAN_NET_PROFILE 打开，仅用于性能实测日志。
    // Opt in only after entering PLAY. No login, registry or translated packets.
    void set_chunk_cache(const std::shared_ptr<ChunkCompressionCache>& cache,
                         std::uint8_t packet_id) noexcept {
        chunk_cache_ = cache;
        chunk_packet_id_ = packet_id;
    }
    void set_profile(bool on) noexcept { profile_ = on; }
    bool profile() const noexcept { return profile_; }
    std::int32_t threshold() const noexcept { return threshold_; }
    bool enabled() const noexcept { return threshold_ >= 0 || pending_ >= 0; }
    bool supporting_present() const noexcept { return pending_ >= 0; }

    // 编码一帧或多帧（frames = 一个或多个已带外层 VarInt 长度的线缆帧，例如
    // WriteBuffer 里连续 append 的包）。成功返回 true，out 覆盖为压缩线缆字节。
    bool encode(const std::uint8_t* frames, std::size_t frames_len,
                std::vector<std::uint8_t>& out, std::string& err);

    const Stats& stats() const noexcept { return stats_; }
    Stats& stats() noexcept { return stats_; }
    void reset_stats() noexcept { stats_ = Stats{}; }

private:
    std::int32_t threshold_ = -1;
    std::int32_t pending_ = -1;
    std::int32_t level_ = kDefaultCompressionLevel;
    std::shared_ptr<ChunkCompressionCache> chunk_cache_;
    std::uint8_t chunk_packet_id_ = 0;
    bool profile_ = false;
    ZlibCompressor zlib_;
    Stats stats_;
    // 逐帧临时缓冲（压缩输出），跨帧复用
    std::vector<std::uint8_t> scratch_;
};

// ---------------------------------------------------------------------------
//  入站帧解码：Set Compression 已生效时的 packet_next。
//
//  与 packet_next 的语义约定完全一致：
//    ok        → reader 前进到帧尾，out 指向 scratch 里的 payload（下一次调用
//                前有效；调用方应在本帧处理完再解下一帧）；
//    need_more → 数据不完整，reader 不前进；
//    error     → 非法帧，调用方应断开。
//  scratch 由调用方持有并跨帧复用（解压输出落在这里，零拷贝交给 handler）。
//  threshold >= 0 时按 vanilla 校验"压缩帧的 data_length 必须 >= threshold"。
// ---------------------------------------------------------------------------
FrameStatus packet_next_compressed(Reader& reader, PacketView& out, ZlibDecompressor& inflater,
                                   std::vector<std::uint8_t>& scratch, std::int32_t threshold,
                                   CodecError* err = nullptr) noexcept;

}  // namespace mc::net
