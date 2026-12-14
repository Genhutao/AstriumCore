// Test-only addition to mixed_tick_plugin.cpp. Requires a fresh disposable world.
// 固定屋顶让电源变化不改变直射光起点；每 8 tick 换一组亮灯状态。
namespace {
unsigned roof_pattern(uint64_t step) {
    return static_cast<unsigned>(((step + 1) * 37) & 127u);
}
uint64_t roof_checked, roof_edges;
void tick_roof(mc_chunk_store* store, uint64_t t) {
    constexpr int z = 24, y = 187;
    for (int bit = 0; bit < 7; ++bit) {
        const int x = 18 + bit * 2;
        const unsigned mask = 1u << bit;
        if (t == 0) {
            if (!mc_store_apply_silent(store, x, y + 2, z, stone) ||
                !mc_store_apply_silent(store, x, y + 1, z, 0) ||
                !mc_store_apply_silent(store, x, y, z, lamp)) ++errors;
        } else {
            // 输入在下一 tick 生效；断电后的 4 tick 内仍然亮。
            const uint64_t step = (t - 1) / 8;
            const auto delayed = (step && (t - 1) % 8 < 4) ? roof_pattern(step - 1) : 0u;
            const bool lit = ((roof_pattern(step) | delayed) & mask) != 0;
            const auto actual = mc_store_get(store, x, y, z);
            if (actual != (lit ? lamp_on : lamp)) {
                if (!errors) std::printf("[roof-error] t=%llu bit=%d actual=%u lit=%d\n",t,bit,actual,int(lit));
                ++errors;
            }
            ++roof_checked;
            digest ^= actual;
            digest *= 1099511628211ULL;
        }
        if (t % 8) continue;
        const auto prev = mc_store_get(store, x, y + 1, z);
        const auto next = (roof_pattern(t / 8) & mask) ? source : 0u;
        if (prev == next) continue;
        if (!mc_store_apply_silent(store, x, y + 1, z, next) ||
            mc_world_updates_notify(x, y + 1, z, prev, next) < 0) ++errors;
        ++roof_edges;
    }
}
} // namespace
