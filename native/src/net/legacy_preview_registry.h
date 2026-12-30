#pragma once

#include "legacy340.h"

#include <algorithm>
#include <bit>
#include <initializer_list>
#include <iterator>
#include <string_view>

namespace mc::net::legacy340 {

// 1.16 needs a dimension codec even for a single saved Overworld. 1.16.2
// introduced the separate dimension-type and biome registries. Write only the
// entries used by this preview, in the order emitted by each stock codec.
// Names are all bounded ASCII literals, so NBT modified UTF-8 equals UTF-8.
class PreviewRegistry {
public:
    PreviewRegistry(WriteBuffer& target, const PlayFormat& version)
        : out(version.split_registries() ? payload : target), packets(target), format(version) {}

    void write(bool registries) {
        if (!format.split_registries()) {
            if (format.configuration()) out.append_u8(10);  // unnamed network NBT
            else tag(10, "");
        }
        if (registries) {
            if (format.damage_registry()) {
                // Spectators in this projection have no equipment or trims.
                for (const auto type : {"minecraft:trim_pattern", "minecraft:trim_material"}) {
                    registry(type, 0);
                    finish_registry();
                }
            }
            if (format.generation >= Generation::v119) chat();
            entry("minecraft:dimension_type", "minecraft:overworld", 0);
            dimension(true);
            close_entry();
            if (format.damage_registry()) damage_types();
            entry("minecraft:worldgen/biome", "minecraft:plains", format.plains_id());
            plains();
            close_entry();
            if (format.split_registries()) {
                variants();
                return;
            }
        } else {
            one_compound("dimension");
            dimension(false);
            end();
        }
        end();
        if (format.configuration()) return;
        if (registries && format.generation < Generation::v119) {
            tag(10, "");
            dimension(true);
            end();
        } else {
            out.append_string("minecraft:overworld");
        }
    }

private:
    WriteBuffer payload;
    WriteBuffer& out;
    WriteBuffer& packets;
    const PlayFormat& format;

    void text(std::string_view value) {
        out.append_u16(static_cast<std::uint16_t>(value.size()));
        out.append(value.data(), value.size());
    }
    void tag(std::uint8_t type, std::string_view name) { out.append_u8(type); text(name); }
    void end() { out.append_u8(0); }
    void flag(std::string_view name, bool value) { tag(1, name); out.append_u8(value ? 1 : 0); }
    void integer(std::string_view name, std::int32_t value) { tag(3, name); out.append_i32(value); }
    void decimal(std::string_view name, float value) {
        tag(5, name);
        out.append_i32(std::bit_cast<std::int32_t>(value));
    }
    void string(std::string_view name, std::string_view value) { tag(8, name); text(value); }
    void one_compound(std::string_view name) {
        tag(9, name);
        out.append_u8(10);
        out.append_i32(1);
    }
    void registry(std::string_view type, std::int32_t count) {
        if (format.split_registries()) {
            out.append_string(std::string(type));
            out.append_varint(count);
            return;
        }
        tag(10, type);
        string("type", type);
        tag(9, "value");
        out.append_u8(count ? 10 : 0);
        out.append_i32(count);
    }
    void member(std::string_view name, std::int32_t id) {
        if (format.split_registries()) {
            // The registry index is implicit in the ordered entry list.
            out.append_string(std::string(name));
            out.append_u8(1);   // always include data, even for built-in keys
            out.append_u8(10);  // unnamed network compound
            return;
        }
        string("name", name);
        integer("id", id);
        tag(10, "element");
    }
    void entry(std::string_view type, std::string_view name, std::int32_t id) {
        registry(type, 1);
        member(name, id);
    }
    void close_member() {
        end();  // element
        if (!format.split_registries()) end();  // list member
    }
    void finish_registry() {
        if (format.split_registries()) {
            packet_append(packets, 0x07, out.raw());
            out.clear();
        } else {
            end();
        }
    }
    void close_entry() {
        close_member();
        finish_registry();
    }
    void sound_variant(const std::string& animal, std::initializer_list<const char*> sounds,
                       bool juvenile = true) {
        entry("minecraft:" + animal + "_sound_variant", "minecraft:classic", 0);
        const auto fields = [&](const std::string& key) {
            for (const auto sound : sounds) {
                string(std::string(sound) + "_sound", "minecraft:entity." + key + "." + sound);
            }
        };
        if (juvenile) {
            tag(10, "adult_sounds");
            fields(animal);
            end();
            tag(10, "baby_sounds");
            fields("baby_" + animal);
            end();
        } else {
            fields(animal);
        }
        close_entry();
    }
    void clock_registries() {
        registry("minecraft:world_clock", 2);
        member("minecraft:overworld", 0);
        close_member();
        member("minecraft:the_end", 1);
        close_member();
        finish_registry();
        sound_variant("wolf", {"ambient", "hurt", "death", "step", "whine", "growl", "pant"});
        sound_variant("cat", {"hiss", "eat", "purreow", "ambient", "hurt", "death",
                              "beg_for_food", "purr", "stray_ambient"});
        sound_variant("chicken", {"ambient", "hurt", "death", "step"});
        sound_variant("pig", {"eat", "ambient", "hurt", "death", "step"});
        sound_variant("cow", {"ambient", "hurt", "death", "step"}, false);
        if (format.generation >= Generation::v262) {
            registry("minecraft:sulfur_cube_archetype", 0);
            finish_registry();
        }
        if (format.generation >= Generation::v263) {
            for (const auto type : {"minecraft:decorated_pot_pattern", "minecraft:block_transformer",
                                    "minecraft:worldgen/block_state_provider"}) {
                registry(type, 0);
                finish_registry();
            }
        }
        if (format.generation >= Generation::v264) {
            for (const auto type : {"minecraft:block_sound_set", "minecraft:dispense_behavior"}) {
                registry(type, 0);
                finish_registry();
            }
        }
    }
    void variants() {
        // Client-side registry loading requires a wolf, and since 1.21 also
        // a painting. Only identifiers are sent. No resources are transferred.
        entry("minecraft:wolf_variant", "minecraft:pale", 0);
        if (format.generation >= Generation::v1215) {
            tag(10, "assets");
            string("tame", "minecraft:entity/wolf/wolf_tame");
            string("angry", "minecraft:entity/wolf/wolf_angry");
            string("wild", "minecraft:entity/wolf/wolf");
            end();
            if (format.generation >= Generation::v261) {
                tag(10, "baby_assets");
                string("tame", "minecraft:entity/wolf/wolf_tame_baby");
                string("angry", "minecraft:entity/wolf/wolf_angry_baby");
                string("wild", "minecraft:entity/wolf/wolf_baby");
                end();
            }
        } else {
            string("wild_texture", "minecraft:entity/wolf/wolf");
            string("angry_texture", "minecraft:entity/wolf/wolf_angry");
            string("biomes", "minecraft:plains");
            string("tame_texture", "minecraft:entity/wolf/wolf_tame");
        }
        close_entry();
        if (format.generation >= Generation::v1215) {
            if (format.world_clocks()) {
                clock_registries();
            } else {
                sound_variant("wolf", {"ambient", "hurt", "death", "whine", "growl", "pant"}, false);
            }
            for (const std::string animal : {"pig", "frog", "cow", "chicken", "cat"}) {
                const std::string variant = animal == "cat" ? "tabby" : "temperate";
                entry("minecraft:" + animal + "_variant", "minecraft:" + variant, 0);
                const std::string base = "minecraft:entity/" + animal + "/";
                if (format.generation >= Generation::v261) {
                    const auto asset = base + animal + "_" + variant;
                    if (animal != "frog") string("baby_asset_id", asset + "_baby");
                    string("asset_id", asset);
                } else {
                    string("asset_id", base + (animal == "cat" ? variant : variant + "_" + animal));
                }
                close_entry();
            }
            for (const auto type : {"minecraft:test_environment", "minecraft:test_instance"}) {
                registry(type, 0);
                finish_registry();
            }
            if (format.generation >= Generation::v1216) {
                registry("minecraft:dialog", 0);
                finish_registry();
            }
            if (format.generation >= Generation::v12111) {
                entry("minecraft:zombie_nautilus_variant", "minecraft:temperate", 0);
                string("asset_id", "minecraft:entity/nautilus/zombie_nautilus");
                close_entry();
                registry("minecraft:timeline", 0);
                finish_registry();
            }
        }
        entry("minecraft:banner_pattern", "minecraft:base", 0);
        string("translation_key", "block.minecraft.banner.base");
        string("asset_id", "minecraft:base");
        close_entry();
        if (format.generation >= Generation::v121) {
            entry("minecraft:painting_variant", "minecraft:kebab", 0);
            integer("width", 1);
            string("asset_id", "minecraft:kebab");
            integer("height", 1);
            close_entry();
            for (const auto type : {"minecraft:enchantment", "minecraft:jukebox_song"}) {
                registry(type, 0);
                finish_registry();
            }
            if (format.generation >= Generation::v1212) {
                registry("minecraft:instrument", 0);
                finish_registry();
            }
        }
    }
    void chat() {
        if (format.generation == Generation::v119) {
            // 759 System Chat references this entry directly by numeric ID.
            entry("minecraft:chat_type", "minecraft:system", 1);
            tag(10, "chat");
            end();
            tag(10, "narration");
            string("priority", "system");
            end();
        } else {
            entry("minecraft:chat_type", "minecraft:chat", 0);
            const auto decoration = [&](std::string_view name, std::string_view key) {
                tag(10, name);
                string("translation_key", key);
                tag(9, "parameters");
                out.append_u8(8);
                out.append_i32(2);
                text("sender");
                text("content");
                end();
            };
            decoration("chat", "chat.type.text");
            decoration("narration", "chat.type.text.narrate");
        }
        close_entry();
    }
    void damage_types() {
        // Starting in 1.19.4 the level constructs its damage sources eagerly.
        // Supply every key from the selected revision, including the two new
        // 1.20 keys. The spectator preview never deals damage or uses hunger.
        constexpr std::string_view keys[] = {
            "minecraft:arrow", "minecraft:bad_respawn_point", "minecraft:cactus",
            "minecraft:campfire", "minecraft:cramming", "minecraft:dragon_breath", "minecraft:drown",
            "minecraft:dry_out", "minecraft:ender_pearl", "minecraft:explosion", "minecraft:fall",
            "minecraft:falling_anvil", "minecraft:falling_block", "minecraft:falling_stalactite",
            "minecraft:fireball", "minecraft:fireworks", "minecraft:fly_into_wall",
            "minecraft:freeze", "minecraft:generic", "minecraft:generic_kill",
            "minecraft:hot_floor", "minecraft:in_fire", "minecraft:in_wall",
            "minecraft:indirect_magic", "minecraft:lava", "minecraft:lightning_bolt",
            "minecraft:mace_smash", "minecraft:magic", "minecraft:mob_attack", "minecraft:mob_attack_no_aggro",
            "minecraft:mob_projectile", "minecraft:on_fire", "minecraft:out_of_world",
            "minecraft:outside_border", "minecraft:player_attack", "minecraft:player_explosion",
            "minecraft:sonic_boom", "minecraft:spear", "minecraft:spit",
            "minecraft:stalagmite", "minecraft:starve", "minecraft:sting",
            "minecraft:sulfur_cube_hot", "minecraft:sweet_berry_bush", "minecraft:thorns",
            "minecraft:thrown", "minecraft:trident",
            "minecraft:unattributed_fireball", "minecraft:wind_charge", "minecraft:wither", "minecraft:wither_skull"
        };
        const auto supported = [&](std::string_view key) {
            if (key == "minecraft:sulfur_cube_hot") return format.generation >= Generation::v262;
            if (key == "minecraft:spear") return format.generation >= Generation::v12111;
            if (key == "minecraft:ender_pearl" || key == "minecraft:mace_smash")
                return format.generation >= Generation::v1212;
            if (key == "minecraft:campfire" || key == "minecraft:wind_charge")
                return format.generation >= Generation::v121;
            if (key == "minecraft:spit") return format.generation >= Generation::v1205;
            if (key == "minecraft:generic_kill" || key == "minecraft:outside_border")
                return format.generation >= Generation::v120;
            return true;
        };
        const auto count = std::count_if(std::begin(keys), std::end(keys), supported);
        registry("minecraft:damage_type", static_cast<std::int32_t>(count));
        std::int32_t id = 0;
        for (const auto key : keys) {
            if (!supported(key)) continue;
            member(key, id++);
            string("scaling", "never");
            decimal("exhaustion", 0.0f);
            string("message_id", "generic");
            close_member();
        }
        finish_registry();
    }
    void dimension(bool registries) {
        if (format.generation >= Generation::v12111) {
            // The saved view is a static Overworld. Bind no timelines, so
            // there is no dependence on a tag from the client's data pack.
            const auto no_timelines = [&] {
                tag(9, "timelines");
                out.append_u8(0);
                out.append_i32(0);
            };
            // The two clock fields change the stock compound's iteration
            // order. Keep both forms stable on decode and re-encode.
            if (format.world_clocks()) {
                string("default_clock", "minecraft:overworld");
                flag("has_ender_dragon_fight", false);
            } else {
                no_timelines();
            }
            decimal("ambient_light", 0.0f);
            integer("monster_spawn_block_light_limit", 0);
            if (format.world_clocks()) {
                if (format.generation >= Generation::v262) {
                    // This is a HolderSet since 26.2. Resolve the built-in
                    // blocks directly because no tag pack was negotiated.
                    tag(9, "infiniburn");
                    out.append_u8(8);
                    out.append_i32(2);
                    text("minecraft:netherrack");
                    text("minecraft:magma_block");
                } else {
                    string("infiniburn", "#minecraft:infiniburn_overworld");
                }
                flag("has_skylight", true);
                no_timelines();
            }
            tag(6, "coordinate_scale");
            out.append_i64(std::bit_cast<std::int64_t>(1.0));
            integer("logical_height", 256);
            tag(10, "attributes");
            string("minecraft:visual/fog_color", "#c0d8ff");
            string("minecraft:visual/sky_color", "#78a7ff");
            end();
            if (!format.world_clocks()) string("infiniburn", "#minecraft:infiniburn_overworld");
            integer("min_y", 0);
            integer("monster_spawn_light_level", 7);
            flag("has_ceiling", false);
            if (!format.world_clocks()) flag("has_skylight", true);
            integer("height", 256);
            return;
        }
        flag("piglin_safe", false);
        flag("natural", true);
        decimal("ambient_light", 0.0f);
        if (format.generation >= Generation::v119) integer("monster_spawn_block_light_limit", 0);
        string("infiniburn", format.generation >= Generation::v1182
                                 ? "#minecraft:infiniburn_overworld" : "minecraft:infiniburn_overworld");
        flag("respawn_anchor_works", false);
        flag("has_skylight", true);
        flag("bed_works", true);
        if (registries) string("effects", "minecraft:overworld");
        flag("has_raids", true);
        if (!registries) string("name", "minecraft:overworld");
        integer("logical_height", 256);
        if (registries) {
            tag(6, "coordinate_scale");
            out.append_i64(std::bit_cast<std::int64_t>(1.0));
        } else {
            flag("shrunk", false);
        }
        if (format.variable_height()) {
            // Describe exactly the 16 sections present in the legacy storage
            // format, independent of the modern server's dimension height.
            if (format.generation >= Generation::v119) integer("monster_spawn_light_level", 7);
            integer("min_y", 0);
            if (format.generation >= Generation::v119) {
                flag("ultrawarm", false);
                flag("has_ceiling", false);
            } else {
                flag("has_ceiling", false);
                flag("ultrawarm", false);
            }
            integer("height", 256);
        } else {
            flag("ultrawarm", false);
            flag("has_ceiling", false);
        }
    }
    void plains() {
        if (format.generation >= Generation::v12111) {
            tag(10, "effects");
            string("water_color", "#3f76e4");
            end();
            flag("has_precipitation", true);
            decimal("temperature", 0.8f);
            tag(10, "attributes");
            string("minecraft:visual/sky_color", "#78a7ff");
            end();
            decimal("downfall", 0.4f);
            return;
        }
        if (format.generation < Generation::v1194) string("precipitation", "rain");
        tag(10, "effects");
        integer("sky_color", 0x78a7ff);
        integer("water_fog_color", 0x050533);
        integer("fog_color", 0xc0d8ff);
        integer("water_color", 0x3f76e4);
        end();
        if (format.generation >= Generation::v1194) flag("has_precipitation", true);
        if (!format.combined_light()) decimal("depth", 0.125f);
        decimal("temperature", 0.8f);
        if (!format.combined_light()) decimal("scale", 0.05f);
        decimal("downfall", 0.4f);
        if (format.generation < Generation::v119) string("category", "plains");
    }
};

}  // namespace mc::net::legacy340
