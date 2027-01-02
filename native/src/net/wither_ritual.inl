// Run only after the last skull placement has passed its Bukkit verdict.
// Never expose a partially consumed altar or retain a pool reference over Java.
namespace wither_ritual {
using Position = std::array<int,4>;
struct Candidate { Position at; std::uint32_t state; };
std::vector<Candidate> placed_skulls;

enum class Part : std::uint8_t { other, air, base, head };
Part part(std::uint32_t state) {
    if (!state) return Part::air;
    static const auto table=[] {
        std::vector<Part> parts(mc_reg_block_count());
        for (std::uint32_t i=0;i<parts.size();++i) {
            const char* id=mc_reg_block_name(i);
            if (!id) continue;
            const std::string_view name{id};
            if (name=="wither_skeleton_skull" || name=="wither_skeleton_wall_skull") parts[i]=Part::head;
            else if (name=="soul_sand" || name=="soul_soil") parts[i]=Part::base;
            else if (name=="air" || name=="cave_air" || name=="void_air") parts[i]=Part::air;
        }
        return parts;
    }();
    const auto block=mc_reg_block_of_state_exact(state);
    return block<table.size() ? table[block] : Part::other;
}

void placed(int dim,int x,int y,int z,std::uint32_t state) {
    if (part(state)==Part::head && placed_skulls.size()<block_actions::max_total)
        placed_skulls.push_back({{dim,x,y,z},state});
}

struct Reservation {
    std::array<Position,9> positions{};
    bool held{};
    bool acquire() {
        // Allocate all nine nodes before publication. After the conflict
        // check, merge splices those nodes without allocating under the lock.
        decltype(block_actions::cells) staged;
        for (const auto& pos:positions) staged.emplace(pos,0);
        std::lock_guard guard(block_actions::mutex);
        for (const auto& pos:positions) if (block_actions::cells.contains(pos)) return false;
        block_actions::cells.merge(staged);
        held=true;
        return true;
    }
    ~Reservation() {
        if (!held) return;
        {
            std::lock_guard guard(block_actions::mutex);
            for (const auto& pos:positions) {
                const auto it=block_actions::cells.find(pos);
                if (it!=block_actions::cells.end() && !it->second) block_actions::cells.erase(it);
            }
        }
        block_actions::cell_available.notify_all();
    }
};

// The low corners must remain air through the commit, even if a listener
// places a block there. Include them as compare-only rows in the same CAS.
bool attempt(const Candidate& trigger,int dx,int dz,int offset,
             std::map<std::array<int,5>,bool>& tried) {
    const auto [dim,tx,ty,tz]=trigger.at;
    auto* store=mc_store_dimension_store(dim);
    const int x=tx-dx*offset,y=ty-2,z=tz-dz*offset;
    std::array<std::int64_t,9*mc::command::kReadWords> snapshot{};
    if (!store || mc_command_blocks_read(store,x,y,z,1+dx*2,3,1+dz*2,
                                        snapshot.data(),static_cast<int>(snapshot.size()))!=9 ||
        snapshot[(6+offset)*2]!=trigger.state) return false;
    Reservation reservation;
    std::array<std::int64_t,9*mc::command::kEditWords> edits{};
    for (int i=0;i<9;++i) {
        const auto required=i>=6 ? Part::head : i==0 || i==2 ? Part::air : Part::base;
        const auto before=static_cast<std::uint32_t>(snapshot[i*2]);
        if (part(before)!=required) return false;
        const int bx=x+dx*(i%3),by=y+i/3,bz=z+dz*(i%3);
        reservation.positions[i]={dim,bx,by,bz};
        auto* row=edits.data()+i*mc::command::kEditWords;
        row[0]=static_cast<std::int64_t>((std::uint64_t(bx & 0x3ffffff)<<38) |
               (std::uint64_t(bz & 0x3ffffff)<<12) | (by & 4095));
        row[1]=before;
        row[2]=snapshot[i*2+1];
        row[3]=required==Part::air ? before : 0;
        row[4]=INT64_MIN;
    }
    // Other skulls of this frame can land in the same tick. One plugin veto
    // is final for the entire frame until a player actually places a new head.
    if (!tried.emplace(std::array<int,5>{dim,x,y,z,dx},true).second) return true;
    if (!reservation.acquire()) return false;
    const int wire=mc::mobs::wither::begin(dim,x+dx,y,z+dz,dx ? 0.f : 90.f);
    if (wire<=0) return true;
    mc::mobs::wither::Meta meta;
    const bool accepted=approve_creature_spawn(dim,wire,static_cast<int>(mc::mobs::Origin::build_wither)) &&
            play_difficulty_state().difficulty!=kPlayDifficultyPeaceful &&
            mc::mobs::wither::read(dim,wire,meta) && store==mc_store_dimension_store(dim) &&
            mc_command_blocks_apply(store,edits.data(),9,0)==9;
    (void)mc::mobs::finish_spawn(static_cast<std::uint32_t>(wire),accepted);
    return true;
}

void drain() {
    if (placed_skulls.empty()) return;
    std::vector<Candidate> pending;
    pending.swap(placed_skulls);
    if (play_difficulty_state().difficulty==kPlayDifficultyPeaceful) return;
    std::map<std::array<int,5>,bool> tried;
    for (const auto& trigger:pending) {
        for (int offset=0;offset<3;++offset) {
            if (attempt(trigger,1,0,offset,tried) || attempt(trigger,0,1,offset,tried)) break;
        }
    }
}
} // namespace wither_ritual
