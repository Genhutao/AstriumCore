// ============================================================================
//  HostShadowDispatch — embedding-host E2E harness for the C-category shadow
//  method dispatch table (M-A shadow layer, dispatch ABI v3).
//
//  Why this exists: the C++ side that the generated Java calls (the generated
//  dispatch table + curated handlers inside the PRODUCTION bridge) needs a real
//  host: a real bridge with a real tick, a real entity pool, and a JVM that
//  loads the generated shadow classes.  The harness reproduces exactly that:
//
//    * links the selected product bridge build (Debug by default; no test copy
//      of the dispatch table or the handlers);
//    * creates the bridge, sets it current and calls mc_bridge_begin_tick(tick)
//      so Level.getGameTime() has a real host tick to return;
//    * spawns real entities in the C++ entity pool so Entity.getX/Y/Z() has
//      real coordinates (the Java driver binds the shadow object to the slot);
//    * two binding modes:
//        host : the harness calls mc_shadow_dispatch_bind_jni() (RegisterNatives,
//               host-authority path);
//        load : no registration; the generated ShadowDispatch binds itself via
//               System.load of -Dmcchajian.shadow.library (standalone mod path);
//    * calls DispatchDriver.run(...) for two different host ticks/entities and
//      benchmarks the O(1) table lookup (C++ side, no JNI) with QPC.
//
//  Usage:
//    HostShadowDispatch.exe <classesCp> <bridgeDll> <host|load> [<tableFpHex> <layoutFpHex>]
// ============================================================================
#define NOMINMAX
#define _CRT_SECURE_NO_WARNINGS  // std::getenv is fine for a read-only test harness path
#include <windows.h>

#include <jni.h>

#include <algorithm>
#include <cstdarg>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "entitypool.h"
#include "mcchajian/bridge/abi.h"
#include "mcchajian/registry/api.h"
#include "shadowdispatch.h"
#include "shadowmem.h"
#include "store.h"
#include "worldtime.h"

namespace {

int g_pass = 0;
int g_fail = 0;

void check(bool condition, const std::string& label, const std::string& detail = std::string()) {
    std::string line = condition ? "PASS " : "FAIL ";
    line += label;
    if (!detail.empty()) {
        line += " [";
        line += detail;
        line += "]";
    }
    if (condition) {
        ++g_pass;
    } else {
        ++g_fail;
    }
    std::printf("%s\n", line.c_str());
    std::fflush(stdout);
}

std::string format(const char* pattern, ...) {
    char buffer[1024];
    va_list args;
    va_start(args, pattern);
    std::vsnprintf(buffer, sizeof(buffer), pattern, args);
    va_end(args);
    return std::string(buffer);
}

// ---------------------------------------------------------------- JVM boot

struct Jvm {
    JavaVM* vm = nullptr;
    JNIEnv* env = nullptr;

    ~Jvm() {
        if (vm != nullptr) {
            vm->DestroyJavaVM();
        }
        vm = nullptr;
        env = nullptr;
    }

    bool create(const std::string& classpath, const std::vector<std::string>& props,
            std::string& error) {
        const std::string jvm_path = locate_jvm_dll();
        if (jvm_path.empty()) {
            error = "jvm.dll not found (checked JAVA_HOME and PATH java.exe)";
            return false;
        }
        HMODULE module =
            ::LoadLibraryExA(jvm_path.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
        if (module == nullptr) {
            error = "LoadLibrary(" + jvm_path + ") failed: " +
                    std::to_string(static_cast<long>(::GetLastError()));
            return false;
        }
        FARPROC proc = ::GetProcAddress(module, "JNI_CreateJavaVM");
        if (proc == nullptr) {
            error = "JNI_CreateJavaVM missing from " + jvm_path;
            return false;
        }
        using CreateJavaVmFn = jint(JNICALL*)(JavaVM**, void**, void*);
        CreateJavaVmFn create_vm = nullptr;
        static_assert(sizeof(create_vm) == sizeof(proc), "function pointer size mismatch");
        std::memcpy(&create_vm, &proc, sizeof(create_vm));

        std::vector<std::string> option_strings;
        option_strings.push_back("-Djava.class.path=" + classpath);
        option_strings.push_back("-Xmx256m");
        option_strings.push_back("-Dfile.encoding=UTF-8");
        option_strings.push_back("-Dstdout.encoding=UTF-8");
        option_strings.push_back("-Dstderr.encoding=UTF-8");
        for (const std::string& prop : props) {
            option_strings.push_back(prop);
        }
        std::vector<JavaVMOption> options(option_strings.size());
        for (std::size_t i = 0; i < option_strings.size(); ++i) {
            options[i].optionString = const_cast<char*>(option_strings[i].c_str());
            options[i].extraInfo = nullptr;
        }
        JavaVMInitArgs args{};
        args.version = JNI_VERSION_1_8;
        args.nOptions = static_cast<jint>(options.size());
        args.options = options.data();
        args.ignoreUnrecognized = JNI_FALSE;

        const jint rc = create_vm(&vm, reinterpret_cast<void**>(&env), &args);
        if (rc != JNI_OK || env == nullptr) {
            error = "JNI_CreateJavaVM failed: rc=" + std::to_string(static_cast<int>(rc));
            vm = nullptr;
            env = nullptr;
            return false;
        }
        return true;
    }

private:
    static bool file_exists(const std::string& path) {
        const DWORD attributes = ::GetFileAttributesA(path.c_str());
        return attributes != INVALID_FILE_ATTRIBUTES &&
               (attributes & FILE_ATTRIBUTE_DIRECTORY) == 0;
    }

    static std::string locate_jvm_dll() {
        char buffer[4096] = {};
        const DWORD length =
            ::GetEnvironmentVariableA("JAVA_HOME", buffer, static_cast<DWORD>(sizeof(buffer)));
        if (length > 0 && static_cast<std::size_t>(length) < sizeof(buffer)) {
            std::string home(buffer, static_cast<std::size_t>(length));
            while (!home.empty() && (home.back() == '\\' || home.back() == '/')) {
                home.pop_back();
            }
            for (const char* relative :
                 {"\\bin\\server\\jvm.dll", "\\jre\\bin\\server\\jvm.dll", "\\bin\\client\\jvm.dll"}) {
                const std::string candidate = home + relative;
                if (file_exists(candidate)) {
                    return candidate;
                }
            }
        }
        char found[4096] = {};
        char* file_part = nullptr;
        const DWORD count = ::SearchPathA(nullptr, "java.exe", nullptr,
                                          static_cast<DWORD>(sizeof(found)), found, &file_part);
        if (count > 0 && static_cast<std::size_t>(count) < sizeof(found)) {
            const std::string exe(found);
            const std::size_t slash = exe.find_last_of("\\/");
            if (slash != std::string::npos) {
                const std::string bin = exe.substr(0, slash);
                for (const char* relative : {"\\server\\jvm.dll", "\\client\\jvm.dll"}) {
                    const std::string candidate = bin + relative;
                    if (file_exists(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return std::string();
    }
};

bool describe_pending(JNIEnv* env, const char* context) {
    if (env->ExceptionCheck() != JNI_TRUE) {
        return false;
    }
    std::printf("[jni ] %s\n", context);
    env->ExceptionDescribe();
    env->ExceptionClear();
    return true;
}

// Test-only query of the exact allocation. A pool-wide free counter can move
// when the JVM Cleaner handles unrelated objects during either driver run.
jboolean JNICALL test_shadow_object_live(JNIEnv*, jclass, jlong ptr) {
    return mc_shadow_obj_owned(reinterpret_cast<const void*>(static_cast<std::uintptr_t>(ptr)))
        ? JNI_TRUE : JNI_FALSE;
}

bool bind_test_natives(JNIEnv* env) {
    jclass cls = env->FindClass("DispatchDriver");
    if (cls == nullptr) {
        describe_pending(env, "FindClass(DispatchDriver) failed (classpath missing the driver)");
        return false;
    }
    JNINativeMethod method = {const_cast<char*>("nShadowObjectLive"), const_cast<char*>("(J)Z"),
                             reinterpret_cast<void*>(&test_shadow_object_live)};
    const jint rc = env->RegisterNatives(cls, &method, 1);
    env->DeleteLocalRef(cls);
    const bool exception = describe_pending(env, "RegisterNatives(DispatchDriver) failed");
    return rc == JNI_OK && !exception;
}

// Run DispatchDriver.run(...) and return the number of Java-side failures, or -1 when the driver
// could not be invoked.  The extra arguments are the real C++ world data the expanded curated
// handlers must reproduce: the host day_time, the spawned entity id, and the loaded/empty chunk
// coordinates of the C++ chunk store.
int run_driver(JNIEnv* env, std::int64_t tick, int slot, double x, double y, double z,
               std::int64_t day_time, int entity_id, int loaded_cx, int loaded_cz, int empty_cx,
               int empty_cz, int other_slot, int block_x, int block_y, int block_z,
               int state_id, int block_index, int default_state_id) {
    jclass cls = env->FindClass("DispatchDriver");
    if (cls == nullptr) {
        describe_pending(env, "FindClass(DispatchDriver) failed (classpath missing the driver)");
        return -1;
    }
    jmethodID method = env->GetStaticMethodID(cls, "run", "(JIDDDJIIIIIIIIIIII)I");
    if (method == nullptr) {
        describe_pending(env, "GetStaticMethodID(DispatchDriver.run) failed");
        env->DeleteLocalRef(cls);
        return -1;
    }
    const jint failures = env->CallStaticIntMethod(
        cls, method, static_cast<jlong>(tick), static_cast<jint>(slot), static_cast<jdouble>(x),
        static_cast<jdouble>(y), static_cast<jdouble>(z), static_cast<jlong>(day_time),
        static_cast<jint>(entity_id), static_cast<jint>(loaded_cx), static_cast<jint>(loaded_cz),
        static_cast<jint>(empty_cx), static_cast<jint>(empty_cz),
        static_cast<jint>(other_slot), static_cast<jint>(block_x), static_cast<jint>(block_y),
        static_cast<jint>(block_z), static_cast<jint>(state_id),
        static_cast<jint>(block_index), static_cast<jint>(default_state_id));
    env->DeleteLocalRef(cls);
    if (describe_pending(env, "DispatchDriver.run threw")) {
        return -1;
    }
    return static_cast<int>(failures);
}

// Reads the u32 id of an entity-pool slot (frozen layout: 48-byte slots, id at +0).
std::uint32_t entity_pool_id(int slot) {
    const void* pool = mc_entity_pool();
    if (pool == nullptr || slot < 0) {
        return 0U;
    }
    std::uint32_t id = 0U;
    std::memcpy(&id, static_cast<const unsigned char*>(pool)
                         + static_cast<std::size_t>(slot) * 48U,
                sizeof(id));
    return id;
}

// ---------------------------------------------------------------- C++ lookup benchmark
// Measures the generated O(1) methodId -> entry switch + table read, WITHOUT any JNI, so the
// number is the pure dispatch-table cost that the Java call adds on top of its JNI crossing.
double bench_lookup_ns(std::uint32_t method_id, int iterations) {
    LARGE_INTEGER frequency{};
    LARGE_INTEGER start{};
    LARGE_INTEGER end{};
    if (::QueryPerformanceFrequency(&frequency) == 0) {
        return -1.0;
    }
    volatile int sink = 0;
    for (int i = 0; i < 1000; ++i) {  // warm-up
        sink += mc_shadow_dispatch_find(method_id);
    }
    ::QueryPerformanceCounter(&start);
    for (int i = 0; i < iterations; ++i) {
        sink += mc_shadow_dispatch_find(method_id);
    }
    ::QueryPerformanceCounter(&end);
    (void)sink;
    const double seconds = static_cast<double>(end.QuadPart - start.QuadPart) /
                           static_cast<double>(frequency.QuadPart);
    return seconds * 1e9 / static_cast<double>(iterations);
}

}  // namespace

int main(int argc, char** argv) {
    if (argc != 4 && argc != 6) {
        std::printf("usage: %s <classesCp> <bridgeDll> <host|load> [<tableFpHex> <layoutFpHex>]\n", argv[0]);
        return 2;
    }
    const std::string classpath = argv[1];
    const std::string bridge_dll = argv[2];
    const std::string mode = argv[3];
    // Standalone Release benchmark callers can omit the pair; the E2E runner always supplies it.
    const bool has_expected_fingerprints = argc == 6;
    std::uint64_t expected_table_fp = 0;
    std::uint64_t expected_layout_fp = 0;
    if (has_expected_fingerprints) {
        auto parse = [](const std::string& hex, std::uint64_t& fp) {
            if (hex.size() != 16 || hex.find_first_not_of("0123456789ABCDEFabcdef") != std::string::npos) {
                return false;
            }
            fp = std::strtoull(hex.c_str(), nullptr, 16);
            return fp != 0;
        };
        if (!parse(argv[4], expected_table_fp) || !parse(argv[5], expected_layout_fp)) {
            std::printf("expected two nonzero 16-digit hexadecimal fingerprints\n");
            return 2;
        }
    }
    const bool host_mode = (mode == "host");
    if (!host_mode && mode != "load") {
        std::printf("unknown mode: %s (expected host|load)\n", mode.c_str());
        return 2;
    }

    std::printf("=== shadow C dispatch host harness (%s mode) ===\n", mode.c_str());
    std::printf("classpath  = %s (%zu chars, %zu entries)\n", classpath.substr(0, 120).c_str(),
                classpath.size(),
                static_cast<std::size_t>(std::count(classpath.begin(), classpath.end(), ';')) + 1);
    std::printf("bridge-dll = %s\n", bridge_dll.c_str());

    // ---- real host data: bridge tick + entity pool
    mc_bridge* bridge = mc_bridge_create(1024, 1024);
    check(bridge != nullptr, "cpp-bridge-created");
    if (bridge == nullptr) {
        return 1;
    }
    mc_bridge_set_current(bridge);
    mc_bridge_begin_tick(bridge, 4242);
    const int slot_a = mc_entity_spawn(1, 1.5, 64.0, -3.25, 20.0);
    check(slot_a >= 0, "cpp-entity-spawn-a", format("slot=%d", slot_a));

    // ---- real C++ world data for the expanded curated handlers: chunk store + world clock.
    // The chunk store is loaded read-only from the frozen fixture (path in MCCHAJIAN_REGION_DIR);
    // the world-time state machine is the production mc_worldtime (native/src/world/worldtime.h).
    const mc_chunk_store* store = nullptr;
    {
        const char* region_dir = std::getenv("MCCHAJIAN_REGION_DIR");
        check(region_dir != nullptr && region_dir[0] != '\0', "cpp-store-region-dir",
              region_dir == nullptr ? "MCCHAJIAN_REGION_DIR unset" : std::string(region_dir));
        if (region_dir != nullptr && region_dir[0] != '\0') {
            mc_chunk_store* created = mc_store_create();
            check(created != nullptr, "cpp-store-created");
            if (created != nullptr) {
                mc_store_stats stats{};
                const int load_rc = mc_store_load_region(created, region_dir, 0, 0, 4, 4, &stats);
                check(load_rc == 0, "cpp-store-load",
                      format("rc=%d chunks=%llu sections=%llu", load_rc,
                             static_cast<unsigned long long>(stats.chunks_loaded),
                             static_cast<unsigned long long>(stats.sections_allocated)));
                mc_store_set_current(created);
                store = created;
            }
        }
    }
    mc_worldtime world_time{};
    mc_worldtime_init(&world_time, nullptr);
    mc_worldtime_set_day_time(&world_time, 6000);
    check(mc_worldtime_day_time(&world_time) == 6000, "cpp-worldtime-day-time",
          format("day_time=%d", static_cast<int>(mc_worldtime_day_time(&world_time))));
    check(mc_shadow_dispatch_bind_worldtime(&world_time) == 1, "cpp-worldtime-bound");

    // Pick a chunk that the real store reports as loaded; the driver asserts hasChunk on it.
    int loaded_cx = -1;
    int loaded_cz = -1;
    for (int cx = 0; cx < 4 && loaded_cx < 0; ++cx) {
        for (int cz = 0; cz < 4 && loaded_cx < 0; ++cz) {
            if (store != nullptr && mc_store_has_chunk(store, cx, cz) != 0) {
                loaded_cx = cx;
                loaded_cz = cz;
            }
        }
    }
    check(loaded_cx >= 0, "cpp-store-loaded-chunk",
          loaded_cx < 0 ? std::string("no loaded chunk in [0,4)x[0,4)")
                        : format("chunk=(%d,%d)", loaded_cx, loaded_cz));
    constexpr int kEmptyChunk = 9000;  // far outside the loaded range: must report false

    // Pick the first non-air block state of the loaded store region: the Java driver asserts
    // Level.getBlockState(pos).shadowStateId() == the state id read here by C++.
    int block_x = 0;
    int block_y = 0;
    int block_z = 0;
    int expected_state_id = 0;
    if (store != nullptr) {
        bool found = false;
        for (int cx = 0; cx < 4 && !found; ++cx) {
            for (int cz = 0; cz < 4 && !found; ++cz) {
                for (int y = -64; y < 320 && !found; ++y) {
                    for (int lx = 0; lx < 16 && !found; ++lx) {
                        for (int lz = 0; lz < 16; ++lz) {
                            const int wx = cx * 16 + lx;
                            const int wz = cz * 16 + lz;
                            const std::uint32_t state = mc_store_get(store, wx, y, wz);
                            if (state != 0U) {
                                block_x = wx;
                                block_y = y;
                                block_z = wz;
                                expected_state_id = static_cast<int>(state);
                                found = true;
                                break;
                            }
                        }
                    }
                }
            }
        }
        check(found, "cpp-store-non-air-block",
              format("pos=(%d,%d,%d) state_id=%d", block_x, block_y, block_z,
                     expected_state_id));
    }
    // Real generated-registry data for the Block/BlockState carrier handlers: the driver
    // asserts state.getBlock().shadowBlockIndex() == block_index and
    // block.defaultBlockState().shadowStateId() == default_state_id.
    int expected_block_index = 0;
    int expected_default_state_id = 0;
    if (expected_state_id > 0
        && static_cast<std::uint32_t>(expected_state_id) < mc_reg_state_count()) {
        const std::uint32_t block =
            mc_reg_block_of_state(static_cast<std::uint32_t>(expected_state_id));
        expected_block_index = static_cast<int>(block);
        expected_default_state_id = static_cast<int>(mc_reg_block_default_state(block));
    }
    check(expected_block_index > 0, "cpp-registry-block-of-state",
          format("block_index=%d default_state=%d", expected_block_index,
                 expected_default_state_id));

    // ---- JVM + generated shadow classes; both modes load the DLL itself for ShadowMemory
    Jvm jvm;
    std::string error;
    std::vector<std::string> props;
    props.push_back("-Dmcchajian.shadow.library=" + bridge_dll);
    if (!jvm.create(classpath, props, error)) {
        std::printf("FAIL jvm-create [%s]\n", error.c_str());
        return 1;
    }
    JNIEnv* env = jvm.env;
    std::printf("[host] JVM created\n");
    if (!bind_test_natives(env)) {
        std::printf("FAIL bind-dispatch-driver-natives\n");
        return 1;
    }

    // ---- host-authority binding: RegisterNatives the generated ShadowDispatch class
    if (host_mode) {
        const int registered = mc_shadow_dispatch_bind_jni(env);
        check(registered == 22, "host-register-dispatch-natives",
              format("registered=%d (8 primitive + void + ref + nCall/nCallE/nCall8/nCallE8 arity entries + "
                     "bind/unbind + 6 diagnostics)",
                     registered));
    } else {
        std::printf("[host] load mode: no RegisterNatives (Java System.load path)\n");
    }

    // ---- C++ table diagnostics (production bridge)
    const std::uint64_t fingerprint = mc_shadow_dispatch_table_fingerprint();
    check(fingerprint != 0, "cpp-table-fingerprint",
          format("0x%016llX", static_cast<unsigned long long>(fingerprint)));
    if (has_expected_fingerprints) {
        check(fingerprint == expected_table_fp, "cpp-table-fingerprint-matches-generated",
              format("actual=0x%016llX expected=0x%016llX",
                     static_cast<unsigned long long>(fingerprint),
                     static_cast<unsigned long long>(expected_table_fp)));
    }
    check(mc_shadow_dispatch_table_size() > 100, "cpp-table-size",
          format("entries=%u", mc_shadow_dispatch_table_size()));
    check(mc_shadow_dispatch_implemented_count() >= 400, "cpp-implemented-count",
          format("implemented=%u cpp-handlers=%u java_native=%u (target >= 400)",
                 mc_shadow_dispatch_implemented_count(),
                 mc_shadow_dispatch_cpp_handler_count(),
                 mc_shadow_dispatch_java_native_count()));
    check(mc_shadow_dispatch_implemented_count()
              == mc_shadow_dispatch_cpp_handler_count() + mc_shadow_dispatch_java_native_count(),
          "cpp-implemented-count-consistent", "cpp + java_native == implemented");

    // ---- generated shadow layout (reference ABI lookups: class#member -> slot, instance bytes)
    const std::uint64_t layout_fp = mc_shadow_layout_fingerprint();
    check(layout_fp != 0, "cpp-layout-fingerprint",
          format("0x%016llX", static_cast<unsigned long long>(layout_fp)));
    if (has_expected_fingerprints) {
        check(layout_fp == expected_layout_fp, "cpp-layout-fingerprint-matches-generated",
              format("actual=0x%016llX expected=0x%016llX",
                     static_cast<unsigned long long>(layout_fp),
                     static_cast<unsigned long long>(expected_layout_fp)));
    }
    check(mc_shadow_layout_cell_count() > 100, "cpp-layout-cell-count",
          format("cells=%u", mc_shadow_layout_cell_count()));
    check(mc_shadow_layout_class_count() > 100, "cpp-layout-class-count",
          format("classes=%u", mc_shadow_layout_class_count()));
    {
        std::uint32_t offset = 0, width = 0;
        int is_ref = -1;
        const bool found = mc_shadow_layout_lookup("net/minecraft/core/Vec3i", "x", &offset,
                                                  &width, &is_ref) != 0;
        check(found && offset == 0 && width == 4 && is_ref == 0, "cpp-layout-vec3i-x",
              format("found=%d offset=%u width=%u is_ref=%d", found ? 1 : 0, offset, width,
                     is_ref));
        const bool found_ref = mc_shadow_layout_lookup("net/minecraft/core/Vec3i", "CODEC",
                                                       &offset, &width, &is_ref) != 0;
        check(found_ref && is_ref == 1, "cpp-layout-ref-slot",
              format("found=%d offset=%u width=%u is_ref=%d", found_ref ? 1 : 0, offset, width,
                     is_ref));
        const std::uint32_t blockpos_bytes =
            mc_shadow_layout_object_bytes("net/minecraft/core/BlockPos");
        check(blockpos_bytes == 32u, "cpp-layout-blockpos-bytes",
              format("instance_bytes=%u (Vec3i prefix 12 -> aligned 16 + 2 ref cells = 32)",
                     blockpos_bytes));
        check(mc_shadow_layout_lookup("net/minecraft/core/Vec3i", "noSuchMember", &offset, &width,
                                      &is_ref) == 0,
              "cpp-layout-unknown-member-refused");
    }

    // ---- Java end-to-end: run 1 at tick 4242 with entity A, day_time 6000
    // Second real entity at a fixed offset (dx=3, dy=4, dz=12 -> distance 13) so the Java
    // assertions can check distanceToSqr == 169, distanceTo == 13 and closerThan on real pool data.
    const int other_a = mc_entity_spawn(1, 1.5 + 3.0, 64.0 + 4.0, -3.25 + 12.0, 20.0);
    check(other_a >= 0, "cpp-entity-spawn-other-a", format("slot=%d", other_a));
    const int failures_a =
        run_driver(env, 4242, slot_a, 1.5, 64.0, -3.25, 6000,
                   static_cast<int>(entity_pool_id(slot_a)), loaded_cx, loaded_cz, kEmptyChunk,
                   kEmptyChunk, other_a, block_x, block_y, block_z, expected_state_id,
                   expected_block_index, expected_default_state_id);
    check(failures_a == 0, "java-dispatch-run-a", format("java-failures=%d", failures_a));

    // ---- advance the host tick/day_time and use a second, differently positioned entity
    mc_bridge_begin_tick(bridge, 990001);
    mc_worldtime_set_day_time(&world_time, 18000);
    const int slot_b = mc_entity_spawn(1, 7.5, -2.0, 33.25, 20.0);
    check(slot_b >= 0, "cpp-entity-spawn-b", format("slot=%d", slot_b));
    const int other_b = mc_entity_spawn(1, 7.5 + 3.0, -2.0 + 4.0, 33.25 + 12.0, 20.0);
    check(other_b >= 0, "cpp-entity-spawn-other-b", format("slot=%d", other_b));
    const int failures_b =
        run_driver(env, 990001, slot_b, 7.5, -2.0, 33.25, 18000,
                   static_cast<int>(entity_pool_id(slot_b)), loaded_cx, loaded_cz, kEmptyChunk,
                   kEmptyChunk, other_b, block_x, block_y, block_z, expected_state_id,
                   expected_block_index, expected_default_state_id);
    check(failures_b == 0, "java-dispatch-run-b", format("java-failures=%d", failures_b));

    // ---- C++-side dispatch-table lookup cost (no JNI involved)
    const std::uint32_t implemented_id = mc_shadow_dispatch_implemented_id(0u);
    check(implemented_id != 0u, "cpp-implemented-id",
          format("0x%08X", static_cast<unsigned>(implemented_id)));
    if (implemented_id != 0u) {
        const double lookup_ns = bench_lookup_ns(implemented_id, 20 * 1000 * 1000);
        check(lookup_ns >= 0.0, "cpp-lookup-bench",
              format("%.2f ns/lookup (20M lookups, no JNI)", lookup_ns));
    }

    mc_entity_despawn(slot_a);
    mc_entity_despawn(slot_b);
    mc_entity_despawn(other_a);
    mc_entity_despawn(other_b);
    mc_shadow_dispatch_unbind_worldtime();
    mc_bridge_destroy(bridge);
    if (store != nullptr) {
        mc_store_set_current(nullptr);
        mc_store_destroy(const_cast<mc_chunk_store*>(store));
    }

    std::printf("HARNESS RESULT: passed=%d failed=%d mode=%s\n", g_pass, g_fail, mode.c_str());
    return g_fail == 0 ? 0 : 1;
}
