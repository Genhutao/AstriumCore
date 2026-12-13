// ============================================================================
//  HostShadowRuntime - embedding-host E2E harness for the shadow class runtime.
//
//  Why this exists: the production change that puts the generated shadow tree on the
//  host runtime classpath lives in native/src/host/main.cpp / jvm_host.cpp (owned by the
//  host author).  This harness reproduces exactly that runtime wiring in one process so
//  the chain can be proven before the host is touched:
//
//    * C++ owns the shadow-object pool (links build/native/msvc-x64-debug/mcchajian_bridge.dll,
//      the production bridge),
//    * JVM classpath = java/rt classes + generated shadow classes (classes-real-named),
//    * two binding modes:
//        host : the harness itself calls RegisterNatives on gen_nms.shadow.ShadowMemory
//               (host authority; the generated Java is told -Dmcchajian.shadow.native.bound=true
//               so it never loads a library behind the host's back),
//        load : no RegisterNatives; ShadowMemory binds itself through
//               MCCHAJIAN_SHADOW_LIBRARY -> System.load(absolute path) (with duplicate-load
//               tolerance), proving the standalone mod path.
//    * C++ writes into the block it allocated, then calls the generated Java getter
//      (real 0-JNI Unsafe read) and compares;
//    * C++ calls a generated Java setter, then reads the raw pool bytes back;
//    * a mod jar mixin is registered through the real MixinRegistry + ShadowClassLoader,
//      the shadow class is transformed at define time, and C++ verifies the handler ran
//      and the transformed getter returned the C++-written value.
//
//  Usage:
//    HostShadowRuntime.exe <classesCp> <bridgeDll> <pointsTsv> <modJar> <shadowRoot> <host|load>
// ============================================================================
#define NOMINMAX
#include <windows.h>

#include <jni.h>

#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

#include "shadowmem.h"

namespace {

// ---------------------------------------------------------------- test accounting

int g_pass = 0;
int g_fail = 0;

void check(bool condition, const std::string& label) {
    if (condition) {
        ++g_pass;
        std::printf("PASS %s\n", label.c_str());
    } else {
        ++g_fail;
        std::printf("FAIL %s\n", label.c_str());
    }
    std::fflush(stdout);
}

void note(const char* format, ...) {
    char buffer[4096];
    va_list args;
    va_start(args, format);
    std::vsnprintf(buffer, sizeof(buffer), format, args);
    va_end(args);
    std::printf("%s\n", buffer);
    std::fflush(stdout);
}

// ---------------------------------------------------------------- small helpers

std::string from_java(JNIEnv* env, jstring text) {
    if (text == nullptr) {
        return "<null>";
    }
    const char* raw = env->GetStringUTFChars(text, nullptr);
    std::string out = (raw == nullptr) ? "<unreadable>" : raw;
    if (raw != nullptr) {
        env->ReleaseStringUTFChars(text, raw);
    }
    env->DeleteLocalRef(text);
    return out;
}

std::string describe_pending(JNIEnv* env) {
    if (env->ExceptionCheck() != JNI_TRUE) {
        return "no pending exception";
    }
    jthrowable pending = env->ExceptionOccurred();
    env->ExceptionClear();
    jclass throwable = env->FindClass("java/lang/Throwable");
    std::string text = "<unknown throwable>";
    if (throwable != nullptr) {
        jmethodID to_string = env->GetMethodID(throwable, "toString", "()Ljava/lang/String;");
        if (to_string != nullptr) {
            jstring rendered = static_cast<jstring>(env->CallObjectMethod(pending, to_string));
            if (env->ExceptionCheck() != JNI_TRUE) {
                text = from_java(env, rendered);
            } else {
                env->ExceptionClear();
            }
        }
        env->DeleteLocalRef(throwable);
    }
    env->DeleteLocalRef(pending);
    return text;
}

bool fail_if_exception(JNIEnv* env, const char* context) {
    if (env->ExceptionCheck() != JNI_TRUE) {
        return false;
    }
    std::string text = describe_pending(env);
    std::printf("[jni ] %s: %s\n", context, text.c_str());
    std::fflush(stdout);
    check(false, std::string(context) + " (java exception: " + text + ")");
    return true;
}

template <typename Fn>
void* fn_ptr(Fn fn) {
    void* raw = nullptr;
    static_assert(sizeof(Fn) == sizeof(void*), "function pointer must fit in void*");
    std::memcpy(&raw, &fn, sizeof(raw));
    return raw;
}

// ---------------------------------------------------------------- JVM boot

struct Jvm {
    JavaVM* vm = nullptr;
    JNIEnv* env = nullptr;

    ~Jvm() { destroy(); }

    bool create(const std::string& classpath, const std::vector<std::string>& props,
            std::string& error) {
#if defined(_WIN32)
        const std::string jvm_path = locate_jvm_dll();
        if (jvm_path.empty()) {
            error = "jvm.dll not found (checked JAVA_HOME and PATH java.exe)";
            return false;
        }
        HMODULE module = ::LoadLibraryExA(jvm_path.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
        if (module == nullptr) {
            error = "LoadLibrary(" + jvm_path + ") failed: "
                    + std::to_string(static_cast<long>(::GetLastError()));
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
#endif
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

#if defined(_WIN32)
        const jint rc = create_vm(&vm, reinterpret_cast<void**>(&env), &args);
#else
        const jint rc = JNI_CreateJavaVM(&vm, reinterpret_cast<void**>(&env), &args);
#endif
        if (rc != JNI_OK || env == nullptr) {
            error = "JNI_CreateJavaVM failed: rc=" + std::to_string(static_cast<int>(rc));
            vm = nullptr;
            env = nullptr;
            return false;
        }
        return true;
    }

    void destroy() {
        if (vm != nullptr) {
            vm->DestroyJavaVM();
        }
        vm = nullptr;
        env = nullptr;
    }

private:
    static bool file_exists(const std::string& path) {
        const DWORD attributes = ::GetFileAttributesA(path.c_str());
        return attributes != INVALID_FILE_ATTRIBUTES
                && (attributes & FILE_ATTRIBUTE_DIRECTORY) == 0;
    }

    static std::string locate_jvm_dll() {
        char buffer[4096] = {};
        const DWORD length = ::GetEnvironmentVariableA("JAVA_HOME", buffer,
                static_cast<DWORD>(sizeof(buffer)));
        if (length > 0 && static_cast<std::size_t>(length) < sizeof(buffer)) {
            std::string home(buffer, static_cast<std::size_t>(length));
            while (!home.empty() && (home.back() == '\\' || home.back() == '/')) {
                home.pop_back();
            }
            for (const char* relative : { "\\bin\\server\\jvm.dll", "\\jre\\bin\\server\\jvm.dll",
                         "\\bin\\client\\jvm.dll" }) {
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
                for (const char* relative : { "\\server\\jvm.dll", "\\client\\jvm.dll" }) {
                    const std::string candidate = bin + relative;
                    if (file_exists(candidate)) {
                        return candidate;
                    }
                }
                const std::string jre_server = bin + "\\..\\jre\\bin\\server\\jvm.dll";
                if (file_exists(jre_server)) {
                    return jre_server;
                }
            }
        }
        return std::string();
    }
};

// ---------------------------------------------------------------- native binding (host mode)

jlong JNICALL sh_nAlloc(JNIEnv*, jclass, jint bytes) {
    mc_shadow_note_jni_call();
    if (bytes <= 0) {
        return 0;
    }
    const auto* raw = static_cast<const unsigned char*>(mc_shadow_obj_alloc(static_cast<std::size_t>(bytes)));
    return static_cast<jlong>(reinterpret_cast<std::uintptr_t>(raw));
}

void JNICALL sh_nFree(JNIEnv*, jclass, jlong ptr) {
    mc_shadow_note_jni_call();
    if (ptr != 0) {
        mc_shadow_obj_free(reinterpret_cast<void*>(static_cast<std::uintptr_t>(ptr)));
    }
}

jlong JNICALL sh_nPoolUsed(JNIEnv*, jclass) {
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_used());
}

jlong JNICALL sh_nPoolPeak(JNIEnv*, jclass) {
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_peak());
}

jlong JNICALL sh_nPoolAllocs(JNIEnv*, jclass) {
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_allocs());
}

jlong JNICALL sh_nPoolFrees(JNIEnv*, jclass) {
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_frees());
}

jlong JNICALL sh_nJniCalls(JNIEnv*, jclass) {
    return static_cast<jlong>(mc_shadow_jni_calls());
}

bool register_shadow_natives(JNIEnv* env, jclass shadow_memory, std::string& error) {
    JNINativeMethod methods[7] = {
        { const_cast<char*>("nAlloc"), const_cast<char*>("(I)J"), fn_ptr(&sh_nAlloc) },
        { const_cast<char*>("nFree"), const_cast<char*>("(J)V"), fn_ptr(&sh_nFree) },
        { const_cast<char*>("nPoolUsed"), const_cast<char*>("()J"), fn_ptr(&sh_nPoolUsed) },
        { const_cast<char*>("nPoolPeak"), const_cast<char*>("()J"), fn_ptr(&sh_nPoolPeak) },
        { const_cast<char*>("nPoolAllocs"), const_cast<char*>("()J"), fn_ptr(&sh_nPoolAllocs) },
        { const_cast<char*>("nPoolFrees"), const_cast<char*>("()J"), fn_ptr(&sh_nPoolFrees) },
        { const_cast<char*>("nJniCalls"), const_cast<char*>("()J"), fn_ptr(&sh_nJniCalls) },
    };
    const jint rc = env->RegisterNatives(shadow_memory, methods, 7);
    if (rc != JNI_OK) {
        error = "RegisterNatives(gen_nms.shadow.ShadowMemory) returned "
                + std::to_string(static_cast<int>(rc));
        return false;
    }
    return true;
}

// ---------------------------------------------------------------- points file

struct Point {
    std::string cls;
    std::string getter;
    std::string setter;  // "-" = none
    std::string prim;    // Z I8 I16 I32 I64 F32 F64 C
    std::string storage; // instance | static
    int offset = 0;
    int width = 0;
};

bool load_points(const std::string& path, std::vector<Point>& out, std::string& error) {
    std::ifstream file(path);
    if (!file) {
        error = "cannot open points file: " + path;
        return false;
    }
    std::string line;
    while (std::getline(file, line)) {
        if (line.empty() || line[0] == '#') {
            continue;
        }
        std::vector<std::string> fields;
        std::string current;
        for (char ch : line) {
            if (ch == '|') {
                fields.push_back(current);
                current.clear();
            } else {
                current.push_back(ch);
            }
        }
        fields.push_back(current);
        if (fields.size() != 7) {
            error = "malformed points line: " + line;
            return false;
        }
        Point point;
        point.cls = fields[0];
        point.getter = fields[1];
        point.setter = fields[2];
        point.prim = fields[3];
        point.storage = fields[4];
        point.offset = std::atoi(fields[5].c_str());
        point.width = std::atoi(fields[6].c_str());
        out.push_back(point);
    }
    return true;
}

// ---------------------------------------------------------------- test values

struct PrimValue {
    std::uint64_t bits;
    const char* text;
};

// Test values per primitive: [0] = C++ -> Java read path, [1] = Java setter -> C++ read.
PrimValue value_for(const std::string& prim, int which) {
    if (prim == "Z") {
        return which == 0 ? PrimValue{ 1ULL, "true" } : PrimValue{ 0ULL, "false" };
    }
    if (prim == "I8") {
        return which == 0 ? PrimValue{ static_cast<std::uint64_t>(static_cast<std::uint8_t>(-77)), "-77" }
                          : PrimValue{ static_cast<std::uint64_t>(static_cast<std::uint8_t>(42)), "42" };
    }
    if (prim == "I16") {
        return which == 0 ? PrimValue{ static_cast<std::uint64_t>(static_cast<std::uint16_t>(-12345)), "-12345" }
                          : PrimValue{ static_cast<std::uint64_t>(static_cast<std::uint16_t>(4321)), "4321" };
    }
    if (prim == "I32") {
        return which == 0 ? PrimValue{ 0x1234ABCDULL, "0x1234ABCD" }
                          : PrimValue{ static_cast<std::uint64_t>(static_cast<std::uint32_t>(-12345678)), "-12345678" };
    }
    if (prim == "I64") {
        return which == 0 ? PrimValue{ 0x1122334455667788ULL, "0x1122334455667788" }
                          : PrimValue{ static_cast<std::uint64_t>(-2000000000LL), "-2000000000" };
    }
    if (prim == "F32") {
        float a = 3.75f;
        float b = -8.5f;
        std::uint32_t raw_a = 0;
        std::uint32_t raw_b = 0;
        std::memcpy(&raw_a, &a, 4);
        std::memcpy(&raw_b, &b, 4);
        return which == 0 ? PrimValue{ raw_a, "3.75f" } : PrimValue{ raw_b, "-8.5f" };
    }
    if (prim == "F64") {
        double a = -2.25;
        double b = 1.0e9 + 0.5;
        std::uint64_t raw_a = 0;
        std::uint64_t raw_b = 0;
        std::memcpy(&raw_a, &a, 8);
        std::memcpy(&raw_b, &b, 8);
        return which == 0 ? PrimValue{ raw_a, "-2.25" } : PrimValue{ raw_b, "1.0e9+0.5" };
    }
    if (prim == "C") {
        return which == 0 ? PrimValue{ 0x4E2DULL, "U+4E2D" } : PrimValue{ 0x0041ULL, "U+0041" };
    }
    return PrimValue{ 0, "0" };
}

const char* getter_signature(const std::string& prim) {
    if (prim == "Z") return "()Z";
    if (prim == "I8") return "()B";
    if (prim == "I16") return "()S";
    if (prim == "I32") return "()I";
    if (prim == "I64") return "()J";
    if (prim == "F32") return "()F";
    if (prim == "F64") return "()D";
    if (prim == "C") return "()C";
    return "()V";
}

const char* setter_signature(const std::string& prim) {
    if (prim == "Z") return "(Z)V";
    if (prim == "I8") return "(B)V";
    if (prim == "I16") return "(S)V";
    if (prim == "I32") return "(I)V";
    if (prim == "I64") return "(J)V";
    if (prim == "F32") return "(F)V";
    if (prim == "F64") return "(D)V";
    if (prim == "C") return "(C)V";
    return "()V";
}

// Builds a jvalue holding the low bits of a primitive value.
jvalue jval_for(const std::string& prim, std::uint64_t bits) {
    jvalue value{};
    if (prim == "Z") {
        value.z = (bits != 0) ? JNI_TRUE : JNI_FALSE;
    } else if (prim == "I8") {
        value.b = static_cast<jbyte>(static_cast<std::uint8_t>(bits));
    } else if (prim == "I16") {
        value.s = static_cast<jshort>(static_cast<std::uint16_t>(bits));
    } else if (prim == "I32") {
        value.i = static_cast<jint>(static_cast<std::uint32_t>(bits));
    } else if (prim == "I64") {
        value.j = static_cast<jlong>(bits);
    } else if (prim == "F32") {
        std::uint32_t raw = static_cast<std::uint32_t>(bits);
        float as_float = 0.0f;
        std::memcpy(&as_float, &raw, 4);
        value.f = as_float;
    } else if (prim == "F64") {
        double as_double = 0.0;
        std::memcpy(&as_double, &bits, 8);
        value.d = as_double;
    } else if (prim == "C") {
        value.c = static_cast<jchar>(static_cast<std::uint16_t>(bits));
    }
    return value;
}

// Calls a getter (static or instance) and returns the primitive bits.
bool call_getter(JNIEnv* env, const Point& point, jobject object, jmethodID method,
        jclass type, std::uint64_t& bits) {
    bits = 0;
    if (point.prim == "Z") {
        const jboolean value = (point.storage == "static")
                ? env->CallStaticBooleanMethod(type, method)
                : env->CallBooleanMethod(object, method);
        bits = (value != JNI_FALSE) ? 1ULL : 0ULL;
        return true;
    }
    if (point.prim == "I8") {
        const jbyte value = (point.storage == "static")
                ? env->CallStaticByteMethod(type, method)
                : env->CallByteMethod(object, method);
        bits = static_cast<std::uint8_t>(value);
    } else if (point.prim == "I16") {
        const jshort value = (point.storage == "static")
                ? env->CallStaticShortMethod(type, method)
                : env->CallShortMethod(object, method);
        bits = static_cast<std::uint16_t>(value);
    } else if (point.prim == "I32") {
        const jint value = (point.storage == "static")
                ? env->CallStaticIntMethod(type, method)
                : env->CallIntMethod(object, method);
        bits = static_cast<std::uint32_t>(value);
    } else if (point.prim == "I64") {
        const jlong value = (point.storage == "static")
                ? env->CallStaticLongMethod(type, method)
                : env->CallLongMethod(object, method);
        bits = static_cast<std::uint64_t>(value);
    } else if (point.prim == "F32") {
        const jfloat value = (point.storage == "static")
                ? env->CallStaticFloatMethod(type, method)
                : env->CallFloatMethod(object, method);
        std::uint32_t raw = 0;
        const float as_float = value;
        std::memcpy(&raw, &as_float, 4);
        bits = raw;
    } else if (point.prim == "F64") {
        const jdouble value = (point.storage == "static")
                ? env->CallStaticDoubleMethod(type, method)
                : env->CallDoubleMethod(object, method);
        std::memcpy(&bits, &value, 8);
    } else if (point.prim == "C") {
        const jchar value = (point.storage == "static")
                ? env->CallStaticCharMethod(type, method)
                : env->CallCharMethod(object, method);
        bits = static_cast<std::uint16_t>(value);
    } else {
        return false;
    }
    return true;
}

void call_setter(JNIEnv* env, const Point& point, jobject object, jmethodID method,
        jclass type, std::uint64_t bits) {
    const jvalue value = jval_for(point.prim, bits);
    if (point.storage == "static") {
        env->CallStaticVoidMethodA(type, method, &value);
    } else {
        env->CallVoidMethodA(object, method, &value);
    }
}

std::string display_bits(const std::string& prim, std::uint64_t bits) {
    char buffer[128];
    if (prim == "F32") {
        std::uint32_t raw = static_cast<std::uint32_t>(bits);
        float value = 0.0f;
        std::memcpy(&value, &raw, 4);
        std::snprintf(buffer, sizeof(buffer), "%.6g", static_cast<double>(value));
    } else if (prim == "F64") {
        double value = 0.0;
        std::memcpy(&value, &bits, 8);
        std::snprintf(buffer, sizeof(buffer), "%.17g", value);
    } else if (prim == "Z") {
        std::snprintf(buffer, sizeof(buffer), "%s", bits != 0 ? "true" : "false");
    } else if (prim == "C") {
        std::snprintf(buffer, sizeof(buffer), "U+%04X", static_cast<unsigned>(bits & 0xFFFF));
    } else if (prim == "I64") {
        std::snprintf(buffer, sizeof(buffer), "%lld", static_cast<long long>(bits));
    } else if (prim == "I8") {
        std::snprintf(buffer, sizeof(buffer), "%d", static_cast<int>(static_cast<signed char>(bits)));
    } else if (prim == "I16") {
        std::snprintf(buffer, sizeof(buffer), "%d", static_cast<int>(static_cast<short>(bits)));
    } else {
        std::snprintf(buffer, sizeof(buffer), "%d", static_cast<int>(bits));
    }
    return std::string(buffer);
}

// ---------------------------------------------------------------- E2E driver

struct DriverApi {
    jclass driver = nullptr;
    jmethodID new_shadow = nullptr;
    jmethodID native_status = nullptr;
    jmethodID duplicate_load = nullptr;
    jmethodID second_loader = nullptr;
    jmethodID load_mixin = nullptr;
    jmethodID mixin_count = nullptr;
    jmethodID mixin_target_method = nullptr;
    jmethodID mixin_log = nullptr;
    jmethodID mixin_transformed = nullptr;

    jclass shadow_memory = nullptr;
    jclass shadow_base = nullptr;
    jmethodID ptr_of = nullptr;
    jmethodID release = nullptr;
    jmethodID shadow_memory_static_base = nullptr;
    jmethodID read_i16 = nullptr;
    jmethodID write_i16 = nullptr;
};

bool load_driver_api(JNIEnv* env, DriverApi& api, std::string& error) {
    api.driver = env->FindClass("shadowrt/RuntimeDriver");
    api.shadow_memory = env->FindClass("gen_nms/shadow/ShadowMemory");
    api.shadow_base = env->FindClass("gen_nms/shadow/ShadowBase");
    if (api.driver == nullptr || api.shadow_memory == nullptr || api.shadow_base == nullptr) {
        error = "cannot find driver/shadow runtime classes on the JVM classpath: "
                + describe_pending(env);
        return false;
    }
    api.new_shadow = env->GetStaticMethodID(api.driver, "newShadow",
            "(Ljava/lang/String;)Ljava/lang/Object;");
    api.native_status = env->GetStaticMethodID(api.driver, "nativeLoadDiagnostics",
            "()Ljava/lang/String;");
    api.duplicate_load = env->GetStaticMethodID(api.driver, "duplicateLoadTolerance",
            "(Ljava/lang/String;)Ljava/lang/String;");
    api.second_loader = env->GetStaticMethodID(api.driver, "secondLoaderShadowMemory",
            "()Ljava/lang/String;");
    api.load_mixin = env->GetStaticMethodID(api.driver, "loadMixinTarget",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Class;");
    api.mixin_count = env->GetStaticMethodID(api.driver, "mixinHandlerCount", "()I");
    api.mixin_target_method = env->GetStaticMethodID(api.driver, "mixinTargetMethod",
            "()Ljava/lang/String;");
    api.mixin_log = env->GetStaticMethodID(api.driver, "mixinLog", "()Ljava/lang/String;");
    api.mixin_transformed = env->GetStaticMethodID(api.driver, "mixinTransformed",
            "(Ljava/lang/String;)Z");
    api.ptr_of = env->GetMethodID(api.shadow_base, "shadowPtr", "()J");
    api.release = env->GetMethodID(api.shadow_base, "shadowRelease", "()V");
    api.shadow_memory_static_base = env->GetStaticMethodID(api.shadow_memory,
            "staticBaseAddress", "()J");
    api.read_i16 = env->GetStaticMethodID(api.shadow_memory, "readI16", "(Ljava/lang/Object;I)S");
    api.write_i16 = env->GetStaticMethodID(api.shadow_memory, "writeI16", "(Ljava/lang/Object;IS)V");
    if (api.new_shadow == nullptr || api.native_status == nullptr || api.ptr_of == nullptr
            || api.release == nullptr || api.shadow_memory_static_base == nullptr
            || api.read_i16 == nullptr || api.write_i16 == nullptr
            || api.duplicate_load == nullptr || api.second_loader == nullptr
            || api.load_mixin == nullptr || api.mixin_count == nullptr
            || api.mixin_target_method == nullptr || api.mixin_log == nullptr
            || api.mixin_transformed == nullptr) {
        error = "one or more driver/shadow method ids are missing: " + describe_pending(env);
        return false;
    }
    return true;
}

std::string internal(const std::string& dotted_name) {
    std::string out = dotted_name;
    for (char& ch : out) {
        if (ch == '.') {
            ch = '/';
        }
    }
    return out;
}

jobject call_new_shadow(JNIEnv* env, const DriverApi& api, const std::string& class_name, bool& ok) {
    jstring name = env->NewStringUTF(class_name.c_str());
    jobject object = env->CallStaticObjectMethod(api.driver, api.new_shadow, name);
    env->DeleteLocalRef(name);
    ok = !fail_if_exception(env, ("newShadow(" + class_name + ")").c_str());
    return ok ? object : nullptr;
}

long long shadow_ptr(JNIEnv* env, const DriverApi& api, jobject object) {
    return static_cast<long long>(env->CallLongMethod(object, api.ptr_of));
}

void release_shadow(JNIEnv* env, const DriverApi& api, jobject object) {
    env->CallVoidMethod(object, api.release);
    (void)fail_if_exception(env, "shadowRelease");
}

// ---------------------------------------------------------------- test 1: real accessors

void run_accessor_tests(JNIEnv* env, const DriverApi& api, const std::vector<Point>& points,
        long long static_base) {
    note("");
    note("== [test 1] generated shadow getters/setters <-> C++ shadow-object memory ==");
    for (const Point& point : points) {
        note("");
        note("[point] %s.%s %s storage=%s offset=%d width=%d", point.cls.c_str(),
                point.getter.c_str(), point.prim.c_str(), point.storage.c_str(), point.offset,
                point.width);

        jclass type = env->FindClass(internal(point.cls).c_str());
        if (type == nullptr) {
            check(false, "load shadow class " + point.cls + ": " + describe_pending(env));
            continue;
        }

        bool created = false;
        jobject object = call_new_shadow(env, api, point.cls, created);
        if (!created || object == nullptr) {
            env->DeleteLocalRef(type);
            continue;
        }
        const long long ptr = shadow_ptr(env, api, object);
        const long long base = (point.storage == "static") ? static_base : ptr;
        check(ptr != 0, "new " + point.cls + " -> C++ shadow object allocated (shadowPtr!=0)");

        const PrimValue write_value = value_for(point.prim, 0);
        if (base != 0) {
            std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(base + point.offset)),
                    &write_value.bits, static_cast<std::size_t>(point.width));
        }

        jmethodID getter = (point.storage == "static")
                ? env->GetStaticMethodID(type, point.getter.c_str(), getter_signature(point.prim))
                : env->GetMethodID(type, point.getter.c_str(), getter_signature(point.prim));
        if (getter == nullptr) {
            check(false, "method id " + point.getter + ": " + describe_pending(env));
        } else {
            std::uint64_t got = 0;
            const bool called = call_getter(env, point, object, getter, type, got);
            const bool no_exception = !fail_if_exception(env, "getter call");
            const bool equal = called && no_exception && got == write_value.bits;
            char label[512];
            std::snprintf(label, sizeof(label),
                    "C++ wrote %s at +%d -> Java %s.%s() read %s", write_value.text, point.offset,
                    point.cls.c_str(), point.getter.c_str(), display_bits(point.prim, got).c_str());
            check(equal, label);
        }

        if (point.setter != "-") {
            const PrimValue set_value = value_for(point.prim, 1);
            jmethodID setter = (point.storage == "static")
                    ? env->GetStaticMethodID(type, point.setter.c_str(), setter_signature(point.prim))
                    : env->GetMethodID(type, point.setter.c_str(), setter_signature(point.prim));
            if (setter == nullptr) {
                check(false, "method id " + point.setter + ": " + describe_pending(env));
            } else {
                call_setter(env, point, object, setter, type, set_value.bits);
                const bool no_exception = !fail_if_exception(env, "setter call");
                std::uint64_t raw = 0;
                if (base != 0) {
                    std::memcpy(&raw,
                            reinterpret_cast<const void*>(static_cast<std::uintptr_t>(base + point.offset)),
                            static_cast<std::size_t>(point.width));
                }
                const bool equal = no_exception && raw == set_value.bits;
                char label[512];
                std::snprintf(label, sizeof(label),
                        "Java %s.%s(%s) -> C++ read back %s at +%d", point.cls.c_str(),
                        point.setter.c_str(), set_value.text, display_bits(point.prim, raw).c_str(),
                        point.offset);
                check(equal, label);
            }
        }

        release_shadow(env, api, object);
        env->DeleteLocalRef(object);
        env->DeleteLocalRef(type);
    }
}

// ---------------------------------------------------------------- test 2: I16 via API

void run_i16_api_test(JNIEnv* env, const DriverApi& api) {
    note("");
    note("== [test 2] I16 primitive coverage through ShadowMemory.readI16/writeI16 ==");
    note("[note] the 200-class real window has no generated short-typed accessor; this uses the");
    note("       same ShadowMemory primitive API that generated accessors would call.");
    bool created = false;
    jobject object = call_new_shadow(env, api, "net.minecraft.advancements.AdvancementProgress",
            created);
    if (!created || object == nullptr) {
        return;
    }
    const long long ptr = shadow_ptr(env, api, object);
    const int offset = 16;
    const std::uint16_t cpp_value = static_cast<std::uint16_t>(0x8000u | 0x0123u);
    std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(ptr + offset)), &cpp_value, 2);
    const jshort read = env->CallStaticShortMethod(api.shadow_memory, api.read_i16, object,
            static_cast<jint>(offset));
    const bool no_exception = !fail_if_exception(env, "readI16");
    check(no_exception && static_cast<std::uint16_t>(read) == cpp_value,
            "C++ wrote short 0x8123 at +16 -> Java ShadowMemory.readI16 -> 0x8123");

    const jshort java_value = static_cast<jshort>(static_cast<std::uint16_t>(0x7FFFu));
    env->CallStaticVoidMethod(api.shadow_memory, api.write_i16, object,
            static_cast<jint>(offset), java_value);
    const bool set_exception = !fail_if_exception(env, "writeI16");
    std::uint16_t raw = 0;
    std::memcpy(&raw, reinterpret_cast<const void*>(static_cast<std::uintptr_t>(ptr + offset)), 2);
    check(set_exception && raw == static_cast<std::uint16_t>(java_value),
            "Java ShadowMemory.writeI16(0x7FFF) -> C++ read back 0x7FFF");

    release_shadow(env, api, object);
    env->DeleteLocalRef(object);
}

// ---------------------------------------------------------------- test 3: mixin

void run_mixin_test(JNIEnv* env, const DriverApi& api, const std::string& mod_jar,
        const std::string& shadow_root, const std::vector<Point>& points) {
    note("");
    note("== [test 3] mod jar -> MixinRegistry -> MixinTransformer -> shadow class -> C++ data ==");
    const std::string target = "net.minecraft.advancements.AdvancementProgress";
    const Point* percent = nullptr;
    for (const Point& point : points) {
        if (point.cls == target && point.getter == "getPercent") {
            percent = &point;
        }
    }
    if (percent == nullptr) {
        check(false, "points file has no getPercent point");
        return;
    }

    jstring jar = env->NewStringUTF(mod_jar.c_str());
    jstring root = env->NewStringUTF(shadow_root.c_str());
    jstring target_name = env->NewStringUTF(target.c_str());
    jclass target_class = static_cast<jclass>(env->CallStaticObjectMethod(api.driver,
            api.load_mixin, jar, root, target_name));
    env->DeleteLocalRef(jar);
    env->DeleteLocalRef(root);
    env->DeleteLocalRef(target_name);
    if (fail_if_exception(env, "loadMixinTarget") || target_class == nullptr) {
        return;
    }

    const std::string log = from_java(env,
            static_cast<jstring>(env->CallStaticObjectMethod(api.driver, api.mixin_log)));
    note("[mixin] transformation log: %s", log.c_str());
    check(log.find("MixinAdvancementProgress") != std::string::npos,
            "mixin registry applied MixinAdvancementProgress to the shadow class");
    check(log.find("inject=1") != std::string::npos,
            "transformation log reports inject=1");

    const jboolean transformed = env->CallStaticBooleanMethod(api.driver,
            api.mixin_transformed, env->NewStringUTF(target.c_str()));
    check(transformed == JNI_TRUE, "ShadowClassLoader retained rewritten bytes for " + target);

    jmethodID ctor = env->GetMethodID(target_class, "<init>", "()V");
    jobject object = (ctor == nullptr) ? nullptr : env->NewObject(target_class, ctor);
    const bool no_ctor_exception = !fail_if_exception(env, "new transformed shadow instance");
    check(no_ctor_exception && object != nullptr,
            "new transformed shadow instance (C++ pool allocation through rewritten constructor)");
    if (!no_ctor_exception || object == nullptr) {
        return;
    }
    const long long ptr = shadow_ptr(env, api, object);
    check(ptr != 0, "transformed shadow object has a C++ shadow pointer");

    const std::uint32_t raw_bits = [&]() {
        float value = 4.25f;
        std::uint32_t raw = 0;
        std::memcpy(&raw, &value, 4);
        return raw;
    }();
    std::memcpy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(ptr + percent->offset)),
            &raw_bits, 4);

    const jint count_before = env->CallStaticIntMethod(api.driver, api.mixin_count);
    jmethodID get_percent = env->GetMethodID(target_class, "getPercent", "()F");
    const jfloat returned = (get_percent == nullptr)
            ? 0.0f
            : env->CallFloatMethod(object, get_percent);
    const bool no_call_exception = !fail_if_exception(env, "call transformed getPercent");
    const jint count_after = env->CallStaticIntMethod(api.driver, api.mixin_count);
    const std::string recorded = from_java(env,
            static_cast<jstring>(env->CallStaticObjectMethod(api.driver, api.mixin_target_method)));
    note("[mixin] handler call count: before=%d after=%d recorded=%s", count_before, count_after,
            recorded.c_str());

    check(count_before == 0 && count_after == 1,
            "mod mixin handler executed exactly once (Counter 0 -> 1)");
    check(recorded.find("getPercent") != std::string::npos
                    && recorded.find("()F") != std::string::npos,
            "handler saw the target method getPercent()F");
    check(no_call_exception
                    && std::memcmp(&returned, &raw_bits, 4) == 0,
            "transformed getPercent() returned the C++-written float 4.25");

    release_shadow(env, api, object);
    env->DeleteLocalRef(object);
    env->DeleteLocalRef(target_class);
}

// ---------------------------------------------------------------- native status / duplicate load

void run_native_binding_tests(JNIEnv* env, const DriverApi& api, const std::string& dll,
        const char* mode) {
    note("");
    note("== [test 0] native binding (%s mode) ==", mode);
    const std::string status = from_java(env,
            static_cast<jstring>(env->CallStaticObjectMethod(api.driver, api.native_status)));
    note("[native] status: %s", status.c_str());
    check(status.rfind("bound", 0) == 0, "ShadowMemory reports a live native binding");

    const std::string tolerance = from_java(env, static_cast<jstring>(
            env->CallStaticObjectMethod(api.driver, api.duplicate_load,
                    env->NewStringUTF(dll.c_str()))));
    note("[native] duplicateLoadTolerance: %s", tolerance.c_str());
    check(tolerance.find("threw") == std::string::npos,
            "repeated System.load of the same bridge DLL does not raise an exception");
    check(tolerance.find("ensure1=true") != std::string::npos
                    && tolerance.find("ensure2=true") != std::string::npos,
            "ensureNativeLoaded() is idempotent (true, true)");

    const std::string second = from_java(env, static_cast<jstring>(
            env->CallStaticObjectMethod(api.driver, api.second_loader)));
    note("[native] secondLoaderShadowMemory: %s", second.c_str());
    check(second.rfind("second-loader threw", 0) != 0,
            "a second class-loader copy of ShadowMemory tolerates the duplicate library load");
}

} // namespace

// ---------------------------------------------------------------- main

int main(int argc, char** argv) {
    if (argc != 7) {
        std::printf("usage: HostShadowRuntime.exe <classesCp> <bridgeDll> <pointsTsv> "
                    "<modJar> <shadowRoot> <host|load>\n");
        return 2;
    }
    const std::string classpath = argv[1];
    const std::string bridge_dll = argv[2];
    const std::string points_path = argv[3];
    const std::string mod_jar = argv[4];
    const std::string shadow_root = argv[5];
    const std::string mode = argv[6];

    std::printf("[host] HostShadowRuntime (embedding-host shadow runtime E2E)\n");
    std::printf("[host] mode=%s\n", mode.c_str());
    std::printf("[host] bridge=%s\n", bridge_dll.c_str());
    std::printf("[host] classes=%s\n", classpath.c_str());
    std::printf("[host] bridge pool before JVM: allocs=%zu used=%zu\n",
            mc_shadow_pool_allocs(), mc_shadow_pool_used());

    std::vector<Point> points;
    std::string error;
    if (!load_points(points_path, points, error)) {
        std::printf("[host] %s\n", error.c_str());
        return 2;
    }
    std::printf("[host] accessor points: %zu (from %s)\n", points.size(), points_path.c_str());

    // The load path binds through the environment; the host path binds through
    // RegisterNatives and tells the generated Java not to load anything.
    if (mode == "load") {
        _putenv_s("MCCHAJIAN_SHADOW_LIBRARY", bridge_dll.c_str());
    }
    std::vector<std::string> props;
    if (mode == "host") {
        props.push_back("-Dmcchajian.shadow.native.bound=true");
    }

    Jvm jvm;
    if (!jvm.create(classpath, props, error)) {
        std::printf("[host] JVM create failed: %s\n", error.c_str());
        return 2;
    }
    JNIEnv* env = jvm.env;
    std::printf("[host] jvm created (%s)\n", mode == "host" ? "RegisterNatives" : "System.load");

    jclass shadow_memory = env->FindClass("gen_nms/shadow/ShadowMemory");
    if (shadow_memory == nullptr) {
        std::printf("[host] FindClass(gen_nms.shadow.ShadowMemory) failed: %s\n",
                describe_pending(env).c_str());
        return 3;
    }
    if (mode == "host") {
        if (!register_shadow_natives(env, shadow_memory, error)) {
            std::printf("[host] %s\n", error.c_str());
            return 3;
        }
        std::printf("[host] RegisterNatives(gen_nms.shadow.ShadowMemory) -> 7 methods bound\n");
    }
    env->DeleteLocalRef(shadow_memory);

    DriverApi api;
    if (!load_driver_api(env, api, error)) {
        std::printf("[host] %s\n", error.c_str());
        return 3;
    }

    const long long static_base = static_cast<long long>(env->CallStaticLongMethod(
            api.shadow_memory, api.shadow_memory_static_base));
    note("[host] static shadow region base=0x%llx (SHADOW_STATIC_BYTES block from C++ pool)",
            static_cast<unsigned long long>(static_base));

    run_native_binding_tests(env, api, bridge_dll, mode.c_str());
    run_accessor_tests(env, api, points, static_base);
    run_i16_api_test(env, api);
    run_mixin_test(env, api, mod_jar, shadow_root, points);

    note("");
    note("== C++ shadow-object pool telemetry ==");
    note("[pool] allocs=%zu frees=%zu used=%zu peak=%zu chunks=%zu jni_calls=%zu",
            mc_shadow_pool_allocs(), mc_shadow_pool_frees(), mc_shadow_pool_used(),
            mc_shadow_pool_peak(), mc_shadow_pool_chunks(), mc_shadow_jni_calls());
    check(mc_shadow_pool_allocs() > 0, "C++ pool served the shadow allocations");
    check(mc_shadow_pool_frees() > 0, "shadowRelease returned blocks to the C++ pool");

    note("");
    if (g_fail == 0) {
        std::printf("RESULT: PASS (%d checks)\n", g_pass);
        jvm.destroy();
        return 0;
    }
    std::printf("RESULT: FAIL (%d failed, %d passed)\n", g_fail, g_pass);
    jvm.destroy();
    return 1;
}
