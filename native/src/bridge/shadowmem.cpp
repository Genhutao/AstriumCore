// ============================================================================
//  Shadow object memory — fixed-block pool + tracked large allocations.
//  See shadowmem.h for the contract; JNI exports at the bottom are the one-time
//  construction path for gen_nms.shadow.ShadowMemory (never the read/write path).
// ============================================================================
#include "shadowmem.h"

#include <jni.h>

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <deque>
#include <mutex>
#include <new>
#include <stdexcept>
#include <string>
#include <unordered_set>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#endif

namespace {

// Small objects come from 256-byte blocks carved out of 1 MiB arenas.  Larger
// shadow objects (a class with very many fields) get their own tracked block.
constexpr size_t kBlockBytes = 256;
constexpr size_t kChunkBlocks = 4096;
constexpr size_t kChunkBytes = kBlockBytes * kChunkBlocks;
constexpr size_t kChunkLiveWords = kChunkBlocks / 64;

// Address range published for lock-free ownership checks.  A 1 MiB arena per chunk means this
// covers 4 GiB of pooled objects, far beyond anything the shadow layer hands out.
constexpr size_t kMaxChunks = 4096;

// Large-allocation header: [size][magic], 16 bytes so the payload stays 16-aligned
// (calloc returns max_align_t memory on both MSVC and glibc).
constexpr size_t kLargeHeader = 16;
constexpr std::uint64_t kLargeMagic = 0x534844575F4C5247ULL;  // "SHDW_LRG"

// One 1 MiB arena.  `live` has one bit per block (1 = handed out, 0 = free) and is what makes
// mc_shadow_obj_owned() O(1) without a global container lookup: address range -> block index ->
// bit test.  The bitmaps are atomic because the check side never takes g_mu.
struct Chunk {
    unsigned char* base;
    std::atomic<std::uint64_t>* live;
};

#ifdef _WIN32
// A standalone JVM can preload an older msvcp140.dll. Its mutex functions
// may expect runtime initialization that recent MSVC headers perform inline
// with a different internal representation. Use the Win32 lock directly.
class ShadowMutex {
public:
    void lock() noexcept { AcquireSRWLockExclusive(&lock_); }
    void unlock() noexcept { ReleaseSRWLockExclusive(&lock_); }

private:
    SRWLOCK lock_ = SRWLOCK_INIT;
};
#else
using ShadowMutex = std::mutex;
#endif

constinit ShadowMutex g_mu;            // guards g_chunks, g_free_blocks, g_large_live
std::deque<Chunk> g_chunks;            // deque: element addresses stay valid as it grows
std::vector<void*> g_free_blocks;
// Pointers currently live from the large-allocation path (payload pointers).  Small blocks are
// answered by the per-chunk live bitmap instead, so this set is only consulted off the hot path.
std::unordered_set<const void*> g_large_live;

// Lock-free view for mc_shadow_obj_owned(): chunk records published with release/acquire.
std::atomic<const Chunk*> g_chunk_list[kMaxChunks];
std::atomic<unsigned> g_chunk_count{0};

std::atomic<size_t> g_used{0};
std::atomic<size_t> g_peak{0};
std::atomic<size_t> g_allocs{0};
std::atomic<size_t> g_frees{0};
std::atomic<size_t> g_jni{0};

// ---------------------------------------------------------------------------
//  F-1（审计 build/tmp/a2-guard/REPORT.md §2 F-1）：JNI 入口异常护栏
//
//  本文件 7 个 Java_* 入口原先 catch=0：mc_shadow_obj_alloc 里 deque/vector/
//  unordered_set 的增长（std::bad_alloc）会直接越过 JNI 边界（UB；HotSpot 通常
//  std::terminate 整进程退出）。这里与 jvm_host.cpp / shadowdispatch.cpp 同款：
//  捕获 -> 明确记录（入口名 + what + 累计次数）-> ThrowNew IllegalStateException
//  （Java 侧得到明确失败），**绝不吞异常**。
//
//  这些入口是构造/遥测路径（match 头注释：Java 读写热路径零 JNI），不是热路径。
//  性能：MSVC x64 零成本异常模型 —— 正常路径只有 try 边界，不产生运行时指令。
//
//  测试注入：MCCHAJIAN_TEST_INJECT_JNI_EXCEPTION=1（与 jvm_host.cpp 同一 knob）
//  时每个入口抛 std::runtime_error —— 验证异常被护栏捕获、ThrowNew 生效、
//  JVM/宿主进程存活。默认关闭（静态缓存一次 getenv）。
// ---------------------------------------------------------------------------
std::atomic<unsigned long long> g_shadowmem_jni_cpp_exceptions{0};

bool shadowmem_test_exception_injected() {
    static const bool enabled = []() {
        const char* value = std::getenv("MCCHAJIAN_TEST_INJECT_JNI_EXCEPTION");
        return value != nullptr && value[0] != '\0' && std::strcmp(value, "0") != 0;
    }();
    return enabled;
}

void shadowmem_maybe_inject(const char* entry) {
    if (!shadowmem_test_exception_injected()) {
        return;
    }
    throw std::runtime_error(
        std::string("TEST INJECTION MCCHAJIAN_TEST_INJECT_JNI_EXCEPTION=1: forced C++ "
                    "exception in shadowmem JNI entry ") + ((entry != nullptr) ? entry : "?"));
}

void shadowmem_jni_report_cpp_exception(JNIEnv* env, const char* entry,
                                        const char* what) noexcept {
    const unsigned long long n =
        g_shadowmem_jni_cpp_exceptions.fetch_add(1, std::memory_order_relaxed) + 1;
    std::fprintf(stderr,
                 "[shadowmem] JNI exception guard: entry=%s what=%s count=%llu\n",
                 (entry != nullptr) ? entry : "(unknown)",
                 (what != nullptr) ? what : "(null)", n);
    if (env == nullptr) {
        return;
    }
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls == nullptr) {
        return;  // FindClass 已挂起异常：保留它（调用方能看到明确失败）
    }
    char message[512];
    std::snprintf(message, sizeof(message),
                  "shadowmem native %s 捕获 C++ 异常（已记录日志，不让异常越过 JNI 边界）：%s",
                  (entry != nullptr) ? entry : "(unknown)",
                  (what != nullptr) ? what : "(null)");
    env->ThrowNew(cls, message);
    env->DeleteLocalRef(cls);
}

void note_alloc(size_t bytes) {
    const size_t used = g_used.fetch_add(bytes, std::memory_order_relaxed) + bytes;
    g_allocs.fetch_add(1, std::memory_order_relaxed);
    size_t peak = g_peak.load(std::memory_order_relaxed);
    while (used > peak && !g_peak.compare_exchange_weak(peak, used, std::memory_order_relaxed)) {
        // retry: another thread raised the high-water mark concurrently
    }
}

void note_free(size_t bytes) {
    g_used.fetch_sub(bytes, std::memory_order_relaxed);
    g_frees.fetch_add(1, std::memory_order_relaxed);
}

// Byte offset of `p` inside chunk `c`, or kChunkBytes when `p` is outside the chunk.  Uses
// unsigned wraparound so a pointer before the base cannot satisfy the range test.
inline std::uintptr_t chunk_offset(const Chunk& c, const void* p) {
    const std::uintptr_t addr = reinterpret_cast<std::uintptr_t>(p);
    const std::uintptr_t base = reinterpret_cast<std::uintptr_t>(c.base);
    if (addr < base || addr - base >= kChunkBytes) {
        return kChunkBytes;
    }
    return addr - base;
}

}  // namespace

extern "C" {

size_t mc_shadow_block_bytes(void) {
    return kBlockBytes;
}

void* mc_shadow_obj_alloc(size_t bytes) {
    if (bytes == 0) {
        bytes = 1;
    }
    if (bytes <= kBlockBytes) {
        void* p = nullptr;
        {
            std::lock_guard lock(g_mu);
            if (g_free_blocks.empty()) {
                if (g_chunks.size() >= kMaxChunks) {
                    return nullptr;  // pool address space exhausted (4 GiB of small objects)
                }
                unsigned char* chunk =
                    static_cast<unsigned char*>(std::calloc(kChunkBlocks, kBlockBytes));
                if (chunk == nullptr) {
                    return nullptr;
                }
                auto* live = new (std::nothrow) std::atomic<std::uint64_t>[kChunkLiveWords];
                if (live == nullptr) {
                    std::free(chunk);
                    return nullptr;
                }
                for (size_t i = 0; i < kChunkLiveWords; ++i) {
                    live[i].store(0, std::memory_order_relaxed);
                }
                g_chunks.push_back(Chunk{chunk, live});
                // Publish the arena for lock-free ownership checks before any block is handed
                // out (release: base/live writes above must be visible to readers).
                const unsigned index = g_chunk_count.load(std::memory_order_relaxed);
                g_chunk_list[index].store(&g_chunks.back(), std::memory_order_release);
                g_chunk_count.store(index + 1, std::memory_order_release);
                for (size_t i = 0; i < kChunkBlocks; ++i) {
                    g_free_blocks.push_back(chunk + i * kBlockBytes);
                }
            }
            p = g_free_blocks.back();
            g_free_blocks.pop_back();
            // Mark it live before it is visible to any other thread (still under g_mu).
            // The free list only contains blocks of our chunks, so one of them must match.
            for (const Chunk& c : g_chunks) {
                const std::uintptr_t off = chunk_offset(c, p);
                if (off < kChunkBytes) {
                    const size_t bi = off / kBlockBytes;
                    c.live[bi >> 6].fetch_or(std::uint64_t{1} << (bi & 63),
                                             std::memory_order_relaxed);
                    break;
                }
            }
        }
        // Zero on every reuse: pooled memory carries stale values otherwise.
        std::memset(p, 0, kBlockBytes);
        note_alloc(kBlockBytes);
        return p;
    }

    unsigned char* raw = static_cast<unsigned char*>(std::calloc(1, kLargeHeader + bytes));
    if (raw == nullptr) {
        return nullptr;
    }
    auto* header = reinterpret_cast<size_t*>(raw);
    header[0] = bytes;
    auto* magic = reinterpret_cast<std::uint64_t*>(raw + sizeof(size_t));
    *magic = kLargeMagic;
    void* payload = raw + kLargeHeader;
    {
        std::lock_guard lock(g_mu);
        g_large_live.insert(payload);
    }
    note_alloc(bytes);
    return payload;
}

void mc_shadow_obj_free(void* p) {
    if (p == nullptr) {
        return;
    }
    // Small-block path: block-aligned pointer inside a published arena.
    const unsigned count = g_chunk_count.load(std::memory_order_acquire);
    for (unsigned i = 0; i < count; ++i) {
        const Chunk* c = g_chunk_list[i].load(std::memory_order_acquire);
        const std::uintptr_t off = chunk_offset(*c, p);
        if (off >= kChunkBytes) {
            continue;
        }
        if ((off & (kBlockBytes - 1)) != 0) {
            return;  // interior pointer: not an allocation, ignore defensively
        }
        const size_t bi = off / kBlockBytes;
        const std::uint64_t bit = std::uint64_t{1} << (bi & 63);
        const std::uint64_t was_live =
            c->live[bi >> 6].fetch_and(~bit, std::memory_order_acq_rel);
        if ((was_live & bit) == 0) {
            return;  // already freed
        }
        {
            std::lock_guard lock(g_mu);
            g_free_blocks.push_back(p);
        }
        note_free(kBlockBytes);
        return;
    }

    // Large-allocation path: registry membership (never dereference an unknown pointer).
    {
        std::lock_guard lock(g_mu);
        const auto it = g_large_live.find(p);
        if (it == g_large_live.end()) {
            return;  // not ours / already freed: ignore instead of corrupting the heap
        }
        g_large_live.erase(it);
    }
    unsigned char* raw = static_cast<unsigned char*>(p) - kLargeHeader;
    auto* magic = reinterpret_cast<const std::uint64_t*>(raw + sizeof(size_t));
    if (*magic != kLargeMagic) {
        return;  // registry said ours but the header is gone: corrupt, stay defensive
    }
    const size_t bytes = *reinterpret_cast<const size_t*>(raw);
    // Poison the magic so a stale header is detected as "unknown".
    *reinterpret_cast<std::uint64_t*>(raw + sizeof(size_t)) = 0;
    std::free(raw);
    note_free(bytes);
}

int mc_shadow_obj_owned(const void* p) {
    if (p == nullptr) {
        return 0;
    }
    // O(1) for pooled blocks: arena address range -> block index -> live bit.  No mutex, no
    // global container lookup, and an arbitrary foreign pointer is only ever compared.
    const unsigned count = g_chunk_count.load(std::memory_order_acquire);
    for (unsigned i = 0; i < count; ++i) {
        const Chunk* c = g_chunk_list[i].load(std::memory_order_acquire);
        const std::uintptr_t off = chunk_offset(*c, p);
        if (off >= kChunkBytes) {
            continue;
        }
        if ((off & (kBlockBytes - 1)) != 0) {
            return 0;  // interior pointer: not a live shadow object
        }
        const size_t bi = off / kBlockBytes;
        return static_cast<int>((c->live[bi >> 6].load(std::memory_order_acquire) >> (bi & 63)) &
                                1u);
    }
    std::lock_guard lock(g_mu);
    return g_large_live.find(p) != g_large_live.end() ? 1 : 0;
}

size_t mc_shadow_pool_used(void) {
    return g_used.load(std::memory_order_relaxed);
}

size_t mc_shadow_pool_peak(void) {
    return g_peak.load(std::memory_order_relaxed);
}

size_t mc_shadow_pool_allocs(void) {
    return g_allocs.load(std::memory_order_relaxed);
}

size_t mc_shadow_pool_frees(void) {
    return g_frees.load(std::memory_order_relaxed);
}

size_t mc_shadow_pool_chunks(void) {
    std::lock_guard lock(g_mu);
    return g_chunks.size();
}

size_t mc_shadow_jni_calls(void) {
    return g_jni.load(std::memory_order_relaxed);
}

void mc_shadow_note_jni_call(void) {
    g_jni.fetch_add(1, std::memory_order_relaxed);
}

// ---------------------------------------------------------------------------
// JNI entry points for gen_nms.shadow.ShadowMemory.
//
// These are construction / telemetry only: every read*/write* helper in the
// generated ShadowMemory class is pure Unsafe and never reaches this file.
//
// NOTE the `gen_1nms` spelling: JNI name mangling escapes the underscore of the
// Java package `gen_nms` as `_1` (slashes become `_`, `_` becomes `_1`).  Using
// the plain `gen_nms` spelling would make UnsatisfiedLinkError at the first call.
// ---------------------------------------------------------------------------

// 手套宏（与 jvm_host.cpp 的 MC_JNI_GUARD_* / shadowdispatch.cpp 的
// MC_SHADOW_JNI_GUARD_* 同款写法）：守卫开始 + 原函数体 + 守卫结束（带入口名与 fallback）。
// 结束宏也覆盖"注入异常"：shadowmem_maybe_inject() 在 try 内抛，同样被捕获/记录。
#define MC_SHADOWMEM_JNI_GUARD_BEGIN(entry) try { shadowmem_maybe_inject((entry));
#define MC_SHADOWMEM_JNI_GUARD_END(env, entry, fallback)                            \
    } catch (const std::exception& e) {                                             \
        shadowmem_jni_report_cpp_exception((env), (entry), e.what());               \
        return (fallback);                                                          \
    } catch (...) {                                                                 \
        shadowmem_jni_report_cpp_exception((env), (entry),                          \
                                           "non-standard C++ exception");           \
        return (fallback);                                                          \
    }
#define MC_SHADOWMEM_JNI_GUARD_END_VOID(env, entry)                                 \
    } catch (const std::exception& e) {                                             \
        shadowmem_jni_report_cpp_exception((env), (entry), e.what());               \
    } catch (...) {                                                                 \
        shadowmem_jni_report_cpp_exception((env), (entry),                          \
                                           "non-standard C++ exception");           \
    }

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowMemory_nAlloc(JNIEnv* env, jclass /*cls*/, jint bytes) {
    MC_SHADOWMEM_JNI_GUARD_BEGIN("Java_gen_1nms_shadow_ShadowMemory_nAlloc")
    mc_shadow_note_jni_call();
    if (bytes <= 0) {
        return 0;
    }
    void* p = mc_shadow_obj_alloc(static_cast<size_t>(bytes));
    return static_cast<jlong>(reinterpret_cast<std::uintptr_t>(p));
    MC_SHADOWMEM_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowMemory_nAlloc", 0)
}

JNIEXPORT void JNICALL Java_gen_1nms_shadow_ShadowMemory_nFree(JNIEnv* env, jclass /*cls*/, jlong ptr) {
    MC_SHADOWMEM_JNI_GUARD_BEGIN("Java_gen_1nms_shadow_ShadowMemory_nFree")
    mc_shadow_note_jni_call();
    if (ptr == 0) {
        return;
    }
    mc_shadow_obj_free(reinterpret_cast<void*>(static_cast<std::uintptr_t>(ptr)));
    MC_SHADOWMEM_JNI_GUARD_END_VOID(env, "Java_gen_1nms_shadow_ShadowMemory_nFree")
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowMemory_nPoolUsed(JNIEnv* env, jclass /*cls*/) {
    MC_SHADOWMEM_JNI_GUARD_BEGIN("Java_gen_1nms_shadow_ShadowMemory_nPoolUsed")
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_used());
    MC_SHADOWMEM_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowMemory_nPoolUsed", 0)
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowMemory_nPoolPeak(JNIEnv* env, jclass /*cls*/) {
    MC_SHADOWMEM_JNI_GUARD_BEGIN("Java_gen_1nms_shadow_ShadowMemory_nPoolPeak")
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_peak());
    MC_SHADOWMEM_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowMemory_nPoolPeak", 0)
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowMemory_nPoolAllocs(JNIEnv* env, jclass /*cls*/) {
    MC_SHADOWMEM_JNI_GUARD_BEGIN("Java_gen_1nms_shadow_ShadowMemory_nPoolAllocs")
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_allocs());
    MC_SHADOWMEM_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowMemory_nPoolAllocs", 0)
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowMemory_nPoolFrees(JNIEnv* env, jclass /*cls*/) {
    MC_SHADOWMEM_JNI_GUARD_BEGIN("Java_gen_1nms_shadow_ShadowMemory_nPoolFrees")
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_frees());
    MC_SHADOWMEM_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowMemory_nPoolFrees", 0)
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowMemory_nJniCalls(JNIEnv* env, jclass /*cls*/) {
    MC_SHADOWMEM_JNI_GUARD_BEGIN("Java_gen_1nms_shadow_ShadowMemory_nJniCalls")
    // Deliberately does not increment: it is the sampling probe itself.
    return static_cast<jlong>(mc_shadow_jni_calls());
    MC_SHADOWMEM_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowMemory_nJniCalls", 0)
}

}  // extern "C"
