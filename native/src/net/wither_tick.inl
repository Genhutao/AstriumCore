// Publish only after every dimension has released its viewer locks. Bukkit
// reads the same tracking sets used by Add Entity and Remove Entities.
void publish_wither_bars() {
    HostActionCall call;
    wither_bars_dirty=!wither_bars.empty();
    if (call.env && call.jni.wither_bars) {
        auto n=static_cast<jsize>(wither_bars.size());
        auto rows=call.env->NewIntArray(n);
        if (rows) {
            if (n) call.env->SetIntArrayRegion(rows,0,n,wither_bars.data());
            if (!call.env->ExceptionCheck())
                call.env->CallStaticVoidMethod(call.jni.bootstrap_cls,call.jni.wither_bars,rows);
            call.env->DeleteLocalRef(rows);
        }
        if (call.failed("networkWitherBars")) wither_bars_dirty=true;
    }
    wither_bars.clear();
}

void wither_regain(int dim,int wire,int reason,double amount) {
    int actual=-1;
    mc_mob_view actor{};
    if (!mc::mobs::lookup(wire,actual,actor) || actual!=dim ||
        actor.net_type!=mc::mobs::wither::type || actor.health>=mc::mobs::wither::max_health) return;
    HostActionCall call;
    if (call.jni.wither_heal) {
        if (!call.env) return;
        amount=call.env->CallStaticDoubleMethod(call.jni.bootstrap_cls,call.jni.wither_heal,dim,wire,reason,amount);
        if (call.failed("networkWitherHeal")) return;
    }
    mc::mobs::wither::heal(dim,wire,actor.health,amount);
}

void settle_withers(int dimension) {
    using mc::mobs::wither::Phase;
    static std::vector<mc::mobs::wither::Event> pending;
    mc::mobs::wither::consume(dimension,pending);
    for (const auto& e:pending) {
        if (e.phase==Phase::starting || e.phase==Phase::regenerate) {
            const bool start=e.phase==Phase::starting;
            wither_regain(dimension,e.wire,start ? 0 : 1,start ? 10. : 1.);
            continue;
        }
        if (e.phase!=Phase::detonate) continue;
        int actual=-1;
        mc_mob_view actor{};
        if (!mc::mobs::lookup(e.wire,actual,actor) || actual!=dimension ||
            !mc::mobs::wither::active(dimension,e.wire)) continue;
        float radius=7.f;
        bool fire=false;
        HostActionCall call;
        if (call.jni.wither_prime) {
            if (!call.env) continue;
            const auto result=call.env->CallStaticLongMethod(call.jni.bootstrap_cls,call.jni.wither_prime,
                                                              dimension,e.wire);
            if (call.failed("networkWitherPrime") || result<0) continue;
            radius=std::bit_cast<float>(static_cast<std::uint32_t>(result));
            fire=((result>>32)&1)!=0;
        }
        if (!mc::mobs::wither::active(dimension,e.wire) ||
            mc::mobs::wither::invulnerable(dimension,e.wire)) continue;
        fireball_tick::explode(dimension,e.wire,11,e.wire,false,{actor.x,actor.y+2.975,actor.z},radius,fire);
        end_world::effect({static_cast<int>(std::floor(actor.x)),static_cast<int>(std::floor(actor.y)),
                           static_cast<int>(std::floor(actor.z))},1023,0,dimension);
    }
}
