// ============================================================================
//  共享内存布局清单 —— 实现（B1）
//
//  清单是进程内单例：懒分配、64 B 对齐、永不释放（地址对诊断工具稳定）。
//  本文件只提供"存储 + 登记 + 查询 + 格式化"，区域的真实来源在
//  layout_regions.cpp（拉取式注册），尺寸模型在 layout_sizing.cpp。
// ============================================================================
#include "layout.h"

#include <atomic>
#include <cstdarg>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>

#if defined(_WIN32)
#  ifndef WIN32_LEAN_AND_MEAN
#    define WIN32_LEAN_AND_MEAN
#  endif
#  include <windows.h>
#else
#  include <sys/mman.h>
#endif

namespace {

std::atomic<mc_layout_manifest*> g_manifest{nullptr};

// 64 B 对齐的系统分配（只成功、不释放；失败返回 nullptr）。
void* system_alloc(std::size_t bytes) noexcept {
#if defined(_WIN32)
    void* p = ::VirtualAlloc(nullptr, static_cast<SIZE_T>(bytes),
                             MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    return p; // VirtualAlloc 返回页对齐（>= 64 B）且已清零
#else
    void* p = ::mmap(nullptr, bytes, PROT_READ | PROT_WRITE,
                     MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    return (p == MAP_FAILED) ? nullptr : p; // mmap 返回页对齐且已清零
#endif
}

void system_free(void* p) noexcept {
    if (p == nullptr) {
        return;
    }
#if defined(_WIN32)
    ::VirtualFree(p, 0, MEM_RELEASE);
#else
    ::munmap(p, 0); // 仅用于"竞争失败 / 未对齐"的失败回滚；长度忽略
#endif
}

const char* kind_name(std::uint64_t kind) noexcept {
    switch (kind) {
        case MC_LA_BRIDGE:       return "BRIDGE";
        case MC_LA_WORLD:        return "WORLD";
        case MC_LA_VIEW:         return "VIEW";
        case MC_LA_CMDRING:      return "CMDRING";
        case MC_LA_EVENTRING:    return "EVENTRING";
        case MC_LA_ENTITY:       return "ENTITY";
        case MC_LA_REGTABLE:     return "REGTABLE";
        case MC_LA_DEFAULTSTATE: return "DEFAULTSTATE";
        default:                 return "UNKNOWN";
    }
}

// 饱和加法：base + bytes 在极端输入下也不回绕。
std::uint64_t saturate_add(std::uint64_t a, std::uint64_t b) noexcept {
    const std::uint64_t max = ~static_cast<std::uint64_t>(0);
    return (a > max - b) ? max : (a + b);
}

// total_bytes = 所有 area 的 [base, base+bytes) 并集（重叠部分只计一次）。
// 不依赖登记顺序：先按 base 排序再合并。
std::uint64_t compute_union_bytes(const mc_layout_manifest* m) noexcept {
    struct Interval {
        std::uint64_t begin;
        std::uint64_t end;
    };
    Interval iv[MC_LAYOUT_MAX_AREAS];
    std::size_t n = 0;

    std::size_t count = static_cast<std::size_t>(m->area_count);
    if (count > MC_LAYOUT_MAX_AREAS) {
        count = MC_LAYOUT_MAX_AREAS;
    }
    for (std::size_t i = 0; i < count; ++i) {
        const mc_layout_area& ar = m->areas[i];
        if (ar.bytes == 0) {
            continue;
        }
        iv[n].begin = ar.base;
        iv[n].end   = saturate_add(ar.base, ar.bytes);
        ++n;
    }

    // 插入排序（n <= 64，简单稳定）。
    for (std::size_t i = 1; i < n; ++i) {
        const Interval key = iv[i];
        std::size_t j = i;
        while (j > 0 && iv[j - 1].begin > key.begin) {
            iv[j] = iv[j - 1];
            --j;
        }
        iv[j] = key;
    }

    std::uint64_t total = 0;
    if (n == 0) {
        return 0;
    }
    std::uint64_t cur_begin = iv[0].begin;
    std::uint64_t cur_end   = iv[0].end;
    for (std::size_t i = 1; i < n; ++i) {
        if (iv[i].begin > cur_end) {
            total += cur_end - cur_begin;
            cur_begin = iv[i].begin;
            cur_end   = iv[i].end;
        } else if (iv[i].end > cur_end) {
            cur_end = iv[i].end;
        }
    }
    total += cur_end - cur_begin;
    return total;
}

// 所有 area 的 bytes 朴素之和（与并集并列打印，便于识别父子区域重复计数）。
std::uint64_t compute_sum_bytes(const mc_layout_manifest* m) noexcept {
    std::uint64_t sum = 0;
    std::size_t count = static_cast<std::size_t>(m->area_count);
    if (count > MC_LAYOUT_MAX_AREAS) {
        count = MC_LAYOUT_MAX_AREAS;
    }
    for (std::size_t i = 0; i < count; ++i) {
        sum = saturate_add(sum, m->areas[i].bytes);
    }
    return sum;
}

// 带容量上限的追加（snprintf 语义：始终累计**完整**长度，只按空间截断拷贝）。
void append_text(char* out, std::uint64_t cap, std::uint64_t* used, const char* text) noexcept {
    const std::uint64_t n = static_cast<std::uint64_t>(std::strlen(text));
    if (out != nullptr && *used < cap) {
        const std::uint64_t room = (cap - 1ULL) - *used; // 预留结尾 NUL
        const std::uint64_t copy = (n < room) ? n : room;
        if (copy > 0) {
            std::memcpy(out + *used, text, static_cast<std::size_t>(copy));
        }
    }
    *used += n;
}

void append_format(char* out, std::uint64_t cap, std::uint64_t* used,
                   const char* fmt, ...) noexcept {
    char tmp[1024];
    va_list ap;
    va_start(ap, fmt);
    const int n = std::vsnprintf(tmp, sizeof(tmp), fmt, ap);
    va_end(ap);
    if (n <= 0) {
        return; // 格式化失败：不累计（避免污染长度）
    }
    std::size_t len = static_cast<std::size_t>(n);
    if (len >= sizeof(tmp)) {
        len = sizeof(tmp) - 1; // 超长行截断（warn/err 之外的区域名不可能这么长）
    }
    tmp[len] = '\0';
    append_text(out, cap, used, tmp);
}

} // namespace

extern "C" mc_layout_manifest* mc_layout(void) {
    mc_layout_manifest* cur = g_manifest.load(std::memory_order_acquire);
    if (cur != nullptr) {
        return cur;
    }

    void* raw = system_alloc(sizeof(mc_layout_manifest));
    if (raw == nullptr) {
        return nullptr;
    }
    if ((reinterpret_cast<std::uintptr_t>(raw) & 63ULL) != 0ULL) {
        system_free(raw); // VirtualAlloc/mmap 不会发生，防御性保留
        return nullptr;
    }

    auto* cand = static_cast<mc_layout_manifest*>(raw);
    std::memset(cand, 0, sizeof(*cand));
    cand->magic = MC_LAYOUT_MAGIC;
    cand->abi   = MC_LAYOUT_ABI;

    mc_layout_manifest* expected = nullptr;
    if (g_manifest.compare_exchange_strong(expected, cand, std::memory_order_acq_rel,
                                           std::memory_order_acquire)) {
        return cand;
    }
    system_free(cand); // 竞争失败：用对方发布的清单
    return expected;
}

extern "C" int mc_layout_register(uint32_t kind, uint64_t base, uint64_t bytes,
                                  uint64_t capacity) {
    mc_layout_manifest* m = mc_layout();
    if (m == nullptr) {
        return 0;
    }
    if (kind < 1u || kind > MC_LAYOUT_MAX_AREAS) {
        return 0;
    }

    std::size_t count = static_cast<std::size_t>(m->area_count);
    if (count > MC_LAYOUT_MAX_AREAS) {
        count = MC_LAYOUT_MAX_AREAS;
    }
    for (std::size_t i = 0; i < count; ++i) {
        if (m->areas[i].kind == static_cast<std::uint64_t>(kind)) {
            m->areas[i].base     = base;     // 幂等：同 kind 就地覆盖
            m->areas[i].bytes    = bytes;
            m->areas[i].capacity = capacity;
            return 1;
        }
    }
    if (count >= MC_LAYOUT_MAX_AREAS) {
        return 0; // 清单已满
    }
    m->areas[count].kind     = static_cast<std::uint64_t>(kind);
    m->areas[count].base     = base;
    m->areas[count].bytes    = bytes;
    m->areas[count].capacity = capacity;
    m->area_count = static_cast<std::uint64_t>(count + 1);
    return 1;
}

// ---------------------------------------------------------------- R3（B2）：撤销
extern "C" int mc_layout_unregister(uint32_t kind) {
    mc_layout_manifest* m = mc_layout();
    if (m == nullptr) {
        return 0;
    }
    if (kind < 1u || kind > MC_LAYOUT_MAX_AREAS) {
        return 0;
    }
    std::size_t count = static_cast<std::size_t>(m->area_count);
    if (count > MC_LAYOUT_MAX_AREAS) {
        count = MC_LAYOUT_MAX_AREAS;
    }
    for (std::size_t i = 0; i < count; ++i) {
        if (m->areas[i].kind != static_cast<std::uint64_t>(kind)) {
            continue;
        }
        // 顺序左移保持登记顺序；尾项清零（不让陈旧 base/bytes 留在数组里）。
        for (std::size_t j = i + 1; j < count; ++j) {
            m->areas[j - 1] = m->areas[j];
        }
        m->areas[count - 1] = mc_layout_area{};
        m->area_count = static_cast<std::uint64_t>(count - 1);
        return 1;
    }
    return 0;
}

extern "C" int mc_layout_publish(void) {
    mc_layout_manifest* m = mc_layout();
    if (m == nullptr) {
        return 0;
    }

    const bool valid = (m->magic == MC_LAYOUT_MAGIC && m->abi == MC_LAYOUT_ABI);
    if (!valid) {
        // 校验失败：就地自愈（清单可能被外部误写），仍按当前 areas 发布。
        m->magic = MC_LAYOUT_MAGIC;
        m->abi   = MC_LAYOUT_ABI;
    }
    if (m->area_count > MC_LAYOUT_MAX_AREAS) {
        m->area_count = MC_LAYOUT_MAX_AREAS; // 防御：外部篡改时夹紧
    }
    m->total_bytes = compute_union_bytes(m);
    return valid ? 1 : 0;
}

extern "C" const mc_layout_area* mc_layout_find(uint32_t kind) {
    const mc_layout_manifest* m = mc_layout();
    if (m == nullptr) {
        return nullptr;
    }
    std::size_t count = static_cast<std::size_t>(m->area_count);
    if (count > MC_LAYOUT_MAX_AREAS) {
        count = MC_LAYOUT_MAX_AREAS;
    }
    for (std::size_t i = 0; i < count; ++i) {
        if (m->areas[i].kind == static_cast<std::uint64_t>(kind)) {
            return &m->areas[i];
        }
    }
    return nullptr;
}

extern "C" uint64_t mc_layout_each(void) {
    const mc_layout_manifest* m = mc_layout();
    return (m == nullptr) ? 0ULL : m->area_count;
}

extern "C" uint64_t mc_layout_format(char* out, uint64_t cap) {
    const mc_layout_manifest* m = mc_layout();
    std::uint64_t used = 0;
    if (m == nullptr) {
        append_text(out, cap, &used, "MCLAYOUT unavailable (allocation failed)\n");
        if (out != nullptr && cap > 0) {
            out[(used < cap) ? used : (cap - 1)] = '\0';
        }
        return used;
    }

    append_format(out, cap, &used,
                  "MCLAYOUT magic=0x%016llX abi=%llu areas=%llu total_bytes=%llu "
                  "sum_bytes=%llu\n",
                  static_cast<unsigned long long>(m->magic),
                  static_cast<unsigned long long>(m->abi),
                  static_cast<unsigned long long>(m->area_count),
                  static_cast<unsigned long long>(m->total_bytes),
                  static_cast<unsigned long long>(compute_sum_bytes(m)));

    std::size_t count = static_cast<std::size_t>(m->area_count);
    if (count > MC_LAYOUT_MAX_AREAS) {
        count = MC_LAYOUT_MAX_AREAS;
    }
    for (std::size_t i = 0; i < count; ++i) {
        const mc_layout_area& ar = m->areas[i];
        append_format(out, cap, &used,
                      "  [%llu] kind=%llu %-13s base=0x%016llX bytes=%llu capacity=%llu\n",
                      static_cast<unsigned long long>(i),
                      static_cast<unsigned long long>(ar.kind),
                      kind_name(ar.kind),
                      static_cast<unsigned long long>(ar.base),
                      static_cast<unsigned long long>(ar.bytes),
                      static_cast<unsigned long long>(ar.capacity));
    }

    if (out != nullptr && cap > 0) {
        out[(used < cap) ? used : (cap - 1)] = '\0';
    }
    return used;
}
