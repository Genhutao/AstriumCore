// 1.21.11 BrewingStandBlockEntity / PotionBrewing. Disk stack payloads are unnamed
// compounds, e.g. {components:{"minecraft:potion_contents":{potion:"minecraft:water"}}}.
// A prototype potion has PotionContents.EMPTY, not a water bottle.
#pragma once

#include <stddef.h>
#include <stdint.h>

#define BREWING_SLOT_BOTTLE 0
#define BREWING_BOTTLES 3
#define BREWING_SLOT_INGREDIENT 3
#define BREWING_SLOT_FUEL 4
#define BREWING_SLOT_COUNT 5
#define BREWING_TICKS_PER_BREW 400
#define BREWING_FUEL_USES 20

#ifdef __cplusplus
namespace mc::brewing {
bool may_place(int slot, const char* item) noexcept;
}
extern "C" {
#endif

int brewing_is_fuel(const char* item);
// Returns 1 only for a valid mix; both result ids are fully qualified.
int brewing_find_recipe(const char* bottle_item, const char* bottle_potion,
                        const char* ingredient_item, char* out_item, size_t item_cap,
                        char* out_potion, size_t potion_cap);
// Returns 0 for a non-potion item, missing base potion or invalid component.
int brewing_potion_from_payload(const char* item, const unsigned char* payload,
                                size_t len, char* out, size_t cap);
size_t brewing_build_payload(const char* item, const char* potion, unsigned char* out,
                             size_t cap);

#ifdef __cplusplus
}
#endif
