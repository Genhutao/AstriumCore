// ============================================================================
//  Shadow method dispatch — see shadowdispatch.h for the contract.
//
//  The generated table (tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h) is included
//  HERE instead of being added to native/CMakeLists.txt (the CMake file is frozen and
//  src/bridge/*.cpp is GLOB_RECURSE'd, so a new bridge .cpp is picked up automatically).
//  When the header is absent (workspace where the generator was never run) the module still
//  builds: every dispatch then fails with "native dispatch table absent", which is honest.
// ============================================================================
#include "shadowdispatch.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdarg>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <exception>   // 异常护栏：std::exception 捕获（JNI 热入口）
#include <limits>
#include <utility>

#include "mcchajian/bridge/abi.h"
#include "mcchajian/bridge/impl/bridge_impl.h"
#include "mcchajian/registry/api.h"
#include "entitypool.h"
#include "shadowmem.h"
#include "store.h"
#include "worldtime.h"

// An explicit override must compile with the private header or fail; never fall back.
#if defined(MC_SHADOW_DISPATCH_TABLE_OVERRIDE)
#  include <shadow_dispatch_table.h>
#  define MC_SHADOW_HAVE_TABLE 1
#elif defined(__has_include)
#  if __has_include("../../../tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h")
#    include "../../../tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h"
#    define MC_SHADOW_HAVE_TABLE 1
#  endif
#endif
#ifndef MC_SHADOW_HAVE_TABLE
#  define MC_SHADOW_HAVE_TABLE 0
#endif

namespace mc::net {
void play_broadcast_block_update(int x, int y, int z, std::uint32_t state_id,
                                 int dimension) noexcept;
}

namespace {

// 第 132 轮：仅当 MCCHAJIAN_SHADOW_TRACE 设置时，把 shadow 未实现/失败原因打到 stderr
// （模组常自行 catch 异常并交给静默 logger；该门控用于定位下一个真实缺口，不改变语义）。
bool shadow_trace_enabled() noexcept {
    static const bool on = std::getenv("MCCHAJIAN_SHADOW_TRACE") != nullptr;
    return on;
}

// ------------------------------------------------------------------ failure reporting

thread_local char g_error[1024] = {};
// 0 = IllegalStateException (default handler failure), 1 = IllegalArgumentException.
thread_local int g_error_kind = 0;

int fail(const char* format, ...) {
    va_list args;
    va_start(args, format);
    std::vsnprintf(g_error, sizeof(g_error), format, args);
    va_end(args);
    g_error_kind = 0;
    return 0;
}

// Same as fail(), but the JNI bridge throws IllegalArgumentException (a method whose real
// server bytecode throws IllegalArgumentException/ArithmeticException keeps that Java type).
int fail_illegal_argument(const char* format, ...) {
    va_list args;
    va_start(args, format);
    std::vsnprintf(g_error, sizeof(g_error), format, args);
    va_end(args);
    g_error_kind = 1;
    return 0;
}

void throw_java(JNIEnv* env, const char* class_name, const char* message) {
    if (env == nullptr) {
        return;
    }
    jclass cls = env->FindClass(class_name);
    if (cls == nullptr) {
        env->ExceptionClear();
        return;
    }
    env->ThrowNew(cls, message);
    env->DeleteLocalRef(cls);
}

void throw_unsupported(JNIEnv* env, const char* message) {
    if (shadow_trace_enabled()) {
        std::fprintf(stderr, "[shadow-trace] %s\n", message);
        std::fflush(stderr);
    }
    throw_java(env, "java/lang/UnsupportedOperationException", message);
}

void throw_illegal_state(JNIEnv* env, const char* message) {
    throw_java(env, "java/lang/IllegalStateException", message);
}

// ------------------------------------------------------------------ generated table fallback

#if !MC_SHADOW_HAVE_TABLE
// No generated table in this workspace: an explicit empty one keeps the module linkable and
// makes every dispatch fail with "table absent" instead of guessing.
constexpr unsigned long long MC_SHADOW_TABLE_FINGERPRINT = 0ULL;
constexpr unsigned MC_SHADOW_TABLE_COUNT = 0U;

struct mc_shadow_method_entry {
    std::uint32_t id;
    std::uint32_t sig_hash;
    const char* cls;
    const char* name;
    const char* desc;
    mc_shadow_fn fn;
};

const mc_shadow_method_entry mc_shadow_dispatch_table[1] = {
    {0U, 0U, "", "", "", nullptr}};


// No generated layout either: a reference argument cannot be read and a reference return
// cannot be allocated.  Keep the module linkable and make both fail explicitly.
struct mc_shadow_layout_cell {
    const char* cls;
    const char* member;
    std::uint32_t offset;
    std::uint16_t width;
    std::uint8_t is_ref;
    std::uint8_t reserved;
};

inline const mc_shadow_layout_cell* mc_shadow_layout_find(const char* /*cls*/,
                                                          const char* /*member*/) {
    return nullptr;
}

inline std::uint32_t mc_shadow_layout_instance_bytes(const char* /*cls*/) {
    return 0u;
}

static constexpr unsigned long long MC_SHADOW_LAYOUT_FINGERPRINT = 0ULL;
static constexpr unsigned MC_SHADOW_LAYOUT_INSTANCE_COUNT = 0u;
static constexpr unsigned MC_SHADOW_LAYOUT_STATIC_COUNT = 0u;
static constexpr unsigned MC_SHADOW_LAYOUT_CLASS_COUNT = 0u;
#endif

// Number of dispatch-table entries with a curated C++ handler / a java_native (0-JNI) body.
// The generator emits these two counts as preprocessor macros in shadow_dispatch_table.h (next
// to the table itself).  The #ifndef fallback keeps the module building in a workspace where the
// generated header has not been regenerated yet (all counts read 0, never a made-up number).
#if !MC_SHADOW_HAVE_TABLE
constexpr unsigned MC_SHADOW_CPP_HANDLER_COUNT = 0u;
constexpr unsigned MC_SHADOW_JAVA_NATIVE_COUNT = 0u;
#endif
#ifndef MC_SHADOW_CPP_HANDLER_COUNT
#define MC_SHADOW_CPP_HANDLER_COUNT 0u
#endif
#ifndef MC_SHADOW_JAVA_NATIVE_COUNT
#define MC_SHADOW_JAVA_NATIVE_COUNT 0u
#endif

// ------------------------------------------------------------------ dispatch core

// Cold introspection helper (C API diagnostics): methodId -> entry, nullptr = unknown.
// mc_shadow_dispatch_find() is the generated, exported hot-path lookup (one call frame).
const mc_shadow_method_entry* find_entry(std::uint32_t method_id) {
    const int index = mc_shadow_dispatch_find(method_id);
    return index < 0 ? nullptr : &mc_shadow_dispatch_table[index];
}

std::uint32_t implemented_count() {
    std::uint32_t n = 0;
    for (unsigned i = 0; i < MC_SHADOW_TABLE_COUNT; ++i) {
        if (mc_shadow_dispatch_table[i].fn != nullptr) {
            ++n;
        }
    }
    return n;
}

std::uint32_t cpp_handler_count() {
    return MC_SHADOW_CPP_HANDLER_COUNT;
}

std::uint32_t java_native_count() {
    return MC_SHADOW_JAVA_NATIVE_COUNT;
}

// ------------------------------------------------------------------ entity bindings
//
// Small open-addressing map: key = C++ shadow-object pointer, value = entity-pool slot + 1
// (0 = tombstone).  Writes happen on the host/binding thread, reads on the Java tick thread;
// every cell is atomic, so a missed concurrent update can only look "unbound" (a loud
// failure) and never fabricate coordinates.

constexpr std::size_t kBindCapacity = 4096;
constexpr std::size_t kBindMask = kBindCapacity - 1;

struct Binding {
    std::atomic<std::uintptr_t> key{0};
    std::atomic<std::uint32_t> slot_plus_one{0};
};

Binding g_bindings[kBindCapacity];

std::size_t bind_hash(std::uintptr_t key) {
    std::uint64_t x = static_cast<std::uint64_t>(key >> 4);
    x ^= x >> 30;
    x *= 0xbf58476d1ce4e5b9ULL;
    x ^= x >> 27;
    x *= 0x94d049bb133111ebULL;
    x ^= x >> 31;
    return static_cast<std::size_t>(x) & kBindMask;
}

// Frozen contract: docs/contracts/entity-pool-v1.md / native/src/bridge/entitypool.cpp.
constexpr std::uint32_t kEntitySlotBytes = 48U;
constexpr std::size_t kEntityIdOffset = 0U;
constexpr std::size_t kEntityXOffset = 8U;
constexpr std::size_t kEntityYOffset = 16U;
constexpr std::size_t kEntityZOffset = 24U;

int bind_entity(void* shadow_obj, std::uint32_t entity_slot) {
    if (shadow_obj == nullptr) {
        return fail("shadow: bindEntity called with a null shadow-object pointer; "
                    "missing: a live gen_nms.shadow.ShadowBase instance");
    }
    const std::uint32_t capacity = mc_entity_pool_capacity();
    const void* pool = mc_entity_pool();
    if (pool == nullptr || capacity == 0U) {
        return fail("shadow: entity pool is not available; missing: entitypool.cpp in the bridge");
    }
    if (entity_slot >= capacity) {
        return fail("shadow: entity slot %u is out of range (pool capacity %u); "
                    "missing: a slot returned by mc_entity_spawn()",
                    entity_slot, capacity);
    }
    std::uint32_t id = 0U;
    std::memcpy(&id, static_cast<const unsigned char*>(pool) +
                            static_cast<std::size_t>(entity_slot) * kEntitySlotBytes +
                            kEntityIdOffset,
                sizeof(id));
    if (id == 0U) {
        return fail("shadow: entity slot %u is empty (mc_entity_spawn() not called or the entity "
                    "was despawned)",
                    entity_slot);
    }
    const std::uintptr_t key = reinterpret_cast<std::uintptr_t>(shadow_obj);
    const std::size_t start = bind_hash(key);
    for (std::size_t probe = 0; probe < kBindCapacity; ++probe) {
        Binding& cell = g_bindings[(start + probe) & kBindMask];
        const std::uintptr_t current = cell.key.load(std::memory_order_acquire);
        if (current == key) {
            cell.slot_plus_one.store(entity_slot + 1U, std::memory_order_release);
            return 1;
        }
        if (current == 0U) {
            std::uintptr_t expected = 0U;
            if (cell.key.compare_exchange_strong(expected, key, std::memory_order_acq_rel,
                                                 std::memory_order_acquire)) {
                cell.slot_plus_one.store(entity_slot + 1U, std::memory_order_release);
                return 1;
            }
            if (expected == key) {
                cell.slot_plus_one.store(entity_slot + 1U, std::memory_order_release);
                return 1;
            }
            // another thread claimed this cell with a different key: keep probing
        }
    }
    return fail("shadow: entity binding table is full (%u entries); missing: unbind released "
                "shadow objects with ShadowDispatch.unbindEntity()",
                static_cast<unsigned>(kBindCapacity));
}

int unbind_entity(void* shadow_obj) {
    if (shadow_obj == nullptr) {
        return fail("shadow: unbindEntity called with a null shadow-object pointer");
    }
    const std::uintptr_t key = reinterpret_cast<std::uintptr_t>(shadow_obj);
    const std::size_t start = bind_hash(key);
    for (std::size_t probe = 0; probe < kBindCapacity; ++probe) {
        Binding& cell = g_bindings[(start + probe) & kBindMask];
        const std::uintptr_t current = cell.key.load(std::memory_order_acquire);
        if (current == key) {
            cell.slot_plus_one.store(0U, std::memory_order_release);
            return 1;
        }
        if (current == 0U) {
            break;
        }
    }
    return fail("shadow: unbindEntity: shadow object 0x%llx has no entity binding",
                static_cast<unsigned long long>(key));
}

bool entity_slot_of(void* shadow_obj, std::uint32_t* slot_out) {
    if (shadow_obj == nullptr) {
        return false;
    }
    const std::uintptr_t key = reinterpret_cast<std::uintptr_t>(shadow_obj);
    const std::size_t start = bind_hash(key);
    for (std::size_t probe = 0; probe < kBindCapacity; ++probe) {
        const Binding& cell = g_bindings[(start + probe) & kBindMask];
        const std::uintptr_t current = cell.key.load(std::memory_order_acquire);
        if (current == key) {
            const std::uint32_t value = cell.slot_plus_one.load(std::memory_order_acquire);
            if (value == 0U) {
                return false;
            }
            *slot_out = value - 1U;
            return true;
        }
        if (current == 0U) {
            return false;
        }
    }
    return false;
}

// Reads the bound entity-pool slot's (x, y, z) into out[0..2].  Every failure names the missing
// wiring; the coordinates are never invented.
int read_entity_position(mc_shadow_call* call, double out[3]) {
    if (call->self == nullptr) {
        return fail("shadow: Entity coordinate dispatch got a null receiver; "
                    "missing: an instance shadow object (static call?)");
    }
    std::uint32_t slot = 0U;
    if (!entity_slot_of(call->self, &slot)) {
        return fail("shadow: Entity shadow object 0x%llx is not bound to an entity-pool slot; "
                    "missing: ShadowDispatch.bindEntity(e.shadowPtr(), slot) after spawn",
                    static_cast<unsigned long long>(
                        reinterpret_cast<std::uintptr_t>(call->self)));
    }
    const std::uint32_t capacity = mc_entity_pool_capacity();
    const void* pool = mc_entity_pool();
    if (pool == nullptr || slot >= capacity) {
        return fail("shadow: entity slot %u is no longer valid (pool capacity %u); "
                    "missing: a live entity bound to this shadow object",
                    slot, capacity);
    }
    const unsigned char* base =
        static_cast<const unsigned char*>(pool) + static_cast<std::size_t>(slot) * kEntitySlotBytes;
    std::uint32_t id = 0U;
    std::memcpy(&id, base + kEntityIdOffset, sizeof(id));
    if (id == 0U) {
        return fail("shadow: entity slot %u is empty (stale binding -- the entity was despawned); "
                    "missing: re-bind the shadow object to a live entity slot",
                    slot);
    }
    std::memcpy(&out[0], base + kEntityXOffset, sizeof(double));
    std::memcpy(&out[1], base + kEntityYOffset, sizeof(double));
    std::memcpy(&out[2], base + kEntityZOffset, sizeof(double));
    return 1;
}

int read_entity_component(mc_shadow_call* call, int component) {
    double position[3] = {0.0, 0.0, 0.0};
    if (read_entity_position(call, position) == 0) {
        return 0;
    }
    call->r.f64 = position[component];
    return 1;
}

// ------------------------------------------------------------------ shadow layout / reference ABI
//
// A reference argument is a shadow object of the generated tree: the Java call site passes its
// C++ pointer (ShadowDispatch.refArg), so the curated handler can read the argument's slots from
// shadow memory using the generated class#member layout.  A reference return is allocated here
// (mc_shadow_obj_alloc(instance_bytes)) and filled slot by slot; the Java call site wraps the
// pointer in the declared shadow class, which then owns the block.

const mc_shadow_layout_cell* layout_cell(const char* cls, const char* member) {
    const mc_shadow_layout_cell* cell = mc_shadow_layout_find(cls, member);
    if (cell == nullptr) {
        fail("shadow: the generated shadow layout has no slot %s#%s -- missing: regenerate the "
             "C++ dispatch table/layout (tools/codegen/gen-nms/test/dispatch/run-dispatch-e2e.sh) "
             "and rebuild the bridge",
             cls, member);
    }
    return cell;
}

// Reads a 32-bit value slot of `base` (a shadow object of class `cls`).
int read_i32_slot(const void* base, const char* cls, const char* member, std::int32_t* out) {
    if (base == nullptr) {
        return fail("shadow: cannot read %s#%s of a null shadow object; missing: a live shadow "
                    "object argument",
                    cls, member);
    }
    const mc_shadow_layout_cell* cell = layout_cell(cls, member);
    if (cell == nullptr) {
        return 0;
    }
    if (cell->is_ref != 0U) {
        return fail("shadow: slot %s#%s is a reference slot (is_ref=1) and cannot be read as a "
                    "32-bit value; missing: a Java-side reference handle, not a raw pointer",
                    cls, member);
    }
    std::int32_t value = 0;
    std::memcpy(&value, static_cast<const unsigned char*>(base) + cell->offset, sizeof(value));
    *out = value;
    return 1;
}

// Writes a 32-bit value slot of `base` (a shadow object of class `cls`).
int write_i32_slot(void* base, const char* cls, const char* member, std::int32_t value) {
    if (base == nullptr) {
        return fail("shadow: cannot write %s#%s of a null shadow object; missing: a live shadow "
                    "object",
                    cls, member);
    }
    const mc_shadow_layout_cell* cell = layout_cell(cls, member);
    if (cell == nullptr) {
        return 0;
    }
    if (cell->is_ref != 0U) {
        return fail("shadow: slot %s#%s is a reference slot (is_ref=1) and cannot be written as a "
                    "raw 32-bit value; missing: write the handle through the Java side",
                    cls, member);
    }
    std::memcpy(static_cast<unsigned char*>(base) + cell->offset, &value, sizeof(value));
    return 1;
}

// Allocates a returned shadow object with the class's exact instance size; 0 on failure.
void* alloc_shadow_object(const char* cls) {
    const std::uint32_t bytes = mc_shadow_layout_instance_bytes(cls);
    if (bytes == 0U) {
        fail("shadow: the generated shadow layout does not know class %s -- missing: include the "
             "class in the shadow tree generation and rebuild the bridge",
             cls);
        return nullptr;
    }
    void* object = mc_shadow_obj_alloc(static_cast<std::size_t>(bytes));
    if (object == nullptr) {
        fail("shadow: allocating a %u-byte shadow object of %s failed (out of memory)",
             bytes, cls);
        return nullptr;
    }
    return object;
}

// Validates a reference argument: non-null and a live shadow object of this bridge's pool.
int require_shadow_arg(std::uint64_t arg, const char* method, const char* expected_cls,
                       void** out) {
    if (arg == 0U) {
        return fail("shadow: %s got a null reference argument -- missing: a live shadow object "
                    "(expected %s; ShadowDispatch.refArg refuses null on the Java side too)",
                    method, expected_cls);
    }
    void* object = reinterpret_cast<void*>(static_cast<std::uintptr_t>(arg));
    if (mc_shadow_obj_owned(object) == 0) {
        return fail("shadow: %s got reference argument 0x%llx which is not a live C++ shadow "
                    "object -- missing: a shadow object of the generated tree (expected %s); "
                    "freed/foreign/String/array pointers are refused, never dereferenced",
                    method, static_cast<unsigned long long>(static_cast<std::uintptr_t>(arg)),
                    expected_cls);
    }
    *out = object;
    return 1;
}

// Mth.floor(double) from the real server (truncate towards zero, then adjust down).
int mc_floor(double value) {
    const int truncated = static_cast<int>(value);
    return value < static_cast<double>(truncated) ? truncated - 1 : truncated;
}

// ------------------------------------------------------------------ JNI plumbing

template <typename Fn>
void* to_jni_fn(Fn fn) noexcept {
    static_assert(sizeof(Fn) == sizeof(void*), "function pointer must fit in void*");
    void* raw = nullptr;
    std::memcpy(&raw, &fn, sizeof(raw));
    return raw;
}

// ------------------------------------------------------------------ hot dispatch preparation
//
// The bridge is compiled /Od in Debug, so every call frame on the dispatch path is real cost.
// This one function does the whole validation and fills the call; each failure is delegated to
// a cold reporter below that formats exactly the diagnostic the previous implementation used.
//   * sigHash equality stays the security boundary: a Java tree and a C++ table generated from
//     different mappings fail loudly instead of returning a wrong value;
//   * the return-kind check uses the generated per-entry return character (one byte load)
//     instead of rescanning the descriptor string with strrchr() on every dispatch.

__declspec(noinline) void report_unknown_method(JNIEnv* env, std::uint32_t method_id) {
    char message[1024];
    std::snprintf(message, sizeof(message),
                  "shadow: unknown methodId=0x%08X -- missing: the Java shadow tree and the "
                  "C++ dispatch table must be generated from the same mapping and options "
                  "(native table has %u entries, fingerprint=0x%016llX)",
                  static_cast<unsigned>(method_id), static_cast<unsigned>(MC_SHADOW_TABLE_COUNT),
                  static_cast<unsigned long long>(MC_SHADOW_TABLE_FINGERPRINT));
    throw_unsupported(env, message);
}

__declspec(noinline) void report_signature_mismatch(JNIEnv* env, std::uint32_t method_id,
                                                    std::uint32_t sig_hash,
                                                    const mc_shadow_method_entry* entry) {
    char message[1024];
    std::snprintf(message, sizeof(message),
                  "shadow: signature mismatch for methodId=0x%08X %s#%s%s -- missing: "
                  "regenerate the Java shadow tree and the C++ dispatch table together "
                  "(caller sigHash=0x%08X, table sigHash=0x%08X)",
                  static_cast<unsigned>(method_id), entry->cls, entry->name, entry->desc,
                  static_cast<unsigned>(sig_hash),
                  static_cast<unsigned>(entry->sig_hash));
    throw_unsupported(env, message);
}

__declspec(noinline) void report_return_type_mismatch(JNIEnv* env, std::uint32_t method_id,
                                                      char expected_return,
                                                      const mc_shadow_method_entry* entry,
                                                      char table_return) {
    char message[1024];
    std::snprintf(message, sizeof(message),
                  "shadow: return type mismatch for methodId=0x%08X %s#%s%s: the table says "
                  "'%c' but the Java call site asked for '%c' -- missing: regenerate the Java "
                  "call site (a returned value is never truncated)",
                  static_cast<unsigned>(method_id), entry->cls, entry->name, entry->desc,
                  table_return, expected_return);
    throw_unsupported(env, message);
}

__declspec(noinline) void report_unimplemented(JNIEnv* env, std::uint32_t method_id,
                                               const mc_shadow_method_entry* entry) {
    char message[1024];
    std::snprintf(message, sizeof(message),
                  "shadow: %s#%s%s [methodId=0x%08X] is not implemented in C++ -- missing: no "
                  "curated handler for this method (dispatch ABI v3 implements %u of %u "
                  "entries; see tools/codegen/gen-nms/dispatch/curated-methods.txt)",
                  entry->cls, entry->name, entry->desc, static_cast<unsigned>(method_id),
                  static_cast<unsigned>(implemented_count()),
                  static_cast<unsigned>(MC_SHADOW_TABLE_COUNT));
    throw_unsupported(env, message);
}

__declspec(noinline) void throw_handler_failure(JNIEnv* env) {
    const char* message =
        g_error[0] == '\0' ? "shadow: handler failed without a reason" : g_error;
    if (g_error_kind == 1) {
        throw_java(env, "java/lang/IllegalArgumentException", message);
    } else {
        throw_illegal_state(env, message);
    }
}

// ---------------------------------------------------------------------------
//  JNI 异常护栏（审计 §5.2 / 判据 3）
//
//  铁律：任何 C++ 异常都不得越过 JNI 边界（UB）。ShadowDispatch 的 22 个 JNI 热入口
//  原先 catch 计数 = 0 —— curated handler / 日志格式化抛出的异常会穿过 JNI。
//  这里统一护栏：捕获 → 明确记录（入口名 + what + 累计次数）→ ThrowNew
//  java/lang/IllegalStateException（Java 侧明确失败）；ThrowNew 失败时返回 fallback
//  但日志已记录。性能：零成本异常模型，正常路径不产生任何指令。
// ---------------------------------------------------------------------------
std::atomic<unsigned long long> g_shadow_jni_cpp_exceptions{0};

void shadow_jni_report_cpp_exception(JNIEnv* env, const char* entry,
                                     const char* what) noexcept {
    const unsigned long long n =
        g_shadow_jni_cpp_exceptions.fetch_add(1, std::memory_order_relaxed) + 1;
    std::fprintf(stderr,
                 "[shadow] JNI exception guard: entry=%s what=%s count=%llu\n",
                 (entry != nullptr) ? entry : "(unknown)",
                 (what != nullptr) ? what : "(null)", n);
    if (env == nullptr) {
        return;
    }
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls == nullptr) {
        return;
    }
    char message[512];
    std::snprintf(message, sizeof(message),
                  "shadow native %s 捕获 C++ 异常（已记录日志，不让异常越过 JNI 边界）：%s",
                  (entry != nullptr) ? entry : "(unknown)",
                  (what != nullptr) ? what : "(null)");
    env->ThrowNew(cls, message);
    env->DeleteLocalRef(cls);
}

#define MC_SHADOW_JNI_GUARD_BEGIN try {
#define MC_SHADOW_JNI_GUARD_END(env, entry, fallback)                               \
    } catch (const std::exception& e) {                                             \
        shadow_jni_report_cpp_exception((env), (entry), e.what());                  \
        return (fallback);                                                          \
    } catch (...) {                                                                 \
        shadow_jni_report_cpp_exception((env), (entry),                           \
                                        "non-standard C++ exception");              \
        return (fallback);                                                          \
    }
#define MC_SHADOW_JNI_GUARD_END_VOID(env, entry)                                    \
    } catch (const std::exception& e) {                                             \
        shadow_jni_report_cpp_exception((env), (entry), e.what());                  \
    } catch (...) {                                                                 \
        shadow_jni_report_cpp_exception((env), (entry),                           \
                                        "non-standard C++ exception");              \
    }

// Validates (methodId, sigHash, return kind) and returns the curated handler whose function
// pointer is in the table.  nullptr = an exception was already thrown.  Shared by the legacy
// 2-slot entry points and the ABI v3 generic arity entry (0..6 params / bridged enum receiver).
mc_shadow_fn validate_entry(JNIEnv* env, jint method_id, jint sig_hash, char expected_return) {
    const int index = mc_shadow_dispatch_find(static_cast<std::uint32_t>(method_id));
    if (index < 0) {
        report_unknown_method(env, static_cast<std::uint32_t>(method_id));
        return nullptr;
    }
    const mc_shadow_method_entry* entry = &mc_shadow_dispatch_table[index];
    if (entry->sig_hash != static_cast<std::uint32_t>(sig_hash)) {
        report_signature_mismatch(env, static_cast<std::uint32_t>(method_id),
                                  static_cast<std::uint32_t>(sig_hash), entry);
        return nullptr;
    }
    const char table_return = mc_shadow_table_ret[index];
    if (table_return != expected_return) {
        report_return_type_mismatch(env, static_cast<std::uint32_t>(method_id), expected_return,
                                    entry, table_return);
        return nullptr;
    }
    const mc_shadow_fn fn = entry->fn;
    if (fn == nullptr) {
        report_unimplemented(env, static_cast<std::uint32_t>(method_id), entry);
        return nullptr;
    }
    return fn;
}

// Legacy (ABI v2) preparation: two argument slots, shadow-object receiver.
mc_shadow_fn prepare_call(JNIEnv* env, jint method_id, jint sig_hash, char expected_return,
                          jlong self_ptr, jlong a0, jlong a1, mc_shadow_call* call) {
    const mc_shadow_fn fn = validate_entry(env, method_id, sig_hash, expected_return);
    if (fn == nullptr) {
        return nullptr;
    }
    call->self = reinterpret_cast<void*>(static_cast<std::uintptr_t>(self_ptr));
    call->a0 = static_cast<std::uint64_t>(a0);
    call->a1 = static_cast<std::uint64_t>(a1);
    call->r.i64 = 0;
    return fn;
}

// ABI v3 preparation: eight argument slots (arity 3..8 use a2..a7) and an optional
// bridged-enum receiver (self == nullptr, self_ordinal >= 0).  The legacy nCall/nCallE entries
// pass a zero-padded 8-slot array, so their behaviour is byte-for-byte unchanged; the appended
// nCall8/nCallE8 entries fill a6/a7.  Validation is byte-for-byte the legacy path.
mc_shadow_fn prepare_call_ex(JNIEnv* env, jint method_id, jint sig_hash, char expected_return,
                             jlong self_ptr, std::uint32_t self_ordinal, const jlong* args,
                             mc_shadow_call* call) {
    const mc_shadow_fn fn = validate_entry(env, method_id, sig_hash, expected_return);
    if (fn == nullptr) {
        return nullptr;
    }
    call->self = reinterpret_cast<void*>(static_cast<std::uintptr_t>(self_ptr));
    call->self_ordinal = self_ordinal;
    call->a0 = static_cast<std::uint64_t>(args[0]);
    call->a1 = static_cast<std::uint64_t>(args[1]);
    call->a2 = static_cast<std::uint64_t>(args[2]);
    call->a3 = static_cast<std::uint64_t>(args[3]);
    call->a4 = static_cast<std::uint64_t>(args[4]);
    call->a5 = static_cast<std::uint64_t>(args[5]);
    call->a6 = static_cast<std::uint64_t>(args[6]);
    call->a7 = static_cast<std::uint64_t>(args[7]);
    call->r.i64 = 0;
    return fn;
}

// Every JNI value entry follows the same shape: one prepare_call(), one handler call, one
// extraction.  A handler that returns 0 throws IllegalStateException naming the missing wiring
// (never a fabricated value).  nRef returns the shadow-object pointer in r.i64 ('L' descriptor).
#define MC_SHADOW_DISPATCH_VALUE(expected_return, convert_expr, failure_value)          \
    mc_shadow_call call{};                                                              \
    const mc_shadow_fn fn =                                                             \
        prepare_call(env, method_id, sig_hash, expected_return, self_ptr, a0, a1, &call); \
    if (fn == nullptr) {                                                                \
        return failure_value;                                                           \
    }                                                                                   \
    if (fn(&call) == 0) {                                                               \
        throw_handler_failure(env);                                                     \
        return failure_value;                                                           \
    }                                                                                   \
    return convert_expr;

}  // namespace

// Host-bound world clock for Level.getDayTime() (host/test binds it; nullptr = explicit failure).
static std::atomic<mc_worldtime*> g_shadow_worldtime{nullptr};

// ------------------------------------------------------------------ curated handlers
//
// Only methods whose data really lives in C++ are implemented here.  Every other table entry
// keeps fn == nullptr and fails explicitly, so no method ever invents a return value.

#if MC_SHADOW_HAVE_TABLE

int mc_shadow_h_level_get_game_time(mc_shadow_call* call) {
    call->r.i64 = 0;
    mc_bridge* bridge = mc_bridge_current();
    if (bridge == nullptr || bridge->header == nullptr) {
        return fail("shadow: Level.getGameTime() has no host tick source; missing: the host must "
                    "create the bridge (mc_bridge_create) and call mc_bridge_set_current + "
                    "mc_bridge_begin_tick before plugin code runs");
    }
    call->r.i64 = static_cast<std::int64_t>(
        mcchajian::bridge::detail::load_relaxed(bridge->header->tick_index));
    return 1;
}

int mc_shadow_h_entity_get_x(mc_shadow_call* call) {
    return read_entity_component(call, 0);
}

int mc_shadow_h_entity_get_y(mc_shadow_call* call) {
    return read_entity_component(call, 1);
}

int mc_shadow_h_entity_get_z(mc_shadow_call* call) {
    return read_entity_component(call, 2);
}

// ---- reference ABI (argument = shadow object pointer, return = freshly allocated shadow object) --

// Vec3i.setX/setY/setZ(I)LVec3i;  Real bytecode: putfield x; aload_0; areturn -- i.e. write the
// receiver's int slot and return the receiver.  a0 carries the int; the return is the ref ABI.
int vec3i_set_component(mc_shadow_call* call, const char* member) {
    if (call->self == nullptr) {
        return fail("shadow: Vec3i.%s(int) got a null receiver; missing: an instance shadow object",
                    member);
    }
    if (mc_shadow_obj_owned(call->self) == 0) {
        return fail("shadow: Vec3i.%s(int) receiver 0x%llx is not a live C++ shadow object; "
                    "missing: a shadow object of the generated tree",
                    member,
                    static_cast<unsigned long long>(
                        reinterpret_cast<std::uintptr_t>(call->self)));
    }
    const std::int32_t value = static_cast<std::int32_t>(call->a0);
    if (write_i32_slot(call->self, "net/minecraft/core/Vec3i", member, value) == 0) {
        return 0;
    }
    call->r.i64 = static_cast<std::int64_t>(
        reinterpret_cast<std::uintptr_t>(call->self));  // the receiver is the result
    return 1;
}

int mc_shadow_h_vec3i_set_x(mc_shadow_call* call) {
    return vec3i_set_component(call, "x");
}

int mc_shadow_h_vec3i_set_y(mc_shadow_call* call) {
    return vec3i_set_component(call, "y");
}

int mc_shadow_h_vec3i_set_z(mc_shadow_call* call) {
    return vec3i_set_component(call, "z");
}

// BlockPos.offset(LVec3i;)LBlockPos;  Result = new BlockPos(x+dx, y+dy, z+dz).  Both operands are
// shadow objects whose data lives in C++ shadow memory (the receiver's prefix is Vec3i storage),
// so this is the real computation, not a fabricated value.
int mc_shadow_h_blockpos_offset(mc_shadow_call* call) {
    static const char* const kMethod =
        "net/minecraft/core/BlockPos#offset:(Lnet/minecraft/core/Vec3i;)Lnet/minecraft/core/BlockPos;";
    void* delta = nullptr;
    if (require_shadow_arg(call->a0, kMethod, "net/minecraft/core/Vec3i", &delta) == 0) {
        return 0;
    }
    std::int32_t self_x = 0, self_y = 0, self_z = 0;
    std::int32_t dx = 0, dy = 0, dz = 0;
    if (read_i32_slot(call->self, "net/minecraft/core/Vec3i", "x", &self_x) == 0
        || read_i32_slot(call->self, "net/minecraft/core/Vec3i", "y", &self_y) == 0
        || read_i32_slot(call->self, "net/minecraft/core/Vec3i", "z", &self_z) == 0
        || read_i32_slot(delta, "net/minecraft/core/Vec3i", "x", &dx) == 0
        || read_i32_slot(delta, "net/minecraft/core/Vec3i", "y", &dy) == 0
        || read_i32_slot(delta, "net/minecraft/core/Vec3i", "z", &dz) == 0) {
        return 0;
    }
    void* result = alloc_shadow_object("net/minecraft/core/BlockPos");
    if (result == nullptr) {
        return 0;
    }
    if (write_i32_slot(result, "net/minecraft/core/Vec3i", "x", self_x + dx) == 0
        || write_i32_slot(result, "net/minecraft/core/Vec3i", "y", self_y + dy) == 0
        || write_i32_slot(result, "net/minecraft/core/Vec3i", "z", self_z + dz) == 0) {
        mc_shadow_obj_free(result);
        return 0;
    }
    call->r.i64 = static_cast<std::int64_t>(reinterpret_cast<std::uintptr_t>(result));
    return 1;
}

// Entity.blockPosition()LBlockPos;  The entity pool stores the position only; Entity.setPosRaw
// derives the cached blockPosition as BlockPos(Mth.floor(x), Mth.floor(y), Mth.floor(z)), so this
// handler computes exactly that function of the authoritative pool coordinates.
int mc_shadow_h_entity_block_position(mc_shadow_call* call) {
    double position[3] = {0.0, 0.0, 0.0};
    if (read_entity_position(call, position) == 0) {
        return 0;
    }
    void* result = alloc_shadow_object("net/minecraft/core/BlockPos");
    if (result == nullptr) {
        return 0;
    }
    if (write_i32_slot(result, "net/minecraft/core/Vec3i", "x", mc_floor(position[0])) == 0
        || write_i32_slot(result, "net/minecraft/core/Vec3i", "y", mc_floor(position[1])) == 0
        || write_i32_slot(result, "net/minecraft/core/Vec3i", "z", mc_floor(position[2])) == 0) {
        mc_shadow_obj_free(result);
        return 0;
    }
    call->r.i64 = static_cast<std::int64_t>(reinterpret_cast<std::uintptr_t>(result));
    return 1;
}

// ============================================================================
//  shadow-expand curated handlers (append-only; extends the 9-method subset with
//  the dispatch-table methods whose data really lives in C++).
//
//  Data sources (nothing is invented):
//    * Vec3i / BlockPos / BlockPos$MutableBlockPos integer components -> C++ shadow
//      memory slots (the very bytes the generated Java tree reads with Unsafe);
//    * Vec3 double components -> C++ shadow memory slots;
//    * Entity identity / position / distances -> the C++ entity pool (bindEntity);
//    * Mth.* -> exact JLS arithmetic on the arguments (no external data involved);
//    * Level.getDayTime -> the host-bound mc_worldtime state machine;
//    * LevelAccessor.hasChunk -> the C++ chunk store (mc_store_has_chunk).
//
//  Every replica below follows the real 1.21.11 bytecode of the method (checked with
//  javap -c on _testserver/versions/1.21.11/paper-1.21.11.jar): wrap-around is Java
//  two's-complement wrap, narrowing is JLS 5.1.3, and a branch that would need a
//  Java-side static singleton (Vec3.ZERO / BlockPos.ZERO / Vec3i.ZERO, whose
//  references live in the Java handle table and cannot be materialised from C++) fails
//  explicitly instead of returning a fresh object with different identity semantics.
// ============================================================================
namespace {

const char* const kVec3iCls = "net/minecraft/core/Vec3i";
const char* const kBlockPosCls = "net/minecraft/core/BlockPos";
const char* const kMutableBlockPosCls = "net/minecraft/core/BlockPos$MutableBlockPos";
const char* const kVec3Cls = "net/minecraft/world/phys/Vec3";
const char* const kEntityCls = "net/minecraft/world/entity/Entity";

// ---- Java two's-complement wrap-around (javac emits plain iadd/isub/imul) ----
std::int32_t wrap_add_i32(std::int32_t a, std::int32_t b) {
    return static_cast<std::int32_t>(static_cast<std::uint32_t>(a)
                                     + static_cast<std::uint32_t>(b));
}

std::int32_t wrap_sub_i32(std::int32_t a, std::int32_t b) {
    return static_cast<std::int32_t>(static_cast<std::uint32_t>(a)
                                     - static_cast<std::uint32_t>(b));
}

std::int32_t wrap_mul_i32(std::int32_t a, std::int32_t b) {
    return static_cast<std::int32_t>(static_cast<std::uint32_t>(a)
                                     * static_cast<std::uint32_t>(b));
}

std::int64_t wrap_sub_i64(std::int64_t a, std::int64_t b) {
    return static_cast<std::int64_t>(static_cast<std::uint64_t>(a)
                                     - static_cast<std::uint64_t>(b));
}

// Math.abs(int) from the JDK: Integer.MIN_VALUE stays Integer.MIN_VALUE.
std::int32_t java_abs_i32(std::int32_t value) {
    return value < 0 ? wrap_sub_i32(0, value) : value;
}

// ---- JLS 5.1.3 narrowing: NaN -> 0, out of range saturates, otherwise truncate ----
std::int32_t java_d2i(double value) {
    if (value != value) {
        return 0;
    }
    if (value >= 2147483647.0) {
        return 2147483647;
    }
    if (value <= -2147483648.0) {
        return (-2147483647 - 1);
    }
    return static_cast<std::int32_t>(value);
}

std::int32_t java_f2i(float value) {
    if (value != value) {
        return 0;
    }
    if (value >= 2147483648.0f) {
        return 2147483647;
    }
    if (value <= -2147483648.0f) {
        return (-2147483647 - 1);
    }
    return static_cast<std::int32_t>(value);
}

std::int64_t java_d2l(double value) {
    if (value != value) {
        return 0;
    }
    if (value >= 9223372036854775808.0) {
        return (std::numeric_limits<std::int64_t>::max)();
    }
    if (value <= -9223372036854775808.0) {
        return (std::numeric_limits<std::int64_t>::min)();
    }
    return static_cast<std::int64_t>(value);
}

// Mth.lfloor(double): (long)d, then d < (double)l ? l - 1 : l.
std::int64_t java_lfloor(double value) {
    const std::int64_t truncated = java_d2l(value);
    return value < static_cast<double>(truncated) ? wrap_sub_i64(truncated, 1) : truncated;
}

// ---- shadow-memory slot helpers -------------------------------------------------

int read_f64_slot(const void* base, const char* cls, const char* member, double* out) {
    if (base == nullptr) {
        return fail("shadow: cannot read %s#%s of a null shadow object; missing: a live shadow "
                    "object argument",
                    cls, member);
    }
    const mc_shadow_layout_cell* cell = layout_cell(cls, member);
    if (cell == nullptr) {
        return 0;
    }
    if (cell->is_ref != 0U) {
        return fail("shadow: slot %s#%s is a reference slot (is_ref=1) and cannot be read as a "
                    "64-bit value; missing: a Java-side reference handle, not a raw pointer",
                    cls, member);
    }
    if (cell->width != 8U) {
        return fail("shadow: slot %s#%s has width %u, expected 8 (double); missing: regenerate "
                    "the layout from the same mapping",
                    cls, member, static_cast<unsigned>(cell->width));
    }
    std::memcpy(out, static_cast<const unsigned char*>(base) + cell->offset, sizeof(*out));
    return 1;
}

int write_f64_slot(void* base, const char* cls, const char* member, double value) {
    if (base == nullptr) {
        return fail("shadow: cannot write %s#%s of a null shadow object; missing: a live shadow "
                    "object",
                    cls, member);
    }
    const mc_shadow_layout_cell* cell = layout_cell(cls, member);
    if (cell == nullptr) {
        return 0;
    }
    if (cell->is_ref != 0U) {
        return fail("shadow: slot %s#%s is a reference slot (is_ref=1) and cannot be written as a "
                    "64-bit value; missing: write the handle through the Java side",
                    cls, member);
    }
    if (cell->width != 8U) {
        return fail("shadow: slot %s#%s has width %u, expected 8 (double); missing: regenerate "
                    "the layout from the same mapping",
                    cls, member, static_cast<unsigned>(cell->width));
    }
    std::memcpy(static_cast<unsigned char*>(base) + cell->offset, &value, sizeof(value));
    return 1;
}

int read_int3(const void* object, std::int32_t out[3]) {
    return read_i32_slot(object, kVec3iCls, "x", &out[0]) != 0
        && read_i32_slot(object, kVec3iCls, "y", &out[1]) != 0
        && read_i32_slot(object, kVec3iCls, "z", &out[2]) != 0;
}

int write_int3(void* object, const std::int32_t in[3]) {
    return write_i32_slot(object, kVec3iCls, "x", in[0]) != 0
        && write_i32_slot(object, kVec3iCls, "y", in[1]) != 0
        && write_i32_slot(object, kVec3iCls, "z", in[2]) != 0;
}

// Allocates a shadow object of `cls` and writes the Vec3i-prefix int components.
void* alloc_int3(const char* cls, const std::int32_t in[3]) {
    void* object = alloc_shadow_object(cls);
    if (object == nullptr) {
        return nullptr;
    }
    if (write_int3(object, in) == 0) {
        mc_shadow_obj_free(object);
        return nullptr;
    }
    return object;
}

int read_double3(const void* object, double out[3]) {
    return read_f64_slot(object, kVec3Cls, "x", &out[0]) != 0
        && read_f64_slot(object, kVec3Cls, "y", &out[1]) != 0
        && read_f64_slot(object, kVec3Cls, "z", &out[2]) != 0;
}

int write_double3(void* object, const double in[3]) {
    return write_f64_slot(object, kVec3Cls, "x", in[0]) != 0
        && write_f64_slot(object, kVec3Cls, "y", in[1]) != 0
        && write_f64_slot(object, kVec3Cls, "z", in[2]) != 0;
}

void* alloc_shadow_vec3(double x, double y, double z) {
    void* object = alloc_shadow_object(kVec3Cls);
    if (object == nullptr) {
        return nullptr;
    }
    const double components[3] = {x, y, z};
    if (write_double3(object, components) == 0) {
        mc_shadow_obj_free(object);
        return nullptr;
    }
    return object;
}

// ---- receiver / argument validation ---------------------------------------------

int require_live_receiver(mc_shadow_call* call, const char* method) {
    if (call->self == nullptr) {
        return fail("shadow: %s got a null receiver; missing: an instance shadow object of the "
                    "generated tree",
                    method);
    }
    if (mc_shadow_obj_owned(call->self) == 0) {
        return fail("shadow: %s receiver 0x%llx is not a live C++ shadow object; missing: a shadow "
                    "object of the generated tree",
                    method,
                    static_cast<unsigned long long>(
                        reinterpret_cast<std::uintptr_t>(call->self)));
    }
    return 1;
}

int read_int3_receiver(mc_shadow_call* call, const char* method, std::int32_t out[3]) {
    if (require_live_receiver(call, method) == 0) {
        return 0;
    }
    return read_int3(call->self, out);
}

int read_double3_receiver(mc_shadow_call* call, const char* method, double out[3]) {
    if (require_live_receiver(call, method) == 0) {
        return 0;
    }
    return read_double3(call->self, out);
}

int self_as_result(mc_shadow_call* call) {
    call->r.i64 = static_cast<std::int64_t>(reinterpret_cast<std::uintptr_t>(call->self));
    return 1;
}

int return_object(mc_shadow_call* call, void* object) {
    if (object == nullptr) {
        mc_shadow_obj_free(object);
        return 0;
    }
    call->r.i64 = static_cast<std::int64_t>(reinterpret_cast<std::uintptr_t>(object));
    return 1;
}

// ---- entity pool access ---------------------------------------------------------

int entity_ref_position(void* shadow_obj, const char* method, double out[3]) {
    if (shadow_obj == nullptr) {
        return fail("shadow: %s got a null entity reference; missing: a live Entity shadow object",
                    method);
    }
    if (mc_shadow_obj_owned(shadow_obj) == 0) {
        return fail("shadow: %s entity reference 0x%llx is not a live C++ shadow object; missing: "
                    "a shadow object of the generated tree",
                    method,
                    static_cast<unsigned long long>(
                        reinterpret_cast<std::uintptr_t>(shadow_obj)));
    }
    std::uint32_t slot = 0U;
    if (!entity_slot_of(shadow_obj, &slot)) {
        return fail("shadow: %s entity shadow object is not bound to an entity-pool slot; missing: "
                    "ShadowDispatch.bindEntity(e.shadowPtr(), slot) after spawn",
                    method);
    }
    const std::uint32_t capacity = mc_entity_pool_capacity();
    const void* pool = mc_entity_pool();
    if (pool == nullptr || slot >= capacity) {
        return fail("shadow: %s entity slot %u is no longer valid (pool capacity %u); missing: a "
                    "live entity bound to this shadow object",
                    method, slot, capacity);
    }
    const unsigned char* base =
        static_cast<const unsigned char*>(pool) + static_cast<std::size_t>(slot) * kEntitySlotBytes;
    std::uint32_t id = 0U;
    std::memcpy(&id, base + kEntityIdOffset, sizeof(id));
    if (id == 0U) {
        return fail("shadow: %s entity slot %u is empty (stale binding -- the entity was "
                    "despawned); missing: re-bind the shadow object to a live entity slot",
                    method, slot);
    }
    std::memcpy(&out[0], base + kEntityXOffset, sizeof(double));
    std::memcpy(&out[1], base + kEntityYOffset, sizeof(double));
    std::memcpy(&out[2], base + kEntityZOffset, sizeof(double));
    return 1;
}

// ---- Vec3i arithmetic implementations -------------------------------------------

// this + (dx, dy, dz); all-zero delta returns the receiver (Vec3i.offset(III) shortcut).
int vec3i_shift_impl(mc_shadow_call* call, const char* method, std::int32_t dx,
                     std::int32_t dy, std::int32_t dz) {
    std::int32_t base[3];
    if (read_int3_receiver(call, method, base) == 0) {
        return 0;
    }
    const std::int32_t shifted[3] = {wrap_add_i32(base[0], dx), wrap_add_i32(base[1], dy),
                                     wrap_add_i32(base[2], dz)};
    if (shifted[0] == base[0] && shifted[1] == base[1] && shifted[2] == base[2]) {
        return self_as_result(call);
    }
    return return_object(call, alloc_int3(kVec3iCls, shifted));
}

int vec3i_shift_n_impl(mc_shadow_call* call, const char* method, std::int32_t dx,
                       std::int32_t dy, std::int32_t dz) {
    const std::int32_t n = static_cast<std::int32_t>(call->a0);
    return vec3i_shift_impl(call, method, wrap_mul_i32(dx, n), wrap_mul_i32(dy, n),
                            wrap_mul_i32(dz, n));
}

// allocates `result_cls` from three ints.
int return_int3_object(mc_shadow_call* call, const char* result_cls,
                       const std::int32_t components[3]) {
    return return_object(call, alloc_int3(result_cls, components));
}

// Vec3i/BlockPos subtract(Vec3i): offset(-x, -y, -z); all-zero delta returns the receiver.
int vec3_combine_impl(mc_shadow_call* call, const char* method, const char* result_cls,
                      std::int32_t sign) {
    void* other = nullptr;
    if (require_shadow_arg(call->a0, method, kVec3iCls, &other) == 0) {
        return 0;
    }
    std::int32_t base[3];
    std::int32_t delta[3];
    if (read_int3_receiver(call, method, base) == 0) {
        return 0;
    }
    if (read_int3(other, delta) == 0) {
        return 0;
    }
    const std::int32_t combined[3] = {
        wrap_add_i32(base[0], wrap_mul_i32(sign, delta[0])),
        wrap_add_i32(base[1], wrap_mul_i32(sign, delta[1])),
        wrap_add_i32(base[2], wrap_mul_i32(sign, delta[2]))};
    if (combined[0] == base[0] && combined[1] == base[1] && combined[2] == base[2]) {
        return self_as_result(call);
    }
    return return_int3_object(call, result_cls, combined);
}

// cross(Vec3i) for Vec3i/BlockPos: (y*oz - z*oy, z*ox - x*oz, x*oy - y*ox).
int vec3_cross_impl(mc_shadow_call* call, const char* method, const char* result_cls) {
    void* other = nullptr;
    if (require_shadow_arg(call->a0, method, kVec3iCls, &other) == 0) {
        return 0;
    }
    std::int32_t base[3];
    std::int32_t o[3];
    if (read_int3_receiver(call, method, base) == 0) {
        return 0;
    }
    if (read_int3(other, o) == 0) {
        return 0;
    }
    const std::int32_t cross[3] = {
        wrap_sub_i32(wrap_mul_i32(base[1], o[2]), wrap_mul_i32(base[2], o[1])),
        wrap_sub_i32(wrap_mul_i32(base[2], o[0]), wrap_mul_i32(base[0], o[2])),
        wrap_sub_i32(wrap_mul_i32(base[0], o[1]), wrap_mul_i32(base[1], o[0]))};
    return return_int3_object(call, result_cls, cross);
}

// multiply(int) for Vec3i/BlockPos: n == 1 -> receiver; n == 0 -> static ZERO singleton
// (Java reference handle -> cannot be materialised; explicit failure); else new object.
int vec3_multiply_impl(mc_shadow_call* call, const char* method, const char* result_cls) {
    std::int32_t base[3];
    if (read_int3_receiver(call, method, base) == 0) {
        return 0;
    }
    const std::int32_t n = static_cast<std::int32_t>(call->a0);
    if (n == 1) {
        return self_as_result(call);
    }
    if (n == 0) {
        return fail("shadow: %s(0) returns the static ZERO singleton of %s, whose Java reference "
                    "lives in the Java handle table and cannot be materialised from C++; missing: a "
                    "Java-side static-constant bridge for ZERO (a fresh object would break the "
                    "identity semantics, so it is refused instead)",
                    method, result_cls);
    }
    const std::int32_t scaled[3] = {wrap_mul_i32(base[0], n), wrap_mul_i32(base[1], n),
                                    wrap_mul_i32(base[2], n)};
    return return_int3_object(call, result_cls, scaled);
}

// BlockPos direction shifts: the no-arg variants always allocate a new BlockPos.
int blockpos_shift_impl(mc_shadow_call* call, const char* method, std::int32_t dx,
                        std::int32_t dy, std::int32_t dz) {
    std::int32_t base[3];
    if (read_int3_receiver(call, method, base) == 0) {
        return 0;
    }
    const std::int32_t shifted[3] = {wrap_add_i32(base[0], dx), wrap_add_i32(base[1], dy),
                                     wrap_add_i32(base[2], dz)};
    return return_int3_object(call, kBlockPosCls, shifted);
}

// BlockPos.xxx(int n): n == 0 returns this.immutable(), which is virtual (a
// MutableBlockPos receiver returns a fresh BlockPos).  The receiver class is not tracked in
// C++ shadow memory, so that one branch fails explicitly instead of guessing.
int blockpos_shift_n_impl(mc_shadow_call* call, const char* method, std::int32_t dx,
                          std::int32_t dy, std::int32_t dz) {
    const std::int32_t n = static_cast<std::int32_t>(call->a0);
    if (n == 0) {
        return fail("shadow: %s(0) forwards to the virtual immutable(), which returns `this` for a "
                    "BlockPos receiver but a fresh BlockPos for a MutableBlockPos receiver; "
                    "missing: receiver-class identity in C++ shadow memory (it is not tracked, and "
                    "guessing would change identity semantics)",
                    method);
    }
    return blockpos_shift_impl(call, method, wrap_mul_i32(dx, n), wrap_mul_i32(dy, n),
                               wrap_mul_i32(dz, n));
}

}  // namespace

namespace {

double bits_to_f64(std::uint64_t bits) {
    double value = 0.0;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

float bits_to_f32(std::uint32_t bits) {
    float value = 0.0f;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

// this/other integer components for Vec3i-metric methods.
int vec3i_read_pair(mc_shadow_call* call, const char* method, std::int32_t base[3],
                    std::int32_t other[3]) {
    void* object = nullptr;
    if (require_shadow_arg(call->a0, method, kVec3iCls, &object) == 0) {
        return 0;
    }
    if (read_int3_receiver(call, method, base) == 0) {
        return 0;
    }
    return read_int3(object, other);
}

double vec3i_dist_sqr(const std::int32_t a[3], const std::int32_t b[3]) {
    const double dx = static_cast<double>(a[0]) - static_cast<double>(b[0]);
    const double dy = static_cast<double>(a[1]) - static_cast<double>(b[1]);
    const double dz = static_cast<double>(a[2]) - static_cast<double>(b[2]);
    return dx * dx + dy * dy + dz * dz;
}

// Vec3 read pair for distance/dot methods (reference argument is a Vec3 shadow object).
int vec3_read_pair(mc_shadow_call* call, const char* method, double base[3],
                   double other[3]) {
    void* object = nullptr;
    if (require_shadow_arg(call->a0, method, kVec3Cls, &object) == 0) {
        return 0;
    }
    if (read_double3_receiver(call, method, base) == 0) {
        return 0;
    }
    return read_double3(object, other);
}

// Vec3.atLowerCornerWithOffset(Vec3i, dx, dy, dz) == new Vec3(v.x + dx, v.y + dy, v.z + dz).
int vec3_at_lower_corner_impl(mc_shadow_call* call, const char* method, double dx,
                              double dy, double dz) {
    void* object = nullptr;
    if (require_shadow_arg(call->a0, method, kVec3iCls, &object) == 0) {
        return 0;
    }
    std::int32_t corner[3];
    if (read_int3(object, corner) == 0) {
        return 0;
    }
    return return_object(call,
                         alloc_shadow_vec3(static_cast<double>(corner[0]) + dx,
                                           static_cast<double>(corner[1]) + dy,
                                           static_cast<double>(corner[2]) + dz));
}

}  // namespace

// ============================================================================
//  Vec3i: 21 methods (direction shifts, arithmetic, metrics)
// ============================================================================

int mc_shadow_h_vec3i_above(mc_shadow_call* call) {
    return vec3i_shift_impl(call, "Vec3i.above()", 0, 1, 0);
}

int mc_shadow_h_vec3i_above_n(mc_shadow_call* call) {
    return vec3i_shift_n_impl(call, "Vec3i.above(int)", 0, 1, 0);
}

int mc_shadow_h_vec3i_below(mc_shadow_call* call) {
    return vec3i_shift_impl(call, "Vec3i.below()", 0, -1, 0);
}

int mc_shadow_h_vec3i_below_n(mc_shadow_call* call) {
    return vec3i_shift_n_impl(call, "Vec3i.below(int)", 0, -1, 0);
}

int mc_shadow_h_vec3i_east(mc_shadow_call* call) {
    return vec3i_shift_impl(call, "Vec3i.east()", 1, 0, 0);
}

int mc_shadow_h_vec3i_east_n(mc_shadow_call* call) {
    return vec3i_shift_n_impl(call, "Vec3i.east(int)", 1, 0, 0);
}

int mc_shadow_h_vec3i_north(mc_shadow_call* call) {
    return vec3i_shift_impl(call, "Vec3i.north()", 0, 0, -1);
}

int mc_shadow_h_vec3i_north_n(mc_shadow_call* call) {
    return vec3i_shift_n_impl(call, "Vec3i.north(int)", 0, 0, -1);
}

int mc_shadow_h_vec3i_south(mc_shadow_call* call) {
    return vec3i_shift_impl(call, "Vec3i.south()", 0, 0, 1);
}

int mc_shadow_h_vec3i_south_n(mc_shadow_call* call) {
    return vec3i_shift_n_impl(call, "Vec3i.south(int)", 0, 0, 1);
}

int mc_shadow_h_vec3i_west(mc_shadow_call* call) {
    return vec3i_shift_impl(call, "Vec3i.west()", -1, 0, 0);
}

int mc_shadow_h_vec3i_west_n(mc_shadow_call* call) {
    return vec3i_shift_n_impl(call, "Vec3i.west(int)", -1, 0, 0);
}

int mc_shadow_h_vec3i_offset(mc_shadow_call* call) {
    return vec3_combine_impl(call, "Vec3i.offset(Vec3i)", kVec3iCls, 1);
}

int mc_shadow_h_vec3i_subtract(mc_shadow_call* call) {
    return vec3_combine_impl(call, "Vec3i.subtract(Vec3i)", kVec3iCls, -1);
}

int mc_shadow_h_vec3i_multiply(mc_shadow_call* call) {
    return vec3_multiply_impl(call, "Vec3i.multiply(int)", kVec3iCls);
}

int mc_shadow_h_vec3i_cross(mc_shadow_call* call) {
    return vec3_cross_impl(call, "Vec3i.cross(Vec3i)", kVec3iCls);
}

int mc_shadow_h_vec3i_dist_sqr(mc_shadow_call* call) {
    std::int32_t base[3];
    std::int32_t other[3];
    if (vec3i_read_pair(call, "Vec3i.distSqr(Vec3i)", base, other) == 0) {
        return 0;
    }
    call->r.f64 = vec3i_dist_sqr(base, other);
    return 1;
}

int mc_shadow_h_vec3i_dist_manhattan(mc_shadow_call* call) {
    std::int32_t base[3];
    std::int32_t other[3];
    if (vec3i_read_pair(call, "Vec3i.distManhattan(Vec3i)", base, other) == 0) {
        return 0;
    }
    // Real bytecode converts each |difference| to float, sums in float, then narrows back to int.
    const float dx = static_cast<float>(java_abs_i32(wrap_sub_i32(other[0], base[0])));
    const float dy = static_cast<float>(java_abs_i32(wrap_sub_i32(other[1], base[1])));
    const float dz = static_cast<float>(java_abs_i32(wrap_sub_i32(other[2], base[2])));
    call->r.i32 = java_f2i(dx + dy + dz);
    return 1;
}

int mc_shadow_h_vec3i_dist_chessboard(mc_shadow_call* call) {
    std::int32_t base[3];
    std::int32_t other[3];
    if (vec3i_read_pair(call, "Vec3i.distChessboard(Vec3i)", base, other) == 0) {
        return 0;
    }
    const std::int32_t dx = java_abs_i32(wrap_sub_i32(other[0], base[0]));
    const std::int32_t dy = java_abs_i32(wrap_sub_i32(other[1], base[1]));
    const std::int32_t dz = java_abs_i32(wrap_sub_i32(other[2], base[2]));
    call->r.i32 = dx > dy ? (dx > dz ? dx : dz) : (dy > dz ? dy : dz);
    return 1;
}

int mc_shadow_h_vec3i_closer_than(mc_shadow_call* call) {
    std::int32_t base[3];
    std::int32_t other[3];
    if (vec3i_read_pair(call, "Vec3i.closerThan(Vec3i,double)", base, other) == 0) {
        return 0;
    }
    const double distance = bits_to_f64(static_cast<std::uint64_t>(call->a1));
    call->r.z = vec3i_dist_sqr(base, other) < distance * distance ? static_cast<std::uint8_t>(1U) : static_cast<std::uint8_t>(0U);
    return 1;
}

int mc_shadow_h_vec3i_compare_to(mc_shadow_call* call) {
    std::int32_t base[3];
    std::int32_t other[3];
    if (vec3i_read_pair(call, "Vec3i.compareTo(Vec3i)", base, other) == 0) {
        return 0;
    }
    // Real bytecode: compare y, then z, then x (each difference is the plain int subtraction).
    if (base[1] != other[1]) {
        call->r.i32 = wrap_sub_i32(base[1], other[1]);
    } else if (base[2] != other[2]) {
        call->r.i32 = wrap_sub_i32(base[2], other[2]);
    } else {
        call->r.i32 = wrap_sub_i32(base[0], other[0]);
    }
    return 1;
}

// ============================================================================
//  BlockPos: 22 methods (direction shifts, packing, factories, mutable view)
// ============================================================================

int mc_shadow_h_blockpos_above(mc_shadow_call* call) {
    return blockpos_shift_impl(call, "BlockPos.above()", 0, 1, 0);
}

int mc_shadow_h_blockpos_above_n(mc_shadow_call* call) {
    return blockpos_shift_n_impl(call, "BlockPos.above(int)", 0, 1, 0);
}

int mc_shadow_h_blockpos_below(mc_shadow_call* call) {
    return blockpos_shift_impl(call, "BlockPos.below()", 0, -1, 0);
}

int mc_shadow_h_blockpos_below_n(mc_shadow_call* call) {
    return blockpos_shift_n_impl(call, "BlockPos.below(int)", 0, -1, 0);
}

int mc_shadow_h_blockpos_east(mc_shadow_call* call) {
    return blockpos_shift_impl(call, "BlockPos.east()", 1, 0, 0);
}

int mc_shadow_h_blockpos_east_n(mc_shadow_call* call) {
    return blockpos_shift_n_impl(call, "BlockPos.east(int)", 1, 0, 0);
}

int mc_shadow_h_blockpos_north(mc_shadow_call* call) {
    return blockpos_shift_impl(call, "BlockPos.north()", 0, 0, -1);
}

int mc_shadow_h_blockpos_north_n(mc_shadow_call* call) {
    return blockpos_shift_n_impl(call, "BlockPos.north(int)", 0, 0, -1);
}

int mc_shadow_h_blockpos_south(mc_shadow_call* call) {
    return blockpos_shift_impl(call, "BlockPos.south()", 0, 0, 1);
}

int mc_shadow_h_blockpos_south_n(mc_shadow_call* call) {
    return blockpos_shift_n_impl(call, "BlockPos.south(int)", 0, 0, 1);
}

int mc_shadow_h_blockpos_west(mc_shadow_call* call) {
    return blockpos_shift_impl(call, "BlockPos.west()", -1, 0, 0);
}

int mc_shadow_h_blockpos_west_n(mc_shadow_call* call) {
    return blockpos_shift_n_impl(call, "BlockPos.west(int)", -1, 0, 0);
}

int mc_shadow_h_blockpos_subtract(mc_shadow_call* call) {
    return vec3_combine_impl(call, "BlockPos.subtract(Vec3i)", kBlockPosCls, -1);
}

int mc_shadow_h_blockpos_multiply(mc_shadow_call* call) {
    return vec3_multiply_impl(call, "BlockPos.multiply(int)", kBlockPosCls);
}

int mc_shadow_h_blockpos_cross(mc_shadow_call* call) {
    return vec3_cross_impl(call, "BlockPos.cross(Vec3i)", kBlockPosCls);
}

int mc_shadow_h_blockpos_immutable(mc_shadow_call* call) {
    if (require_live_receiver(call, "BlockPos.immutable()") == 0) {
        return 0;
    }
    return self_as_result(call);  // BlockPos.immutable() is `return this;`
}

int mc_shadow_h_blockpos_mutable(mc_shadow_call* call) {
    std::int32_t base[3];
    if (read_int3_receiver(call, "BlockPos.mutable()", base) == 0) {
        return 0;
    }
    return return_object(call, alloc_int3(kMutableBlockPosCls, base));
}

int mc_shadow_h_blockpos_as_long(mc_shadow_call* call) {
    std::int32_t base[3];
    if (read_int3_receiver(call, "BlockPos.asLong()", base) == 0) {
        return 0;
    }
    // BlockPos.asLong(int,int,int): (x & 0x3FFFFFF) << 38 | (y & 0xFFF) | (z & 0x3FFFFFF) << 12
    const std::uint64_t packed =
        ((static_cast<std::uint64_t>(static_cast<std::uint32_t>(base[0])) & 0x3FFFFFFULL) << 38)
        | (static_cast<std::uint64_t>(static_cast<std::uint32_t>(base[1])) & 0xFFFULL)
        | ((static_cast<std::uint64_t>(static_cast<std::uint32_t>(base[2])) & 0x3FFFFFFULL) << 12);
    call->r.i64 = static_cast<std::int64_t>(packed);
    return 1;
}

int mc_shadow_h_blockpos_at_y(mc_shadow_call* call) {
    std::int32_t base[3];
    if (read_int3_receiver(call, "BlockPos.atY(int)", base) == 0) {
        return 0;
    }
    const std::int32_t moved[3] = {base[0], static_cast<std::int32_t>(call->a0), base[2]};
    return return_int3_object(call, kBlockPosCls, moved);
}

int mc_shadow_h_blockpos_of(mc_shadow_call* call) {
    const std::int64_t packed = static_cast<std::int64_t>(call->a0);
    const std::int32_t x = static_cast<std::int32_t>(packed >> 38);
    const std::int32_t y = static_cast<std::int32_t>((packed << 52) >> 52);
    const std::int32_t z = static_cast<std::int32_t>((packed << 26) >> 38);
    const std::int32_t components[3] = {x, y, z};
    return return_int3_object(call, kBlockPosCls, components);
}

int mc_shadow_h_blockpos_min(mc_shadow_call* call) {
    void* first = nullptr;
    void* second = nullptr;
    if (require_shadow_arg(call->a0, "BlockPos.min(BlockPos,BlockPos)", kBlockPosCls, &first) == 0
        || require_shadow_arg(call->a1, "BlockPos.min(BlockPos,BlockPos)", kBlockPosCls, &second)
               == 0) {
        return 0;
    }
    std::int32_t a[3];
    std::int32_t b[3];
    if (read_int3(first, a) == 0 || read_int3(second, b) == 0) {
        return 0;
    }
    const std::int32_t mint[3] = {a[0] < b[0] ? a[0] : b[0], a[1] < b[1] ? a[1] : b[1],
                                  a[2] < b[2] ? a[2] : b[2]};
    return return_int3_object(call, kBlockPosCls, mint);
}

int mc_shadow_h_blockpos_max(mc_shadow_call* call) {
    void* first = nullptr;
    void* second = nullptr;
    if (require_shadow_arg(call->a0, "BlockPos.max(BlockPos,BlockPos)", kBlockPosCls, &first) == 0
        || require_shadow_arg(call->a1, "BlockPos.max(BlockPos,BlockPos)", kBlockPosCls, &second)
               == 0) {
        return 0;
    }
    std::int32_t a[3];
    std::int32_t b[3];
    if (read_int3(first, a) == 0 || read_int3(second, b) == 0) {
        return 0;
    }
    const std::int32_t maxt[3] = {a[0] > b[0] ? a[0] : b[0], a[1] > b[1] ? a[1] : b[1],
                                  a[2] > b[2] ? a[2] : b[2]};
    return return_int3_object(call, kBlockPosCls, maxt);
}

// ============================================================================
//  BlockPos$MutableBlockPos: 6 methods (in-place writes return the receiver)
// ============================================================================

int mutable_set_component(mc_shadow_call* call, const char* method, const char* member) {
    if (require_live_receiver(call, method) == 0) {
        return 0;
    }
    if (write_i32_slot(call->self, kVec3iCls, member, static_cast<std::int32_t>(call->a0)) == 0) {
        return 0;
    }
    return self_as_result(call);
}

int mc_shadow_h_mutableblockpos_set_x(mc_shadow_call* call) {
    return mutable_set_component(call, "MutableBlockPos.setX(int)", "x");
}

int mc_shadow_h_mutableblockpos_set_y(mc_shadow_call* call) {
    return mutable_set_component(call, "MutableBlockPos.setY(int)", "y");
}

int mc_shadow_h_mutableblockpos_set_z(mc_shadow_call* call) {
    return mutable_set_component(call, "MutableBlockPos.setZ(int)", "z");
}

int mc_shadow_h_mutableblockpos_set(mc_shadow_call* call) {
    static const char* const kMethod = "MutableBlockPos.set(Vec3i)";
    void* other = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kVec3iCls, &other) == 0) {
        return 0;
    }
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    std::int32_t components[3];
    if (read_int3(other, components) == 0) {
        return 0;
    }
    if (write_int3(call->self, components) == 0) {
        return 0;
    }
    return self_as_result(call);
}

int mc_shadow_h_mutableblockpos_move(mc_shadow_call* call) {
    static const char* const kMethod = "MutableBlockPos.move(Vec3i)";
    void* other = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kVec3iCls, &other) == 0) {
        return 0;
    }
    std::int32_t base[3];
    std::int32_t delta[3];
    if (read_int3_receiver(call, kMethod, base) == 0) {
        return 0;
    }
    if (read_int3(other, delta) == 0) {
        return 0;
    }
    const std::int32_t moved[3] = {wrap_add_i32(base[0], delta[0]),
                                   wrap_add_i32(base[1], delta[1]),
                                   wrap_add_i32(base[2], delta[2])};
    if (write_int3(call->self, moved) == 0) {
        return 0;
    }
    return self_as_result(call);
}

int mc_shadow_h_mutableblockpos_immutable(mc_shadow_call* call) {
    std::int32_t base[3];
    if (read_int3_receiver(call, "MutableBlockPos.immutable()", base) == 0) {
        return 0;
    }
    return return_int3_object(call, kBlockPosCls, base);
}

// ============================================================================
//  Entity: 5 methods backed by the C++ entity pool
// ============================================================================

int mc_shadow_h_entity_get_id(mc_shadow_call* call) {
    static const char* const kMethod = "Entity.getId()";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    double position[3] = {0.0, 0.0, 0.0};
    if (entity_ref_position(call->self, kMethod, position) == 0) {
        return 0;
    }
    std::uint32_t slot = 0U;
    if (!entity_slot_of(call->self, &slot)) {
        return fail("shadow: %s entity shadow object is not bound to an entity-pool slot; missing: "
                    "ShadowDispatch.bindEntity(e.shadowPtr(), slot) after spawn",
                    kMethod);
    }
    const void* pool = mc_entity_pool();
    if (pool == nullptr) {
        return fail("shadow: %s entity pool is not available; missing: entitypool.cpp in the bridge",
                    kMethod);
    }
    const unsigned char* base =
        static_cast<const unsigned char*>(pool) + static_cast<std::size_t>(slot) * kEntitySlotBytes;
    std::uint32_t id = 0U;
    std::memcpy(&id, base + kEntityIdOffset, sizeof(id));
    call->r.i32 = static_cast<std::int32_t>(id);
    return 1;
}

int mc_shadow_h_entity_position(mc_shadow_call* call) {
    static const char* const kMethod = "Entity.position()";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    double position[3] = {0.0, 0.0, 0.0};
    if (entity_ref_position(call->self, kMethod, position) == 0) {
        return 0;
    }
    return return_object(call, alloc_shadow_vec3(position[0], position[1], position[2]));
}

int mc_shadow_h_entity_distance_to_sqr(mc_shadow_call* call) {
    static const char* const kMethod = "Entity.distanceToSqr(Entity)";
    void* other = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kEntityCls, &other) == 0) {
        return 0;
    }
    double self_position[3] = {0.0, 0.0, 0.0};
    double other_position[3] = {0.0, 0.0, 0.0};
    if (require_live_receiver(call, kMethod) == 0
        || entity_ref_position(call->self, kMethod, self_position) == 0
        || entity_ref_position(other, kMethod, other_position) == 0) {
        return 0;
    }
    const double dx = self_position[0] - other_position[0];
    const double dy = self_position[1] - other_position[1];
    const double dz = self_position[2] - other_position[2];
    call->r.f64 = dx * dx + dy * dy + dz * dz;
    return 1;
}

int mc_shadow_h_entity_distance_to(mc_shadow_call* call) {
    static const char* const kMethod = "Entity.distanceTo(Entity)";
    void* other = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kEntityCls, &other) == 0) {
        return 0;
    }
    double self_position[3] = {0.0, 0.0, 0.0};
    double other_position[3] = {0.0, 0.0, 0.0};
    if (require_live_receiver(call, kMethod) == 0
        || entity_ref_position(call->self, kMethod, self_position) == 0
        || entity_ref_position(other, kMethod, other_position) == 0) {
        return 0;
    }
    // Real bytecode narrows each difference to float, sums in float, then Mth.sqrt(float).
    const float dx = static_cast<float>(self_position[0] - other_position[0]);
    const float dy = static_cast<float>(self_position[1] - other_position[1]);
    const float dz = static_cast<float>(self_position[2] - other_position[2]);
    const float sum = dx * dx + dy * dy + dz * dz;
    call->r.f32 = static_cast<float>(std::sqrt(static_cast<double>(sum)));
    return 1;
}

int mc_shadow_h_entity_closer_than(mc_shadow_call* call) {
    static const char* const kMethod = "Entity.closerThan(Entity,double)";
    void* other = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kEntityCls, &other) == 0) {
        return 0;
    }
    double self_position[3] = {0.0, 0.0, 0.0};
    double other_position[3] = {0.0, 0.0, 0.0};
    if (require_live_receiver(call, kMethod) == 0
        || entity_ref_position(call->self, kMethod, self_position) == 0
        || entity_ref_position(other, kMethod, other_position) == 0) {
        return 0;
    }
    const double dx = self_position[0] - other_position[0];
    const double dy = self_position[1] - other_position[1];
    const double dz = self_position[2] - other_position[2];
    const double distance = bits_to_f64(static_cast<std::uint64_t>(call->a1));
    call->r.z = dx * dx + dy * dy + dz * dz < distance * distance ? static_cast<std::uint8_t>(1U) : static_cast<std::uint8_t>(0U);
    return 1;
}

// ============================================================================
//  Vec3: 19 methods (double components live in C++ shadow memory)
// ============================================================================

int mc_shadow_h_vec3_x(mc_shadow_call* call) {
    double components[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.x()", components) == 0) {
        return 0;
    }
    call->r.f64 = components[0];
    return 1;
}

int mc_shadow_h_vec3_y(mc_shadow_call* call) {
    double components[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.y()", components) == 0) {
        return 0;
    }
    call->r.f64 = components[1];
    return 1;
}

int mc_shadow_h_vec3_z(mc_shadow_call* call) {
    double components[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.z()", components) == 0) {
        return 0;
    }
    call->r.f64 = components[2];
    return 1;
}

int mc_shadow_h_vec3_length_sqr(mc_shadow_call* call) {
    double v[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.lengthSqr()", v) == 0) {
        return 0;
    }
    call->r.f64 = v[0] * v[0] + v[1] * v[1] + v[2] * v[2];
    return 1;
}

int mc_shadow_h_vec3_length(mc_shadow_call* call) {
    double v[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.length()", v) == 0) {
        return 0;
    }
    call->r.f64 = std::sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
    return 1;
}

int mc_shadow_h_vec3_horizontal_distance_sqr(mc_shadow_call* call) {
    double v[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.horizontalDistanceSqr()", v) == 0) {
        return 0;
    }
    call->r.f64 = v[0] * v[0] + v[2] * v[2];
    return 1;
}

int mc_shadow_h_vec3_horizontal_distance(mc_shadow_call* call) {
    double v[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.horizontalDistance()", v) == 0) {
        return 0;
    }
    call->r.f64 = std::sqrt(v[0] * v[0] + v[2] * v[2]);
    return 1;
}

int mc_shadow_h_vec3_distance_to_sqr(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    double other[3] = {0.0, 0.0, 0.0};
    if (vec3_read_pair(call, "Vec3.distanceToSqr(Vec3)", base, other) == 0) {
        return 0;
    }
    const double dx = other[0] - base[0];
    const double dy = other[1] - base[1];
    const double dz = other[2] - base[2];
    call->r.f64 = dx * dx + dy * dy + dz * dz;
    return 1;
}

int mc_shadow_h_vec3_distance_to(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    double other[3] = {0.0, 0.0, 0.0};
    if (vec3_read_pair(call, "Vec3.distanceTo(Vec3)", base, other) == 0) {
        return 0;
    }
    const double dx = other[0] - base[0];
    const double dy = other[1] - base[1];
    const double dz = other[2] - base[2];
    call->r.f64 = std::sqrt(dx * dx + dy * dy + dz * dz);
    return 1;
}

int mc_shadow_h_vec3_dot(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    double other[3] = {0.0, 0.0, 0.0};
    if (vec3_read_pair(call, "Vec3.dot(Vec3)", base, other) == 0) {
        return 0;
    }
    call->r.f64 = base[0] * other[0] + base[1] * other[1] + base[2] * other[2];
    return 1;
}

int mc_shadow_h_vec3_add(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    double other[3] = {0.0, 0.0, 0.0};
    if (vec3_read_pair(call, "Vec3.add(Vec3)", base, other) == 0) {
        return 0;
    }
    return return_object(call,
                         alloc_shadow_vec3(base[0] + other[0], base[1] + other[1],
                                           base[2] + other[2]));
}

int mc_shadow_h_vec3_subtract(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    double other[3] = {0.0, 0.0, 0.0};
    if (vec3_read_pair(call, "Vec3.subtract(Vec3)", base, other) == 0) {
        return 0;
    }
    return return_object(call,
                         alloc_shadow_vec3(base[0] - other[0], base[1] - other[1],
                                           base[2] - other[2]));
}

int mc_shadow_h_vec3_scale(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.scale(double)", base) == 0) {
        return 0;
    }
    const double factor = bits_to_f64(static_cast<std::uint64_t>(call->a0));
    return return_object(call,
                         alloc_shadow_vec3(base[0] * factor, base[1] * factor,
                                           base[2] * factor));
}

int mc_shadow_h_vec3_reverse(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.reverse()", base) == 0) {
        return 0;
    }
    return return_object(call, alloc_shadow_vec3(base[0] * -1.0, base[1] * -1.0,
                                                 base[2] * -1.0));
}

int mc_shadow_h_vec3_horizontal(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.horizontal()", base) == 0) {
        return 0;
    }
    return return_object(call, alloc_shadow_vec3(base[0], 0.0, base[2]));
}

int mc_shadow_h_vec3_normalize(mc_shadow_call* call) {
    double base[3] = {0.0, 0.0, 0.0};
    if (read_double3_receiver(call, "Vec3.normalize()", base) == 0) {
        return 0;
    }
    const double length = std::sqrt(base[0] * base[0] + base[1] * base[1] + base[2] * base[2]);
    if (length < 9.999999747378752E-6) {
        return fail("shadow: Vec3.normalize() of a (near) zero vector returns the static "
                    "Vec3.ZERO singleton, whose Java reference lives in the Java handle table and "
                    "cannot be materialised from C++; missing: a Java-side static-constant bridge "
                    "for ZERO (a fresh (0,0,0) would break identity semantics, so it is refused)");
    }
    return return_object(call, alloc_shadow_vec3(base[0] / length, base[1] / length,
                                                 base[2] / length));
}

int mc_shadow_h_vec3_at_lower_corner_of(mc_shadow_call* call) {
    return vec3_at_lower_corner_impl(call, "Vec3.atLowerCornerOf(Vec3i)", 0.0, 0.0, 0.0);
}

int mc_shadow_h_vec3_at_center_of(mc_shadow_call* call) {
    return vec3_at_lower_corner_impl(call, "Vec3.atCenterOf(Vec3i)", 0.5, 0.5, 0.5);
}

int mc_shadow_h_vec3_at_bottom_center_of(mc_shadow_call* call) {
    return vec3_at_lower_corner_impl(call, "Vec3.atBottomCenterOf(Vec3i)", 0.5, 0.0, 0.5);
}

// ============================================================================
//  Mth: 13 pure-math methods (exact JLS arithmetic; no external data involved)
// ============================================================================

int mc_shadow_h_mth_floor_d(mc_shadow_call* call) {
    const double value = bits_to_f64(static_cast<std::uint64_t>(call->a0));
    const std::int32_t truncated = java_d2i(value);
    call->r.i32 = value < static_cast<double>(truncated) ? wrap_sub_i32(truncated, 1) : truncated;
    return 1;
}

int mc_shadow_h_mth_floor_f(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(call->a0));
    const std::int32_t truncated = java_f2i(value);
    call->r.i32 = value < static_cast<float>(truncated) ? wrap_sub_i32(truncated, 1) : truncated;
    return 1;
}

int mc_shadow_h_mth_ceil_d(mc_shadow_call* call) {
    const double value = bits_to_f64(static_cast<std::uint64_t>(call->a0));
    const std::int32_t truncated = java_d2i(value);
    call->r.i32 = value > static_cast<double>(truncated) ? wrap_add_i32(truncated, 1) : truncated;
    return 1;
}

int mc_shadow_h_mth_ceil_f(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(call->a0));
    const std::int32_t truncated = java_f2i(value);
    call->r.i32 = value > static_cast<float>(truncated) ? wrap_add_i32(truncated, 1) : truncated;
    return 1;
}

int mc_shadow_h_mth_abs_i(mc_shadow_call* call) {
    call->r.i32 = java_abs_i32(static_cast<std::int32_t>(call->a0));
    return 1;
}

int mc_shadow_h_mth_abs_f(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(call->a0));
    // JDK Math.abs(float) 源码语义 = (a <= 0.0F) ? 0.0F - a : a —— 注意 -0.0f <= 0.0f 成立，
    // 所以 -0.0f 必须返回 +0.0f（原实现 `value < 0.0f` 对 -0.0f 返回 -0.0f，与注释相反）。
    // 逐位与 HotSpot 一致：NaN 直接返回入参（保留符号位），不能用 std::fabs（会清 NaN 符号位）。
    call->r.f32 = value <= 0.0f ? 0.0f - value : value;
    return 1;
}

int mc_shadow_h_mth_square_d(mc_shadow_call* call) {
    const double value = bits_to_f64(static_cast<std::uint64_t>(call->a0));
    call->r.f64 = value * value;
    return 1;
}

int mc_shadow_h_mth_square_f(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(call->a0));
    call->r.f32 = value * value;
    return 1;
}

int mc_shadow_h_mth_square_i(mc_shadow_call* call) {
    const std::int32_t value = static_cast<std::int32_t>(call->a0);
    call->r.i32 = wrap_mul_i32(value, value);
    return 1;
}

int mc_shadow_h_mth_sqrt_f(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(call->a0));
    call->r.f32 = static_cast<float>(std::sqrt(static_cast<double>(value)));
    return 1;
}

int mc_shadow_h_mth_sign_d(mc_shadow_call* call) {
    const double value = bits_to_f64(static_cast<std::uint64_t>(call->a0));
    // Real bytecode: d == 0.0 -> 0; d > 0.0 -> 1; else (including NaN) -> -1.
    call->r.i32 = value == 0.0 ? 0 : (value > 0.0 ? 1 : -1);
    return 1;
}

int mc_shadow_h_mth_frac_d(mc_shadow_call* call) {
    const double value = bits_to_f64(static_cast<std::uint64_t>(call->a0));
    call->r.f64 = value - static_cast<double>(java_lfloor(value));
    return 1;
}

int mc_shadow_h_mth_wrap_degrees_f(mc_shadow_call* call) {
    float value = std::fmod(bits_to_f32(static_cast<std::uint32_t>(call->a0)), 360.0f);
    if (value >= 180.0f) {
        value -= 360.0f;
    }
    if (value < -180.0f) {
        value += 360.0f;
    }
    call->r.f32 = value;
    return 1;
}

// ============================================================================
//  World data: Level.getDayTime (mc_worldtime) / LevelAccessor.hasChunk (store)
// ============================================================================

int mc_shadow_h_level_get_day_time(mc_shadow_call* call) {
    mc_worldtime* world_time = g_shadow_worldtime.load(std::memory_order_acquire);
    if (world_time == nullptr) {
        return fail("shadow: Level.getDayTime() has no world clock; missing: the host must call "
                    "mc_shadow_dispatch_bind_worldtime(&world_time) with its mc_worldtime state "
                    "machine (native/src/world/worldtime.h) before plugin code runs");
    }
    call->r.i64 = static_cast<std::int64_t>(mc_worldtime_day_time(world_time));
    return 1;
}

int mc_shadow_h_levelaccessor_has_chunk(mc_shadow_call* call) {
    const mc_chunk_store* store = mc_store_current();
    if (store == nullptr) {
        return fail("shadow: LevelAccessor.hasChunk(int,int) has no chunk store; missing: the host "
                    "must create the C++ chunk store and call mc_store_set_current() before plugin "
                    "code runs");
    }
    const std::int32_t chunk_x = static_cast<std::int32_t>(call->a0);
    const std::int32_t chunk_z = static_cast<std::int32_t>(call->a1);
    call->r.z = mc_store_has_chunk(store, chunk_x, chunk_z) != 0 ? static_cast<std::uint8_t>(1U) : static_cast<std::uint8_t>(0U);
    return 1;
}

// ============================================================================
//  ABI v3 handlers: arity 3..6 (Mth/vector math), bridged enum constants
//  (Direction) and state carriers (BlockState).
//
//  Every handler below is a replication of the real 1.21.11 bytecode of the
//  method (javap -c on _testserver/versions/1.21.11/paper-1.21.11.jar), and the
//  e2e driver checks it against values produced by the REAL server class
//  (test/dispatch/java/mth-expected.tsv was generated by calling the real
//  net.minecraft.util.Mth with the same inputs).  Nothing is invented:
//    * bridged enum constants are int ordinals; C++ never materialises a Java enum;
//    * a shadow object's components are its C++ shadow-memory slots;
//    * BlockState only carries the state id a store read returned for a block;
//      there is no state -> Block mapping in C++, so BlockState.getBlock() stays
//      an explicit UOE instead of faking a Block.
// ============================================================================
//  (helpers are file-local; handlers below are global because the generated table
//   header declares their prototypes at global scope)
std::uint64_t arg_bits(const mc_shadow_call* call, int index);

static double arg_f64(const mc_shadow_call* call, int index) {
    return bits_to_f64(arg_bits(call, index));
}

std::uint64_t arg_bits(const mc_shadow_call* call, int index) {
    switch (index) {
        case 0: return call->a0;
        case 1: return call->a1;
        case 2: return call->a2;
        case 3: return call->a3;
        case 4: return call->a4;
        case 5: return call->a5;
        case 6: return call->a6;
        default: return call->a7;
    }
}

std::int32_t arg_i32(const mc_shadow_call* call, int index) {
    return static_cast<std::int32_t>(arg_bits(call, index));
}

// Bridged-enum receiver: nCallE passes the ordinal instead of a shadow-object pointer.
int require_enum_receiver(mc_shadow_call* call, const char* method, std::int32_t* ordinal) {
    if (call->self != nullptr) {
        return fail("shadow: %s expected a bridged enum receiver (an ordinal), but got a "
                    "shadow-object pointer; missing: --enum-bridge generation for this enum",
                    method);
    }
    *ordinal = static_cast<std::int32_t>(call->self_ordinal);
    return 1;
}

int return_enum_ordinal(mc_shadow_call* call, std::int32_t ordinal) {
    call->r.i32 = ordinal;
    return 1;
}

// ---- Direction (real constant order: DOWN, UP, NORTH, SOUTH, WEST, EAST) -----------------
constexpr std::int32_t kDirDown = 0;
constexpr std::int32_t kDirUp = 1;
constexpr std::int32_t kDirNorth = 2;
constexpr std::int32_t kDirSouth = 3;
constexpr std::int32_t kDirWest = 4;
constexpr std::int32_t kDirEast = 5;

int direction_ordinal(mc_shadow_call* call, const char* method, std::int32_t* ordinal) {
    if (require_enum_receiver(call, method, ordinal) == 0) {
        return 0;
    }
    if (*ordinal < 0 || *ordinal > 5) {
        return fail("shadow: %s got enum ordinal %d outside 0..5; missing: a Direction constant "
                    "of this dispatch table generation",
                    method, static_cast<int>(*ordinal));
    }
    return 1;
}

const std::int32_t kDirectionStepX[6] = {0, 0, 0, 0, -1, 1};
const std::int32_t kDirectionStepY[6] = {-1, 1, 0, 0, 0, 0};
const std::int32_t kDirectionStepZ[6] = {0, 0, -1, 1, 0, 0};
// getOpposite() table (DOWN<->UP, NORTH<->SOUTH, WEST<->EAST).
const std::int32_t kDirectionOpposite[6] = {1, 0, 3, 2, 5, 4};
// get2DDataValue(): SOUTH=0, WEST=1, NORTH=2, EAST=3; vertical directions have -1.
const std::int32_t kDirection2D[6] = {-1, -1, 2, 0, 1, 3};
// from2DDataValue / fromYRot index table: [SOUTH, WEST, NORTH, EAST].
const std::int32_t kDirectionBy2D[4] = {3, 4, 2, 5};

int mc_shadow_h_direction_opposite(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_ordinal(call, "Direction.getOpposite()", &ordinal) == 0) {
        return 0;
    }
    return return_enum_ordinal(call, kDirectionOpposite[ordinal]);
}

int mc_shadow_h_direction_3d_data(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_ordinal(call, "Direction.get3DDataValue()", &ordinal) == 0) {
        return 0;
    }
    call->r.i32 = ordinal;
    return 1;
}

int mc_shadow_h_direction_2d_data(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_ordinal(call, "Direction.get2DDataValue()", &ordinal) == 0) {
        return 0;
    }
    call->r.i32 = kDirection2D[ordinal];
    return 1;
}

int direction_step_component(mc_shadow_call* call, const char* method, const std::int32_t* table) {
    std::int32_t ordinal = 0;
    if (direction_ordinal(call, method, &ordinal) == 0) {
        return 0;
    }
    call->r.i32 = table[ordinal];
    return 1;
}

int mc_shadow_h_direction_step_x(mc_shadow_call* call) {
    return direction_step_component(call, "Direction.getStepX()", kDirectionStepX);
}

int mc_shadow_h_direction_step_y(mc_shadow_call* call) {
    return direction_step_component(call, "Direction.getStepY()", kDirectionStepY);
}

int mc_shadow_h_direction_step_z(mc_shadow_call* call) {
    return direction_step_component(call, "Direction.getStepZ()", kDirectionStepZ);
}

int mc_shadow_h_direction_unit_vec3i(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_ordinal(call, "Direction.getUnitVec3i()", &ordinal) == 0) {
        return 0;
    }
    const std::int32_t components[3] = {kDirectionStepX[ordinal], kDirectionStepY[ordinal],
                                        kDirectionStepZ[ordinal]};
    return return_int3_object(call, kVec3iCls, components);
}

int direction_horizontal(mc_shadow_call* call, const char* method, std::int32_t* ordinal) {
    if (direction_ordinal(call, method, ordinal) == 0) {
        return 0;
    }
    if (*ordinal == kDirDown || *ordinal == kDirUp) {
        return fail("shadow: %s on DOWN/UP is undefined in the server (it throws "
                    "IllegalStateException: Unable to get Y-rotated facing); missing: a horizontal "
                    "direction constant",
                    method);
    }
    return 1;
}

int mc_shadow_h_direction_clockwise(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_horizontal(call, "Direction.getClockWise()", &ordinal) == 0) {
        return 0;
    }
    // NORTH -> EAST, EAST -> SOUTH, SOUTH -> WEST, WEST -> NORTH.
    const std::int32_t table[6] = {-1, -1, kDirEast, kDirWest, kDirNorth, kDirSouth};
    return return_enum_ordinal(call, table[ordinal]);
}

int mc_shadow_h_direction_counter_clockwise(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_horizontal(call, "Direction.getCounterClockWise()", &ordinal) == 0) {
        return 0;
    }
    // NORTH -> WEST, WEST -> SOUTH, SOUTH -> EAST, EAST -> NORTH.
    const std::int32_t table[6] = {-1, -1, kDirWest, kDirEast, kDirSouth, kDirNorth};
    return return_enum_ordinal(call, table[ordinal]);
}

int mc_shadow_h_direction_from_3d(mc_shadow_call* call) {
    // BY_3D_DATA == values(); index = Math.abs(i % 6).
    const std::int32_t value = arg_i32(call, 0);
    const std::int32_t index = value % 6 < 0 ? -(value % 6) : (value % 6);
    return return_enum_ordinal(call, index);
}

int mc_shadow_h_direction_from_2d(mc_shadow_call* call) {
    // BY_2D_DATA[Math.abs(i % 4)] where BY_2D_DATA = {SOUTH, WEST, NORTH, EAST}.
    const std::int32_t value = arg_i32(call, 0);
    const std::int32_t index = value % 4 < 0 ? -(value % 4) : (value % 4);
    return return_enum_ordinal(call, kDirectionBy2D[index]);
}

int mc_shadow_h_direction_from_y_rot(mc_shadow_call* call) {
    // Math.abs(Mth.floor(d * 4.0 / 360.0 + 0.5) & 3)
    const double rot = arg_f64(call, 0);
    const double shifted = rot * 4.0 / 360.0 + 0.5;
    std::int32_t index = 0;
    if (shifted != shifted) {  // NaN -> (int)Math.floor(NaN) == 0
        index = 0;
    } else if (shifted <= -2147483648.0) {
        index = (std::numeric_limits<std::int32_t>::min)();
    } else if (shifted >= 2147483647.0) {
        index = (std::numeric_limits<std::int32_t>::max)();
    } else {
        index = mc_floor(shifted);
    }
    index &= 3;
    return return_enum_ordinal(call, kDirectionBy2D[index]);
}

int mc_shadow_h_direction_get_y_rot(mc_shadow_call* call) {
    // static Direction.getYRot(Direction): enum parameter arrives as its ordinal.
    const std::int32_t ordinal = arg_i32(call, 0);
    double yrot = 0.0;
    switch (ordinal) {
        case kDirNorth: yrot = 180.0; break;
        case kDirSouth: yrot = 0.0; break;
        case kDirWest: yrot = 90.0; break;
        case kDirEast: yrot = -90.0; break;
        default:
            return fail("shadow: Direction.getYRot(Direction) has no y-rot for the vertical "
                        "direction (ordinal %d); missing: a horizontal direction constant",
                        static_cast<int>(ordinal));
    }
    call->r.f32 = static_cast<float>(yrot);
    return 1;
}

int mc_shadow_h_direction_to_y_rot(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_horizontal(call, "Direction.toYRot()", &ordinal) == 0) {
        return 0;
    }
    const double table[6] = {0.0, 0.0, 180.0, 0.0, 90.0, -90.0};
    double yrot = table[ordinal];
    if (yrot < 0.0) {
        yrot += 360.0;
    }
    call->r.f32 = static_cast<float>(yrot);
    return 1;
}

int mc_shadow_h_direction_is_facing_angle(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_horizontal(call, "Direction.isFacingAngle(float)", &ordinal) == 0) {
        return 0;
    }
    const float angle = bits_to_f32(static_cast<std::uint32_t>(call->a0));
    const double table[6] = {0.0, 0.0, 180.0, 0.0, 90.0, -90.0};
    double yrot = table[ordinal];
    if (yrot < 0.0) {
        yrot += 360.0;
    }
    // Math.abs(Mth.wrapDegrees(angle - yRot)) <= 45.0F
    double diff = static_cast<double>(angle) - yrot;
    diff = std::fmod(diff, 360.0);
    if (diff >= 180.0) {
        diff -= 360.0;
    }
    if (diff < -180.0) {
        diff += 360.0;
    }
    call->r.z = (diff <= 45.0 && diff >= -45.0) ? 1U : 0U;
    return 1;
}

int mc_shadow_h_direction_unit_vec3(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_ordinal(call, "Direction.getUnitVec3()", &ordinal) == 0) {
        return 0;
    }
    return return_object(call, alloc_shadow_vec3(kDirectionStepX[ordinal],
                                                 kDirectionStepY[ordinal],
                                                 kDirectionStepZ[ordinal]));
}

// ---- BlockPos / Vec3i / Vec3 / MutableBlockPos (arity 3..6) -------------------------------

int blockpos_relative_impl(mc_shadow_call* call, const char* method, const char* result_cls) {
    const std::int32_t ordinal = arg_i32(call, 0);
    if (ordinal < 0 || ordinal > 5) {
        return fail("shadow: %s got Direction ordinal %d outside 0..5; missing: a Direction "
                    "constant of this dispatch table generation",
                    method, static_cast<int>(ordinal));
    }
    std::int32_t base[3];
    if (read_int3_receiver(call, method, base) == 0) {
        return 0;
    }
    const std::int32_t shifted[3] = {wrap_add_i32(base[0], kDirectionStepX[ordinal]),
                                     wrap_add_i32(base[1], kDirectionStepY[ordinal]),
                                     wrap_add_i32(base[2], kDirectionStepZ[ordinal])};
    return return_int3_object(call, result_cls, shifted);
}

int mc_shadow_h_blockpos_relative_direction(mc_shadow_call* call) {
    return blockpos_relative_impl(call, "BlockPos.relative(Direction)", kBlockPosCls);
}

int mc_shadow_h_blockpos_relative_direction_n(mc_shadow_call* call) {
    const std::int32_t ordinal = arg_i32(call, 0);
    const std::int32_t n = arg_i32(call, 1);
    if (ordinal < 0 || ordinal > 5) {
        return fail("shadow: BlockPos.relative(Direction,int) got Direction ordinal %d outside "
                    "0..5; missing: a Direction constant of this dispatch table generation",
                    static_cast<int>(ordinal));
    }
    std::int32_t base[3];
    if (read_int3_receiver(call, "BlockPos.relative(Direction,int)", base) == 0) {
        return 0;
    }
    const std::int32_t shifted[3] = {
        wrap_add_i32(base[0], wrap_mul_i32(kDirectionStepX[ordinal], n)),
        wrap_add_i32(base[1], wrap_mul_i32(kDirectionStepY[ordinal], n)),
        wrap_add_i32(base[2], wrap_mul_i32(kDirectionStepZ[ordinal], n))};
    return return_int3_object(call, kBlockPosCls, shifted);
}

int mc_shadow_h_blockpos_offset_iii(mc_shadow_call* call) {
    std::int32_t base[3];
    if (read_int3_receiver(call, "BlockPos.offset(int,int,int)", base) == 0) {
        return 0;
    }
    const std::int32_t out[3] = {wrap_add_i32(base[0], arg_i32(call, 0)),
                                 wrap_add_i32(base[1], arg_i32(call, 1)),
                                 wrap_add_i32(base[2], arg_i32(call, 2))};
    return return_int3_object(call, kBlockPosCls, out);
}

int mc_shadow_h_blockpos_containing_ddd(mc_shadow_call* call) {
    std::int32_t out[3];
    for (int i = 0; i < 3; i++) {
        const double value = arg_f64(call, i);
        if (value != value) {
            out[i] = 0;
        } else if (value <= -2147483648.0) {
            out[i] = (std::numeric_limits<std::int32_t>::min)();
        } else if (value >= 2147483647.0) {
            out[i] = (std::numeric_limits<std::int32_t>::max)();
        } else {
            out[i] = mc_floor(value);
        }
    }
    return return_int3_object(call, kBlockPosCls, out);
}

int mc_shadow_h_blockpos_as_long_iii(mc_shadow_call* call) {
    const std::int32_t x = arg_i32(call, 0);
    const std::int32_t y = arg_i32(call, 1);
    const std::int32_t z = arg_i32(call, 2);
    const std::int64_t packed =
        ((static_cast<std::int64_t>(x) & 0x3FFFFFFLL) << 38)
        | ((static_cast<std::int64_t>(z) & 0x3FFFFFFLL) << 12)
        | (static_cast<std::int64_t>(y) & 0xFFFLL);
    call->r.i64 = packed;
    return 1;
}

int mc_shadow_h_blockpos_get_x_long(mc_shadow_call* call) {
    const std::int64_t packed = static_cast<std::int64_t>(arg_bits(call, 0));
    call->r.i32 = static_cast<std::int32_t>(packed >> 38);
    return 1;
}

int mc_shadow_h_blockpos_get_y_long(mc_shadow_call* call) {
    const std::int64_t packed = static_cast<std::int64_t>(arg_bits(call, 0));
    call->r.i32 = static_cast<std::int32_t>((packed << 52) >> 52);
    return 1;
}

int mc_shadow_h_blockpos_get_z_long(mc_shadow_call* call) {
    const std::int64_t packed = static_cast<std::int64_t>(arg_bits(call, 0));
    call->r.i32 = static_cast<std::int32_t>((packed << 26) >> 38);
    return 1;
}

int mc_shadow_h_vec3i_offset_iii(mc_shadow_call* call) {
    std::int32_t base[3];
    if (read_int3_receiver(call, "Vec3i.offset(int,int,int)", base) == 0) {
        return 0;
    }
    const std::int32_t out[3] = {wrap_add_i32(base[0], arg_i32(call, 0)),
                                 wrap_add_i32(base[1], arg_i32(call, 1)),
                                 wrap_add_i32(base[2], arg_i32(call, 2))};
    return return_int3_object(call, kVec3iCls, out);
}

int mc_shadow_h_vec3i_multiply_iii(mc_shadow_call* call) {
    std::int32_t base[3];
    if (read_int3_receiver(call, "Vec3i.multiply(int,int,int)", base) == 0) {
        return 0;
    }
    const std::int32_t out[3] = {wrap_mul_i32(base[0], arg_i32(call, 0)),
                                 wrap_mul_i32(base[1], arg_i32(call, 1)),
                                 wrap_mul_i32(base[2], arg_i32(call, 2))};
    return return_int3_object(call, kVec3iCls, out);
}

int mc_shadow_h_vec3i_relative_direction_n(mc_shadow_call* call) {
    const std::int32_t ordinal = arg_i32(call, 0);
    const std::int32_t n = arg_i32(call, 1);
    if (ordinal < 0 || ordinal > 5) {
        return fail("shadow: Vec3i.relative(Direction,int) got Direction ordinal %d outside "
                    "0..5; missing: a Direction constant of this dispatch table generation",
                    static_cast<int>(ordinal));
    }
    std::int32_t base[3];
    if (read_int3_receiver(call, "Vec3i.relative(Direction,int)", base) == 0) {
        return 0;
    }
    const std::int32_t out[3] = {
        wrap_add_i32(base[0], wrap_mul_i32(kDirectionStepX[ordinal], n)),
        wrap_add_i32(base[1], wrap_mul_i32(kDirectionStepY[ordinal], n)),
        wrap_add_i32(base[2], wrap_mul_i32(kDirectionStepZ[ordinal], n))};
    return return_int3_object(call, kVec3iCls, out);
}

// MutableBlockPos in-place mutations: write the receiver's Vec3i-prefix slots, return the
// receiver (the server returns `this`).
int mutable_write_and_return(mc_shadow_call* call, const char* method, const std::int32_t in[3]) {
    if (require_live_receiver(call, method) == 0) {
        return 0;
    }
    if (write_int3(call->self, in) == 0) {
        return 0;
    }
    return self_as_result(call);
}

int mc_shadow_h_mutable_set_iii(mc_shadow_call* call) {
    const std::int32_t in[3] = {arg_i32(call, 0), arg_i32(call, 1), arg_i32(call, 2)};
    return mutable_write_and_return(call, "MutableBlockPos.set(int,int,int)", in);
}

int mc_shadow_h_mutable_set_ddd(mc_shadow_call* call) {
    std::int32_t in[3];
    for (int i = 0; i < 3; i++) {
        const double value = arg_f64(call, i);
        in[i] = value != value ? 0
                : (value <= -2147483648.0 ? (std::numeric_limits<std::int32_t>::min)()
                   : (value >= 2147483647.0 ? (std::numeric_limits<std::int32_t>::max)()
                                            : mc_floor(value)));
    }
    return mutable_write_and_return(call, "MutableBlockPos.set(double,double,double)", in);
}

int mc_shadow_h_mutable_set_long(mc_shadow_call* call) {
    const std::int64_t packed = static_cast<std::int64_t>(arg_bits(call, 0));
    const std::int32_t in[3] = {
        static_cast<std::int32_t>(packed >> 38),
        static_cast<std::int32_t>((packed << 52) >> 52),
        static_cast<std::int32_t>((packed << 26) >> 38)};
    return mutable_write_and_return(call, "MutableBlockPos.set(long)", in);
}

int mutable_move_by(mc_shadow_call* call, const char* method, const std::int32_t delta[3]) {
    std::int32_t base[3];
    if (read_int3_receiver(call, method, base) == 0) {
        return 0;
    }
    const std::int32_t in[3] = {wrap_add_i32(base[0], delta[0]),
                                wrap_add_i32(base[1], delta[1]),
                                wrap_add_i32(base[2], delta[2])};
    return mutable_write_and_return(call, method, in);
}

int mc_shadow_h_mutable_move_iii(mc_shadow_call* call) {
    const std::int32_t delta[3] = {arg_i32(call, 0), arg_i32(call, 1), arg_i32(call, 2)};
    return mutable_move_by(call, "MutableBlockPos.move(int,int,int)", delta);
}

int mc_shadow_h_mutable_move_direction(mc_shadow_call* call) {
    const std::int32_t ordinal = arg_i32(call, 0);
    if (ordinal < 0 || ordinal > 5) {
        return fail("shadow: MutableBlockPos.move(Direction) got Direction ordinal %d outside "
                    "0..5; missing: a Direction constant of this dispatch table generation",
                    static_cast<int>(ordinal));
    }
    const std::int32_t delta[3] = {kDirectionStepX[ordinal], kDirectionStepY[ordinal],
                                   kDirectionStepZ[ordinal]};
    return mutable_move_by(call, "MutableBlockPos.move(Direction)", delta);
}

int mc_shadow_h_mutable_move_direction_n(mc_shadow_call* call) {
    const std::int32_t ordinal = arg_i32(call, 0);
    const std::int32_t n = arg_i32(call, 1);
    if (ordinal < 0 || ordinal > 5) {
        return fail("shadow: MutableBlockPos.move(Direction,int) got Direction ordinal %d "
                    "outside 0..5; missing: a Direction constant of this dispatch table generation",
                    static_cast<int>(ordinal));
    }
    const std::int32_t delta[3] = {wrap_mul_i32(kDirectionStepX[ordinal], n),
                                   wrap_mul_i32(kDirectionStepY[ordinal], n),
                                   wrap_mul_i32(kDirectionStepZ[ordinal], n)};
    return mutable_move_by(call, "MutableBlockPos.move(Direction,int)", delta);
}

int mc_shadow_h_mutable_set_with_offset_direction(mc_shadow_call* call) {
    void* base = nullptr;
    if (require_shadow_arg(call->a0, "MutableBlockPos.setWithOffset(Vec3i,Direction)", kVec3iCls,
                           &base) == 0) {
        return 0;
    }
    const std::int32_t ordinal = arg_i32(call, 1);
    if (ordinal < 0 || ordinal > 5) {
        return fail("shadow: MutableBlockPos.setWithOffset(Vec3i,Direction) got Direction "
                    "ordinal %d outside 0..5; missing: a Direction constant",
                    static_cast<int>(ordinal));
    }
    std::int32_t pos[3];
    if (read_int3(base, pos) == 0) {
        return 0;
    }
    const std::int32_t in[3] = {wrap_add_i32(pos[0], kDirectionStepX[ordinal]),
                                wrap_add_i32(pos[1], kDirectionStepY[ordinal]),
                                wrap_add_i32(pos[2], kDirectionStepZ[ordinal])};
    return mutable_write_and_return(call, "MutableBlockPos.setWithOffset(Vec3i,Direction)", in);
}

int mc_shadow_h_mutable_set_with_offset_iii(mc_shadow_call* call) {
    void* base = nullptr;
    if (require_shadow_arg(call->a0, "MutableBlockPos.setWithOffset(Vec3i,int,int,int)", kVec3iCls,
                           &base) == 0) {
        return 0;
    }
    std::int32_t pos[3];
    if (read_int3(base, pos) == 0) {
        return 0;
    }
    const std::int32_t in[3] = {wrap_add_i32(pos[0], arg_i32(call, 1)),
                                wrap_add_i32(pos[1], arg_i32(call, 2)),
                                wrap_add_i32(pos[2], arg_i32(call, 3))};
    return mutable_write_and_return(call, "MutableBlockPos.setWithOffset(Vec3i,int,int,int)", in);
}

int vec3_binary_ddd(mc_shadow_call* call, const char* method, int op) {
    double base[3];
    if (read_double3_receiver(call, method, base) == 0) {
        return 0;
    }
    double out[3];
    for (int i = 0; i < 3; i++) {
        const double arg = arg_f64(call, i);
        if (op == 0) {
            out[i] = base[i] + arg;
        } else if (op == 1) {
            out[i] = base[i] - arg;
        } else {
            out[i] = base[i] * arg;
        }
    }
    return return_object(call, alloc_shadow_vec3(out[0], out[1], out[2]));
}

int mc_shadow_h_vec3_add_ddd(mc_shadow_call* call) {
    return vec3_binary_ddd(call, "Vec3.add(double,double,double)", 0);
}

int mc_shadow_h_vec3_subtract_ddd(mc_shadow_call* call) {
    return vec3_binary_ddd(call, "Vec3.subtract(double,double,double)", 1);
}

int mc_shadow_h_vec3_multiply_ddd(mc_shadow_call* call) {
    return vec3_binary_ddd(call, "Vec3.multiply(double,double,double)", 2);
}

int mc_shadow_h_vec3_add_d(mc_shadow_call* call) {
    double base[3];
    if (read_double3_receiver(call, "Vec3.add(double)", base) == 0) {
        return 0;
    }
    const double arg = arg_f64(call, 0);
    return return_object(call, alloc_shadow_vec3(base[0] + arg, base[1] + arg, base[2] + arg));
}

int mc_shadow_h_vec3_subtract_d(mc_shadow_call* call) {
    double base[3];
    if (read_double3_receiver(call, "Vec3.subtract(double)", base) == 0) {
        return 0;
    }
    const double arg = arg_f64(call, 0);
    return return_object(call, alloc_shadow_vec3(base[0] - arg, base[1] - arg, base[2] - arg));
}

int mc_shadow_h_vec3_relative_direction_d(mc_shadow_call* call) {
    const std::int32_t ordinal = arg_i32(call, 0);
    if (ordinal < 0 || ordinal > 5) {
        return fail("shadow: Vec3.relative(Direction,double) got Direction ordinal %d outside "
                    "0..5; missing: a Direction constant",
                    static_cast<int>(ordinal));
    }
    double base[3];
    if (read_double3_receiver(call, "Vec3.relative(Direction,double)", base) == 0) {
        return 0;
    }
    const double scale = arg_f64(call, 1);
    return return_object(call, alloc_shadow_vec3(
                                    base[0] + static_cast<double>(kDirectionStepX[ordinal]) * scale,
                                    base[1] + static_cast<double>(kDirectionStepY[ordinal]) * scale,
                                    base[2] + static_cast<double>(kDirectionStepZ[ordinal]) * scale));
}

int mc_shadow_h_vec3_distance_to_sqr_ddd(mc_shadow_call* call) {
    double base[3];
    if (read_double3_receiver(call, "Vec3.distanceToSqr(double,double,double)", base) == 0) {
        return 0;
    }
    const double dx = base[0] - arg_f64(call, 0);
    const double dy = base[1] - arg_f64(call, 1);
    const double dz = base[2] - arg_f64(call, 2);
    call->r.f64 = dx * dx + dy * dy + dz * dz;
    return 1;
}

int mc_shadow_h_vec3_cross(mc_shadow_call* call) {
    double base[3];
    if (read_double3_receiver(call, "Vec3.cross(Vec3)", base) == 0) {
        return 0;
    }
    void* other = nullptr;
    if (require_shadow_arg(call->a0, "Vec3.cross(Vec3)", kVec3Cls, &other) == 0) {
        return 0;
    }
    double o[3];
    if (read_double3(other, o) == 0) {
        return 0;
    }
    return return_object(call, alloc_shadow_vec3(
                                    base[1] * o[2] - base[2] * o[1],
                                    base[2] * o[0] - base[0] * o[2],
                                    base[0] * o[1] - base[1] * o[0]));
}

int mc_shadow_h_vec3_vector_to(mc_shadow_call* call) {
    double base[3];
    if (read_double3_receiver(call, "Vec3.vectorTo(Vec3)", base) == 0) {
        return 0;
    }
    void* other = nullptr;
    if (require_shadow_arg(call->a0, "Vec3.vectorTo(Vec3)", kVec3Cls, &other) == 0) {
        return 0;
    }
    double o[3];
    if (read_double3(other, o) == 0) {
        return 0;
    }
    return return_object(call, alloc_shadow_vec3(o[0] - base[0], o[1] - base[1], o[2] - base[2]));
}

int mc_shadow_h_vec3_at_lower_corner_with_offset(mc_shadow_call* call) {
    void* base = nullptr;
    if (require_shadow_arg(call->a0, "Vec3.atLowerCornerWithOffset(Vec3i,double,double,double)",
                           kVec3iCls, &base) == 0) {
        return 0;
    }
    std::int32_t i[3];
    if (read_int3(base, i) == 0) {
        return 0;
    }
    return return_object(call, alloc_shadow_vec3(
                                    static_cast<double>(i[0]) + arg_f64(call, 1),
                                    static_cast<double>(i[1]) + arg_f64(call, 2),
                                    static_cast<double>(i[2]) + arg_f64(call, 3)));
}

int mc_shadow_h_vec3_up_from_bottom_center_of(mc_shadow_call* call) {
    void* base = nullptr;
    if (require_shadow_arg(call->a0, "Vec3.upFromBottomCenterOf(Vec3i,double)", kVec3iCls,
                           &base) == 0) {
        return 0;
    }
    std::int32_t i[3];
    if (read_int3(base, i) == 0) {
        return 0;
    }
    return return_object(call, alloc_shadow_vec3(
                                    static_cast<double>(i[0]) + 0.5,
                                    static_cast<double>(i[1]) + arg_f64(call, 1),
                                    static_cast<double>(i[2]) + 0.5));
}

// ---- state carrier: Level.getBlockState(BlockPos) -> BlockState(stateId) ------------------
const char* const kBlockStateCls = "net/minecraft/world/level/block/state/BlockState";

int mc_shadow_h_level_get_block_state(mc_shadow_call* call) {
    static const char* const kMethod = "Level.getBlockState(BlockPos)";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    const mc_chunk_store* store = mc_store_current();
    if (store == nullptr) {
        return fail("shadow: %s has no chunk store; missing: the host must create the C++ chunk "
                    "store and call mc_store_set_current() before plugin code runs",
                    kMethod);
    }
    void* position = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kBlockPosCls, &position) == 0) {
        return 0;
    }
    std::int32_t xyz[3];
    if (read_int3(position, xyz) == 0) {
        return 0;
    }
    const std::uint32_t state = mc_store_get(store, xyz[0], xyz[1], xyz[2]);
    void* result = alloc_shadow_object(kBlockStateCls);
    if (result == nullptr) {
        return 0;
    }
    if (write_i32_slot(result, kBlockStateCls, "stateId", static_cast<std::int32_t>(state)) == 0) {
        mc_shadow_obj_free(result);
        return 0;
    }
    return return_object(call, result);
}

// ---- 第 132 轮：模组世界写接口（Level.setBlock / isEmptyBlock / 高度边界） ---------------
//   setBlock：按真实 WorldEditor 调用语义把 BlockState carrier 的 stateId 写进 C++ 权威
//   store（静默直写段 + refresh slot，不派发 EV_BLOCK2 破块事件），并向在线客户端排队
//   Block Update(0x08)（tick 边界由既有播放态 flush 合并/发送）。flags 仅保留参数位：
//   本运行时没有独立的光照/邻块更新调度可暴露给模组写路径，故不伪称执行了 flags 分支。
int mc_shadow_h_level_set_block_impl(mc_shadow_call* call, const char* method,
                                     int pos_index, int state_index) {
    if (require_live_receiver(call, method) == 0) {
        return 0;
    }
    mc_chunk_store* store = mc_store_current();
    if (store == nullptr) {
        return fail("shadow: %s has no chunk store; missing: the host must create the C++ "
                    "chunk store and call mc_store_set_current() before plugin code runs",
                    method);
    }
    void* position = nullptr;
    void* state_obj = nullptr;
    const std::uint64_t pos_bits = pos_index == 0 ? call->a0 : call->a1;
    const std::uint64_t state_bits = state_index == 0 ? call->a0 : call->a1;
    if (require_shadow_arg(pos_bits, method, kBlockPosCls, &position) == 0
            || require_shadow_arg(state_bits, method, kBlockStateCls, &state_obj) == 0) {
        return 0;
    }
    std::int32_t xyz[3];
    if (read_int3(position, xyz) == 0) {
        return 0;
    }
    std::int32_t state = 0;
    if (read_i32_slot(state_obj, kBlockStateCls, "stateId", &state) == 0) {
        return 0;
    }
    if (state < 0 || state > 0xFFFF) {
        return fail("shadow: %s got BlockState.stateId=%d outside u16; missing: a real block "
                    "state carrier", method, state);
    }
    const std::uint32_t old_state = mc_store_get(store, xyz[0], xyz[1], xyz[2]);
    if (old_state == static_cast<std::uint32_t>(state)) {
        call->r.z = 0; // vanilla setBlock 对同状态返回 false
        return 1;
    }
    if (mc_store_apply_silent(store, xyz[0], xyz[1], xyz[2],
                              static_cast<std::uint32_t>(state)) == 0) {
        return fail("shadow: %s write failed at (%d,%d,%d) state=%d; missing: a loaded chunk at "
                    "that position (mc_store_apply_silent refused)", method, xyz[0], xyz[1],
                    xyz[2], state);
    }
    mc::net::play_broadcast_block_update(xyz[0], xyz[1], xyz[2],
                                         static_cast<std::uint32_t>(state), -1);
    call->r.z = 1;
    return 1;
}

int mc_shadow_h_level_set_block(mc_shadow_call* call) {
    return mc_shadow_h_level_set_block_impl(call, "Level.setBlock(BlockPos,BlockState,int)", 0, 1);
}

int mc_shadow_h_level_set_block_and_update(mc_shadow_call* call) {
    return mc_shadow_h_level_set_block_impl(
            call, "Level.setBlockAndUpdate(BlockPos,BlockState)", 0, 1);
}

int mc_shadow_h_level_is_empty_block(mc_shadow_call* call) {
    static const char* const kMethod = "Level.isEmptyBlock(BlockPos)";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    const mc_chunk_store* store = mc_store_current();
    if (store == nullptr) {
        return fail("shadow: %s has no chunk store; missing: host mc_store_set_current()",
                    kMethod);
    }
    void* position = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kBlockPosCls, &position) == 0) {
        return 0;
    }
    std::int32_t xyz[3];
    if (read_int3(position, xyz) == 0) {
        return 0;
    }
    const std::uint32_t state_id = mc_store_get(store, xyz[0], xyz[1], xyz[2]);
    bool air = state_id == 0U;
    if (!air) {
        const char* name = mc_reg_block_name(mc_reg_block_of_state(state_id));
        air = name != nullptr
                && (std::strcmp(name, "air") == 0 || std::strcmp(name, "cave_air") == 0
                    || std::strcmp(name, "void_air") == 0);
    }
    call->r.z = air ? 1U : 0U;
    return 1;
}

// ---- 第 133 轮：结构集 placement / 放置判定（无结构放置引擎模型） ----------------------
//   WorldInfo.getStructureLocation：StructureSet.placement() → StructurePlacement；
//   若 placement.isStructureChunk(state, x, z) 为真才返回候选坐标。当前运行时没有结构放置
//   引擎/数据包结构集，placement 返回新壳、isStructureChunk 恒 false（不产生任何候选结构
//   坐标；不伪造结构位置）。state 参数不检查内容（无引擎可查），仅校验 receiver 存活。
const char* const kStructurePlacementCls =
        "net/minecraft/world/level/levelgen/structure/placement/StructurePlacement";

int mc_shadow_h_structure_set_placement(mc_shadow_call* call) {
    static const char* const kMethod = "StructureSet.placement()";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    void* result = alloc_shadow_object(kStructurePlacementCls);
    if (result == nullptr) {
        return 0;
    }
    return return_object(call, result);
}

int mc_shadow_h_structure_placement_is_structure_chunk(mc_shadow_call* call) {
    static const char* const kMethod =
            "StructurePlacement.isStructureChunk(ChunkGeneratorStructureState,int,int)";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    call->r.z = 0;
    return 1;
}

// ---- misc pure functions ----------------------------------------------------------------
int mc_shadow_h_systemreport_size_in_mib(mc_shadow_call* call) {
    const std::int64_t bytes = static_cast<std::int64_t>(arg_bits(call, 0));
    call->r.f32 = static_cast<float>(static_cast<double>(bytes) / 1048576.0);
    return 1;
}

// Entity.setPosRaw(DDD): writes the authoritative entity-pool position slots.  The pool stores
// id/x/y/z only (frozen layout); the bounding box a real setPosRaw would also refresh is not
// part of the C++ entity pool, so only the stored coordinates change (documented, not faked).
int mc_shadow_h_entity_set_pos_raw(mc_shadow_call* call) {
    static const char* const kMethod = "Entity.setPosRaw(DDD)";
    if (call->self == nullptr) {
        return fail("shadow: %s got a null receiver; missing: an instance Entity shadow object",
                    kMethod);
    }
    std::uint32_t slot = 0U;
    if (!entity_slot_of(call->self, &slot)) {
        return fail("shadow: %s receiver is not bound to an entity-pool slot; missing: "
                    "ShadowDispatch.bindEntity(e.shadowPtr(), slot) after spawn",
                    kMethod);
    }
    const std::uint32_t capacity = mc_entity_pool_capacity();
    void* pool = mc_entity_pool();
    if (pool == nullptr || slot >= capacity) {
        return fail("shadow: %s entity slot %u is no longer valid (pool capacity %u); missing: a "
                    "live entity bound to this shadow object",
                    kMethod, slot, capacity);
    }
    unsigned char* base =
        static_cast<unsigned char*>(pool) + static_cast<std::size_t>(slot) * kEntitySlotBytes;
    const double values[3] = {arg_f64(call, 0), arg_f64(call, 1), arg_f64(call, 2)};
    std::memcpy(base + kEntityXOffset, &values[0], sizeof(double));
    std::memcpy(base + kEntityYOffset, &values[1], sizeof(double));
    std::memcpy(base + kEntityZOffset, &values[2], sizeof(double));
    return 1;
}

int mc_shadow_h_entity_distance_to_sqr_vec3(mc_shadow_call* call) {
    double position[3] = {0.0, 0.0, 0.0};
    if (read_entity_position(call, position) == 0) {
        return 0;
    }
    void* other = nullptr;
    if (require_shadow_arg(call->a0, "Entity.distanceToSqr(Vec3)", kVec3Cls, &other) == 0) {
        return 0;
    }
    double o[3];
    if (read_double3(other, o) == 0) {
        return 0;
    }
    const double dx = position[0] - o[0];
    const double dy = position[1] - o[1];
    const double dz = position[2] - o[2];
    call->r.f64 = dx * dx + dy * dy + dz * dz;
    return 1;
}

int mc_shadow_h_entity_distance_to_sqr_ddd(mc_shadow_call* call) {
    double position[3] = {0.0, 0.0, 0.0};
    if (read_entity_position(call, position) == 0) {
        return 0;
    }
    const double dx = position[0] - arg_f64(call, 0);
    const double dy = position[1] - arg_f64(call, 1);
    const double dz = position[2] - arg_f64(call, 2);
    call->r.f64 = dx * dx + dy * dy + dz * dz;
    return 1;
}

// ---- Mth: pure argument math, replicated from the real 1.21.11 bytecode --------------------
// Ground truth for these handlers is test/dispatch/java/mth-expected.tsv, generated by calling
// the REAL net.minecraft.util.Mth with the same inputs (see build/tmp/gen_mth_probe.py).

constexpr double kEpsilon = 9.999999747378752E-6;

// Used by the Mth replica handlers below (definition is at the bottom of this section).
float mth_clamp_f(float value, float min, float max);

// java.lang.Math.max/min semantics: NaN propagates, and of +0.0/-0.0 the result follows
// Math.max => +0.0, Math.min => -0.0 (std::fmax/fmin already pick the +0.0 side, but they
// return the non-NaN operand for NaN input, which Java does not).
float java_math_max(float a, float b) {
    if (a != a) {
        return a;
    }
    if (b != b) {
        return b;
    }
    return std::fmax(a, b);
}

float java_math_min(float a, float b) {
    if (a != a) {
        return a;
    }
    if (b != b) {
        return b;
    }
    return std::fmin(a, b);
}

double java_math_max(double a, double b) {
    if (a != a) {
        return a;
    }
    if (b != b) {
        return b;
    }
    return std::fmax(a, b);
}

double java_math_min(double a, double b) {
    if (a != a) {
        return a;
    }
    if (b != b) {
        return b;
    }
    return std::fmin(a, b);
}

double mth_wrap_degrees_d(double value) {
    value = std::fmod(value, 360.0);
    if (value >= 180.0) {
        value -= 360.0;
    }
    if (value < -180.0) {
        value += 360.0;
    }
    return value;
}

float mth_wrap_degrees_f(float value) {
    value = std::fmod(value, 360.0f);
    if (value >= 180.0f) {
        value -= 360.0f;
    }
    if (value < -180.0f) {
        value += 360.0f;
    }
    return value;
}

int mth_floor_f(float value) {
    if (value != value) {
        return 0;
    }
    if (value <= -2147483648.0f) {
        return (std::numeric_limits<std::int32_t>::min)();
    }
    if (value >= 2147483647.0f) {
        return (std::numeric_limits<std::int32_t>::max)();
    }
    return mc_floor(static_cast<double>(value));
}

std::int64_t mth_ceil_long(double value) {
    const std::int64_t truncated = java_d2l(value);
    return value > static_cast<double>(truncated) ? truncated + 1 : truncated;
}

double mth_inverse_lerp_d(double value, double start, double end) {
    return (value - start) / (end - start);
}

int mc_shadow_h_mth_clamp_iii(mc_shadow_call* call) {
    const std::int32_t value = arg_i32(call, 0);
    const std::int32_t min = arg_i32(call, 1);
    const std::int32_t max = arg_i32(call, 2);
    call->r.i32 = value < min ? min : (value > max ? max : value);
    return 1;
}

int mc_shadow_h_mth_clamp_jjj(mc_shadow_call* call) {
    const std::int64_t value = static_cast<std::int64_t>(arg_bits(call, 0));
    const std::int64_t min = static_cast<std::int64_t>(arg_bits(call, 1));
    const std::int64_t max = static_cast<std::int64_t>(arg_bits(call, 2));
    call->r.i64 = value < min ? min : (value > max ? max : value);
    return 1;
}

int mc_shadow_h_mth_clamp_fff(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float min = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float max = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2)));
    // Real bytecode: `value < min ? min : Math.min(value, max)` (NOT max-then-min: the mixed
    // signed-zero cases differ and are covered by mth-expected.tsv).
    call->r.f32 = value < min ? min : java_math_min(value, max);
    return 1;
}

int mc_shadow_h_mth_clamp_ddd(mc_shadow_call* call) {
    const double value = arg_f64(call, 0);
    const double min = arg_f64(call, 1);
    const double max = arg_f64(call, 2);
    call->r.f64 = value < min ? min : java_math_min(value, max);
    return 1;
}

int mc_shadow_h_mth_lerp_ddd(mc_shadow_call* call) {
    const double delta = arg_f64(call, 0);
    const double start = arg_f64(call, 1);
    const double end = arg_f64(call, 2);
    call->r.f64 = start + delta * (end - start);
    return 1;
}

int mc_shadow_h_mth_lerp_fff(mc_shadow_call* call) {
    const float delta = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float start = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float end = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2)));
    call->r.f32 = start + delta * (end - start);
    return 1;
}

int mc_shadow_h_mth_lerp2(mc_shadow_call* call) {
    // lerp(p1, lerp(p0, p2, p3), lerp(p0, p4, p5)) from the real bytecode.
    const double p0 = arg_f64(call, 0);
    const double p1 = arg_f64(call, 1);
    const double r1 = arg_f64(call, 2) + p0 * (arg_f64(call, 3) - arg_f64(call, 2));
    const double r2 = arg_f64(call, 4) + p0 * (arg_f64(call, 5) - arg_f64(call, 4));
    call->r.f64 = r1 + p1 * (r2 - r1);
    return 1;
}

int mc_shadow_h_mth_lerp_int(mc_shadow_call* call) {
    const float delta = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const std::int32_t start = arg_i32(call, 1);
    const std::int32_t end = arg_i32(call, 2);
    const std::int32_t diff = wrap_sub_i32(end, start);
    call->r.i32 = wrap_add_i32(start, mth_floor_f(delta * static_cast<float>(diff)));
    return 1;
}

int mc_shadow_h_mth_lerp_discrete(mc_shadow_call* call) {
    const float delta = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const std::int32_t start = arg_i32(call, 1);
    const std::int32_t end = arg_i32(call, 2);
    const std::int32_t diff = wrap_sub_i32(end, start);
    const std::int32_t step = mth_floor_f(delta * static_cast<float>(wrap_sub_i32(diff, 1)));
    call->r.i32 = wrap_add_i32(wrap_add_i32(start, step), delta > 0.0f ? 1 : 0);
    return 1;
}

int mc_shadow_h_mth_get_seed_iii(mc_shadow_call* call) {
    const std::int32_t x = arg_i32(call, 0);
    const std::int32_t y = arg_i32(call, 1);
    const std::int32_t z = arg_i32(call, 2);
    // long l = (long)(x * 3129871) ^ (long)z * 116129781L ^ (long)y;
    const std::int64_t xterm = static_cast<std::int64_t>(wrap_mul_i32(x, 3129871));
    const std::uint64_t zterm = static_cast<std::uint64_t>(
        static_cast<std::int64_t>(z) * 116129781LL);
    std::uint64_t l = static_cast<std::uint64_t>(xterm) ^ zterm
                      ^ static_cast<std::uint64_t>(static_cast<std::int64_t>(y));
    // l = l * l * 42317861L + l * 11L; return l >> 16;
    l = l * l * 42317861ULL + l * 11ULL;
    call->r.i64 = static_cast<std::int64_t>(l) >> 16;
    return 1;
}

int mc_shadow_h_mth_get_seed_vec3i(mc_shadow_call* call) {
    void* vec = nullptr;
    if (require_shadow_arg(call->a0, "Mth.getSeed(Vec3i)", kVec3iCls, &vec) == 0) {
        return 0;
    }
    std::int32_t xyz[3];
    if (read_int3(vec, xyz) == 0) {
        return 0;
    }
    mc_shadow_call nested{};
    nested.a0 = static_cast<std::uint64_t>(static_cast<std::int64_t>(xyz[0]));
    nested.a1 = static_cast<std::uint64_t>(static_cast<std::int64_t>(xyz[1]));
    nested.a2 = static_cast<std::uint64_t>(static_cast<std::int64_t>(xyz[2]));
    if (mc_shadow_h_mth_get_seed_iii(&nested) == 0) {
        return 0;
    }
    call->r.i64 = nested.r.i64;
    return 1;
}

int mc_shadow_h_mth_square_j(mc_shadow_call* call) {
    const std::int64_t value = static_cast<std::int64_t>(arg_bits(call, 0));
    call->r.i64 = static_cast<std::int64_t>(static_cast<std::uint64_t>(value)
                                           * static_cast<std::uint64_t>(value));
    return 1;
}

int mth_floor_div(std::int32_t x, std::int32_t y) {
    // Java Math.floorDiv: x - floorMod, MIN_VALUE / -1 wraps to MIN_VALUE.
    if (x == (std::numeric_limits<std::int32_t>::min)() && y == -1) {
        return (std::numeric_limits<std::int32_t>::min)();
    }
    std::int32_t q = x / y;
    if ((x % y) != 0 && ((x ^ y) < 0)) {
        q--;
    }
    return q;
}

int mth_floor_mod(std::int32_t x, std::int32_t y) {
    if (x == (std::numeric_limits<std::int32_t>::min)() && y == -1) {
        return 0;
    }
    const std::int32_t r = x % y;
    if (r != 0 && ((x ^ y) < 0)) {
        return r + y;
    }
    return r;
}

int mc_shadow_h_mth_floor_div(mc_shadow_call* call) {
    const std::int32_t x = arg_i32(call, 0);
    const std::int32_t y = arg_i32(call, 1);
    if (y == 0) {
        return fail("shadow: Mth.floorDiv(int, 0) throws ArithmeticException in Java; missing: a "
                    "non-zero divisor");
    }
    call->r.i32 = mth_floor_div(x, y);
    return 1;
}

int mc_shadow_h_mth_positive_ceil_div(mc_shadow_call* call) {
    const std::int32_t x = arg_i32(call, 0);
    const std::int32_t y = arg_i32(call, 1);
    if (y == 0) {
        return fail("shadow: Mth.positiveCeilDiv(int, 0) throws ArithmeticException in Java; "
                    "missing: a non-zero divisor");
    }
    call->r.i32 = 0 - mth_floor_div(0 - x, y);
    return 1;
}

int mth_smallest_encompassing_pow2(std::int32_t value) {
    std::int32_t i = wrap_sub_i32(value, 1);
    i |= i >> 1;
    i |= i >> 2;
    i |= i >> 4;
    i |= i >> 8;
    i |= i >> 16;
    return wrap_add_i32(i, 1);
}

bool mth_is_power_of_two(std::int32_t value) {
    return value != 0 && (value & (value - 1)) == 0;
}

int mc_shadow_h_mth_ceil_log2(mc_shadow_call* call) {
    std::int32_t value = arg_i32(call, 0);
    if (!mth_is_power_of_two(value)) {
        value = mth_smallest_encompassing_pow2(value);
    }
    // De Bruijn multiply is just the position of the single set bit for a power of two.
    std::int32_t position = 0;
    std::uint32_t bits = static_cast<std::uint32_t>(value);
    while ((bits >>= 1) != 0) {
        ++position;
    }
    call->r.i32 = value == 0 ? 0 : position;
    return 1;
}

int mc_shadow_h_mth_log2(mc_shadow_call* call) {
    const std::int32_t value = arg_i32(call, 0);
    mc_shadow_call nested{};
    nested.a0 = static_cast<std::uint64_t>(static_cast<std::int64_t>(value));
    if (mc_shadow_h_mth_ceil_log2(&nested) == 0) {
        return 0;
    }
    call->r.i32 = nested.r.i32 - (mth_is_power_of_two(value) ? 0 : 1);
    return 1;
}

int mc_shadow_h_mth_is_power_of_two(mc_shadow_call* call) {
    call->r.z = mth_is_power_of_two(arg_i32(call, 0)) ? 1U : 0U;
    return 1;
}

int mc_shadow_h_mth_smallest_pow2(mc_shadow_call* call) {
    call->r.i32 = mth_smallest_encompassing_pow2(arg_i32(call, 0));
    return 1;
}

int mc_shadow_h_mth_round_toward(mc_shadow_call* call) {
    const std::int32_t value = arg_i32(call, 0);
    const std::int32_t step = arg_i32(call, 1);
    if (step == 0) {
        return fail("shadow: Mth.roundToward(int, 0) throws ArithmeticException in Java; missing: "
                    "a non-zero step");
    }
    call->r.i32 = wrap_mul_i32(0 - mth_floor_div(0 - value, step), step);
    return 1;
}

int mc_shadow_h_mth_positive_modulo_ii(mc_shadow_call* call) {
    const std::int32_t x = arg_i32(call, 0);
    const std::int32_t y = arg_i32(call, 1);
    if (y == 0) {
        return fail("shadow: Mth.positiveModulo(int, 0) throws ArithmeticException in Java; "
                    "missing: a non-zero modulus");
    }
    call->r.i32 = mth_floor_mod(x, y);
    return 1;
}

int mc_shadow_h_mth_positive_modulo_dd(mc_shadow_call* call) {
    const double x = arg_f64(call, 0);
    const double y = arg_f64(call, 1);
    call->r.f64 = std::fmod(std::fmod(x, y) + y, y);
    return 1;
}

int mc_shadow_h_mth_positive_modulo_ff(mc_shadow_call* call) {
    const float x = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float y = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    call->r.f32 = std::fmod(std::fmod(x, y) + y, y);
    return 1;
}

int mth_abs_i32(std::int32_t value) {
    return value < 0 ? wrap_sub_i32(0, value) : value;
}

int mc_shadow_h_mth_abs_max_ii(mc_shadow_call* call) {
    const std::int32_t a = mth_abs_i32(arg_i32(call, 0));
    const std::int32_t b = mth_abs_i32(arg_i32(call, 1));
    call->r.i32 = a > b ? a : b;
    return 1;
}

int mc_shadow_h_mth_abs_max_dd(mc_shadow_call* call) {
    call->r.f64 = std::max(std::fabs(arg_f64(call, 0)), std::fabs(arg_f64(call, 1)));
    return 1;
}

int mc_shadow_h_mth_abs_max_ff(mc_shadow_call* call) {
    call->r.f32 = std::max(std::fabs(bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)))),
                           std::fabs(bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)))));
    return 1;
}

int mc_shadow_h_mth_clamped_lerp_fff(mc_shadow_call* call) {
    const float delta = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float start = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float end = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2)));
    call->r.f32 = delta < 0.0f ? start : (delta > 1.0f ? end : start + delta * (end - start));
    return 1;
}

int mc_shadow_h_mth_clamped_lerp_ddd(mc_shadow_call* call) {
    const double delta = arg_f64(call, 0);
    const double start = arg_f64(call, 1);
    const double end = arg_f64(call, 2);
    call->r.f64 = delta < 0.0 ? start : (delta > 1.0 ? end : start + delta * (end - start));
    return 1;
}

int mc_shadow_h_mth_inverse_lerp_fff(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float start = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float end = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2)));
    call->r.f32 = (value - start) / (end - start);
    return 1;
}

int mc_shadow_h_mth_inverse_lerp_ddd(mc_shadow_call* call) {
    call->r.f64 = mth_inverse_lerp_d(arg_f64(call, 0), arg_f64(call, 1), arg_f64(call, 2));
    return 1;
}

int mc_shadow_h_mth_clamped_map_ddddd(mc_shadow_call* call) {
    const double delta = mth_inverse_lerp_d(arg_f64(call, 0), arg_f64(call, 1),
                                            arg_f64(call, 2));
    const double start = arg_f64(call, 3);
    const double end = arg_f64(call, 4);
    call->r.f64 = delta < 0.0 ? start : (delta > 1.0 ? end : start + delta * (end - start));
    return 1;
}

int mc_shadow_h_mth_map_ddddd(mc_shadow_call* call) {
    const double delta = mth_inverse_lerp_d(arg_f64(call, 0), arg_f64(call, 1),
                                            arg_f64(call, 2));
    const double start = arg_f64(call, 3);
    const double end = arg_f64(call, 4);
    call->r.f64 = start + delta * (end - start);
    return 1;
}

int mc_shadow_h_mth_rotate_if_needed_fff(mc_shadow_call* call) {
    const float from = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float to = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float max = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2)));
    const float diff = mth_wrap_degrees_f(to - from);
    const float clamped = mth_clamp_f(diff, 0.0f - max, max);
    call->r.f32 = to - clamped;
    return 1;
}

int mc_shadow_h_mth_degrees_difference_ff(mc_shadow_call* call) {
    const float a = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float b = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    call->r.f32 = mth_wrap_degrees_f(b - a);
    return 1;
}

int mc_shadow_h_mth_degrees_difference_abs_ff(mc_shadow_call* call) {
    const float a = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float b = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    call->r.f32 = std::fabs(mth_wrap_degrees_f(b - a));
    return 1;
}

float mth_clamp_f(float value, float min, float max) {
    // Exact Mth.clamp(float,float,float) bytecode: `value < min ? min : Math.min(value, max)`.
    return value < min ? min : java_math_min(value, max);
}

int mc_shadow_h_mth_approach_fff(mc_shadow_call* call) {
    const float from = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float to = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    float step = std::fabs(bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2))));
    if (from < to) {
        call->r.f32 = mth_clamp_f(from + step, from, to);
    } else {
        call->r.f32 = mth_clamp_f(from - step, to, from);
    }
    return 1;
}

int mc_shadow_h_mth_approach_degrees_fff(mc_shadow_call* call) {
    const float from = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float to = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    float step = std::fabs(bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2))));
    const float diff = mth_wrap_degrees_f(to - from);
    if (from < from + diff) {
        call->r.f32 = mth_clamp_f(from + step, from, from + diff);
    } else {
        call->r.f32 = mth_clamp_f(from - step, from + diff, from);
    }
    return 1;
}

int mc_shadow_h_mth_wrap_degrees_d(mc_shadow_call* call) {
    call->r.f64 = mth_wrap_degrees_d(arg_f64(call, 0));
    return 1;
}

int mc_shadow_h_mth_wrap_degrees_i(mc_shadow_call* call) {
    std::int32_t value = arg_i32(call, 0);
    value %= 360;
    if (value >= 180) {
        value -= 360;
    }
    if (value < -180) {
        value += 360;
    }
    call->r.i32 = value;
    return 1;
}

int mc_shadow_h_mth_wrap_degrees_j(mc_shadow_call* call) {
    const std::int64_t value = static_cast<std::int64_t>(arg_bits(call, 0));
    float f = static_cast<float>(value % 360LL);
    if (f >= 180.0f) {
        f -= 360.0f;
    }
    if (f < -180.0f) {
        f += 360.0f;
    }
    call->r.f32 = f;
    return 1;
}

int mc_shadow_h_mth_pack_degrees(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float scaled = value * 256.0f / 360.0f;
    call->r.i8 = static_cast<std::int8_t>(static_cast<std::uint8_t>(mth_floor_f(scaled)));
    return 1;
}

int mc_shadow_h_mth_unpack_degrees(mc_shadow_call* call) {
    const std::int32_t value = static_cast<std::int8_t>(static_cast<std::uint8_t>(arg_bits(call, 0)));
    call->r.f32 = static_cast<float>(value * 360) / 256.0f;
    return 1;
}

int mc_shadow_h_mth_rot_lerp_fff(mc_shadow_call* call) {
    const float delta = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float start = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float end = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2)));
    call->r.f32 = start + delta * mth_wrap_degrees_f(end - start);
    return 1;
}

int mc_shadow_h_mth_rot_lerp_ddd(mc_shadow_call* call) {
    const double delta = arg_f64(call, 0);
    const double start = arg_f64(call, 1);
    const double end = arg_f64(call, 2);
    call->r.f64 = start + delta * mth_wrap_degrees_d(end - start);
    return 1;
}

int mc_shadow_h_mth_rot_lerp_rad_fff(mc_shadow_call* call) {
    const float delta = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float start = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float end = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2)));
    float diff = end - start;
    while (diff < -3.1415927f) {
        diff += 6.2831855f;
    }
    while (diff >= 3.1415927f) {
        diff -= 6.2831855f;
    }
    call->r.f32 = start + delta * diff;
    return 1;
}

int mc_shadow_h_mth_length_squared_ddd(mc_shadow_call* call) {
    const double x = arg_f64(call, 0);
    const double y = arg_f64(call, 1);
    const double z = arg_f64(call, 2);
    call->r.f64 = x * x + y * y + z * z;
    return 1;
}

int mc_shadow_h_mth_length_squared_dd(mc_shadow_call* call) {
    const double x = arg_f64(call, 0);
    const double y = arg_f64(call, 1);
    call->r.f64 = x * x + y * y;
    return 1;
}

int mc_shadow_h_mth_length_squared_fff(mc_shadow_call* call) {
    const float x = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float y = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float z = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 2)));
    call->r.f32 = x * x + y * y + z * z;
    return 1;
}

int mc_shadow_h_mth_length_squared_ff(mc_shadow_call* call) {
    const float x = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float y = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    call->r.f32 = x * x + y * y;
    return 1;
}

int mc_shadow_h_mth_cube_f(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    call->r.f32 = value * value * value;
    return 1;
}

int mc_shadow_h_mth_smoothstep(mc_shadow_call* call) {
    const double value = arg_f64(call, 0);
    call->r.f64 = value * value * value * (value * (value * 6.0 - 15.0) + 10.0);
    return 1;
}

int mc_shadow_h_mth_smoothstep_derivative(mc_shadow_call* call) {
    const double value = arg_f64(call, 0);
    call->r.f64 = 30.0 * value * value * (value - 1.0) * (value - 1.0);
    return 1;
}

int mc_shadow_h_mth_quantize(mc_shadow_call* call) {
    const double value = arg_f64(call, 0);
    const std::int32_t step = arg_i32(call, 1);
    const double scaled = value / static_cast<double>(step);
    const std::int32_t floored = value != value ? 0
        : (scaled <= -2147483648.0 ? (std::numeric_limits<std::int32_t>::min)()
           : (scaled >= 2147483647.0 ? (std::numeric_limits<std::int32_t>::max)()
                                    : mc_floor(scaled)));
    call->r.i32 = wrap_mul_i32(floored, step);
    return 1;
}

int mc_shadow_h_mth_frac_f(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    call->r.f32 = value - static_cast<float>(mth_floor_f(value));
    return 1;
}

int mc_shadow_h_mth_murmur_hash3_mixer(mc_shadow_call* call) {
    std::uint32_t value = static_cast<std::uint32_t>(arg_bits(call, 0));
    value ^= value >> 16;
    value *= 0x85EBCA6BU;  // -2048144789
    value ^= value >> 13;
    value *= 0xC2B2AE35U;  // -1028477387
    value ^= value >> 16;
    call->r.i32 = static_cast<std::int32_t>(value);
    return 1;
}

int mc_shadow_h_mth_inv_sqrt_d(mc_shadow_call* call) {
    call->r.f64 = 1.0 / std::sqrt(arg_f64(call, 0));
    return 1;
}

int mc_shadow_h_mth_inv_sqrt_f(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    call->r.f32 = static_cast<float>(1.0 / std::sqrt(static_cast<double>(value)));
    return 1;
}

int mc_shadow_h_mth_fast_inv_sqrt(mc_shadow_call* call) {
    const double value = arg_f64(call, 0);
    const double half = 0.5 * value;
    std::uint64_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    const std::int64_t raw = static_cast<std::int64_t>(bits);
    const std::int64_t approx = 6910469410427058090LL - (raw >> 1);  // arithmetic shift
    bits = static_cast<std::uint64_t>(approx);
    double estimate = 0.0;
    std::memcpy(&estimate, &bits, sizeof(estimate));
    call->r.f64 = estimate * (1.5 - half * estimate * estimate);
    return 1;
}

int mc_shadow_h_mth_fast_inv_cube_root(mc_shadow_call* call) {
    const float value = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    std::uint32_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    bits = static_cast<std::uint32_t>(1419967116 - static_cast<std::int32_t>(bits) / 3);
    float estimate = 0.0f;
    std::memcpy(&estimate, &bits, sizeof(estimate));
    for (int i = 0; i < 2; i++) {
        estimate = 0.6666667f * estimate
                   + 1.0f / (3.0f * estimate * estimate * value);
    }
    call->r.f32 = estimate;
    return 1;
}

int mc_shadow_h_mth_triangle_wave_ff(mc_shadow_call* call) {
    const float x = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 0)));
    const float y = bits_to_f32(static_cast<std::uint32_t>(arg_bits(call, 1)));
    const float quarter = y * 0.25f;
    call->r.f32 = (std::fabs(std::fmod(x, y) - y * 0.5f) - quarter) / quarter;
    return 1;
}

int mc_shadow_h_mth_equal_dd(mc_shadow_call* call) {
    call->r.z = std::fabs(arg_f64(call, 1) - arg_f64(call, 0)) < kEpsilon ? 1U : 0U;
    return 1;
}

int mc_shadow_h_mth_is_multiple_of(mc_shadow_call* call) {
    const std::int32_t value = arg_i32(call, 0);
    const std::int32_t divisor = arg_i32(call, 1);
    if (divisor == 0) {
        return fail("shadow: Mth.isMultipleOf(int, 0) throws ArithmeticException in Java; "
                    "missing: a non-zero divisor");
    }
    call->r.z = (value == (std::numeric_limits<std::int32_t>::min)() && divisor == -1)
                    ? 1U
                    : (value % divisor == 0 ? 1U : 0U);
    return 1;
}

int mc_shadow_h_mth_smallest_square_side(mc_shadow_call* call) {
    const std::int32_t value = arg_i32(call, 0);
    if (value < 0) {
        return fail_illegal_argument(
            "shadow: Mth.smallestSquareSide(%d) throws IllegalArgumentException in Java "
            "(itemCount must be greater than or equal to zero); missing: a non-negative count",
            static_cast<int>(value));
    }
    const double root = std::sqrt(static_cast<double>(value));
    const std::int32_t floored = static_cast<std::int32_t>(root);
    call->r.i32 = root > static_cast<double>(floored) ? wrap_add_i32(floored, 1) : floored;
    return 1;
}

int mc_shadow_h_mth_ceil_long(mc_shadow_call* call) {
    call->r.i64 = mth_ceil_long(arg_f64(call, 0));
    return 1;
}

int mc_shadow_h_mth_lfloor(mc_shadow_call* call) {
    call->r.i64 = java_lfloor(arg_f64(call, 0));
    return 1;
}

int mc_shadow_h_mth_chessboard_distance(mc_shadow_call* call) {
    const std::int32_t dx = wrap_sub_i32(arg_i32(call, 2), arg_i32(call, 0));
    const std::int32_t dz = wrap_sub_i32(arg_i32(call, 3), arg_i32(call, 1));
    const std::int32_t ax = mth_abs_i32(dx);
    const std::int32_t az = mth_abs_i32(dz);
    call->r.i32 = ax > az ? ax : az;
    return 1;
}

// ============================================================================
//  shadow-expand (2026-12): curated handlers for the Block/BlockState carrier,
//  Direction axis enums, and the arity 7..8 particle-effect no-ops.
//
//  Data sources (nothing is invented):
//    * BlockState.stateId / Block.blockIndex are C++ shadow-memory carrier slots
//      written by the curated handlers below from the C++ block registry
//      (native/include/mcchajian/registry/api.h, contract docs/contracts/registry-v1.md);
//    * the registry itself is generated from the real 1.21.11 block list, so
//      state<->block<->default-state conversions are the real registry data;
//    * Direction/Direction$Axis/Direction$AxisDirection are bridged enum constants:
//      the Java tree holds real enum constants, C++ only sees the ordinal and every
//      mapping table below is a replication of the real 1.21.11 javap bytecode;
//    * Level.addParticle/addAlwaysVisibleParticle have an empty real body on the
//      dedicated server (javap: `return`); the handlers validate the receiver and
//      the carried reference argument, then return success without inventing data.
// ============================================================================

// java_native sentinel: the table row exists so diagnostics can report the method as
// implemented-in-Java; the generated Java body never crosses the ABI, so a call here means a
// stale/mixed Java tree and must fail loudly rather than return a fabricated value.
int mc_shadow_h_java_native_entry(mc_shadow_call* call) {
    (void)call;
    return fail("shadow: this method is implemented in Java (java_native, 0 JNI) and is not a "
                "valid native dispatch target -- missing: call it through the generated Java "
                "shadow class (the C++ table entry is metadata only)");
}

const char* const kBlockCls = "net/minecraft/world/level/block/Block";

// Registry-state helpers: a state id / block index that is outside the generated registry is
// not the same as "air" here -- it means the carrier slot was never written by a curated
// handler, so the method fails explicitly instead of silently reading the air fallback.
int require_registry_state(std::int32_t state, const char* method, std::uint32_t* out) {
    if (state < 0 || static_cast<std::uint32_t>(state) >= mc_reg_state_count()) {
        return fail("shadow: %s got state id %d which is outside the generated block registry "
                    "(0..%u) -- missing: a BlockState shadow object produced by the dispatch "
                    "handlers (Level.getBlockState / Block.defaultBlockState / asState)",
                    method, static_cast<int>(state),
                    static_cast<unsigned>(mc_reg_state_count()));
    }
    *out = static_cast<std::uint32_t>(state);
    return 1;
}

int require_registry_block(std::int32_t block, const char* method, std::uint32_t* out) {
    if (block < 0 || static_cast<std::uint32_t>(block) >= mc_reg_block_count()) {
        return fail("shadow: %s got block index %d which is outside the generated block registry "
                    "(0..%u) -- missing: a Block shadow object produced by BlockState.getBlock()",
                    method, static_cast<int>(block),
                    static_cast<unsigned>(mc_reg_block_count()));
    }
    *out = static_cast<std::uint32_t>(block);
    return 1;
}

// BlockState.asState() -- BlockStateBase real bytecode is `return this`; the shadow carrier
// contract returns a fresh carrier object with the same stateId (documented difference: the
// real server returns the singleton BlockState, the shadow tree has no registry of live
// BlockState objects, so the carrier is copied -- the only carried datum is the state id).
int mc_shadow_h_blockstate_as_state(mc_shadow_call* call) {
    static const char* const kMethod = "BlockState.asState()";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    std::int32_t state = 0;
    if (read_i32_slot(call->self, kBlockStateCls, "stateId", &state) == 0) {
        return 0;
    }
    std::uint32_t state_id = 0U;
    if (require_registry_state(state, kMethod, &state_id) == 0) {
        return 0;
    }
    void* result = alloc_shadow_object(kBlockStateCls);
    if (result == nullptr) {
        return 0;
    }
    if (write_i32_slot(result, kBlockStateCls, "stateId", static_cast<std::int32_t>(state_id)) == 0) {
        mc_shadow_obj_free(result);
        return 0;
    }
    return return_object(call, result);
}

// Block.defaultBlockState(): the real bytecode returns the registry's default state of the
// block's state definition; C++ has the exact blockIndex -> default state table.
int mc_shadow_h_block_default_block_state(mc_shadow_call* call) {
    static const char* const kMethod = "Block.defaultBlockState()";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    std::int32_t block_index = 0;
    if (read_i32_slot(call->self, kBlockCls, "blockIndex", &block_index) == 0) {
        return 0;
    }
    std::uint32_t block = 0U;
    if (require_registry_block(block_index, kMethod, &block) == 0) {
        return 0;
    }
    const std::uint32_t state = mc_reg_block_default_state(block);
    void* result = alloc_shadow_object(kBlockStateCls);
    if (result == nullptr) {
        return 0;
    }
    if (write_i32_slot(result, kBlockStateCls, "stateId", static_cast<std::int32_t>(state)) == 0) {
        mc_shadow_obj_free(result);
        return 0;
    }
    return return_object(call, result);
}

// BlockState.getBlock(): state id -> registry block index, carried in the Block.blockIndex slot.
int mc_shadow_h_blockstate_get_block(mc_shadow_call* call) {
    static const char* const kMethod = "BlockState.getBlock()";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    std::int32_t state = 0;
    if (read_i32_slot(call->self, kBlockStateCls, "stateId", &state) == 0) {
        return 0;
    }
    std::uint32_t state_id = 0U;
    if (require_registry_state(state, kMethod, &state_id) == 0) {
        return 0;
    }
    const std::uint32_t block = mc_reg_block_of_state(state_id);
    void* result = alloc_shadow_object(kBlockCls);
    if (result == nullptr) {
        return 0;
    }
    if (write_i32_slot(result, kBlockCls, "blockIndex", static_cast<std::int32_t>(block)) == 0) {
        mc_shadow_obj_free(result);
        return 0;
    }
    return return_object(call, result);
}

// BlockState.is(Block): the real bytecode compares getBlock() by reference against the
// registry's block singleton; the shadow layer's equivalent identity is the registry block
// index carried by the Block shadow object.
int mc_shadow_h_blockstate_is(mc_shadow_call* call) {
    static const char* const kMethod = "BlockState.is(Block)";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    std::int32_t state = 0;
    if (read_i32_slot(call->self, kBlockStateCls, "stateId", &state) == 0) {
        return 0;
    }
    std::uint32_t state_id = 0U;
    if (require_registry_state(state, kMethod, &state_id) == 0) {
        return 0;
    }
    void* block_object = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kBlockCls, &block_object) == 0) {
        return 0;
    }
    std::int32_t block_index = 0;
    if (read_i32_slot(block_object, kBlockCls, "blockIndex", &block_index) == 0) {
        return 0;
    }
    std::uint32_t block = 0U;
    if (require_registry_block(block_index, kMethod, &block) == 0) {
        return 0;
    }
    call->r.z = mc_reg_block_of_state(state_id) == block ? static_cast<std::uint8_t>(1U)
                                                         : static_cast<std::uint8_t>(0U);
    return 1;
}

// ---- 第 133 轮：BlockState.is(TagKey)（tag 成员未建模 → 空标签视图，恒 false） -----------
int mc_shadow_h_blockstate_is_tag(mc_shadow_call* call) {
    static const char* const kMethod = "BlockState.is(TagKey)";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    std::int32_t state = 0;
    if (read_i32_slot(call->self, kBlockStateCls, "stateId", &state) == 0) {
        return 0;
    }
    std::uint32_t state_id = 0U;
    if (require_registry_state(state, kMethod, &state_id) == 0) {
        return 0;
    }
    void* tag_object = nullptr;
    if (require_shadow_arg(call->a0, kMethod, "net/minecraft/tags/TagKey", &tag_object) == 0) {
        return 0;
    }
    // 第 133 轮边界：block tag 数据未加载/成员关系未建模（空标签视图）；真实成员关系留给
    // 后续标签数据加载，不用硬编码名表冒充。
    call->r.z = 0;
    return 1;
}

// ---- 第 133 轮：FallingBlock.isFree(BlockState) ----------------------------------------
// 真实：state.isAir() || state.is(BlockTags.FIRE) || state.liquid() || state.canBeReplaced()。
// air/liquid 按方块名（air/cave_air/void_air；water/lava/bubble_column）；canBeReplaced 用
// 生成表 mc_reg_gen_state_replaceable（逐 state 1 bit）。FIRE 标签成员暂按空标签视图 false。
extern "C" int mc_reg_gen_state_replaceable(std::uint32_t state);

int mc_shadow_h_falling_block_is_free(mc_shadow_call* call) {
    static const char* const kMethod = "FallingBlock.isFree(BlockState)";
    void* state_object = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kBlockStateCls, &state_object) == 0) {
        return 0;
    }
    std::int32_t state = 0;
    if (read_i32_slot(state_object, kBlockStateCls, "stateId", &state) == 0) {
        return 0;
    }
    std::uint32_t state_id = 0U;
    if (require_registry_state(state, kMethod, &state_id) == 0) {
        return 0;
    }
    const std::uint32_t block = mc_reg_block_of_state(state_id);
    const char* name = mc_reg_block_name(block);
    const bool is_air = name != nullptr
            && (std::strcmp(name, "air") == 0 || std::strcmp(name, "cave_air") == 0
                || std::strcmp(name, "void_air") == 0);
    const bool is_liquid = name != nullptr
            && (std::strcmp(name, "water") == 0 || std::strcmp(name, "lava") == 0
                || std::strcmp(name, "bubble_column") == 0);
    const bool replaceable = mc_reg_gen_state_replaceable(state_id) != 0;
    const bool free = is_air || is_liquid || replaceable;
    call->r.z = free ? static_cast<std::uint8_t>(1U) : static_cast<std::uint8_t>(0U);
    return 1;
}

// ---- 第 133 轮：BlockStateBase.isRedstoneConductor(BlockGetter,BlockPos) ---------------
// 真实默认谓词 = state.isCollisionShapeFullBlock(level,pos)。运行时无 voxel 碰撞形状表，
// 以 registry 实心标志建模：SOLID（boundingBox 非空）且非 TRANSPARENT。边界：非完整立方
// 的实心形状（楼梯/台阶/栅栏等）当前按 true，透明完整立方（玻璃）按 false。
int mc_shadow_h_blockstate_is_redstone_conductor(mc_shadow_call* call) {
    static const char* const kMethod = "BlockState.isRedstoneConductor(BlockGetter,BlockPos)";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    std::int32_t state = 0;
    if (read_i32_slot(call->self, kBlockStateCls, "stateId", &state) == 0) {
        return 0;
    }
    std::uint32_t state_id = 0U;
    if (require_registry_state(state, kMethod, &state_id) == 0) {
        return 0;
    }
    void* level = nullptr;
    if (require_shadow_arg(call->a0, kMethod, "net/minecraft/world/level/BlockGetter", &level) == 0) {
        return 0;
    }
    void* position = nullptr;
    if (require_shadow_arg(call->a1, kMethod, kBlockPosCls, &position) == 0) {
        return 0;
    }
    std::int32_t xyz[3];
    if (read_int3(position, xyz) == 0) {
        return 0;
    }
    const std::uint32_t block = mc_reg_block_of_state(state_id);
    const std::uint32_t flags = mc_reg_flags(block);
    const bool full = (flags & MC_REG_FLAG_SOLID) != 0U
            && (flags & MC_REG_FLAG_TRANSPARENT) == 0U;
    call->r.z = full ? static_cast<std::uint8_t>(1U) : static_cast<std::uint8_t>(0U);
    return 1;
}

// ---- 第 133 轮：getBlockEntity(BlockPos)（无 block-entity 存储 → null） ------------------
int mc_shadow_h_level_get_block_entity(mc_shadow_call* call) {
    static const char* const kMethod = "Level.getBlockEntity(BlockPos)";
    if (require_live_receiver(call, kMethod) == 0) {
        return 0;
    }
    void* position = nullptr;
    if (require_shadow_arg(call->a0, kMethod, kBlockPosCls, &position) == 0) {
        return 0;
    }
    std::int32_t xyz[3];
    if (read_int3(position, xyz) == 0) {
        return 0;
    }
    // 运行时权威 store 仅存 block state（无 block-entity 存储/加载）：任意位置不存在
    // block entity；返回 null（hasBlockEntity=false），不伪造容器/刷怪笼/告示牌实体。
    call->r.i64 = 0;
    return 1;
}

// ---- Direction$Axis / Direction$AxisDirection (real ordinal order: X=0, Y=1, Z=2 /
//      POSITIVE=0, NEGATIVE=1) -------------------------------------------------------------
constexpr std::int32_t kAxisX = 0;
constexpr std::int32_t kAxisY = 1;
constexpr std::int32_t kAxisZ = 2;
constexpr std::int32_t kAxisDirPositive = 0;
constexpr std::int32_t kAxisDirNegative = 1;

// Direction.getAxis(): replication of the real per-constant stored `axis` field.
const std::int32_t kDirectionAxis[6] = {kAxisY, kAxisY, kAxisZ, kAxisZ, kAxisX, kAxisX};
// Direction.getAxisDirection(): real stored per-constant `axisDirection` field.
const std::int32_t kDirectionAxisDirection[6] = {kAxisDirNegative, kAxisDirPositive,
                                                kAxisDirNegative, kAxisDirPositive,
                                                kAxisDirNegative, kAxisDirPositive};
// fromAxisAndDirection(axis, axisDirection) table: [axisOrdinal][axisDirectionOrdinal].
const std::int32_t kFromAxisAndDirection[3][2] = {{5, 4}, {1, 0}, {3, 2}};
// get(axisDirection, axis) table: [axisDirectionOrdinal][axisOrdinal] (real VALUES loop order).
const std::int32_t kByAxisDirectionAndAxis[2][3] = {{5, 1, 3}, {4, 0, 2}};

int require_axis_receiver(mc_shadow_call* call, const char* method, std::int32_t* ordinal) {
    if (require_enum_receiver(call, method, ordinal) == 0) {
        return 0;
    }
    if (*ordinal < 0 || *ordinal > 2) {
        return fail("shadow: %s got axis ordinal %d outside 0..2; missing: a Direction$Axis "
                    "constant of this dispatch table generation",
                    method, static_cast<int>(*ordinal));
    }
    return 1;
}

int mc_shadow_h_direction_get_axis(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_ordinal(call, "Direction.getAxis()", &ordinal) == 0) {
        return 0;
    }
    return return_enum_ordinal(call, kDirectionAxis[ordinal]);
}

int mc_shadow_h_direction_get_axis_direction(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (direction_ordinal(call, "Direction.getAxisDirection()", &ordinal) == 0) {
        return 0;
    }
    return return_enum_ordinal(call, kDirectionAxisDirection[ordinal]);
}

// Direction.fromAxisAndDirection(Axis, AxisDirection): static pure lookup, real MatchException
// on an invalid axis becomes an explicit IllegalArgumentException naming the ordinals.
int mc_shadow_h_direction_from_axis_and_direction(mc_shadow_call* call) {
    const std::int32_t axis = arg_i32(call, 0);
    const std::int32_t direction = arg_i32(call, 1);
    if (axis < 0 || axis > 2) {
        return fail_illegal_argument("shadow: Direction.fromAxisAndDirection got axis ordinal %d "
                                     "outside 0..2 -- missing: a bridged Direction$Axis constant",
                                     static_cast<int>(axis));
    }
    if (direction < kAxisDirPositive || direction > kAxisDirNegative) {
        return fail_illegal_argument("shadow: Direction.fromAxisAndDirection got axis-direction "
                                     "ordinal %d outside 0..1 -- missing: a bridged "
                                     "Direction$AxisDirection constant",
                                     static_cast<int>(direction));
    }
    return return_enum_ordinal(call, kFromAxisAndDirection[axis][direction]);
}

// Direction.get(AxisDirection, Axis): real bytecode scans VALUES in declaration order and
// returns the first constant with that (axisDirection, axis) pair; the pair is unique.
int mc_shadow_h_direction_get_axis_dir_axis(mc_shadow_call* call) {
    const std::int32_t direction = arg_i32(call, 0);
    const std::int32_t axis = arg_i32(call, 1);
    if (direction < kAxisDirPositive || direction > kAxisDirNegative) {
        return fail_illegal_argument("shadow: Direction.get(AxisDirection, Axis) got axis-direction "
                                     "ordinal %d outside 0..1 -- missing: a bridged "
                                     "Direction$AxisDirection constant",
                                     static_cast<int>(direction));
    }
    if (axis < 0 || axis > 2) {
        return fail_illegal_argument("shadow: Direction.get(AxisDirection, Axis) got axis ordinal "
                                     "%d outside 0..2 -- missing: a bridged Direction$Axis constant",
                                     static_cast<int>(axis));
    }
    return return_enum_ordinal(call, kByAxisDirectionAndAxis[direction][axis]);
}

int mc_shadow_h_axis_is_vertical(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_receiver(call, "Direction$Axis.isVertical()", &ordinal) == 0) {
        return 0;
    }
    call->r.z = ordinal == kAxisY ? static_cast<std::uint8_t>(1U)
                                  : static_cast<std::uint8_t>(0U);
    return 1;
}

int mc_shadow_h_axis_is_horizontal(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_receiver(call, "Direction$Axis.isHorizontal()", &ordinal) == 0) {
        return 0;
    }
    call->r.z = (ordinal == kAxisX || ordinal == kAxisZ) ? static_cast<std::uint8_t>(1U)
                                                         : static_cast<std::uint8_t>(0U);
    return 1;
}

int require_axis_direction_receiver(mc_shadow_call* call, const char* method,
                                    std::int32_t* ordinal) {
    if (require_enum_receiver(call, method, ordinal) == 0) {
        return 0;
    }
    if (*ordinal < kAxisDirPositive || *ordinal > kAxisDirNegative) {
        return fail("shadow: %s got axis-direction ordinal %d outside 0..1; missing: a "
                    "Direction$AxisDirection constant of this dispatch table generation",
                    method, static_cast<int>(*ordinal));
    }
    return 1;
}

// Direction$Axis.choose(...): the real anonymous constant bodies (javap: Direction$Axis$1/2/3)
// return the component of their own axis (X -> first, Y -> second, Z -> third argument); the
// bridged enum dispatches on the receiver ordinal and does exactly that.
int mc_shadow_h_axis_choose_iii(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_receiver(call, "Direction$Axis.choose(int,int,int)", &ordinal) == 0) {
        return 0;
    }
    call->r.i32 = arg_i32(call, ordinal);
    return 1;
}

int mc_shadow_h_axis_choose_ddd(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_receiver(call, "Direction$Axis.choose(double,double,double)", &ordinal) == 0) {
        return 0;
    }
    call->r.f64 = arg_f64(call, ordinal);
    return 1;
}

int mc_shadow_h_axis_choose_zzz(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_receiver(call, "Direction$Axis.choose(boolean,boolean,boolean)", &ordinal) == 0) {
        return 0;
    }
    call->r.z = arg_bits(call, ordinal) != 0U ? static_cast<std::uint8_t>(1U)
                                             : static_cast<std::uint8_t>(0U);
    return 1;
}

// Direction$Axis.getPositive/getNegative: real anonymous bodies return EAST/UP/SOUTH and
// WEST/DOWN/NORTH respectively for X/Y/Z.
const std::int32_t kAxisPositive[3] = {5, 1, 3};
const std::int32_t kAxisNegative[3] = {4, 0, 2};

int mc_shadow_h_axis_get_positive(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_receiver(call, "Direction$Axis.getPositive()", &ordinal) == 0) {
        return 0;
    }
    return return_enum_ordinal(call, kAxisPositive[ordinal]);
}

int mc_shadow_h_axis_get_negative(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_receiver(call, "Direction$Axis.getNegative()", &ordinal) == 0) {
        return 0;
    }
    return return_enum_ordinal(call, kAxisNegative[ordinal]);
}

// Direction$Axis.test(Direction): real body is `direction.getAxis() == this`.
int mc_shadow_h_axis_test(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_receiver(call, "Direction$Axis.test(Direction)", &ordinal) == 0) {
        return 0;
    }
    const std::int32_t direction = arg_i32(call, 0);
    if (direction < 0 || direction > 5) {
        return fail_illegal_argument("shadow: Direction$Axis.test(Direction) got direction ordinal "
                                     "%d outside 0..5 -- missing: a Direction constant",
                                     static_cast<int>(direction));
    }
    call->r.z = kDirectionAxis[direction] == ordinal ? static_cast<std::uint8_t>(1U)
                                                     : static_cast<std::uint8_t>(0U);
    return 1;
}

// Direction$AxisDirection.getStep(): real stored `step` field (POSITIVE=1, NEGATIVE=-1).
int mc_shadow_h_axisdirection_get_step(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_direction_receiver(call, "Direction$AxisDirection.getStep()", &ordinal) == 0) {
        return 0;
    }
    call->r.i32 = ordinal == kAxisDirPositive ? 1 : -1;
    return 1;
}

// Direction$AxisDirection.opposite(): POSITIVE <-> NEGATIVE.
int mc_shadow_h_axisdirection_opposite(mc_shadow_call* call) {
    std::int32_t ordinal = 0;
    if (require_axis_direction_receiver(call, "Direction$AxisDirection.opposite()", &ordinal) == 0) {
        return 0;
    }
    return return_enum_ordinal(call, 1 - ordinal);
}

// ---- Level.addParticle / addAlwaysVisibleParticle (arity 7 and 8) ------------------------
//
// Real bytecode on the dedicated server is exactly `return` (Level is the base class; only the
// client subclass renders particles).  The handlers validate the receiver and the carried
// ParticleOptions shadow object, then report success -- a no-op that matches the real body.
// The reference parameter is a generated interface type, so C++ only validates that it is a
// live shadow object; the particle payload is intentionally not inspected (the real body does
// not inspect it either).
int particle_no_op(mc_shadow_call* call, const char* method) {
    if (require_live_receiver(call, method) == 0) {
        return 0;
    }
    if (call->a0 == 0U) {
        return fail("shadow: %s got a null ParticleOptions reference -- missing: a live shadow "
                    "object implementing the generated ParticleOptions interface",
                    method);
    }
    void* particle = reinterpret_cast<void*>(static_cast<std::uintptr_t>(call->a0));
    if (mc_shadow_obj_owned(particle) == 0) {
        return fail("shadow: %s got a ParticleOptions pointer that is not a live C++ shadow "
                    "object -- missing: a shadow object of the generated tree",
                    method);
    }
    return 1;
}

int mc_shadow_h_level_add_particle(mc_shadow_call* call) {
    return particle_no_op(call, "Level.addParticle(ParticleOptions,DDDDDD)V");
}

int mc_shadow_h_level_add_always_visible_particle(mc_shadow_call* call) {
    return particle_no_op(call, "Level.addAlwaysVisibleParticle(ParticleOptions,DDDDDD)V");
}

int mc_shadow_h_level_add_always_visible_particle_z(mc_shadow_call* call) {
    return particle_no_op(call, "Level.addAlwaysVisibleParticle(ParticleOptions,Z,DDDDDD)V");
}

#endif  // MC_SHADOW_HAVE_TABLE

// ------------------------------------------------------------------ C API

extern "C" {

const char* mc_shadow_dispatch_last_error(void) {
    return g_error;
}

uint64_t mc_shadow_dispatch_table_fingerprint(void) {
    return static_cast<uint64_t>(MC_SHADOW_TABLE_FINGERPRINT);
}

uint32_t mc_shadow_dispatch_table_size(void) {
    return static_cast<uint32_t>(MC_SHADOW_TABLE_COUNT);
}

uint32_t mc_shadow_dispatch_implemented_count(void) {
    return implemented_count();
}

uint32_t mc_shadow_dispatch_cpp_handler_count(void) {
    return cpp_handler_count();
}

uint32_t mc_shadow_dispatch_java_native_count(void) {
    return java_native_count();
}

#if !MC_SHADOW_HAVE_TABLE
// No generated table in this workspace: the generated definition does not exist, so the public
// entry point still has to exist and honestly refuse every id.
int mc_shadow_dispatch_find(uint32_t /*method_id*/) {
    return -1;
}
#endif

uint32_t mc_shadow_dispatch_sig_hash(uint32_t method_id) {
    const auto* entry = find_entry(method_id);
    return entry == nullptr ? 0U : entry->sig_hash;
}

uint32_t mc_shadow_dispatch_implemented_id(uint32_t ordinal) {
    std::uint32_t seen = 0;
    for (unsigned i = 0; i < MC_SHADOW_TABLE_COUNT; ++i) {
        if (mc_shadow_dispatch_table[i].fn == nullptr) {
            continue;
        }
        if (seen == ordinal) {
            return mc_shadow_dispatch_table[i].id;
        }
        ++seen;
    }
    return 0U;
}

int mc_shadow_dispatch_bind_entity(void* shadow_obj, uint32_t entity_slot) {
    return bind_entity(shadow_obj, entity_slot);
}

uint64_t mc_shadow_layout_fingerprint(void) {
    return static_cast<uint64_t>(MC_SHADOW_LAYOUT_FINGERPRINT);
}

uint32_t mc_shadow_layout_cell_count(void) {
    return static_cast<uint32_t>(MC_SHADOW_LAYOUT_INSTANCE_COUNT + MC_SHADOW_LAYOUT_STATIC_COUNT);
}

uint32_t mc_shadow_layout_class_count(void) {
    return static_cast<uint32_t>(MC_SHADOW_LAYOUT_CLASS_COUNT);
}

int mc_shadow_layout_lookup(const char* cls, const char* member, uint32_t* offset_out,
                            uint32_t* width_out, int* is_ref_out) {
    if (cls == nullptr || member == nullptr) {
        return 0;
    }
    const mc_shadow_layout_cell* cell = mc_shadow_layout_find(cls, member);
    if (cell == nullptr) {
        return 0;
    }
    if (offset_out != nullptr) {
        *offset_out = cell->offset;
    }
    if (width_out != nullptr) {
        *width_out = cell->width;
    }
    if (is_ref_out != nullptr) {
        *is_ref_out = cell->is_ref != 0U ? 1 : 0;
    }
    return 1;
}

uint32_t mc_shadow_layout_object_bytes(const char* cls) {
    return cls == nullptr ? 0U : mc_shadow_layout_instance_bytes(cls);
}

int mc_shadow_dispatch_unbind_entity(void* shadow_obj) {
    return unbind_entity(shadow_obj);
}

int mc_shadow_dispatch_bind_worldtime(mc_worldtime* wt) {
    if (wt == nullptr) {
        return fail("shadow: bindWorldtime got a null mc_worldtime pointer; missing: the host's "
                    "world-time state machine instance");
    }
    g_shadow_worldtime.store(wt, std::memory_order_release);
    return 1;
}

int mc_shadow_dispatch_unbind_worldtime(void) {
    g_shadow_worldtime.store(nullptr, std::memory_order_release);
    return 1;
}

}  // extern "C"

// ------------------------------------------------------------------ JNI entry points
//
// Symbol names follow JNI mangling for package gen_nms.shadow
// (Java_gen_1nms_shadow_ShadowDispatch_...), so the natives resolve through RegisterNatives
// (host authority path) and through plain System.load() of the bridge (standalone mod path).

extern "C" {

JNIEXPORT jbyte JNICALL Java_gen_1nms_shadow_ShadowDispatch_nI8(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('B', static_cast<jbyte>(call.r.i8), 0)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nI8", 0)
}

JNIEXPORT jshort JNICALL Java_gen_1nms_shadow_ShadowDispatch_nI16(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('S', static_cast<jshort>(call.r.i16), 0)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nI16", 0)
}

JNIEXPORT jint JNICALL Java_gen_1nms_shadow_ShadowDispatch_nI32(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('I', static_cast<jint>(call.r.i32), 0)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nI32", 0)
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowDispatch_nI64(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('J', static_cast<jlong>(call.r.i64), 0)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nI64", 0)
}

JNIEXPORT jfloat JNICALL Java_gen_1nms_shadow_ShadowDispatch_nF32(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('F', static_cast<jfloat>(call.r.f32), 0.0f)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nF32", 0.0f)
}

JNIEXPORT jdouble JNICALL Java_gen_1nms_shadow_ShadowDispatch_nF64(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('D', static_cast<jdouble>(call.r.f64), 0.0)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nF64", 0.0)
}

JNIEXPORT jboolean JNICALL Java_gen_1nms_shadow_ShadowDispatch_nZ(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('Z', call.r.z != 0U ? JNI_TRUE : JNI_FALSE, JNI_FALSE)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nZ", JNI_FALSE)
}

JNIEXPORT jchar JNICALL Java_gen_1nms_shadow_ShadowDispatch_nC(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('C', static_cast<jchar>(call.r.c), 0)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nC", 0)
}

JNIEXPORT void JNICALL Java_gen_1nms_shadow_ShadowDispatch_nV(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    mc_shadow_call call{};
    const mc_shadow_fn fn =
        prepare_call(env, method_id, sig_hash, 'V', self_ptr, a0, a1, &call);
    if (fn == nullptr) {
        return;
    }
    if (fn(&call) == 0) {
        throw_handler_failure(env);
    }
    MC_SHADOW_JNI_GUARD_END_VOID(env, "Java_gen_1nms_shadow_ShadowDispatch_nV")
}

// Reference return: the handler stores a freshly allocated shadow-object pointer in r.i64
// (0 = null).  The descriptor character of a reference return is 'L'.
JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowDispatch_nRef(
    JNIEnv* env, jclass, jint method_id, jint sig_hash, jlong self_ptr, jlong a0, jlong a1) {
    MC_SHADOW_JNI_GUARD_BEGIN
    MC_SHADOW_DISPATCH_VALUE('L', static_cast<jlong>(call.r.i64), 0)
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nRef", 0)
}

// ---- ABI v3 (append-only): generic arity entry points, 0..6 parameters -------------------
//
// The generated Java body calls these with the exact arity; the native side validates the
// return kind character (including 'E' = enum ordinal) exactly like the legacy entries, then
// returns the raw 64-bit union bits which the typed Java wrapper converts.  nCallE carries a
// bridged enum receiver as its ordinal (the C++ side never materialises an enum instance).
JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowDispatch_nCall(
    JNIEnv* env, jclass, jint ret_code, jint method_id, jint sig_hash, jlong self_ptr,
    jlong a0, jlong a1, jlong a2, jlong a3, jlong a4, jlong a5) {
    MC_SHADOW_JNI_GUARD_BEGIN
    const jlong args[8] = {a0, a1, a2, a3, a4, a5, 0, 0};
    mc_shadow_call call{};
    const mc_shadow_fn fn =
        prepare_call_ex(env, method_id, sig_hash, static_cast<char>(ret_code), self_ptr, 0U,
                        args, &call);
    if (fn == nullptr) {
        return 0;
    }
    if (fn(&call) == 0) {
        throw_handler_failure(env);
        return 0;
    }
    return static_cast<jlong>(call.r.i64);
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nCall", 0)
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowDispatch_nCallE(
    JNIEnv* env, jclass, jint ret_code, jint method_id, jint sig_hash, jint self_ordinal,
    jlong a0, jlong a1, jlong a2, jlong a3, jlong a4, jlong a5) {
    MC_SHADOW_JNI_GUARD_BEGIN
    const jlong args[8] = {a0, a1, a2, a3, a4, a5, 0, 0};
    mc_shadow_call call{};
    const mc_shadow_fn fn =
        prepare_call_ex(env, method_id, sig_hash, static_cast<char>(ret_code), 0, self_ordinal,
                        args, &call);
    if (fn == nullptr) {
        return 0;
    }
    if (fn(&call) == 0) {
        throw_handler_failure(env);
        return 0;
    }
    return static_cast<jlong>(call.r.i64);
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nCallE", 0)
}

// Appended ABI v3 arity 7..8 entry points (append-only over the 6-slot nCall/nCallE above).
JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowDispatch_nCall8(
    JNIEnv* env, jclass, jint ret_code, jint method_id, jint sig_hash, jlong self_ptr,
    jlong a0, jlong a1, jlong a2, jlong a3, jlong a4, jlong a5, jlong a6, jlong a7) {
    MC_SHADOW_JNI_GUARD_BEGIN
    const jlong args[8] = {a0, a1, a2, a3, a4, a5, a6, a7};
    mc_shadow_call call{};
    const mc_shadow_fn fn =
        prepare_call_ex(env, method_id, sig_hash, static_cast<char>(ret_code), self_ptr, 0U,
                        args, &call);
    if (fn == nullptr) {
        return 0;
    }
    if (fn(&call) == 0) {
        throw_handler_failure(env);
        return 0;
    }
    return static_cast<jlong>(call.r.i64);
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nCall8", 0)
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowDispatch_nCallE8(
    JNIEnv* env, jclass, jint ret_code, jint method_id, jint sig_hash, jint self_ordinal,
    jlong a0, jlong a1, jlong a2, jlong a3, jlong a4, jlong a5, jlong a6, jlong a7) {
    MC_SHADOW_JNI_GUARD_BEGIN
    const jlong args[8] = {a0, a1, a2, a3, a4, a5, a6, a7};
    mc_shadow_call call{};
    const mc_shadow_fn fn =
        prepare_call_ex(env, method_id, sig_hash, static_cast<char>(ret_code), 0, self_ordinal,
                        args, &call);
    if (fn == nullptr) {
        return 0;
    }
    if (fn(&call) == 0) {
        throw_handler_failure(env);
        return 0;
    }
    return static_cast<jlong>(call.r.i64);
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nCallE8", 0)
}

JNIEXPORT void JNICALL Java_gen_1nms_shadow_ShadowDispatch_nBindEntity(JNIEnv* env, jclass,
                                                                       jlong shadow_ptr,
                                                                       jint entity_slot) {
    MC_SHADOW_JNI_GUARD_BEGIN
    if (mc_shadow_dispatch_bind_entity(
            reinterpret_cast<void*>(static_cast<std::uintptr_t>(shadow_ptr)),
            static_cast<std::uint32_t>(entity_slot)) == 0) {
        throw_java(env, "java/lang/IllegalArgumentException", g_error);
    }
    MC_SHADOW_JNI_GUARD_END_VOID(env, "Java_gen_1nms_shadow_ShadowDispatch_nBindEntity")
}

JNIEXPORT void JNICALL Java_gen_1nms_shadow_ShadowDispatch_nUnbindEntity(JNIEnv* env, jclass,
                                                                         jlong shadow_ptr) {
    MC_SHADOW_JNI_GUARD_BEGIN
    if (mc_shadow_dispatch_unbind_entity(
            reinterpret_cast<void*>(static_cast<std::uintptr_t>(shadow_ptr))) == 0) {
        throw_java(env, "java/lang/IllegalArgumentException", g_error);
    }
    MC_SHADOW_JNI_GUARD_END_VOID(env, "Java_gen_1nms_shadow_ShadowDispatch_nUnbindEntity")
}

JNIEXPORT jint JNICALL Java_gen_1nms_shadow_ShadowDispatch_nSigHashOf(JNIEnv* env, jclass,
                                                                      jint method_id) {
    MC_SHADOW_JNI_GUARD_BEGIN
    return static_cast<jint>(mc_shadow_dispatch_sig_hash(static_cast<uint32_t>(method_id)));
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nSigHashOf", 0)
}

JNIEXPORT jlong JNICALL Java_gen_1nms_shadow_ShadowDispatch_nTableFingerprint(JNIEnv* env, jclass) {
    MC_SHADOW_JNI_GUARD_BEGIN
    return static_cast<jlong>(mc_shadow_dispatch_table_fingerprint());
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nTableFingerprint", 0)
}

JNIEXPORT jint JNICALL Java_gen_1nms_shadow_ShadowDispatch_nTableSize(JNIEnv* env, jclass) {
    MC_SHADOW_JNI_GUARD_BEGIN
    return static_cast<jint>(mc_shadow_dispatch_table_size());
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nTableSize", 0)
}

JNIEXPORT jint JNICALL Java_gen_1nms_shadow_ShadowDispatch_nImplementedCount(JNIEnv* env, jclass) {
    MC_SHADOW_JNI_GUARD_BEGIN
    return static_cast<jint>(mc_shadow_dispatch_implemented_count());
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nImplementedCount", 0)
}

JNIEXPORT jint JNICALL Java_gen_1nms_shadow_ShadowDispatch_nCppHandlerCount(JNIEnv* env, jclass) {
    MC_SHADOW_JNI_GUARD_BEGIN
    return static_cast<jint>(mc_shadow_dispatch_cpp_handler_count());
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nCppHandlerCount", 0)
}

JNIEXPORT jint JNICALL Java_gen_1nms_shadow_ShadowDispatch_nJavaNativeCount(JNIEnv* env, jclass) {
    MC_SHADOW_JNI_GUARD_BEGIN
    return static_cast<jint>(mc_shadow_dispatch_java_native_count());
    MC_SHADOW_JNI_GUARD_END(env, "Java_gen_1nms_shadow_ShadowDispatch_nJavaNativeCount", 0)
}

int mc_shadow_dispatch_bind_jni(JNIEnv* env) {
    if (env == nullptr) {
        return -1;
    }
    static const JNINativeMethod kDispatchNatives[] = {
        {const_cast<char*>("nI8"), const_cast<char*>("(IIJJJ)B"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nI8)},
        {const_cast<char*>("nI16"), const_cast<char*>("(IIJJJ)S"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nI16)},
        {const_cast<char*>("nI32"), const_cast<char*>("(IIJJJ)I"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nI32)},
        {const_cast<char*>("nI64"), const_cast<char*>("(IIJJJ)J"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nI64)},
        {const_cast<char*>("nF32"), const_cast<char*>("(IIJJJ)F"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nF32)},
        {const_cast<char*>("nF64"), const_cast<char*>("(IIJJJ)D"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nF64)},
        {const_cast<char*>("nZ"), const_cast<char*>("(IIJJJ)Z"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nZ)},
        {const_cast<char*>("nC"), const_cast<char*>("(IIJJJ)C"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nC)},
        {const_cast<char*>("nV"), const_cast<char*>("(IIJJJ)V"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nV)},
        {const_cast<char*>("nRef"), const_cast<char*>("(IIJJJ)J"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nRef)},
        {const_cast<char*>("nCall"), const_cast<char*>("(IIIJJJJJJJ)J"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nCall)},
        {const_cast<char*>("nCallE"), const_cast<char*>("(IIIIJJJJJJ)J"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nCallE)},
        {const_cast<char*>("nCall8"), const_cast<char*>("(IIIJJJJJJJJJ)J"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nCall8)},
        {const_cast<char*>("nCallE8"), const_cast<char*>("(IIIIJJJJJJJJ)J"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nCallE8)},
        {const_cast<char*>("nBindEntity"), const_cast<char*>("(JI)V"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nBindEntity)},
        {const_cast<char*>("nUnbindEntity"), const_cast<char*>("(J)V"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nUnbindEntity)},
        {const_cast<char*>("nSigHashOf"), const_cast<char*>("(I)I"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nSigHashOf)},
        {const_cast<char*>("nTableFingerprint"), const_cast<char*>("()J"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nTableFingerprint)},
        {const_cast<char*>("nTableSize"), const_cast<char*>("()I"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nTableSize)},
        {const_cast<char*>("nImplementedCount"), const_cast<char*>("()I"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nImplementedCount)},
        {const_cast<char*>("nCppHandlerCount"), const_cast<char*>("()I"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nCppHandlerCount)},
        {const_cast<char*>("nJavaNativeCount"), const_cast<char*>("()I"),
         to_jni_fn(&Java_gen_1nms_shadow_ShadowDispatch_nJavaNativeCount)},
    };
    jclass local = env->FindClass("gen_nms/shadow/ShadowDispatch");
    if (local == nullptr) {
        env->ExceptionClear();
        return 0;
    }
    const jint total =
        static_cast<jint>(sizeof(kDispatchNatives) / sizeof(kDispatchNatives[0]));
    const jint rc = env->RegisterNatives(local, kDispatchNatives, total);
    env->DeleteLocalRef(local);
    if (rc != JNI_OK) {
        return -1;
    }
    return static_cast<int>(total);
}

}  // extern "C"
