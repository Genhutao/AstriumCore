#include "config_state.h"

#include <cstdint>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

using namespace mc::net;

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
    append_config_registry_data(out, has_core);
    append_config_update_tags(out, has_core);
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
        std::cout << "Protocol 774 native configuration passed (23 registries and 371 entries on both paths)\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
