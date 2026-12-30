#include "preview_build.h"

#include <algorithm>
#include <atomic>
#include <bit>
#include <cmath>
#include <map>
#include <mutex>
#include <string_view>
#include <utility>
#include <vector>

namespace mc::net::preview {
namespace {
using Point = std::uint64_t;
constexpr std::size_t kMaxEdits = 4096;
constexpr std::size_t kMaxInventories = 64;
constexpr std::size_t kHotbar = 9;
constexpr std::size_t kOffhand = 36;
constexpr std::uint16_t kExtended = 0x8000;
constexpr std::uint16_t kChest = 0x4000;
constexpr auto kChestIdle = std::chrono::seconds{60};
constexpr auto ok = CodecError::none;

// The first nine entries preserve the v1 order, followed by menu slots
// 9..35 (the main inventory) and slot 45 (offhand).
using Inventory = std::array<Stack, kOffhand + 1>;
constexpr Inventory kInitial{Stack{1, 64}};
static_assert(4 + kMaxEdits * 9 + kMaxInventories * (16 + kInitial.size() * 2) +
              chest::Contents{}.size() * 2 <= Store::max_payload);

bool has_extra(const Inventory& inventory) {
    return std::any_of(inventory.begin() + kHotbar, inventory.end(), [](Stack stack) { return stack.item != 0; });
}

std::size_t inventory_index(std::uint16_t slot) {
    return slot == 45 ? kOffhand : slot >= 36 ? slot - 36U : slot;
}

std::uint16_t pick_material(Inventory& items, std::uint16_t selected, std::uint8_t material) {
    if (items[selected].item == material) return selected;
    const auto main = items.begin() + kHotbar;
    const auto end = items.begin() + kOffhand;
    const auto found = std::find_if(items.begin(), end, [&](Stack s) { return s.item == material; });
    if (found < main) return static_cast<std::uint16_t>(found - items.begin());

    // Prefer an empty hotbar slot starting at the selected hand. Preserve
    // displaced stacks, even if the entire inventory is full.
    auto dest = selected;
    for (std::size_t i = 0; i < kHotbar; ++i) {
        const auto slot = (selected + i) % kHotbar;
        if (!items[slot].item) {
            dest = static_cast<std::uint16_t>(slot);
            break;
        }
    }
    if (found != end) {
        std::swap(items[dest], *found);
    } else {
        if (items[dest].item) {
            const auto vacant = std::find(main, end, Stack{});
            if (vacant == end) return selected;
            *vacant = items[dest];
        }
        items[dest] = {material, 1};
    }
    return dest;
}

struct Edit {
    Point point;
    std::uint8_t state;
};

struct Pos {
    std::int32_t x, y, z;
    Point packed() const {
        return ((Point(x) & 0x3ffffffU) << 38U) | ((Point(z) & 0x3ffffffU) << 12U) | (Point(y) & 4095U);
    }
    static Pos unpack(Point p) {
        const auto bits = std::bit_cast<std::int64_t>(p);
        return {static_cast<std::int32_t>(bits >> 38U),
                static_cast<std::int32_t>(std::bit_cast<std::int64_t>(p << 52U) >> 52U),
                static_cast<std::int32_t>(std::bit_cast<std::int64_t>(p << 26U) >> 38U)};
    }
    Pos adjacent(std::int32_t face) const {
        constexpr std::array<Pos, 6> offsets{{{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1},
                                              {-1, 0, 0}, {1, 0, 0}}};
        const auto d = offsets[static_cast<std::size_t>(face)];
        return {x + d.x, y + d.y, z + d.z};
    }
    bool intersects(const BuildPosition& p) const {
        return p.x + .3 > x && p.x - .3 < x + 1 && p.z + .3 > z && p.z - .3 < z + 1 &&
               p.y + 1.8 > y && p.y < y + 1;
    }
    bool reachable(const BuildPosition& p) const {
        // Distance from the eye to the nearest point on the block.
        const auto delta = [](double a, double b) { return a - std::clamp(a, b, b + 1); };
        const double dx = delta(p.x, x), dy = delta(p.y + 1.62, y), dz = delta(p.z, z);
        return dx * dx + dy * dy + dz * dz <= 5.0 * 5.0;
    }
};

// Canonical storage packs X,Z,Y. Pre-1.14 packets pack X,Y,Z.
Point convert_position(Point point, std::int32_t protocol, bool to_wire) {
    if (protocol >= 477) return point;
    const auto x = point & (Point{0x3ffffff} << 38);
    if (to_wire) return x | ((point & 4095U) << 26) | ((point >> 12) & 0x3ffffffU);
    return x | ((point & 0x3ffffffU) << 12) | ((point >> 26) & 4095U);
}

int base(const BuildTerrain& terrain, Point point) {
    const auto [x, y, z] = Pos::unpack(point);
    return terrain.state(x, y, z);
}

bool cursor(Reader& data, bool& hits_cell) {
    for (int i = 0; i < 3; ++i) {
        std::int32_t bits = 0;
        if (data.read_i32(bits) != ok) return false;
        const auto value = std::bit_cast<float>(bits);
        if (!std::isfinite(value)) return false;
        if (value < -.001F || value > 1.001F) hits_cell = false;
    }
    return true;
}

enum class SlotResult { valid, unsupported, malformed };

SlotResult read_stack(Reader& data, std::int32_t protocol, Stack& stack) {
    std::int32_t item = 0, count = 0;
    if (protocol >= 766) {
        std::int32_t added = 0, removed = 0;
        if (data.read_varint(count) != ok || count < 0) return SlotResult::malformed;
        if (count) {
            if (data.read_varint(item) != ok || item <= 0 || data.read_varint(added) != ok || added < 0 ||
                data.read_varint(removed) != ok || removed < 0) return SlotResult::malformed;
            if (added || removed) return SlotResult::unsupported;
        }
    } else {
        if (protocol <= 401) {
            std::uint16_t raw = 0;
            if (data.read_u16(raw) != ok) return SlotResult::malformed;
            if (raw != 0xffff) {
                if (!raw || raw > 32767) return SlotResult::malformed;
                item = raw;
            }
        } else {
            std::uint8_t present = 0;
            if (data.read_u8(present) != ok || present > 1 ||
                (present && (data.read_varint(item) != ok || item <= 0))) return SlotResult::malformed;
        }
        if (item) {
            std::uint8_t size = 0, tag = 0;
            if (data.read_u8(size) != ok || !size) return SlotResult::malformed;
            count = size;
            if (protocol == 340) {
                std::uint16_t damage = 0;
                if (data.read_u16(damage) != ok) return SlotResult::malformed;
                if (item != 1 || damage > 6) return SlotResult::unsupported;
                item = damage + 1;
            }
            if (data.read_u8(tag) != ok) return SlotResult::malformed;
            if (tag) return SlotResult::unsupported;
        }
    }
    if (!data.empty()) return SlotResult::malformed;
    if (count > 64 || item > 7) return SlotResult::unsupported;
    stack = {static_cast<std::uint8_t>(item), static_cast<std::uint8_t>(count)};
    return SlotResult::valid;
}

struct Action {
    std::int32_t kind = 0, face = 0, sequence = 0;
    Point source = 0;
    bool hits_cell = true;

    bool read(Reader& data, std::int32_t protocol, bool place) {
        std::int64_t packed = 0;
        const bool hand_after_face = place && protocol < 477;
        if ((!hand_after_face && data.read_varint(kind) != ok) || data.read_i64(packed) != ok) return false;
        if (place) {
            std::uint8_t inside = 0, border = 0;
            if (data.read_varint(face) != ok || (hand_after_face && data.read_varint(kind) != ok) ||
                !cursor(data, hits_cell) || (protocol >= 477 && data.read_u8(inside) != ok) ||
                (protocol >= 768 && data.read_u8(border) != ok) || inside > 1 || border > 1) return false;
            hits_cell = hits_cell && !inside && !border;
        } else {
            std::uint8_t side = 0;
            if (data.read_u8(side) != ok) return false;
            face = side;
        }
        if (protocol >= 759 && data.read_varint(sequence) != ok) return false;
        source = convert_position(static_cast<Point>(packed), protocol, false);
        // 26.3 inserted CHANGE_DESTROY_DIRECTION before abort. 26.4 also
        // added CANCEL_USE_ITEM before swapping. STAB follows the swap on
        // spear-capable revisions, without applying block damage here.
        const auto last_action = swap(protocol) + (protocol >= 774);
        return kind >= 0 && kind <= (place ? 1 : last_action) && face >= 0 && face <= 5 &&
               sequence >= 0 && data.empty();
    }

    static constexpr int drop(std::int32_t protocol) { return protocol >= 777 ? 4 : 3; }
    static constexpr int swap(std::int32_t protocol) { return protocol >= 778 ? 8 : protocol >= 777 ? 7 : 6; }
};

int wire_state(std::int32_t protocol, int state) {
    return protocol == 340 && state >= 1 && state <= 7 ? 15 + state : state;
}

void block_update(WriteBuffer& out, std::int32_t protocol, const BuildWire& wire, Point point, int state) {
    WriteBuffer packet;
    packet.append_i64(std::bit_cast<std::int64_t>(convert_position(point, protocol, true)));
    packet.append_varint(wire_state(protocol, state));
    packet_append(out, wire.update, packet.raw());
}

}  // namespace

struct BuildSnapshot {
    std::vector<Edit> edits;
    std::map<BuildPlayer, Inventory> inventories;
    chest::Contents shared{};
    std::uint64_t chest_revision = 0;  // monotonic in this room, independent of a player's wire state ID

    const Inventory& inventory(const BuildPlayer& id) const {
        const auto it = inventories.find(id);
        return it == inventories.end() ? kInitial : it->second;
    }

    auto find(Point point) const {
        return std::lower_bound(edits.begin(), edits.end(), point,
                                [](const Edit& a, Point b) { return a.point < b; });
    }

    std::uint8_t placed(Point point) const {
        const auto it = find(point);
        return it != edits.end() && it->point == point ? it->state : 0;
    }

    WriteBuffer encode() const {
        WriteBuffer data;
        data.append_u16(static_cast<std::uint16_t>(edits.size()));
        for (const auto& edit : edits) {
            data.append_i64(std::bit_cast<std::int64_t>(edit.point));
            data.append_u8(edit.state);
        }
        // The high bit was invalid in the nine-slot format. Old builds
        // reject an expanded store instead of silently dropping any items.
        const bool extended = std::ranges::any_of(inventories, [](const auto& row) { return has_extra(row.second); });
        const bool chest_items = shared != chest::Contents{};
        data.append_u16(static_cast<std::uint16_t>(inventories.size() | (extended ? kExtended : 0U) |
                                                  (chest_items ? kChest : 0U)));
        for (const auto& [key, items] : inventories) {
            data.append(key.data(), key.size());
            for (const auto& stack : std::span(items).first(extended ? items.size() : kHotbar)) {
                data.append_u8(stack.item);
                data.append_u8(stack.count);
            }
        }
        if (chest_items) {
            for (const auto& stack : shared) {
                data.append_u8(stack.item);
                data.append_u8(stack.count);
            }
        }
        return data;
    }

    bool load(const std::vector<std::uint8_t>& bytes, const BuildTerrain& terrain) {
        Reader data(bytes);
        std::uint16_t count = 0;
        if (data.read_u16(count) != ok || count > kMaxEdits) return false;
        for (std::uint16_t i = 0; i < count; ++i) {
            std::int64_t raw = 0;
            std::uint8_t state = 0;
            if (data.read_i64(raw) != ok || data.read_u8(state) != ok || !state || state > 7) return false;
            const auto point = static_cast<Point>(raw);
            if (base(terrain, point) != 0 || (!edits.empty() && edits.back().point >= point)) return false;
            edits.push_back({point, state});
        }
        if (data.read_u16(count) != ok) return false;
        const bool extended = (count & kExtended) != 0;
        const bool chest_items = (count & kChest) != 0;
        count &= kChest - 1;
        if (count > kMaxInventories) return false;
        bool seen_extra = false;
        for (std::uint16_t i = 0; i < count; ++i) {
            BuildPlayer key{};
            Inventory items{};
            for (auto& b : key) if (data.read_u8(b) != ok) return false;
            for (auto& stack : std::span(items).first(extended ? items.size() : kHotbar)) {
                if (data.read_u8(stack.item) != ok || data.read_u8(stack.count) != ok ||
                    stack.item > 7 || stack.count > 64 || (!stack.count != !stack.item)) return false;
            }
            seen_extra |= has_extra(items);
            if (items == kInitial || !inventories.emplace(key, items).second) return false;
        }
        if (chest_items) {
            for (auto& stack : shared) {
                if (data.read_u8(stack.item) != ok || data.read_u8(stack.count) != ok ||
                    stack.item > 7 || stack.count > 64 || (!stack.count != !stack.item)) return false;
            }
            if (shared == chest::Contents{}) return false;
        }
        return data.empty() && seen_extra == extended;
    }
};

class BuildRoom {
    using Snapshot = std::shared_ptr<const BuildSnapshot>;

    struct Seat {
        BuildPlayer player{};
        BuildPosition position{};
        bool taken = false;
        bool chest_open = false;
        bool exclusive = false;
    };
    std::mutex occupants_;
    std::array<Seat, 4> seats_{};
    std::optional<BuildPosition> spawn_;

    bool blocked(Point point) {
        // Never hold the position mutex over disk I/O. The block decision
        // uses all accepted positions at the instant the edit is validated.
        std::lock_guard guard(occupants_);
        const auto block = Pos::unpack(point);
        if (spawn_ && block.intersects(*spawn_)) return true;
        for (const auto& seat : seats_) {
            if (seat.taken && block.intersects(seat.position)) return true;
        }
        return false;
    }

    std::mutex writers_;
    std::unique_ptr<Store> store_;
    std::atomic<Snapshot> current_;
    std::unique_ptr<BuildTerrain> terrain_;

    Snapshot commit(std::shared_ptr<BuildSnapshot> next) {
        if (!store_->replace(next->encode().raw())) return {};
        current_.store(next);
        return next;
    }

public:
    bool init(const std::filesystem::path& directory, std::span<const std::filesystem::path> inputs,
              const Store::Fingerprint& fingerprint, std::unique_ptr<BuildTerrain> terrain, std::string& why) {
        terrain_ = std::move(terrain);
        std::vector<std::uint8_t> payload;
        store_ = Store::open(directory, inputs, fingerprint, payload, why);
        if (!store_) return false;
        auto initial = std::make_shared<BuildSnapshot>();
        if (payload.empty()) {
            if (!store_->replace(initial->encode().raw())) {
                why = "cannot initialize preview build store";
                return false;
            }
        } else if (!initial->load(payload, *terrain_)) {
            why = "invalid block or inventory in preview build store";
            return false;
        }
        current_.store(std::move(initial));
        return true;
    }

    Snapshot current() const { return current_.load(); }
    bool contains_y(std::int32_t y) const { return terrain_->contains_y(y); }

    int join(const BuildPlayer& player, BuildPosition spawn) {
        std::lock_guard guard(occupants_);
        for (const auto& seat : seats_) {
            if (seat.taken && seat.player == player) return -1;
        }
        for (std::size_t i = 0; i < seats_.size(); ++i) {
            if (seats_[i].taken) continue;
            if (!spawn_) spawn_ = spawn;
            seats_[i] = {player, spawn, true};
            return static_cast<int>(i);
        }
        return -1;
    }

    void move(int seat, BuildPosition position) {
        std::lock_guard guard(occupants_);
        seats_[static_cast<std::size_t>(seat)].position = position;
    }

    void leave(int seat) {
        std::lock_guard guard(occupants_);
        seats_[static_cast<std::size_t>(seat)] = {};
    }

    bool open_chest(int seat, bool exclusive) {
        // Pre-1.17.1 clicks cannot identify the version of the contents
        // that prompted them. Keep a single window for the duration of
        // those sessions. Modern players can continue to share windows.
        if (seat < 0) return false;
        std::lock_guard guard(occupants_);
        for (const auto& peer : seats_) {
            if (peer.chest_open && (peer.exclusive || exclusive)) return false;
        }
        auto& owner = seats_[static_cast<std::size_t>(seat)];
        owner.chest_open = true;
        owner.exclusive = exclusive;
        return true;
    }

    void close_chest(int seat) {
        std::lock_guard guard(occupants_);
        seats_[static_cast<std::size_t>(seat)].chest_open = false;
    }

    int state(const Snapshot& frame, Point point) const {
        const auto placed = frame->placed(point);
        return placed ? placed : base(*terrain_, point);
    }

    int display(const Snapshot& frame, Point point, std::int32_t protocol) const {
        const auto placed = frame->placed(point);
        return placed ? placed : terrain_->display(base(*terrain_, point), protocol);
    }

    template<class Modify>
    Snapshot change_inventory(const BuildPlayer& player, Modify modify) {
        std::lock_guard guard(writers_);
        const auto frame = current();
        auto items = frame->inventory(player);
        modify(items, frame);
        if (items == frame->inventory(player)) return frame;
        if (frame->inventories.size() == kMaxInventories && !frame->inventories.contains(player)) return frame;
        auto next = std::make_shared<BuildSnapshot>(*frame);
        if (items == kInitial) next->inventories.erase(player);
        else next->inventories.insert_or_assign(player, items);
        return commit(std::move(next));
    }

    Snapshot chest_click(const BuildPlayer& player, std::uint64_t revision,
                         const chest::Click& click, chest::Selection& held, bool& accepted) {
        std::lock_guard guard(writers_);
        const auto frame = current();
        const auto& before = frame->inventory(player);
        auto items = before;
        auto box = frame->shared;
        auto selected = held;
        if (frame->chest_revision != revision ||
            !chest::apply(box, std::span(items).first<kOffhand>(), selected, click) ||
            (items != before && frame->inventories.size() == kMaxInventories &&
             !frame->inventories.contains(player))) {
            held = {};
            return frame;
        }
        if (items == before && box == frame->shared) {
            held = selected;
            accepted = true;
            return frame;
        }
        auto next = std::make_shared<BuildSnapshot>(*frame);
        if (items == kInitial) next->inventories.erase(player);
        else next->inventories.insert_or_assign(player, items);
        if (box != frame->shared) {
            next->shared = box;
            ++next->chest_revision;
        }
        auto committed = commit(std::move(next));
        if (committed) held = selected;
        accepted = bool(committed);
        return committed;
    }

    Snapshot edit(Point source, Point target, std::uint8_t item, bool& changed) {
        // Mutations are revalidated inside the commit order, not against
        // a player's last view. A failed write is never published to readers.
        std::lock_guard guard(writers_);
        const auto frame = current();
        const auto it = frame->find(target);
        const bool occupied = it != frame->edits.end() && it->point == target;
        if (item) {
            if (occupied || !terrain_->supports(state(frame, source)) || base(*terrain_, target) != 0 ||
                frame->edits.size() >= kMaxEdits || blocked(target)) return frame;
        } else if (!occupied) {
            return frame;  // Saved terrain is never destructible.
        }
        auto next = std::make_shared<BuildSnapshot>(*frame);
        const auto change = next->edits.begin() + (it - frame->edits.begin());
        changed = true;
        if (item) next->edits.insert(change, Edit{target, item});
        else next->edits.erase(change);
        return commit(std::move(next));
    }
};

std::shared_ptr<BuildRoom> open_build_room(const std::filesystem::path& directory,
                                          std::span<const std::filesystem::path> inputs,
                                          const Store::Fingerprint& fingerprint,
                                          std::unique_ptr<BuildTerrain> terrain, std::string& why) {
    if (!terrain) {
        why = "invalid preview build terrain";
        return {};
    }
    auto room = std::make_shared<BuildRoom>();
    return room->init(directory, inputs, fingerprint, std::move(terrain), why) ? room : nullptr;
}

BuildSession::BuildSession(BuildRoom& room, const BuildPlayer& id, std::int32_t protocol,
                           std::int32_t cx, std::int32_t cz, int radius)
    : room_(room), id_(id), protocol_(protocol), wire_(build_wire(protocol)), radius_(radius),
      window_{cx - radius, cx + radius, cz - radius, cz + radius}, retained_(window_) {}

BuildSession::~BuildSession() {
    if (seat_ >= 0) room_.leave(seat_);
}

bool BuildSession::join(BuildPosition spawn) {
    if (seat_ >= 0) return false;
    seat_ = room_.join(id_, spawn);
    return seat_ >= 0;
}

void BuildSession::move(BuildPosition position) {
    if (seat_ >= 0) room_.move(seat_, position);
}

void BuildSession::menu(WriteBuffer& out, const Snapshot& current) {
    WriteBuffer body;
    body.append_u8(0);  // InventoryMenu (zero is identical as a byte and VarInt)
    if (protocol_ >= 756) {
        menu_state_ = (menu_state_ + 1) & 32767;
        body.append_varint(menu_state_);
        body.append_varint(46);
    } else {
        body.append_u16(46);
    }
    const auto& inventory = current->inventory(id_);
    for (std::uint16_t slot = 0; slot < 46; ++slot) {
        write_stack(body, protocol_, slot < 9 ? Stack{} : inventory[inventory_index(slot)]);
    }
    if (protocol_ >= 756) write_stack(body, protocol_, {});  // cursor
    packet_append(out, wire_.menu, body.raw());
}

void BuildSession::chest_contents(WriteBuffer& out, const Snapshot& current) {
    WriteBuffer body;
    chest_state_ = (chest_state_ + 1) & 32767;
    chest_revision_ = current->chest_revision;
    body.append_varint(chest_id_);  // 1..100 is identical as a byte and VarInt
    if (protocol_ >= 756) {
        body.append_varint(chest_state_);
        body.append_varint(chest::size);
    } else body.append_u16(chest::size);
    const auto& inventory = current->inventory(id_);
    for (unsigned i = 0; i < chest::size; ++i) {
        const auto stack = i < current->shared.size() ? current->shared[i] : inventory[chest::player_slot(i)];
        write_stack(body, protocol_, cursor_.display(i, stack));
    }
    if (protocol_ >= 756) write_stack(body, protocol_, cursor_.carried);
    packet_append(out, wire_.menu, body.raw());
    if (protocol_ < 756) chest_cursor(out);
}

void BuildSession::chest_cursor(WriteBuffer& out) {
    WriteBuffer body;
    body.append_u8(0xff);   // client cursor is window -1, slot -1
    body.append_u16(0xffff);
    write_stack(body, protocol_, cursor_.carried);
    packet_append(out, chest::wire(protocol_).slot, body.raw());
}

void BuildSession::close_chest(WriteBuffer& out, bool expired) {
    if (expired) {
        WriteBuffer body;
        body.append_varint(chest_id_);
        packet_append(out, wire_.menu - (protocol_ <= 404 ? 2 : 1), body.raw());
    }
    room_.close_chest(seat_);
    chest_open_ = false;
    cursor_ = {};
    rejected_transaction_.reset();
    menu(out, room_.current());
    if (protocol_ < 756) chest_cursor(out);
}

bool BuildSession::open_chest(WriteBuffer& out, Clock::time_point now) {
    const auto layout = chest::wire(protocol_);
    if (layout.open < 0) return false;
    if (!spend(now)) return true;
    if (!chest_open_) {
        if (!room_.open_chest(seat_, protocol_ < 756)) return false;
        chest_open_ = true;
        next_transaction_ = 1;
        chest_id_ = static_cast<std::uint8_t>((chest_id_ % 100) + 1);
        WriteBuffer body;
        body.append_varint(chest_id_);
        if (protocol_ <= 404) body.append_string("minecraft:chest");
        else body.append_varint(2);  // MenuType.GENERIC_9x3
        if (protocol_ >= 765) {
            constexpr std::string_view title = "Shared stone chest";
            body.append_u8(8);  // anonymous TAG_String
            body.append_u16(static_cast<std::uint16_t>(title.size()));
            body.append(title.data(), title.size());
        } else {
            body.append_string(R"({"text":"Shared stone chest"})");
            if (protocol_ <= 404) body.append_u8(27);
        }
        packet_append(out, layout.open, body.raw());
    }
    chest_deadline_ = now + kChestIdle;
    cursor_ = {};
    chest_contents(out, room_.current());
    return true;
}

BuildSession::Result BuildSession::chest_action(const PacketView& packet, WriteBuffer& out,
                                                Clock::time_point now, bool ready) {
    const auto layout = chest::wire(protocol_);
    Reader data(packet.payload, packet.length);
    if (packet.id == layout.reply && layout.reply >= 0) {
        std::uint8_t window{}, accepted{};
        std::uint16_t number{};
        if (data.read_u8(window) != ok || data.read_u16(number) != ok ||
            data.read_u8(accepted) != ok || accepted > 1 || !data.empty()) return Result::malformed;
        if (window == chest_id_ && accepted && rejected_transaction_ == number) rejected_transaction_.reset();
        return Result::handled;
    }
    if (packet.id == layout.close) {
        std::uint8_t closing{};
        if (data.read_u8(closing) != ok || !data.empty()) return Result::malformed;
        if (closing == chest_id_) close_chest(out, false);
        return Result::handled;
    }
    if (packet.id == layout.click) {
        if (packet.length > 32767) return Result::malformed;
        chest::Click click;
        auto current = room_.current();
        const bool valid = click.read(data, protocol_);
        if (protocol_ < 755 && !click.numbered) return Result::malformed;
        bool accepted = false;
        // A fast client can have several requests on the wire when it
        // learns of a rejection. Consume consecutive action numbers even
        // while blocked, but publish nothing until the last denial is
        // acknowledged. A previous window must not poison this sequence.
        const bool current_window = click.window == chest_id_;
        const bool consecutive = current_window && (!click.numbered || click.transaction == next_transaction_);
        const bool in_order = consecutive && !rejected_transaction_;
        if (click.numbered && consecutive) ++next_transaction_;
        if (ready && spend(now) && valid && in_order &&
            (protocol_ < 756 || click.state == chest_state_)) {
            current = room_.chest_click(id_, chest_revision_, click, cursor_, accepted);
            if (!current) return Result::save_failed;
        } else cursor_ = {};
        if (accepted) chest_deadline_ = now + kChestIdle;
        if (click.numbered && current_window) {
            WriteBuffer confirmation;
            confirmation.append_u8(chest_id_);
            confirmation.append_u16(click.transaction);
            confirmation.append_u8(accepted ? 1 : 0);
            packet_append(out, layout.ack, confirmation.raw());
            if (!accepted && (consecutive || !rejected_transaction_)) rejected_transaction_ = click.transaction;
        }
        // Every click receives the full authoritative state. Legacy
        // clients must also acknowledge any rejected transaction.
        chest_contents(out, current);
        return Result::handled;
    }
    if (packet.id != wire_.creative && packet.id != wire_.action &&
        packet.id != wire_.place && packet.id != wire_.pick_block) return Result::unrelated;
    // A virtual cursor must never survive a second inventory mutation path.
    cursor_ = {};
    chest_contents(out, room_.current());
    return Result::handled;
}

void BuildSession::spawn(WriteBuffer& out) {
    WriteBuffer body;
    body.append_varint(selected_);
    packet_append(out, wire_.selected, body.raw());
    menu(out, room_.current());
}

Hands BuildSession::hands() const {
    const auto snapshot = room_.current();
    const auto& items = snapshot->inventory(id_);
    return {items[selected_], items[kOffhand]};
}

bool BuildSession::Bounds::contains(Point point) const {
    const auto pos = Pos::unpack(point);
    const auto x = pos.x >> 4;
    const auto z = pos.z >> 4;
    return x >= min_x && x <= max_x && z >= min_z && z <= max_z;
}

void BuildSession::shift(std::int32_t cx, std::int32_t cz) {
    window_ = {cx - radius_, cx + radius_, cz - radius_, cz + radius_};
    // Only replay cells that really left the client's cache. Keep intersecting
    // across deferred moves until the complete sequence of batches is ACKed.
    retained_.min_x = std::max(retained_.min_x, window_.min_x);
    retained_.max_x = std::min(retained_.max_x, window_.max_x);
    retained_.min_z = std::max(retained_.min_z, window_.min_z);
    retained_.max_z = std::min(retained_.max_z, window_.max_z);
    refresh_ = true;
}

bool BuildSession::visible(Point point) const {
    const auto y = Pos::unpack(point).y;
    return room_.contains_y(y) && window_.contains(point);
}

void BuildSession::update(WriteBuffer& out, const Snapshot& current, Point point) const {
    if (!visible(point)) return;
    const auto state = room_.display(current, point, protocol_);
    if (state >= 0) block_update(out, protocol_, wire_, point, state);
}

void BuildSession::sync(WriteBuffer& out) {
    if (chest_open_ && Clock::now() >= chest_deadline_) close_chest(out, true);
    sync(out, room_.current(), {});
}

void BuildSession::sync(WriteBuffer& out, const Snapshot& current, std::optional<Point> predicted) {
    if (!refresh_ && seen_ == current) return;
    if (chest_open_ && chest_revision_ != current->chest_revision) {
        cursor_ = {};
        chest_contents(out, current);
    }
    // Merge the two ordered snapshots. Only retained cells need deletion
    // notices. A reloaded chunk already starts from its saved air state.
    std::size_t prior = 0;
    const auto count = seen_ ? seen_->edits.size() : 0U;
    const auto remove = [&](Point point) {
        if (predicted != point && retained_.contains(point)) block_update(out, protocol_, wire_, point, 0);
    };
    for (const auto& edit : current->edits) {
        while (prior < count && seen_->edits[prior].point < edit.point) remove(seen_->edits[prior++].point);
        const bool existed = prior < count && seen_->edits[prior].point == edit.point;
        if (predicted != edit.point && window_.contains(edit.point) &&
            (!existed || seen_->edits[prior].state != edit.state || !retained_.contains(edit.point))) {
            block_update(out, protocol_, wire_, edit.point, edit.state);
        }
        if (existed) ++prior;
    }
    while (prior < count) remove(seen_->edits[prior++].point);
    seen_ = current;
    retained_ = window_;
    refresh_ = false;
}

bool BuildSession::spend(Clock::time_point now) {
    using namespace std::chrono_literals;
    if (refill_ == Clock::time_point{} || now - refill_ >= 800ms) {
        budget_ = 16;
        refill_ = now;
    } else if (now - refill_ >= 50ms) {
        const auto earned = (now - refill_) / 50ms;
        refill_ += earned * 50ms;
        budget_ = std::min(16U, budget_ + static_cast<unsigned>(earned));
    }
    if (!budget_) return false;
    --budget_;
    return true;
}

BuildSession::Result BuildSession::handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                                          const BuildPosition& position, bool ready, std::optional<Hand>* swing) {
    if (swing) swing->reset();
    if (chest_open_ && now >= chest_deadline_) close_chest(out, true);
    if (chest_open_) {
        const auto result = chest_action(packet, out, now, ready);
        if (result != Result::unrelated) return result;
    }
    Reader data(packet.payload, packet.length);
    if (packet.id == wire_.held) {
        std::uint16_t held = 0;
        if (data.read_u16(held) != ok || !data.empty() || held >= 9) return Result::malformed;
        selected_ = held;
        return Result::handled;
    }
    if (packet.id == wire_.creative) {
        std::uint16_t slot = 0;
        Stack stack;
        if (packet.length > 32767 || data.read_u16(slot) != ok) return Result::malformed;
        const auto result = read_stack(data, protocol_, stack);
        if (result == SlotResult::malformed) return Result::malformed;
        auto current = room_.current();
        if (ready && slot >= 9 && slot <= 45 && result == SlotResult::valid && spend(now)) {
            current = room_.change_inventory(id_, [&](Inventory& items, const auto&) {
                items[inventory_index(slot)] = stack;
            });
            if (!current) return Result::save_failed;
        }
        menu(out, current);
        return Result::handled;
    }
    if (wire_.pick_block >= 0 && packet.id == wire_.pick_block) {
        std::int64_t raw = 0;
        std::uint8_t include_data = 0;
        if (data.read_i64(raw) != ok || data.read_u8(include_data) != ok || include_data > 1 || !data.empty())
            return Result::malformed;
        const auto point = static_cast<Point>(raw);
        auto current = room_.current();
        if (ready && !include_data && visible(point) && Pos::unpack(point).reachable(position) && spend(now)) {
            auto choice = selected_;
            int material = 0;
            current = room_.change_inventory(id_, [&](Inventory& items, const Snapshot& frame) {
                // Re-evaluate the target under the same writer lock as any
                // concurrent removal. Only plain, canonical blocks map to items.
                material = room_.display(frame, point, protocol_);
                if (material >= 1 && material <= 7)
                    choice = pick_material(items, selected_, static_cast<std::uint8_t>(material));
            });
            if (!current) return Result::save_failed;
            if (current->inventory(id_)[choice].item == material) selected_ = choice;
        }
        menu(out, current);
        WriteBuffer body;
        body.append_varint(selected_);
        packet_append(out, wire_.selected, body.raw());
        return Result::handled;
    }
    const bool place = packet.id == wire_.place;
    if (!place && packet.id != wire_.action) return Result::unrelated;
    Action action;
    if (!action.read(data, protocol_, place)) return Result::malformed;
    if (!place && action.kind >= Action::drop(protocol_)) {
        // Releasing use has no stack effect. Drops cannot create an item
        // entity here. A hand swap commits both slots or neither one.
        const bool swap = action.kind == Action::swap(protocol_);
        if (!swap && action.kind > Action::drop(protocol_) + 1) return Result::handled;
        auto current = room_.current();
        if (ready && swap && spend(now)) {
            current = room_.change_inventory(id_, [&](Inventory& items, const auto&) {
                std::swap(items[selected_], items[kOffhand]);
            });
            if (!current) return Result::save_failed;
        }
        menu(out, current);
        return Result::handled;
    }
    const auto source = action.source;
    const auto hit = Pos::unpack(source);
    const auto destination = place ? hit.adjacent(action.face) : hit;
    const auto target = destination.packed();
    auto current = room_.current();
    const auto item = current->inventory(id_)[place && action.kind == 1 ? kOffhand : selected_].item;
    bool applied = false;
    if (ready && (place || action.kind == 0) && (protocol_ < 759 || action.sequence > last_sequence_) &&
        visible(source) && visible(target) && hit.reachable(position) && destination.reachable(position) &&
        (!place || (action.hits_cell && item && !destination.intersects(position))) && spend(now)) {
        current = room_.edit(source, target, place ? item : 0, applied);
        if (!current) return Result::save_failed;
        if (applied && swing) *swing = place && action.kind == 1 ? Hand::off : Hand::main;
    }
    // Publish intervening peer diffs first, then correct predictions using
    // the actual saved state. Never acknowledge an uncommitted mutation.
    if (ready) sync(out, current, target);
    update(out, current, target);
    if (place && !applied) update(out, current, source);
    WriteBuffer body;
    if (protocol_ >= 759) {
        last_sequence_ = std::max(last_sequence_, action.sequence);
        body.append_varint(last_sequence_);
        packet_append(out, wire_.ack, body.raw());
    } else if (!place && wire_.ack && visible(target)) {
        const auto state = room_.display(current, target, protocol_);
        if (state >= 0) {
            body.append_i64(std::bit_cast<std::int64_t>(target));
            body.append_varint(state);
            body.append_varint(action.kind);
            body.append_u8(applied ? 1 : 0);
            packet_append(out, wire_.ack, body.raw());
        }
    }
    return Result::handled;
}

}  // namespace mc::net::preview
