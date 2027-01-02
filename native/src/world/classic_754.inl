// Included by worldsave.cpp to use the same bounded NBT and region readers.
namespace mc::classic754 {
namespace {
namespace fs = std::filesystem;

bool make_level(const fs::path& path, std::string& error) {
    TagOwner root(mc_nbt_new_compound(nullptr)), data(mc_nbt_new_compound("Data"));
    TagOwner packs(mc_nbt_new_compound("DataPacks")), enabled_packs(mc_nbt_new_list("Enabled", W_STRING));
    TagOwner gen(mc_nbt_new_compound("WorldGenSettings")), dims(mc_nbt_new_compound("dimensions"));
    TagOwner overworld(mc_nbt_new_compound("minecraft:overworld")), generator(mc_nbt_new_compound("generator"));
    TagOwner settings(mc_nbt_new_compound("settings")), layers(mc_nbt_new_list("layers", W_COMPOUND));
    for (const auto* state : {"minecraft:bedrock", "minecraft:dirt", "minecraft:grass_block"}) {
        TagOwner layer(mc_nbt_new_compound(nullptr));
        if (!w_add(layer.t, mc_nbt_new_string("block", state)) ||
            !w_add(layer.t, mc_nbt_new_int("height", std::strcmp(state, "minecraft:dirt") == 0 ? 2 : 1)) ||
            !w_add(layers.t, layer.release())) return false;
    }
    if (!w_add(settings.t, layers.release()) || !w_add(settings.t, mc_nbt_new_string("biome", "minecraft:plains")) ||
        !w_add(generator.t, mc_nbt_new_string("type", "minecraft:flat")) || !w_add(generator.t, settings.release()) ||
        !w_add(overworld.t, mc_nbt_new_string("type", kProfile)) || !w_add(overworld.t, generator.release()) ||
        !w_add(dims.t, overworld.release()) || !w_add(gen.t, dims.release()) ||
        !w_add(gen.t, mc_nbt_new_byte("generate_features", 0)) ||
        !w_add(gen.t, mc_nbt_new_long("seed", 754)) || !w_add(data.t, gen.release()) ||
        !w_add(enabled_packs.t, mc_nbt_new_string(nullptr, "vanilla")) ||
        !w_add(packs.t, enabled_packs.release()) || !w_add(data.t, packs.release()) ||
        !w_add(data.t, mc_nbt_new_string(kProfileTag, kProfile)) ||
        !w_add(data.t, mc_nbt_new_int("DataVersion", MC_WS_DEFAULT_DATA_VERSION)) ||
        !w_add(data.t, mc_nbt_new_string("LevelName", "AstriumCore 754")) ||
        !w_add(data.t, mc_nbt_new_int("SpawnX", 8)) || !w_add(data.t, mc_nbt_new_int("SpawnY", 4)) ||
        !w_add(data.t, mc_nbt_new_int("SpawnZ", 8)) || !w_add(root.t, data.release())) return false;
    std::vector<std::uint8_t> raw, bytes;
    return w_serialize(root.t, raw) && gzip_compress(raw, bytes) &&
           write_whole_file_atomic(path.string(), bytes, error);
}

bool regular_entry(const fs::path& path, bool directory) {
#ifdef _WIN32
    const auto attr = GetFileAttributesW(path.c_str());
    if (attr == INVALID_FILE_ATTRIBUTES || (attr & FILE_ATTRIBUTE_REPARSE_POINT)) return false;
#endif
    const auto status = fs::symlink_status(path);
    return directory ? fs::is_directory(status) : fs::is_regular_file(status) && fs::hard_link_count(path) == 1;
}

bool check_region(const fs::path& path, std::string& error) {
    const auto name = path.filename().string();
    int rx{}, rz{};
    if (!name.starts_with("r.") || !name.ends_with(".mca") || name.size() < 9) return false;
    const char* last = name.data() + name.size() - 4;
    auto a = std::from_chars(name.data() + 2, last, rx);
    if (a.ec != std::errc{} || a.ptr >= last || *a.ptr != '.') return false;
    auto b = std::from_chars(a.ptr + 1, last, rz);
    if (b.ec != std::errc{} || b.ptr != last || rx < -32768 || rx >= 32768 ||
        rz < -32768 || rz >= 32768 || name != region_file_name(rx, rz)) return false;
    // These worlds have one region file per 32x32 chunks, no external records.
    const auto size = fs::file_size(path);
    if (size < kHeaderBytes || size % kSectorBytes || size > (256u << 20)) return false;
    bool exists{};
    std::vector<std::uint8_t> file, nbt;
    if (!read_whole_file(path.string(), file, exists, error) || !exists || file.size() != size) return false;
    std::vector<bool> occupied(file.size() / kSectorBytes);
    for (std::size_t i = 0; i < kSlotCount; ++i) {
        const unsigned entry = be32(file.data() + i * 4);
        if (entry == 0) continue;
        const unsigned first = entry >> 8, end = first + (entry & 255);
        if (first < 2 || first == end || end > occupied.size()) return false;
        for (unsigned index = first; index < end; ++index) {
            if (occupied[index]) return false;
            occupied[index] = true;
        }
        const int cx = rx * 32 + static_cast<int>(i % 32);
        const int cz = rz * 32 + static_cast<int>(i / 32);
        if (load_source_chunk_nbt(file, true, cx, cz, nbt, error) != MC_WS_OK) return false;
        TagOwner root(w_parse_root(nbt.data(), nbt.size(), error));
        if (!root.t || !classic_chunk(root.t, cx, cz)) return false;
    }
    return true;
}
} // namespace

std::shared_ptr<void> open_world(const std::string& directory, bool create, std::string& error) {
    try {
        const auto root = fs::absolute(directory).lexically_normal();
        error = create ? "new 754 world needs a nonexistent directory" : "expected an existing dedicated 754 world";
        if ((create && !fs::create_directory(root)) || !regular_entry(root, true)) return {};
        const auto marker = root / kMarker;
        if (create) {
            error = "cannot initialize dedicated 754 world";
            const std::vector<std::uint8_t> bytes(kProfile, kProfile + sizeof(kProfile) - 1);
            if (!write_whole_file_atomic(marker.string(), bytes, error) ||
                !fs::create_directory(root / "region") || !make_level(root / "level.dat", error)) return {};
        }
        error = "missing or invalid dedicated 754 marker";
        if (!regular_entry(marker, false)) return {};
        error = "754 world already in use or unreadable";
#ifdef _WIN32
        auto* fp = _fsopen(marker.string().c_str(), "rb", _SH_DENYRW);
#else
        auto* fp = std::fopen(marker.string().c_str(), "rb");
#endif
        if (!fp) return {};
        std::shared_ptr<void> lease(fp, [](std::FILE* handle) { std::fclose(handle); });
#ifndef _WIN32
        if (flock(fileno(fp), LOCK_EX | LOCK_NB) != 0) return {};
#endif
        char profile[sizeof(kProfile)]{};
        error = "invalid 754 marker";
        if (std::fread(profile, 1, sizeof(profile), fp) != sizeof(profile) - 1 ||
            std::ferror(fp) || std::memcmp(profile, kProfile, sizeof(profile)) != 0) return {};
        error = "foreign files or linked paths in dedicated 754 world";
        for (const auto& entry : fs::recursive_directory_iterator(root)) {
            const auto& path = entry.path();
            if (!regular_entry(path, entry.is_directory())) return {};
            if (entry.is_directory() || path.extension() != ".mca") continue;
            const auto parent = path.parent_path().lexically_relative(root);
            if (parent != "region" && parent != "DIM1/region" && parent != "DIM-1/region") return {};
            error = "invalid 754 chunk or foreign region: " + path.filename().string();
            if (!check_region(path, error)) return {};
        }
        error = "754 world needs dedicated four-layer terrain, spawn and level.dat";
        const auto region = (root / "region").string();
        mc_leveldat level{};
        if (!regular_entry(region, true) || !mc::flat::load_preset(region.c_str()).classic_754 ||
            mc_leveldat_load((root / "level.dat").string().c_str(), &level) != MC_LEVELDAT_OK ||
            !level.has_spawn_pos || level.spawn_y < 0 || level.spawn_y >= kHeight) return {};
        error.clear();
        return lease;
    } catch (const std::exception& ex) {
        error = ex.what();
        return {};
    }
}
}  // namespace mc::classic754
