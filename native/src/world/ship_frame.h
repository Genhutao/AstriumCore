#pragma once

#include <cstdint>

// The template owns exactly one north-facing hanging entity in the captain's
// cabin. Only its disposition and rotation survive a restart. The network
// identity is allocated anew, like end crystals, when the ship is loaded.
namespace mc::mobs::end {
struct ShipFrame {
    static constexpr int x=120, y=66, z=109;
    static constexpr int face=2, entity=73, elytra=862, frame=1224;
    static constexpr double cx=x+.5, cy=y+.5, cz=z+.96875;
    static constexpr double width=.75, depth=.0625;
    enum Stage : std::uint8_t { Unknown, Mounted, Empty, Gone };
    Stage stage=Unknown;
    std::uint8_t rotation=0;
    int wire=0;
    unsigned support_delay=0;

    bool visible() const noexcept { return stage==Mounted || stage==Empty; }
    bool valid(int dimension) const noexcept {
        return stage<=Gone && (stage==Unknown || dimension==2) &&
            (stage==Mounted ? rotation<8 : rotation==0);
    }
    std::uint8_t pack() const noexcept {
        return static_cast<std::uint8_t>(stage | rotation<<2);
    }
    static bool unpack(std::uint8_t value,int dimension,ShipFrame& result) noexcept {
        ShipFrame pending;
        pending.stage=static_cast<Stage>(value&3);
        pending.rotation=static_cast<std::uint8_t>(value>>2);
        if (!value || !pending.valid(dimension)) return false;
        result=pending;
        return true;
    }

    enum Action : int { Pop=0, Break=1, Physics=2, Rotate=3 };
    struct Plan {
        int drops[2]{};
        int count=0;
        Stage next=Unknown;
        std::uint8_t turn=0;
    };
    // A removal which needs two entities must reserve both. The state can
    // remain as-is when a listener vetoes or the item pool is full.
    bool plan(Action action,bool drops,Plan& result) const noexcept {
        if (!visible() || !valid(2)) return false;
        Plan next;
        switch (action) {
            case Rotate:
                if (stage!=Mounted) return false;
                next.next=Mounted;
                next.turn=static_cast<std::uint8_t>((rotation+1)&7);
                break;
            case Pop:
                if (stage!=Mounted) return false;
                next.next=Empty;
                if (drops) next.drops[next.count++]=elytra;
                break;
            case Break:
                if (stage!=Empty) return false;
                [[fallthrough]];
            case Physics:
                next.next=Gone;
                if (drops) {
                    next.drops[next.count++]=frame;
                    if (stage==Mounted) next.drops[next.count++]=elytra;
                }
                break;
            default: return false;
        }
        result=next;
        return true;
    }
    void commit(const Plan& plan) noexcept {
        stage=plan.next;
        rotation=plan.turn;
        if (stage==Gone) wire=0;
    }
};
} // namespace mc::mobs::end
