// Shared with the dragon test so both encounter ledgers and their wire IDs
// are exercised through the real pool, parser, tick and save implementation.
namespace city_test {
int requests = 0;
bool spawn(int dimension, int, int reason) {
    CHECK(dimension==2 && reason==static_cast<int>(Origin::end_city));
    return ++requests>1; // a plugin vetoes the first native request
}

void structure(bool tower, bool ship) {
    using Bytes = mc::chunkdata::Bytes;
    auto root=mc_nbt_new_compound("structures");
    auto append=[](mc_nbt_tag* parent, mc_nbt_tag* child) {
        CHECK(parent && child && mc_nbt_append(parent,child)==1);
    };
    auto starts=mc_nbt_new_compound(mc::structures::kStarts);
    auto city=mc_nbt_new_compound("minecraft:end_city");
    append(city,mc_nbt_new_string("id","minecraft:end_city"));
    append(city,mc_nbt_new_int("ChunkX",6));
    append(city,mc_nbt_new_int("ChunkZ",6));
    auto parts=mc_nbt_new_list("Children",MC_NBT_COMPOUND);
    auto part=[&](std::array<std::int32_t,6> bounds) {
        auto child=mc_nbt_new_compound("");
        append(child,mc_nbt_new_int_array("BB",bounds.data(),bounds.size()));
        append(parts,child);
    };
    part({102,63,102,106,tower ? 85 : 86,106});
    if (ship) part({116,58,97,124,72,111});
    append(city,parts);
    append(starts,city);
    append(root,starts);
    auto bytes=std::make_shared<Bytes>(mc_nbt_serialized_size(root));
    CHECK(!bytes->empty() && mc_nbt_serialize(root,bytes->data(),bytes->size())==bytes->size());
    mc_nbt_free(root);
    mob_fixture::end_city=bytes;
}

void flight() {
    using mc::fireballs::Vec;
    using namespace shulker;
    for (int level=-1;level<=9;++level) {
        int count=0;
        for (std::uint32_t i=0;i<16;++i) count+=shell_roll(i,level);
        CHECK(count==8+std::clamp(level,0,8));
    }
    CHECK(close(armored(4),1.12) && close(armored(60),50.4));
    CHECK(!armored(-1.) && !armored(std::numeric_limits<double>::infinity()));
    Attack attack;
    int delay=0;
    CHECK(!attack.advance(3,delay) && delay==20 && attack.opened());
    for (delay=19;delay>0;--delay) CHECK(!attack.advance(3,delay));
    CHECK(attack.advance(3,delay));
    CHECK(attack.extension==20 && height(attack.extension)==2.);
    CHECK(close(height(10),1.5) && height(0)==1. && height(100)==2.);
    CHECK(hit_height(112,20u<<extension_shift,.4)==2. && hit_height(113,20u<<extension_shift,.4)==.4);
    delay=Attack::recovery(9);
    CHECK(!attack.advance(4,delay) && delay==110);
    CHECK(!attack.advance(0,delay) && !attack.opened());
    for (int tick=1;tick<20;++tick) CHECK(!attack.advance(0,delay));
    CHECK(!attack.extension && !attack.opened());
    Guidance<Vec> guide;
    double target=11.;
    CHECK(!guide.edit(5,&target,1));
    guide.enabled=true;
    CHECK(guide.edit(5,&target,1) && guide.target==11);
    for (double bad : {-1.,3.5,2147483648.,std::numeric_limits<double>::quiet_NaN()}) {
        CHECK(!guide.edit(5,&bad,1) && guide.target==11);
        CHECK(!guide.edit(8,&bad,1));
    }
    const double bad_delta[]{8,1,0}, good_delta[]{.1,.2,.3};
    CHECK(guide.edit(6,good_delta,3) && !guide.edit(6,bad_delta,3) && close(guide.delta.y,.2));
    CHECK(!guide.edit(7,&target,1) && !guide.edit(6,&target,1) && !guide.edit(5,nullptr,1));
    const auto clear=[](Vec p){return p.x<=0.;};
    const auto random=[](){return 0x400u;};
    Vec velocity{};
    guide.guide({0,0,0},velocity,{4,0,4},clear,random);
    CHECK(guide.direction==3 && velocity.z>0. && !velocity.x && guide.steps==49);
    guide.guide({0,0,4},velocity,{4,0,4},[](Vec){return true;},random);
    CHECK(guide.direction==5 && velocity.x>0.);
    guide.steer({0,0,0},{1,0,0},clear,0);
    CHECK(guide.direction==-1 && guide.delta.x>0.);
    target=0;
    CHECK(guide.edit(5,&target,1));
    guide.guide({0,0,0},velocity,{4,0,4},clear,random);
    CHECK(close(velocity.y,-.04));
}

void storage(const std::filesystem::path& dir) {
    const auto file=dir/"city.dat";
    end::Arena arena;
    arena.city_sites=3;
    villager::Settlements settlements;
    Record row{"shulker",shulker::type,{}};
    row.state.origin=Origin::end_city;
    row.state.health=30.;
    row.state.y=64.;
    row.state.attack_cooldown=56;
    CHECK(save_records(file,2,{row,row},false,&arena,&settlements));
    std::ifstream stream(file,std::ios::binary);
    const std::vector<char> data{std::istreambuf_iterator<char>(stream),{}};
    stream.close();
    CHECK(data.size()>13 && std::string_view(data.data(),7)=="MCMOB17");
    CHECK(!save_records(file,2,{row,row,row},false,&arena,&settlements));
    CHECK(!save_records(file,0,{row},false,&arena,&settlements));
    CHECK(!save_records(file,2,{row},false,&arena));
    auto rejected=row;
    rejected.state.health=31.;
    CHECK(!save_records(file,2,{rejected},false,&arena,&settlements));
    rejected=row;
    rejected.net_type=shulker::bullet_type;
    CHECK(!save_records(file,2,{rejected},false,&arena,&settlements));
    bool down=false;
    end::Arena restored;
    std::vector<Record> rows;
    CHECK(load_records(file,2,rows,&down,&restored,&settlements));
    CHECK(!down && restored.city_sites==3 && rows.size()==2 && rows[0].state.attack_cooldown==56);
    rows.clear();
    CHECK(!load_records(file,2,rows,&down,&restored));
    for (int mode=0;mode<4;++mode) {
        auto damaged=data;
        // Last two payload bytes are the site ledger. A correct CRC cannot
        // legitimize an out-of-range bit or more live residents than visits.
        damaged[damaged.size()-6]=1;
        if (mode==2) damaged[damaged.size()-5]=8;
        if (mode==3) damaged.resize(damaged.size()-2);
        if (mode) {
            const auto crc=static_cast<std::uint32_t>(mz_crc32(MZ_CRC32_INIT,
                reinterpret_cast<const unsigned char*>(damaged.data()),damaged.size()-4));
            std::memcpy(damaged.data()+damaged.size()-4,&crc,4);
        }
        std::ofstream out(file,std::ios::binary|std::ios::trunc);
        out.write(damaged.data(),static_cast<std::streamsize>(damaged.size()));
        out.close();
        CHECK(!load_records(file,2,rows,&down,&restored,&settlements));
        CHECK(rows.empty() && restored.city_sites==3);
    }
    CHECK(save_records(file,2,{},true));
    CHECK(load_records(file,2,rows,&down,&restored,&settlements));
    CHECK(down && restored.city_sites==0 && rows.empty());
}

int moving=0;
bool redirect(int dimension,int wire,shulker::Site& target) {
    CHECK(!dimension && wire>0);
    switch (++moving) {
        case 1: return false;
        case 2: target={INT_MAX,64,0}; return true;
        case 3: worlds[0].hole=false; return true;
        case 4: target={1,64,0}; return true;
        case 5: target={1,64,0}; return true;
        default: CHECK(false); return false;
    }
}

void attachment() {
    reset();
    worlds[0].floor=true;
    worlds[0].hole=true;
    const auto wire=summon(0,"shulker",.5,64.,.5);
    CHECK(wire>0);
    auto step=[&](int at,bool occupied=false) {
        mc_mob_player observer{1,1.5,64.,.5};
        TargetState creative{1.62,false};
        const auto* p=occupied ? &observer : nullptr;
        tick(0,at,&worlds[0],p,occupied ? 1 : 0,6000,&creative);
        shulker::settle(0,p,occupied ? 1 : 0,redirect);
        int dimension=-1;
        mc_mob_view view{};
        CHECK(lookup(static_cast<std::uint32_t>(wire),dimension,view) && !dimension);
        CHECK(view.z==.5 && view.y==64. && (view.flags & MC_MOB_SHULKER_OPEN)==0);
        return view.x;
    };
    worlds[0].loaded=false;
    CHECK(step(0)==.5 && !moving);
    worlds[0].loaded=true;
    for (int t=1;t<=25;++t) {
        if (moving==3) worlds[0].hole=true;
        const auto x=step(t,moving==3);
        CHECK(x==(moving==5 ? 1.5 : .5));
    }
    CHECK(moving==5);
    worlds[0].floor=worlds[0].hole=false;
}

void frame(const std::filesystem::path& dir) {
    using Frame=end::ShipFrame;
    Frame f;
    Frame::Plan next;
    CHECK(!f.plan(Frame::Pop,true,next) && !f.visible());
    for (int n=0;n<256;++n) {
        const bool valid=n==2 || n==3 || ((n&3)==1 && n<32);
        const auto code=static_cast<std::uint8_t>(n);
        CHECK(!Frame::unpack(code,1,f) && !Frame::unpack(code,0,f));
        CHECK(Frame::unpack(code,2,f)==valid);
        if (valid) CHECK(f.pack()==n && f.visible()==(n!=3) && !f.wire);
    }
    f.stage=Frame::Mounted;
    f.rotation=0;
    f.wire=918;
    for (int i=1;i<=11;++i) {
        CHECK(f.plan(Frame::Rotate,true,next) && !next.count);
        f.commit(next);
        CHECK(f.rotation==(i&7) && f.wire==918);
    }
    CHECK(!f.plan(Frame::Break,true,next));
    CHECK(f.plan(Frame::Physics,true,next) && next.count==2 &&
          next.drops[0]==1224 && next.drops[1]==862 && next.next==Frame::Gone);
    CHECK(f.plan(Frame::Physics,false,next) && !next.count);
    CHECK(f.plan(Frame::Pop,false,next) && !next.count);
    CHECK(f.stage==Frame::Mounted && f.rotation==3 && f.wire==918); // veto, retry, no allocation

    end::Arena arena;
    arena.ship_frame=f;
    const auto file=dir/"frame.dat";
    villager::Settlements settlements;
    end::Arena restored;
    std::vector<Record> rows;
    bool down=false;
    for (int i=0;i<3;++i) {
        arena.ship_frame=f;
        CHECK(!save_records(file,0,rows,false,&arena,&settlements));
        CHECK(save_records(file,2,rows,false,&arena,&settlements));
        CHECK(load_records(file,2,rows,&down,&restored,&settlements) && rows.empty());
        CHECK(!restored.city_sites && !restored.ship_frame.wire &&
              restored.ship_frame.pack()==f.pack());
        if (i==0) {
            CHECK(f.plan(Frame::Pop,true,next) && next.count==1 && next.drops[0]==862);
            f.commit(next);
            CHECK(f.visible() && !f.rotation && f.wire==918);
            CHECK(!f.plan(Frame::Rotate,true,next) && !f.plan(Frame::Pop,true,next));
        } else if (i==1) {
            CHECK(f.plan(Frame::Break,true,next) && next.count==1 && next.drops[0]==1224);
            f.commit(next);
            CHECK(!f.visible() && !f.wire);
        }
    }
    CHECK(!f.plan(Frame::Physics,true,next));
    std::ifstream stream(file,std::ios::binary);
    const std::vector<char> data{std::istreambuf_iterator<char>(stream),{}};
    stream.close();
    CHECK(data.size()>14 && std::string_view(data.data(),8)=="MCMOB18\n");
    for (auto bad : {0,4,6,7,33,255}) {
        auto copy=data;
        copy[copy.size()-7]=static_cast<char>(bad);
        const auto crc=static_cast<std::uint32_t>(mz_crc32(MZ_CRC32_INIT,
            reinterpret_cast<const unsigned char*>(copy.data()),copy.size()-4));
        std::memcpy(copy.data()+copy.size()-4,&crc,4);
        std::ofstream out(file,std::ios::binary|std::ios::trunc);
        out.write(copy.data(),static_cast<std::streamsize>(copy.size()));
        out.close();
        CHECK(!load_records(file,2,rows,&down,&restored,&settlements));
        CHECK(rows.empty() && restored.ship_frame.stage==Frame::Gone);
    }
    for (bool damaged : {true,false}) {
        reset();
        mc_mobs_set_natural_spawning(0);
        structure(true,true);
        worlds[2].damaged=damaged;
        mc_mob_player viewer{1,120.5,65.,108.5};
        TargetState aim{1.62,true};
        tick(2,1,&worlds[2],&viewer,1,6000,&aim,spawn,true);
        const auto expected=damaged ? Frame::Gone : Frame::Mounted;
        CHECK(!end::arena(2).city_sites && end::arena(2).ship_frame.stage==expected);
        worlds[2].damaged=false;
        tick(2,201,&worlds[2],&viewer,1,6000,&aim,spawn,true);
        CHECK(!end::arena(2).city_sites && end::arena(2).ship_frame.stage==expected);
    }
    std::puts("PASS MCMOB18 ship frame, single-use drops, corrupt records and old cabin protection");
}

void run(const char* dir) {
    frame(dir);
    flight();
    attachment();
    storage(dir);
    reset();
    mc_mobs_set_natural_spawning(1);
    std::array<mc_mob_view,32> views{};
    mc_mob_player viewer{1,104.5,69.,104.5};
    TargetState aim{1.62,true};
    auto step=[&](std::uint64_t at) {
        tick(2,at,&worlds[2],&viewer,1,6000,&aim,spawn);
        return snapshot(2,views.data(),static_cast<int>(views.size()));
    };
    structure(false,true);
    CHECK(step(1)==0 && requests==0 && end::arena(2).ship_frame.stage==end::ShipFrame::Unknown);
    structure(true,false);
    worlds[2].loaded=false;
    CHECK(step(202)==0 && requests==0);
    worlds[2].loaded=true;
    const auto tower_count=step(203);
    if (tower_count!=7 || requests!=8)
        std::printf("tower_count=%d requests=%d\n",tower_count,requests);
    CHECK(tower_count==7 && requests==8 && end::arena(2).ship_frame.stage==end::ShipFrame::Unknown);
    reset();
    requests=0;
    mc_mobs_set_natural_spawning(1);
    structure(true,true);
    CHECK(step(1)==9 && requests==10);
    int open=0, adjacent=0;
    for (int i=0;i<9;++i) {
        const auto& mob=views[i];
        CHECK(mob.net_type==shulker::type && mob.health==30);
        if (mob.flags&MC_MOB_SHULKER_OPEN) {
            ++open;
            if (mob.y==69.) ++adjacent;
            const auto dx=mob.x-viewer.x,dy=mob.y-viewer.y,dz=mob.z-viewer.z;
            CHECK(dx*dx+dy*dy+dz*dz<shulker::range_sq);
        }
    }
    CHECK(adjacent==2 && open>=2 && open<9); // far ship resident is beyond 20 blocks
    std::array<mc_mob_attack_event,32> shots{};
    for (int i=2;i<21;++i) {
        CHECK(step(i)==9);
        CHECK(!take_attacks(2,shots.data(),32));
    }
    CHECK(step(21)==9 && take_attacks(2,shots.data(),32)==open);
    CHECK(std::all_of(shots.begin(),shots.begin()+open,[](const auto& s){
        return s.target_player_entity_id==1 && !s.damage;
    }));
    aim.attackable=false;
    CHECK(step(22)==9 && !(views[0].flags&MC_MOB_SHULKER_OPEN));
    CHECK(!take_attacks(2,shots.data(),32));
    CHECK(mc_mobs_save(dir)==9);
    reset();
    mc_mobs_set_natural_spawning(1);
    CHECK(mc_mobs_load(dir)==9);
    CHECK(step(101)==9 && requests==10 && end::arena(2).ship_frame.stage==end::ShipFrame::Mounted);
    CHECK(step(121)==9 && requests==10); // cancelled resident not retried
    mob_fixture::end_city.reset();
    std::puts("PASS End-city shulkers, seeker steering, MCMOB17 corruption and restart");
}
} // namespace city_test
