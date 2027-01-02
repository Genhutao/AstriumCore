// Wind Charged uses the same collision volume sampling as a damaging
// explosion. All plugin notifications happen outside these reads or writes.
jdouble JNICALL mc_jni_trialExposure(JNIEnv* env, jclass, jint dim, jdouble x, jdouble y, jdouble z,
        jdouble px, jdouble py, jdouble pz, jdouble width, jdouble height) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"trialExposure") || dim<0 || dim>2 ||
        !(std::abs(x)<=30000000 && std::abs(z)<=30000000 && std::abs(y)<=4096 &&
          std::abs(px-x)<=12 && std::abs(py-y)<=12 && std::abs(pz-z)<=12 &&
          width>0 && width<=20 && height>0 && height<=20)) return 0;
    const auto* store=mc_store_dimension_store(dim);
    return store ? mc::blast::exposure(store,x,y,z,px,py,pz,width,height) : 0.;
    MC_JNI_GUARD_END(env,"mc_jni_trialExposure",0.)
}

jintArray JNICALL mc_jni_trialWindBlocks(JNIEnv* env, jclass, jint dim, jdouble x, jdouble y,
                                        jdouble z, jfloat radius, jlong seed) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"trialWindBlocks") || dim<0 || dim>2 || !(radius>=3 && radius<=5)) return nullptr;
    const auto* store=mc_store_dimension_store(dim);
    if (!store) return nullptr;
    auto rng=static_cast<std::uint64_t>(seed) | 1u;
    const auto random=[&] {
        rng^=rng>>12; rng^=rng<<25; rng^=rng>>27;
        return static_cast<float>((rng*0x2545F4914F6CDD1DULL)>>40)*(1.f/16777216.f);
    };
    std::vector<jint> result;
    int cx=INT32_MIN,cz=INT32_MIN;
    bool loaded=false;
    auto sample=[&](int bx,int by,int bz)->std::uint32_t {
        if (by<(dim?0:-64) || by>=(dim?256:320)) return UINT32_MAX;
        if (cx!=(bx>>4) || cz!=(bz>>4)) {
            cx=bx>>4; cz=bz>>4;
            loaded=mc_store_chunk_is_loaded(store,cx,cz)!=0;
        }
        if (!loaded) return UINT32_MAX;
        const auto state=mc_store_get(store,bx,by,bz);
        if (!mc::blast::known(state) || mc::blast::air(state)) return state;
        const char* name=mc_reg_block_name(mc_reg_block_of_state_exact(state));
        return !name || mc_block_tag_contains_name("minecraft:blocks_wind_charge_explosions",name) ?
            UINT32_MAX : state;
    };
    mc::blast::trace<true>(x,y,z,radius,false,sample,random,[&](mc::blast::Cell cell,bool) {
        result.insert(result.end(),{cell.x,cell.y,cell.z,static_cast<jint>(cell.state)});
    });
    const auto length=static_cast<jsize>(result.size());
    auto output=env->NewIntArray(length);
    if (length && output) env->SetIntArrayRegion(output,0,length,result.data());
    return output;
    MC_JNI_GUARD_END(env,"mc_jni_trialWindBlocks",nullptr)
}

jboolean JNICALL mc_jni_trialMobMotion(JNIEnv* env, jclass, jint dim, jint wire,
        jdouble vx, jdouble vy, jdouble vz, jdouble x, jdouble y, jdouble z) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"trialMobMotion") || dim<0 || dim>2 || wire<=0) return JNI_FALSE;
    mc_mob_view mob{};
    int actual=-1;
    if (!mc::mobs::lookup(static_cast<std::uint32_t>(wire),actual,mob) || actual!=dim ||
        mob.health<=0 || mob.vx!=vx || mob.vy!=vy || mob.vz!=vz || mob.net_type==mc::mobs::kDragonType)
        return JNI_FALSE;
    return mc::mobs::replace_motion(mob,x,y,z) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_trialMobMotion",JNI_FALSE)
}
