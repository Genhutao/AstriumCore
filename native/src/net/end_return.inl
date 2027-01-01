// Only read the return area. A furnace, player build or bed at the world
// spawn must survive the trip. Search the original column first, then close
// neighbours. No ticket is issued if every loaded landing is unsafe.
namespace end_return {

bool hazard(std::string_view name) {
    return survival_is_water(name) || survival_is_lava(name) || survival_is_fire(name) ||
        name=="powder_snow" || name=="cactus" || name=="magma_block" ||
        name=="campfire" || name=="soul_campfire" || name=="sweet_berry_bush" ||
        name=="wither_rose" || name=="pointed_dripstone" || name=="nether_portal" ||
        name=="end_gateway" || name=="end_portal";
}

bool entrance(mc_chunk_store* store,double x,double y,double z) {
    if (!portal_events::safe(store,{0,x,y,z})) return false;
    const int bx=static_cast<int>(std::floor(x)), by=static_cast<int>(std::floor(y)),
              bz=static_cast<int>(std::floor(z));
    const auto feet=dim_block_name(store,bx,by,bz);
    const auto head=dim_block_name(store,bx,static_cast<int>(std::floor(y+1.62)),bz);
    return (feet=="end_portal" && (head=="end_portal" || !hazard(head))) ||
           (head=="end_portal" && !hazard(feet));
}

bool fallback(mc_chunk_store* store,double& x,double& y,double& z) {
    const auto spawn=play_world_spawn();
    const int sy=std::clamp(static_cast<int>(spawn.y),-63,318);
    const auto column=[&](int bx,int bz,bool full) {
        if (std::abs(bx)>=29999999 || std::abs(bz)>=29999999 ||
            (!mc_store_chunk_is_loaded(store,bx>>4,bz>>4) &&
             (!dim_load_chunk(store,bx>>4,bz>>4) || !mc_store_chunk_is_loaded(store,bx>>4,bz>>4))))
            return false;
        const auto test=[&](int by) {
            if (by < -63 || by > 318) return false;
            const auto support=mc_store_get(store,bx,by-1,bz);
            if (!support) return false;
            const double cx=bx+.5, cz=bz+.5;
            const auto top=mc::collision::bounds(support,bx,by-1,bz).surface(
                    cx-.3,cz-.3,cx+.3,cz+.3,by+1.e-6);
            if (std::abs(top-by)>1.e-6 || hazard(dim_block_name(store,bx,by-1,bz))) return false;
            for (int i=by;i<=by+1;++i)
                if (mc_store_get(store,bx,i,bz) && hazard(dim_block_name(store,bx,i,bz))) return false;
            if (!portal_events::safe(store,{0,cx,static_cast<double>(by),cz})) return false;
            x=cx; y=by; z=cz;
            return true;
        };
        if (!full && test(sy)) return true;
        for (int d=full?5:1;d<=(full?381:4);++d) if (test(sy+d) || test(sy-d)) return true;
        return false;
    };
    for (bool full : {false,true}) for (int r=0;r<=(full?2:8);++r)
        for (int dx=-r;dx<=r;++dx) for (int dz=-r;dz<=r;++dz)
            if ((std::abs(dx)==r || std::abs(dz)==r) && column(spawn.x+dx,spawn.z+dz,full)) return true;
    return false;
}
} // namespace end_return
