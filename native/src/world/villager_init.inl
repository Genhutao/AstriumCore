// Included inside the private namespace in mobs.cpp.
std::uint64_t villager_revision() noexcept {
    // World state is single-writer. Never reuse an old handle's revision.
    static std::uint64_t generation = 0;
    return ++generation;
}

std::uint8_t appearance_kind(const char* biome) noexcept {
    using namespace mc::mobs::villager;
    if (!biome) return plains;
    std::string_view key(biome);
    if (key.starts_with("minecraft:")) key.remove_prefix(10);
    if (key == "desert" || key == "badlands" || key == "eroded_badlands" || key == "wooded_badlands") return 0;
    if (key == "jungle" || key == "sparse_jungle" || key == "bamboo_jungle") return 1;
    if (key == "savanna" || key == "savanna_plateau" || key == "windswept_savanna") return 3;
    if (key == "snowy_plains" || key == "snowy_taiga" || key == "ice_spikes" || key == "frozen_ocean" || key == "deep_frozen_ocean" ||
        key == "frozen_river" || key == "snowy_beach" || key == "grove" || key == "snowy_slopes" ||
        key == "frozen_peaks" || key == "jagged_peaks") return 4;
    if (key == "swamp" || key == "mangrove_swamp") return 5;
    if (key == "taiga" || key == "old_growth_spruce_taiga" ||
        key == "old_growth_pine_taiga" || key == "windswept_hills" || key == "windswept_forest" ||
        key == "windswept_gravelly_hills") return 6;
    return plains;
}

std::shared_ptr<mc::mobs::villager::Profile> new_villager(MobWorld& world, double x, double y, double z) {
    using namespace mc::mobs::villager;
    auto& last = world.settlements.last_id;
    if (!last) {
        const auto epoch = std::chrono::high_resolution_clock::now().time_since_epoch().count();
        last = (static_cast<std::uint64_t>(epoch) ^ static_cast<std::uint64_t>(mc_store_worldgen_seed(world.store))) &
               (id_limit >> 1);
    }
    if (last >= id_limit) return nullptr;
    auto value = std::make_shared<Profile>();
    value->id = ++last;
    value->revision = villager_revision();
    if (loaded(world,x,z)) {
        const int wire = mc_worldgen_biome_at_store(world.store,static_cast<int>(std::floor(x)),
                static_cast<int>(std::floor(y)),static_cast<int>(std::floor(z)));
        value->kind = appearance_kind(mc_worldgen_biome_key(wire));
    }
    return value;
}
