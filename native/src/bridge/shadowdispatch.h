// ============================================================================
//  Shadow method dispatch (M-A shadow layer, C-category methods).
//
//  The generator (tools/codegen/gen-nms) emits, next to the Java shadow tree:
//
//      tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h
//          mc_shadow_method_entry[]      -- methodId -> metadata + curated handler fn pointer
//          mc_shadow_table_ret[]         -- per-entry return descriptor character (validation)
//          mc_shadow_dispatch_find()     -- generated dense jump-table switch methodId -> index
//
//  This translation unit compiles that table into the bridge and exposes:
//
//    * one JNI entry point per primitive return kind, bound to
//      gen_nms.shadow.ShadowDispatch (either by the host via mc_shadow_dispatch_bind_jni()
//      or by JNI symbol-name resolution when the Java side System.load()s the bridge);
//    * the curated C++ handlers (fn != nullptr).  Entries with fn == nullptr are
//      *deliberately unimplemented*: calling them throws UnsupportedOperationException
//      naming class#member, descriptor, method id and what is missing.  Nothing ever
//      returns a fake 0/null/false for an unimplemented method.
//    * a shadow-object <-> entity-pool slot binding (Entity.getX/getY/getZ need one) and
//      introspection helpers used by the end-to-end test and health checks.
//
//  Contract:
//    * dispatch is O(1): one call into the generated dense jump-table lookup
//      (mc_shadow_dispatch_find: Fibonacci-hash bucket -> jump table -> 1-2 immediate
//      compares -> table index), then one indirect call to the curated handler.  The
//      generated lookup is the exported C entry point itself, so no second frame is added
//      on the hot path (/Od Debug builds never inline helper functions);
//    * the Java call site passes (methodId, sigHash, selfPtr, a0, a1); the dispatcher
//      validates sigHash (FNV-1a 32 of the canonical JVM descriptor) and the return kind
//      against the table entry before invoking a handler -- a Java tree and a C++ table
//      built from different mappings fail with an explicit error instead of a wrong value;
//    * reference ABI (v2): a reference argument arrives as the shadow object's C++ pointer in
//      a0/a1 (validated: null / freed / foreign pointers fail explicitly, never dereferenced),
//      and a reference return is a pointer the handler allocates with mc_shadow_obj_alloc()
//      from the generated class layout; the Java call site wraps it in the declared shadow
//      class.  Strings/arrays/non-shadow objects are refused at generation or Java runtime;
//    * handler failures (e.g. unbound entity) are reported as IllegalStateException with
//      the precise missing wiring; JNI-bound errors never leak a C++ exception;
//    * mc_shadow_dispatch_last_error() is thread local and valid until the next dispatch
//      call on the same thread.
// ============================================================================
#ifndef MCCHAJIAN_BRIDGE_SHADOWDISPATCH_H
#define MCCHAJIAN_BRIDGE_SHADOWDISPATCH_H

#include <jni.h>
#include <stdint.h>

// ---- handler ABI: a curated handler gets the receiver pointer + up to eight 64-bit argument
//      slots (primitive bits, a shadow-object pointer for a reference argument, or the int
//      ordinal of a bridged enum constant) and writes the result into r (i64 holds a
//      shadow-object pointer for reference returns, an int ordinal for enum returns, and the
//      raw 64-bit value for everything else).  Return 1 = ok, 0 = failed (see last_error).
//
//      ABI v3 is append-only over v2: the first fields keep their meaning/offset and the new
//      argument slots (a2..a7) + the enum-receiver ordinal were appended at the end.  No
//      existing handler reads them, and no ABI version string had to change.
struct mc_shadow_call {
    void* self;   // C++ shadow-object pointer (0 for static methods / enum receivers)
    uint64_t a0;  // primitive argument 0 bits, or a reference argument's shadow-object pointer
    uint64_t a1;  // primitive argument 1 bits, or a reference argument's shadow-object pointer
    union {
        int32_t i32;
        int64_t i64;  // also the shadow-object pointer of a reference return (0 = null)
        float f32;
        double f64;
        uint8_t z;
        int8_t i8;
        int16_t i16;
        uint16_t c;
    } r;
    // ---- appended for ABI v3 (arity 3..6 + bridged enum receivers) ---------------------
    uint64_t a2;            // primitive argument 2 bits
    uint64_t a3;            // primitive argument 3 bits
    uint64_t a4;            // primitive argument 4 bits
    uint64_t a5;            // primitive argument 5 bits
    uint32_t self_ordinal;  // ordinal of a bridged-enum receiver (self == nullptr)
    uint32_t reserved0;     // keep the struct 8-byte aligned
    // ---- appended for arity 7..8 (still ABI v3: append-only, no version change) ---------
    uint64_t a6;            // primitive argument 6 bits
    uint64_t a7;            // primitive argument 7 bits
};
typedef int (*mc_shadow_fn)(mc_shadow_call* call);

#ifdef __cplusplus
extern "C" {
#endif

// Reason a C++ handler returned 0 (thread local; "" when the last dispatch succeeded).
const char* mc_shadow_dispatch_last_error(void);

// ---- table introspection (diagnostics / end-to-end evidence) ------------------------------
uint64_t mc_shadow_dispatch_table_fingerprint(void);   // 0 = no generated table compiled in
uint32_t mc_shadow_dispatch_table_size(void);
uint32_t mc_shadow_dispatch_implemented_count(void);   // entries implemented at all (C++ or java_native)
uint32_t mc_shadow_dispatch_cpp_handler_count(void);   // entries with a curated C++ handler
uint32_t mc_shadow_dispatch_java_native_count(void);   // entries implemented in Java (0 JNI)
int      mc_shadow_dispatch_find(uint32_t method_id);  // O(1) table index, -1 = unknown
uint32_t mc_shadow_dispatch_sig_hash(uint32_t method_id); // 0 = method id not in the table
// methodId of the n-th implemented (fn != nullptr) entry, 0 when out of range.  Used by the
// dispatch end-to-end benchmark to obtain a real implemented id without reflection.
uint32_t mc_shadow_dispatch_implemented_id(uint32_t ordinal);

// ---- optional world-clock binding (Level.getDayTime) --------------------------------------
// The host owns the mc_worldtime state machine (native/src/world/worldtime.h).  Binding it makes
// Level.getDayTime() return the real day_time (0..23999) of that state machine; while unbound the
// method fails explicitly (IllegalStateException naming this call) instead of inventing a time.
// Struct tag only: the definition is native/src/world/worldtime.h, which this header does not need.
struct mc_worldtime;
int mc_shadow_dispatch_bind_worldtime(struct mc_worldtime* wt); // 1 ok, 0 = null pointer
int mc_shadow_dispatch_unbind_worldtime(void);                  // 1 ok

// ---- shadow object <-> entity-pool slot binding -------------------------------------------
// Entity.getX/getY/getZ read the entity-pool coordinates of the bound slot.  The host binds
// the shadow object right after spawn (ShadowDispatch.bindEntity(ptr, slot)); a dispatch on an
// unbound or stale object fails explicitly instead of returning 0.0.
int mc_shadow_dispatch_bind_entity(void* shadow_obj, uint32_t entity_slot); // 1 ok, 0 error
int mc_shadow_dispatch_unbind_entity(void* shadow_obj);                     // 1 ok, 0 error

// ---- generated shadow layout (reference ABI) ---------------------------------------------
// The generator also emits shadow_layout.h (next to the dispatch table): class -> instance bytes
// and class#member -> slot tables.  The reference ABI uses it to read a reference argument's
// slots (e.g. BlockPos x/y/z) and to allocate a returned shadow object.  All lookups are pure
// data + binary search: no allocation, no JNI.  0 / nullptr = no generated layout / unknown.
uint64_t mc_shadow_layout_fingerprint(void);
uint32_t mc_shadow_layout_cell_count(void);
uint32_t mc_shadow_layout_class_count(void);
// 1 = found (out parameters filled), 0 = no such class#member.
int mc_shadow_layout_lookup(const char* cls, const char* member, uint32_t* offset_out,
                            uint32_t* width_out, int* is_ref_out);
// Bytes mc_shadow_obj_alloc() needs for one shadow object of the class; 0 = unknown class.
uint32_t mc_shadow_layout_object_bytes(const char* cls);

// ---- JNI binding (host authority path) ----------------------------------------------------
// RegisterNatives every gen_nms.shadow.ShadowDispatch native method.
// Returns the number registered (> 0), 0 when the class is absent (pending exception is
// cleared), -1 when RegisterNatives failed.  The pre-generated JNI symbol names make this
// optional: a Java side that System.load()s the bridge resolves them without registration.
int mc_shadow_dispatch_bind_jni(JNIEnv* env);

#ifdef __cplusplus
}
#endif

#endif  // MCCHAJIAN_BRIDGE_SHADOWDISPATCH_H
