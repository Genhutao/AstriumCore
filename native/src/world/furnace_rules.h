// Furnace block-entity rules (1.21.11 vanilla): fuel values, cooking recipes,
// lit state property and cook times.  Used by bridge/blockentity tick + acceptor.
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// 0 = furnace (smelting, 200 ticks), 1 = blast_furnace (blasting, 100),
// 2 = smoker (smoking, 100).  Returns -1 for a non-furnace state.
int furnace_kind_of_state(uint32_t state);

// Cook time for a furnace kind (0/1/2); returns 0 for unknown kind.
int furnace_cook_time(int kind);

// Find a cooking recipe for `input_item` (e.g. "minecraft:raw_iron") and kind.
// Writes result item id + result count; returns 1 when found.  Data source:
// live C++ recipe table (vanilla embedded + world datapacks); tag ingredients are
// resolved through generated vanilla item-tag membership.
int furnace_find_recipe(int kind, const char* input_item, char* result, size_t cap,
                        int* out_count);

// Return a copy of `state` with its `lit` property set to true/false.
// Returns 0 when the state is not a furnace-family block or has no lit property.
uint32_t furnace_lit_state(uint32_t state, int lit);

// Fuel lookup (item id -> burn ticks); delegates to generated vanilla FuelValues table.
int furnace_fuel_ticks(const char* item, int* out_ticks);

// Lava bucket leaves an empty bucket in the fuel slot after consumption.
const char* furnace_fuel_remainder(const char* item);

// Descriptor classification for container_slots (item registry id): 1/0.
int furnace_item_is_fuel_id(int item_id);
int furnace_item_is_smeltable_id(int item_id, int kind);

#ifdef __cplusplus
}
#endif
