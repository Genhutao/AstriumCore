// Link this executable against mcchajian_bridge. Run in a fresh process.
#include "../src/bridge/itemdrop.h"
#include "../src/bridge/itemdrop_dimension.h"

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <vector>

namespace {
void require(bool ok, int line) {
    if (!ok) {
        std::fprintf(stderr, "FAIL itemdrop payload line %d\n", line);
        std::exit(1);
    }
}
#define CHECK(x) require((x), __LINE__)
}

int main() {
    using mc::drops::kMaxPatchBytes;
    constexpr auto slots = static_cast<unsigned>(mc::drops::kLargePatchBudget / kMaxPatchBytes);
    static_assert(slots > 2 && slots < MC_ITEMDROP_CAPACITY);
    CHECK(mc_itemdrop_state() && mc_itemdrop_active_count() == 0);
    std::vector<std::uint8_t> source(kMaxPatchBytes, 0x53);
    source[0] = 1; source[1] = 0; source[2] = 0;
    std::vector<mc_itemdrop_batch_entry> rows(slots + 1, {1, 1, source.data(), kMaxPatchBytes});
    mc_itemdrop_batch batch;
    auto reserve = [&](unsigned n) { return batch.reserve(0, 80, 0, rows.data(), n); };
    rows[0].patch_len++;
    CHECK(reserve(1) == MC_ITEMDROP_NBT_TOO_LONG);
    rows[0].patch_len--;
    CHECK(reserve(slots + 1) == MC_ITEMDROP_FULL);
    CHECK(mc_itemdrop_active_count() == 0);
    CHECK(reserve(slots) == 0);
    CHECK(mc_itemdrop_active_count() == slots && mc_itemdrop_active_slots(nullptr, 0) == 0);
    batch.cancel();
    CHECK(mc_itemdrop_active_count() == 0);
    CHECK(reserve(slots) == 0);
    batch.publish();
    CHECK(mc_itemdrop_active_count() == slots);
    auto scratch = source;
    std::fill(scratch.begin(), scratch.end(), std::uint8_t{0x99});
    const int extra = mc_itemdrop_spawn(nullptr, 0, 80, 0, 1, 1);
    CHECK(extra >= 0);
    mc_itemdrop_view row{}, first{};
    CHECK(mc_itemdrop_view_at(extra, &row) && mc_itemdrop_view_at(0, &first));
    CHECK(mc_itemdrop_set_nbt(extra, source.data(), 4096) == 0);
    CHECK(mc_itemdrop_set_nbt(extra, scratch.data(), 4097) == MC_ITEMDROP_NBT_TOO_LONG);
    CHECK(!mc_itemdrop_write_patch(extra, row.entity_id, scratch.data(), 4097));
    const std::uint8_t* bytes = nullptr;
    CHECK(mc_itemdrop_nbt(extra, &bytes) == 4096 && !std::memcmp(bytes, source.data(), 4096));
    CHECK(!mc_itemdrop_write_patch(0, row.entity_id, scratch.data(), kMaxPatchBytes));
    CHECK(mc_itemdrop_nbt(0, &bytes) == kMaxPatchBytes);
    CHECK(!std::memcmp(bytes, source.data(), kMaxPatchBytes));
    CHECK(mc_itemdrop_write_patch(0, first.entity_id, scratch.data(), kMaxPatchBytes));
    // An old pointer stays readable until a new extended read on this thread.
    CHECK(!std::memcmp(bytes, source.data(), kMaxPatchBytes));
    CHECK(mc_itemdrop_nbt(0, &bytes) == kMaxPatchBytes);
    CHECK(!std::memcmp(bytes, scratch.data(), kMaxPatchBytes));
    CHECK(mc_itemdrop_despawn(0) == MC_ITEMDROP_OK);
    CHECK(mc_itemdrop_write_patch(extra, row.entity_id, source.data(), kMaxPatchBytes));
    CHECK(!mc_itemdrop_read_patch(extra, first.entity_id, scratch.data(), kMaxPatchBytes));
    CHECK(mc_itemdrop_read_patch(extra, row.entity_id, scratch.data(), kMaxPatchBytes));
    CHECK(scratch == source);
    CHECK(mc_itemdrop_set_nbt(extra, nullptr, 0) == 0);
    CHECK(reserve(1) == 0);
    batch.publish();
    CHECK(!mc_itemdrop_read_patch(0, first.entity_id, scratch.data(), kMaxPatchBytes));
    for (unsigned i = 0; i <= slots; ++i) CHECK(mc_itemdrop_despawn(i) == MC_ITEMDROP_OK);
    CHECK(mc_itemdrop_active_count() == 0);

    // Match two large components exactly; a different final byte must not merge.
    rows[0].patch_len = rows[1].patch_len = rows[2].patch_len = 4097;
    scratch[4096] ^= 1;
    rows[2].patch = scratch.data();
    CHECK(reserve(3) == 0);
    batch.publish();
    CHECK(mc_itemdrop_tick(nullptr, .25) == 2);
    bool merged = false, distinct = false;
    for (int i = 0; i < 3; ++i) {
        if (!mc_itemdrop_view_at(i, &row)) continue;
        CHECK(mc_itemdrop_nbt(i, &bytes) == 4097);
        if (row.count == 2 && !std::memcmp(bytes, source.data(), 4097)) merged = true;
        if (row.count == 1 && !std::memcmp(bytes, scratch.data(), 4097)) distinct = true;
        CHECK(mc_itemdrop_despawn(i) == MC_ITEMDROP_OK);
    }
    CHECK(merged && distinct && mc_itemdrop_active_count() == 0);
    for (auto& row_entry : rows) row_entry.patch_len = kMaxPatchBytes;
    CHECK(reserve(slots) == 0);
    batch.cancel();
    std::puts("PASS itemdrop large patch budget, rollback, generation, pins, reuse and exact merge");
}
