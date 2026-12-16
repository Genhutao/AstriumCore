// Brewing stand rules (task-193, 1.21.11 vanilla recipes, 3-slot model):
//   0 = bottle (potion / splash_potion / lingering_potion)
//   1 = ingredient
//   2 = fuel (blaze_powder)
// Potion state is carried by the item's disk NBT component
//   {components: {"minecraft:potion_contents": {potion: "minecraft:<state>"}}}
// (1.20.5+ item component format; an absent potion_contents means water, the
// vanilla default for minecraft:potion).
//
// 与 furnace_rules 同口径的纯 C 规则层，供 bridge/blockentity.cpp（tick/NBT）
// 与无客户端探针复用；不读写方块实体/仓库，不依赖 acceptor。
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Slot indices inside the 3-slot brewing stand block entity.
#define BREWING_SLOT_BOTTLE 0
#define BREWING_SLOT_INGREDIENT 1
#define BREWING_SLOT_FUEL 2

// Task-193 spec: 20 game ticks per brew (vanilla is 400; this project's task
// contract fixes 20gt), 20 brews per blaze powder (vanilla fuel value).
#define BREWING_TICKS_PER_BREW 20
#define BREWING_FUEL_USES 20

// True (1) when `item` is accepted in the fuel slot: "minecraft:blaze_powder".
int brewing_is_fuel(const char* item);

// Resolve `bottle_item` (potion/splash_potion/lingering_potion) + `bottle_potion`
// state ("minecraft:healing"; "" or NULL means the implicit water default) +
// `ingredient_item` into a brew result. On success writes the result item id and
// potion state into out_item/out_potion (NUL-terminated) and returns 1.
// Supports: water->awkward/mundane/thick/weakness, awkward->effect
// (healing/regeneration/strength/swiftness/poison/leaping/water_breathing/
// fire_resistance/night_vision/turtle_master/slow_falling/weakness),
// redstone->long_, glowstone->strong_, fermented_spider_eye corruptions,
// gunpowder->splash_potion, dragon_breath->lingering_potion.
int brewing_find_recipe(const char* bottle_item, const char* bottle_potion,
                        const char* ingredient_item, char* out_item, size_t item_cap,
                        char* out_potion, size_t potion_cap);

// Extract the potion state from a stack's disk NBT payload (serialized unnamed
// root compound). `item` selects whether the stack is a potion item at all.
// Returns 1 and writes the state id (e.g. "minecraft:water") when the stack is
// a potion item; 0 for non-potion items or unreadable payloads.
int brewing_potion_from_payload(const char* item, const unsigned char* payload,
                                size_t len, char* out, size_t cap);

// Build the disk NBT payload for a potion stack of `item` with potion state
// `potion` (NULL/"" -> "minecraft:water"). Writes into out; returns the payload
// length, or 0 when the buffer is too small / NBT allocation fails.
size_t brewing_build_payload(const char* item, const char* potion, unsigned char* out,
                             size_t cap);

#ifdef __cplusplus
}
#endif
