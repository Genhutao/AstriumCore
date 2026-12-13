// ============================================================================
//  Native helpers for the shadow-memory end-to-end test.
//
//  These live in the TEST layer (not in native/src/bridge) on purpose: the
//  production bridge only exposes allocation/telemetry.  Each helper writes to /
//  reads from the C++ shadow-object memory handed out by mc_shadow_obj_alloc(),
//  which is exactly the memory the generated Java shadow getters/setters access
//  through Unsafe — this is the C++ side of the same allocation.
//
//  Every helper bumps mc_shadow_note_jni_call(), so the test can prove that the
//  Java read loop itself performs zero JNI calls (counter delta == 0).
// ============================================================================
#include "shadowmem.h"

#include <jni.h>

#include <cstddef>
#include <cstdint>
#include <cstring>

namespace {

unsigned char* at(jlong ptr, jint off) {
    return reinterpret_cast<unsigned char*>(static_cast<std::uintptr_t>(ptr)) +
           static_cast<std::ptrdiff_t>(off);
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL Java_ShadowMemoryTest_nWriteI8(JNIEnv* /*env*/, jclass /*cls*/,
                                                     jlong ptr, jint off, jint value) {
    mc_shadow_note_jni_call();
    *reinterpret_cast<std::int8_t*>(at(ptr, off)) = static_cast<std::int8_t>(value);
}

JNIEXPORT void JNICALL Java_ShadowMemoryTest_nWriteI16(JNIEnv* /*env*/, jclass /*cls*/,
                                                      jlong ptr, jint off, jint value) {
    mc_shadow_note_jni_call();
    const std::int16_t v = static_cast<std::int16_t>(value);
    std::memcpy(at(ptr, off), &v, sizeof(v));
}

JNIEXPORT void JNICALL Java_ShadowMemoryTest_nWriteI32(JNIEnv* /*env*/, jclass /*cls*/,
                                                      jlong ptr, jint off, jint value) {
    mc_shadow_note_jni_call();
    const std::int32_t v = static_cast<std::int32_t>(value);
    std::memcpy(at(ptr, off), &v, sizeof(v));
}

JNIEXPORT void JNICALL Java_ShadowMemoryTest_nWriteI64(JNIEnv* /*env*/, jclass /*cls*/,
                                                      jlong ptr, jint off, jlong value) {
    mc_shadow_note_jni_call();
    const std::int64_t v = static_cast<std::int64_t>(value);
    std::memcpy(at(ptr, off), &v, sizeof(v));
}

JNIEXPORT void JNICALL Java_ShadowMemoryTest_nWriteF32(JNIEnv* /*env*/, jclass /*cls*/,
                                                      jlong ptr, jint off, jfloat value) {
    mc_shadow_note_jni_call();
    const float v = value;
    std::memcpy(at(ptr, off), &v, sizeof(v));
}

JNIEXPORT void JNICALL Java_ShadowMemoryTest_nWriteF64(JNIEnv* /*env*/, jclass /*cls*/,
                                                      jlong ptr, jint off, jdouble value) {
    mc_shadow_note_jni_call();
    const double v = value;
    std::memcpy(at(ptr, off), &v, sizeof(v));
}

JNIEXPORT void JNICALL Java_ShadowMemoryTest_nWriteZ(JNIEnv* /*env*/, jclass /*cls*/,
                                                    jlong ptr, jint off, jint value) {
    mc_shadow_note_jni_call();
    *reinterpret_cast<std::uint8_t*>(at(ptr, off)) = value != 0 ? std::uint8_t{1} : std::uint8_t{0};
}

JNIEXPORT void JNICALL Java_ShadowMemoryTest_nWriteC(JNIEnv* /*env*/, jclass /*cls*/,
                                                    jlong ptr, jint off, jint value) {
    mc_shadow_note_jni_call();
    const std::uint16_t v = static_cast<std::uint16_t>(value);
    std::memcpy(at(ptr, off), &v, sizeof(v));
}

JNIEXPORT jint JNICALL Java_ShadowMemoryTest_nReadI8(JNIEnv* /*env*/, jclass /*cls*/,
                                                    jlong ptr, jint off) {
    mc_shadow_note_jni_call();
    return static_cast<jint>(*reinterpret_cast<const std::int8_t*>(at(ptr, off)));
}

JNIEXPORT jint JNICALL Java_ShadowMemoryTest_nReadI16(JNIEnv* /*env*/, jclass /*cls*/,
                                                     jlong ptr, jint off) {
    mc_shadow_note_jni_call();
    std::int16_t v = 0;
    std::memcpy(&v, at(ptr, off), sizeof(v));
    return static_cast<jint>(v);
}

JNIEXPORT jint JNICALL Java_ShadowMemoryTest_nReadI32(JNIEnv* /*env*/, jclass /*cls*/,
                                                     jlong ptr, jint off) {
    mc_shadow_note_jni_call();
    std::int32_t v = 0;
    std::memcpy(&v, at(ptr, off), sizeof(v));
    return static_cast<jint>(v);
}

JNIEXPORT jlong JNICALL Java_ShadowMemoryTest_nReadI64(JNIEnv* /*env*/, jclass /*cls*/,
                                                      jlong ptr, jint off) {
    mc_shadow_note_jni_call();
    std::int64_t v = 0;
    std::memcpy(&v, at(ptr, off), sizeof(v));
    return static_cast<jlong>(v);
}

JNIEXPORT jfloat JNICALL Java_ShadowMemoryTest_nReadF32(JNIEnv* /*env*/, jclass /*cls*/,
                                                       jlong ptr, jint off) {
    mc_shadow_note_jni_call();
    float v = 0.0F;
    std::memcpy(&v, at(ptr, off), sizeof(v));
    return static_cast<jfloat>(v);
}

JNIEXPORT jdouble JNICALL Java_ShadowMemoryTest_nReadF64(JNIEnv* /*env*/, jclass /*cls*/,
                                                        jlong ptr, jint off) {
    mc_shadow_note_jni_call();
    double v = 0.0;
    std::memcpy(&v, at(ptr, off), sizeof(v));
    return static_cast<jdouble>(v);
}

JNIEXPORT jint JNICALL Java_ShadowMemoryTest_nReadZ(JNIEnv* /*env*/, jclass /*cls*/,
                                                   jlong ptr, jint off) {
    mc_shadow_note_jni_call();
    return *reinterpret_cast<const std::uint8_t*>(at(ptr, off)) != 0 ? 1 : 0;
}

JNIEXPORT jint JNICALL Java_ShadowMemoryTest_nReadC(JNIEnv* /*env*/, jclass /*cls*/,
                                                   jlong ptr, jint off) {
    mc_shadow_note_jni_call();
    std::uint16_t v = 0;
    std::memcpy(&v, at(ptr, off), sizeof(v));
    return static_cast<jint>(v);
}

}  // extern "C"
