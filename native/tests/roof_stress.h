// Test-only stress fixture. Separate plugin mode; keeps the 7-lamp roof fixture unchanged.
// 60 redstone lanes + 16 fixed-roof lamps switch together every 10 ticks.
namespace {
uint64_t roof_stress_checked, roof_stress_edges;
void tick_roof_stress(mc_chunk_store* store, uint64_t t) {
    constexpr int z = 24, y = 187, bits = 16;
    for (int bit = 0; bit < bits; ++bit) {
        const int x = 18 + bit * 2;
        if (t == 0) {
            if (!mc_store_apply_silent(store, x, y + 2, z, stone) ||
                !mc_store_apply_silent(store, x, y, z, lamp)) ++errors;
        } else {
            // Same timing as the lane lamps: power at t%10==0; extinguish four ticks later.
            const bool lit = ((t - 1) % 20) < 14;
            const auto actual = mc_store_get(store, x, y, z);
            if (actual != (lit ? lamp_on : lamp)) {
                if (!errors) std::printf("[roof-stress-error] t=%llu bit=%d actual=%u lit=%d\n",
                                         t, bit, actual, int(lit));
                ++errors;
            }
            ++roof_stress_checked;
            digest ^= actual;
            digest *= 1099511628211ULL;
        }
        if (t % 10) continue;
        const auto prev = mc_store_get(store, x, y + 1, z);
        const auto next = ((t / 10) & 1) ? 0u : source;
        if (prev == next) continue;
        if (!mc_store_apply_silent(store, x, y + 1, z, next) ||
            mc_world_updates_notify(x, y + 1, z, prev, next) < 0) ++errors;
        ++roof_stress_edges;
    }
}
} // namespace
