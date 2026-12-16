#pragma once

#include <span>

namespace mc::stonecutting {

struct Recipe {
    int input;
    int output;
    int count;
};

// The client filters the full list by item before sending a zero-based button ID.
// Both views are immutable for the lifetime of the host's startup recipe table.
[[nodiscard]] std::span<const Recipe> recipes();
[[nodiscard]] std::span<const Recipe> for_input(int item_id);

}  // namespace mc::stonecutting
