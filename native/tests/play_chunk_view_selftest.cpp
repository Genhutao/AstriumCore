#include "play_state.h"

#include <algorithm>
#include <array>
#include <cstdlib>
#include <iostream>
#include <iterator>
#include <set>
#include <string_view>

namespace {

using mc::net::PlayChunkDelta;
using mc::net::PlayChunkView;
using mc::net::play_chunk_key;
using mc::net::play_chunk_view_coordinates;
using mc::net::play_chunk_view_reset;
using mc::net::play_chunk_view_update;
using Coordinate = std::pair<int, int>;
using Coordinates = std::set<Coordinate>;

void check(bool condition, std::string_view context) {
    if (!condition) {
        std::cerr << "PLAY chunk view: " << context << '\n';
        std::exit(1);
    }
}

Coordinates stock_radius_four(int cx, int cz) {
    // The 1.21.11 footprint captured at view distance 4 has 9 entries
    // in each outer column and 11 in each of the other 9 columns.
    Coordinates expected;
    for (int x = -5; x <= 5; ++x) {
        const int height = std::abs(x) == 5 ? 4 : 5;
        for (int z = -height; z <= height; ++z) {
            expected.emplace(cx + x, cz + z);
        }
    }
    return expected;
}

Coordinates difference(const Coordinates& left, const Coordinates& right) {
    Coordinates result;
    std::set_difference(left.begin(), left.end(), right.begin(), right.end(),
                        std::inserter(result, result.end()));
    return result;
}

std::set<std::uint64_t> keys(const Coordinates& coordinates) {
    std::set<std::uint64_t> result;
    for (const auto& [x, z] : coordinates) {
        result.insert(play_chunk_key(x, z));
    }
    return result;
}

void check_delta(const PlayChunkDelta& delta, const Coordinates& old_view,
                 const Coordinates& new_view, bool center_changed) {
    check(delta.center_changed == center_changed, "center flag");
    const Coordinates added(delta.added.begin(), delta.added.end());
    const Coordinates removed(delta.removed.begin(), delta.removed.end());
    check(added.size() == delta.added.size(), "duplicate additions");
    check(removed.size() == delta.removed.size(), "duplicate forgets");
    check(added == difference(new_view, old_view), "additions equal next minus previous");
    check(removed == difference(old_view, new_view), "forgets equal previous minus next");
}

}  // namespace

int main() {
    const auto initial_expected = stock_radius_four(0, 0);
    const auto initial = play_chunk_view_coordinates(0, 0, 4);
    check(initial.size() == 117 && Coordinates(initial.begin(), initial.end()) == initial_expected,
          "exact stock radius-four initial footprint (117 versus the former square's 81)");

    PlayChunkView view;
    PlayChunkDelta delta;
    play_chunk_view_reset(view, 0, 0, 4);
    check(view.view_distance == 4 && view.sent == keys(initial_expected), "join baseline");
    play_chunk_view_update(view, 0, 0, 4, delta);
    check_delta(delta, initial_expected, initial_expected, false);

    const auto north_expected = stock_radius_four(0, 1);
    play_chunk_view_update(view, 0, 1, 4, delta);
    check_delta(delta, initial_expected, north_expected, true);
    check(delta.added.size() == 11 && delta.removed.size() == 11, "captured crossing count");
    check(view.sent == keys(north_expected), "crossing baseline");

    const auto negative_expected = stock_radius_four(-1, -1);
    play_chunk_view_update(view, -1, -1, 4, delta);
    check_delta(delta, north_expected, negative_expected, true);
    check(view.sent == keys(negative_expected), "translated footprint across zero");

    const auto remote_expected = stock_radius_four(-50, 50);
    play_chunk_view_update(view, -50, 50, 4, delta);
    check_delta(delta, negative_expected, remote_expected, true);
    check(delta.added.size() == 117 && delta.removed.size() == 117, "disjoint move");

    Coordinates small;
    for (int z = 47; z <= 53; ++z) {
        for (int x = -53; x <= -47; ++x) {
            small.emplace(x, z);
        }
    }
    play_chunk_view_update(view, -50, 50, 2, delta);
    check_delta(delta, remote_expected, small, false);
    check(view.view_distance == 2 && view.sent == keys(small), "radius decrease");
    play_chunk_view_update(view, -50, 50, 4, delta);
    check_delta(delta, small, remote_expected, false);
    check(view.view_distance == 4 && view.sent == keys(remote_expected), "radius increase");

    constexpr std::array<std::size_t, 7> stock_sizes{49, 81, 117, 157, 213, 265, 329};
    for (int radius = 2; radius <= 8; ++radius) {
        const auto coordinates = play_chunk_view_coordinates(0, 0, radius);
        check(coordinates.size() == stock_sizes[static_cast<std::size_t>(radius - 2)],
              "pinned stock footprint size for every supported radius");
    }
    const auto radius_five = play_chunk_view_coordinates(0, 0, 5);
    const Coordinates five(radius_five.begin(), radius_five.end());
    check(five.contains({4, 6}) && !five.contains({5, 6}), "strict distance comparison");
    const auto radius_six = play_chunk_view_coordinates(0, 0, 6);
    const Coordinates six(radius_six.begin(), radius_six.end());
    check(six.contains({7, 5}) && !six.contains({7, 6}), "rounded outer boundary beyond radius four");
    check(play_chunk_view_coordinates(0, 0, -7) == play_chunk_view_coordinates(0, 0, 2),
          "minimum clamp");
    check(play_chunk_view_coordinates(0, 0, 32) == play_chunk_view_coordinates(0, 0, 8),
          "maximum clamp");
    check(mc::net::play_clamp_view_distance(10, 4) == 4, "server view ceiling");
    std::cout << "PLAY chunk view selftest passed\n";
}
