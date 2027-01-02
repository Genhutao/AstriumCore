// The primary thread owns the native row. Never return a pointer or allow
// plugins to retain a direct view of inventory/offer bytes.
jlongArray JNICALL mc_jni_villagerInfo(JNIEnv* env, jclass, jint dim, jint wire) {
    MC_JNI_GUARD_BEGIN
    if (wire<=0 || !world_data_for_java(env,"villagerInfo")) return nullptr;
    const auto* profile = mc::mobs::villager::read(dim,static_cast<std::uint32_t>(wire));
    if (!profile) return nullptr;
    const jlong row[] = {
        static_cast<jlong>(profile->revision),
        static_cast<jlong>(mc::mobs::villager::uuid_prefix | static_cast<std::uint64_t>(dim)),
        static_cast<jlong>(mc::mobs::villager::variant | profile->id),
        profile->kind,profile->job,profile->level,profile->xp,profile->restocks
    };
    auto out = env->NewLongArray(8);
    if (out) env->SetLongArrayRegion(out,0,8,row);
    return out;
    MC_JNI_GUARD_END(env,"mc_jni_villagerInfo",nullptr)
}

// Minecraft BlockPos packing. MIN_VALUE would require an out-of-world X,
// so absent memories and failed writes cannot alias a valid site.
jlong JNICALL mc_jni_villagerMemory(JNIEnv* env,jclass,jint dim,jint wire,jint key,jint action,jlong raw) {
    constexpr jlong missing=(std::numeric_limits<jlong>::min)();
    MC_JNI_GUARD_BEGIN
    if (wire<=0 || !world_data_for_java(env,"villagerMemory")) return missing;
    const auto bits=static_cast<std::uint64_t>(raw);
    const auto decode=[](std::uint64_t value,int sign) {
        return static_cast<int>((value&static_cast<unsigned>(2*sign-1))^static_cast<unsigned>(sign))-sign;
    };
    mc::mobs::villager::Site location{decode(bits>>38,1<<25),decode(bits,1<<11),decode(bits>>12,1<<25)};
    if (!mc::mobs::villager::memory(dim,static_cast<std::uint32_t>(wire),key,action,location)) return missing;
    if (action) return 1;
    if (!location.assigned()) return missing;
    const auto x=static_cast<std::uint64_t>(location.x)&0x3ffffffU;
    const auto z=static_cast<std::uint64_t>(location.z)&0x3ffffffU;
    return static_cast<jlong>((x<<38)|(z<<12)|(static_cast<unsigned>(location.y)&4095U));
    MC_JNI_GUARD_END(env,"mc_jni_villagerMemory",missing)
}

jint JNICALL mc_jni_villagerWire(JNIEnv* env, jclass, jint dim, jlong high, jlong low) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"villagerWire")) return 0;
    return mc::mobs::villager::wire_for(dim,static_cast<std::uint64_t>(high),static_cast<std::uint64_t>(low));
    MC_JNI_GUARD_END(env,"mc_jni_villagerWire",0)
}

jbyteArray JNICALL mc_jni_villagerBook(JNIEnv* env, jclass, jint dim, jint wire, jlong revision) {
    MC_JNI_GUARD_BEGIN
    if (wire<=0 || revision<=0 || !world_data_for_java(env,"villagerBook")) return nullptr;
    const auto* profile = mc::mobs::villager::read(dim,static_cast<std::uint32_t>(wire));
    if (!profile || profile->revision != static_cast<std::uint64_t>(revision)) return nullptr;
    const auto& bytes = profile->book;
    const auto length = bytes ? static_cast<jsize>(bytes->size()) : 0;
    auto out = env->NewByteArray(length);
    if (out && length) env->SetByteArrayRegion(out,0,length,reinterpret_cast<const jbyte*>(bytes->data()));
    return out;
    MC_JNI_GUARD_END(env,"mc_jni_villagerBook",nullptr)
}

jlong JNICALL mc_jni_villagerEdit(JNIEnv* env, jclass, jint dim, jint wire, jlong revision,
                                   jint kind, jint job, jint level, jint xp, jint restocks, jbyteArray book) {
    MC_JNI_GUARD_BEGIN
    if (wire<=0 || revision<=0 || !world_data_for_java(env,"villagerEdit")) return 0;
    mc::mobs::villager::Bytes bytes;
    if (book) {
        const auto n = env->GetArrayLength(book);
        if (n<0 || static_cast<std::size_t>(n)>mc::mobs::villager::max_book) return 0;
        bytes.resize(static_cast<std::size_t>(n));
        if (n) env->GetByteArrayRegion(book,0,n,reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return 0;
    }
    return static_cast<jlong>(mc::mobs::villager::edit(dim,static_cast<std::uint32_t>(wire),
            static_cast<std::uint64_t>(revision),kind,job,level,xp,restocks,book ? &bytes : nullptr));
    MC_JNI_GUARD_END(env,"mc_jni_villagerEdit",0)
}

jboolean JNICALL mc_jni_villagerShake(JNIEnv* env, jclass, jint dim, jint wire) {
    MC_JNI_GUARD_BEGIN
    return wire>0 && world_data_for_java(env,"villagerShake") &&
            mc::mobs::villager::shake(dim,static_cast<std::uint32_t>(wire)) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_villagerShake",JNI_FALSE)
}

jboolean JNICALL mc_jni_villagerTrading(JNIEnv* env, jclass, jint dim, jint wire, jint player) {
    MC_JNI_GUARD_BEGIN
    return wire>0 && world_data_for_java(env,"villagerTrading") &&
            mc::mobs::villager::trading(dim,static_cast<std::uint32_t>(wire),player) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_villagerTrading",JNI_FALSE)
}
