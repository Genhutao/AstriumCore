#include "config_state.h"
#include "registry_runtime.h"

#include <cstdint>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

using namespace mc::net;

extern "C" {
int mc_reg_runtime_registry_add(const char*, const char*);
void mc_reg_runtime_registry_reset();
int mc_reg_runtime_tag_add(const char*, const char*, const char* const*, int, int);
}

namespace {

void check(bool ok, const char* message) {
    if (!ok) {
        throw std::runtime_error(message);
    }
}

bool select_core(const std::vector<KnownPackInfo>& packs) {
    WriteBuffer body;
    body.append_varint(static_cast<std::int32_t>(packs.size()));
    for (const auto& pack : packs) {
        body.append_string(pack.name_space);
        body.append_string(pack.id);
        body.append_string(pack.version);
    }
    std::vector<KnownPackInfo> parsed;
    std::string error;
    check(config_known_packs_parse({kConfigServerboundSelectKnownPacks, body.data(), body.size()},
                                   parsed, error), "parse Select Known Packs reply");
    return config_known_packs_has_core(parsed);
}

void write_configuration(bool has_core, const std::filesystem::path& output) {
    check(config_registry_count(has_core) == 23 && config_registry_entry_count(has_core) == 371,
          "expected complete registry totals on both paths");
    auto tags = config_update_tags_stats(has_core);
    check(tags.registry_count == 14 && tags.tag_count == 602 && tags.entry_ref_count == 7264 &&
              tags.frame_bytes == 29653 && tags.skipped_required == 0 &&
              tags.skipped_optional == 0 && tags.skipped_missing_nested == 0,
          "expected complete tags on both paths");

    WriteBuffer out;
    append_config_registries_and_tags(out, has_core);
    append_config_finish(out);

    Reader wire(out.raw());
    PacketView packet;
    for (std::size_t index = 0; index < config_known_pack_registry_count(); ++index) {
        check(packet_next(wire, packet) == FrameStatus::ok && packet.id == kConfigClientboundRegistryData,
              "expected Registry Data frame");
        Reader body(packet.payload, packet.length);
        std::string name;
        check(body.read_string(name) == CodecError::none && name == config_known_pack_registry_name(index),
              "expected stock registry order");
        const auto expected = config_known_pack_registry_entries(index);
        std::int32_t count = 0;
        check(body.read_varint(count) == CodecError::none && count == static_cast<std::int32_t>(expected.entry_count),
              "expected complete registry entry count");
        // The Mojang check compares every full NBT byte and exercises the
        // stock network loader. Check the first entry's flag here as well.
        const auto readable_entries = has_core ? expected.entry_count : 1;
        for (std::size_t entry = 0; entry < readable_entries; ++entry) {
            std::uint8_t has_data = 0;
            check(body.read_string(name) == CodecError::none && name == expected.entries[entry],
                  "expected stock entry order");
            check(body.read_u8(has_data) == CodecError::none && has_data == (has_core ? 0 : 1),
                  "expected NBT presence to match pack selection");
        }
        check(body.empty() == has_core, "expected NBT payload only on the full path");
    }
    check(packet_next(wire, packet) == FrameStatus::ok && packet.id == kConfigClientboundUpdateTags &&
              packet.length == tags.body_bytes, "expected one complete Update Tags frame");
    check(packet_next(wire, packet) == FrameStatus::ok && packet.id == kConfigClientboundFinishConfiguration &&
              packet.length == 0 && wire.empty(), "expected Finish Configuration after registry data and tags");

    std::ofstream file(output, std::ios::binary);
    file.write(reinterpret_cast<const char*>(out.data()), static_cast<std::streamsize>(out.size()));
    file.close();
    check(file.good(), "write native configuration frames");
}

std::int32_t count(Reader& in) {
    std::int32_t value{};
    check(in.read_varint(value) == CodecError::none && value >= 0 && value <= 65536, "invalid registry count");
    return value;
}

std::string name(Reader& in) {
    std::string text;
    check(in.read_string(text) == CodecError::none, "invalid registry name");
    return text;
}

void check_runtime(bool known, bool custom_entry, bool replaced) {
    WriteBuffer stream;
    append_config_registries_and_tags(stream, known);
    Reader wire(stream.raw());
    PacketView packet;
    const bool extra = known && custom_entry;
    constexpr auto biomes = "minecraft:worldgen/biome";
    bool saw_biomes = false, saw_fish = false;
    for (int i = 0; i < 23 + (extra ? 1 : 0); ++i) {
        check(packet_next(wire, packet) == FrameStatus::ok && packet.id == kConfigClientboundRegistryData,
              "incomplete registry stream after reload");
        Reader data(packet.payload, packet.length);
        auto key = name(data);
        const auto size = count(data);
        if (key == biomes) {
            check(size == 65 + (extra ? 1 : 0), "biome count after reload");
            saw_biomes = true;
        }
        if (key == "test:fish") {
            check(extra && size == 1 && name(data) == "test:cod" && count(data) == 0 && data.empty(),
                  "unknown registry leaked to full stream");
            saw_fish = true;
        }
    }
    check(saw_biomes && saw_fish == extra, "unexpected runtime registry set");
    check(packet_next(wire, packet) == FrameStatus::ok && packet.id == kConfigClientboundUpdateTags &&
          wire.empty(), "missing runtime update tags");
    Reader tags(packet.payload, packet.length);
    const auto registries = count(tags);
    check(registries == 14 + (extra ? 1 : 0), "regenerated tag registry count");
    bool found_biome = false, found_fish = false;
    for (int i = 0; i < registries; ++i) {
        const auto key = name(tags);
        for (int t = count(tags); t > 0; --t) {
            const auto id = name(tags);
            std::vector<int> members;
            for (int j = count(tags); j > 0; --j) members.push_back(count(tags));
            if (id != "test:sample") continue;
            if (key == biomes) {
                std::vector<int> expected{replaced ? 0 : 40};
                if (extra && !replaced) expected.push_back(65);
                check(members == expected, "stale or out-of-range runtime biome tag");
                found_biome = true;
            } else {
                check(key == "test:fish" && extra && members == std::vector<int>{0}, "unexpected runtime tag");
                found_fish = true;
            }
        }
    }
    check(tags.empty() && found_biome && found_fish == extra, "incomplete runtime tag set");
}

void check_reload() {
    constexpr auto biomes = "minecraft:worldgen/biome";
    WriteBuffer vanilla;
    append_config_update_tags(vanilla, false);
    const char* entries[]{"minecraft:plains", "test:valley"};
    const char* fish[]{"test:cod"};
    const char* replacement[]{"minecraft:badlands"};
    check(mc_reg_runtime_tag_add(biomes, "test:sample", entries, 2, 0) &&
          mc_reg_runtime_tag_add("test:fish", "test:sample", fish, 1, 0), "register tags");
    check_runtime(false, false, false);
    check_runtime(true, false, false);
    check(mc_reg_runtime_registry_add(biomes, "test:valley") &&
          mc_reg_runtime_registry_add("test:fish", "test:cod"), "register runtime entries");
    check_runtime(true, true, false);
    check_runtime(false, true, false);
    const auto pinned = registry_runtime_snapshot();
    WriteBuffer before;
    check(tags_runtime_append_snapshot(before, true, pinned), "missing pinned tags");
    check(mc_reg_runtime_tag_add(biomes, "test:sample", replacement, 1, 1), "replace tag");
    check_runtime(false, true, true);
    check_runtime(true, true, true);
    mc_reg_runtime_registry_reset();
    WriteBuffer restored;
    check(tags_runtime_append_snapshot(restored, true, pinned) && restored.raw() == before.raw(),
          "in-flight snapshot changed on reset");
    for (bool known : {false, true}) {
        WriteBuffer tags;
        append_config_update_tags(tags, known);
        check(tags.raw() == vanilla.raw() && !tags_runtime_stats().built, "stale tags after reset");
    }
}

}  // namespace

int main(int argc, char** argv) {
    try {
        check(argc == 2, "expected an output directory");
        const auto output = std::filesystem::path(argv[1]);
        const bool core = select_core({{"minecraft", "core", "1.21.11"}});
        const bool empty = select_core({});
        check(core && !empty, "only an exact core match enables ID-only data");
        check(!select_core({{"minecraft", "core", "26.4"}}), "translated version must not match 1.21.11 core");
        check(!select_core({{"minecraft", "vanilla", "1.21.11"}, {"other", "core", "1.21.11"}}),
              "different pack IDs or namespaces must not match core");
        write_configuration(empty, output / "native-full.bin");
        write_configuration(core, output / "native-known.bin");
        check_reload();
        std::cout << "Protocol 774 native configuration passed (23 registries and 371 entries on both paths)\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
