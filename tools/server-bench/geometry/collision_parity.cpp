// Compare packed native cells against unoptimized mapped-server exports.
// The Python runner decompresses the two streams into separate files.
#include <bit>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <stdexcept>
#include "../../../native/src/world/collision_ray.h"
#include "../../../native/gen/state_support.gen.h"

extern "C" std::uint32_t mc_reg_block_of_state(std::uint32_t id) { return id; }
static unsigned fallbacks = 0;
extern "C" std::uint32_t mc_reg_flags(std::uint32_t) {
    ++fallbacks;
    return 0;
}

namespace {
using namespace mc::collision;

class Input {
    std::ifstream f;
public:
    explicit Input(const char* file) : f(file, std::ios::binary) {
        f.exceptions(std::ios::badbit | std::ios::failbit);
    }
    unsigned byte() { return static_cast<unsigned char>(f.get()); }
    std::uint32_t word() {
        std::uint32_t value = 0;
        for (int i = 0; i < 4; ++i) value = value << 8 | byte();
        return value;
    }
    int coordinate() { return std::bit_cast<std::int32_t>(word()); }
    double number() {
        const std::uint64_t high = word();
        return std::bit_cast<double>((high << 32) | word());
    }
    void skip(unsigned n) { f.ignore(n); }
    void finish() {
        if (f.peek() != std::char_traits<char>::eof()) throw std::runtime_error("Trailing oracle data");
    }
};

void require(bool pass, const char* test, unsigned state, int x, int y, int z) {
    if (pass) return;
    std::fprintf(stderr, "FAIL %s for state %u at (%d,%d,%d)\n", test, state, x, y, z);
    std::exit(1);
}

void cells(Input& input) {
    const unsigned count = input.word();
    if (count != 5) throw std::runtime_error("Expected five oracle positions");
    unsigned boxes = 0;
    for (unsigned pos = 0; pos < count; ++pos) {
        const int x = input.coordinate(), y = input.coordinate(), z = input.coordinate();
        for (unsigned id = 0; id < index::states; ++id) {
            const auto shape = bounds(id, x, y, z);
            const unsigned n = input.byte();
            require(n == shape.size() && (!n == shape.empty()), "box count", id, x, y, z);
            double top = -std::numeric_limits<double>::infinity();
            for (unsigned i = 0; i < n; ++i) {
                const Box b = shape.local(i);
                const Box ref{input.number(), input.number(), input.number(),
                              input.number(), input.number(), input.number()};
                require(ref.x0 == b.x0 && ref.y0 == b.y0 && ref.z0 == b.z0 &&
                        ref.x1 == b.x1 && ref.y1 == b.y1 && ref.z1 == b.z1, "local box", id, x, y, z);
                require(shape.overlaps(x + ref.x0, y + ref.y0, z + ref.z0,
                                       x + ref.x1, y + ref.y1, z + ref.z1), "overlap", id, x, y, z);
                top = (std::max)(top, y + ref.y1);
                ++boxes;
            }
            require(top == shape.surface(x - 2, z - 2, x + 2, z + 2, y + 2), "surface", id, x, y, z);
            if (n) require(!shape.overlaps(x - 2, top, z - 2, x + 2, top + 1, z + 2),
                           "boundary touch", id, x, y, z);
            for (unsigned kind = 1; kind < 5; ++kind) input.skip(input.byte() * 48);
        }
    }
    input.finish();
    std::printf("PASS native collision states=%u positions=%u cells=%u boxes=%u\n",
                index::states, count, index::states * count, boxes);
}

void support(Input& input) {
    using namespace mc::support;
    unsigned count = 0;
    for (unsigned id = 0; id < states; ++id) {
        const unsigned bits = input.word();
        require(conductor(id) == ((bits >> 18) != 0), "conductor", id, 0, 0, 0);
        for (unsigned face = 0; face < 6; ++face) {
            for (const auto type : {Type::full, Type::center, Type::rigid}) {
                const auto expected = (bits & (static_cast<unsigned>(type) << (face * 3))) != 0;
                require(sturdy(id, face, type) == expected, "sturdy", id, face, 0, 0);
                ++count;
            }
        }
    }
    input.finish();
    std::printf("PASS native redstone conductors=%u face support tests=%u\n", states, count);
}

void contacts() {
    // Exercise both signs of each axis, a fractional top and distant cells.
    unsigned slab = 0;
    for (unsigned id = 1; id < index::states; ++id) {
        const auto shape = bounds(id, 0, 0, 0);
        if (shape.size() != 1) continue;
        const auto b = shape.local(0);
        if (b.x0 == 0 && b.x1 == 1 && b.y0 == 0 && b.y1 == .5 && b.z0 == 0 && b.z1 == 1) {
            slab = id;
            break;
        }
    }
    require(slab != 0, "half slab", slab, 0, 0, 0);
    for (int x : {-29999800, -10, 0, 29999800}) {
        const int y = -58, z = -x;
        const double a = x + .5, b = y + .25, c = z + .5;
        ContactPlane surface;
        const auto check = [&](const Ray& ray, int face, double coordinate) {
            double t = ray.clip(slab, x, y, z, &surface);
            require(t < 1 && t == ray.clip(slab, x, y, z) &&
                    surface.face == face && surface.coordinate == coordinate, "plane", slab, x, y, z);
        };
        check(Ray(a,b-1,c,a,b,c), 0, y);
        check(Ray(a,b+1,c,a,b,c), 1, y+.5);
        check(Ray(a,b,c-1,a,b,c), 2, z);
        check(Ray(a,b,c+1,a,b,c), 3, z+1);
        check(Ray(a-1,b,c,a,b,c), 4, x);
        check(Ray(a+1,b,c,a,b,c), 5, x+1);
        check(Ray(a,b,c,a+1,b,c), -1, 0);
        require(Ray(a,b,c,a,b,c).clip(slab, x, y, z, &surface) == 1 && surface.face == -1,
                "stationary", slab, x, y, z);
    }
    std::puts("PASS exact collider planes, interior and stationary contacts");
}

void rays(Input& input) {
    const unsigned count = input.word();
    if (count != 12 * index::states) throw std::runtime_error("Unexpected ray sample count");
    unsigned total = 0, hits = 0;
    for (unsigned i = 0; i < count; ++i) {
        const unsigned id = input.word();
        const int x = input.coordinate(), y = input.coordinate(), z = input.coordinate();
        const unsigned mode = input.byte(), fluid = input.byte();
        const double a = input.number(), b = input.number(), c = input.number();
        const double u = input.number(), v = input.number(), w = input.number();
        const bool hit = input.byte() != 0;
        double px = 0, py = 0, pz = 0;
        if (hit) {
            const unsigned high = input.byte();
            input.skip(high * 256 + input.byte()); // Direction may be overridden by the interaction shape.
            px = input.number();
            py = input.number();
            pz = input.number();
        }
        if (mode || fluid) continue; // Only ClipContext.Block.COLLIDER, Fluid.NONE.
        ++total;
        const Ray ray(a, b, c, u, v, w);
        double t = 1;
        ContactPlane surface;
        const bool clear = ray.clear(24, [&](int ix, int iy, int iz) {
            if (x == ix && y == iy && z == iz) t = ray.clip(id, x, y, z, &surface);
            return t == 1;
        });
        require(clear == !hit && hit == (t < 1), "ray hit", id, x, y, z);
        if (!hit) continue;
        ++hits;
        if (surface.face >= 0) {
            const double axis = surface.face < 2 ? py : surface.face < 4 ? pz : px;
            require(std::abs(axis - surface.coordinate) < 1e-7, "plane axis", id, x, y, z);
        }
        require(a + (u - a) * t == px && b + (v - b) * t == py && c + (w - c) * t == pz,
                "ray coordinates", id, x, y, z);
    }
    input.finish();
    if (total < index::states * 3 || !hits) throw std::runtime_error("Incomplete collider sample");
    std::printf("PASS native collider rays=%u hits=%u\n", total, hits);
}
} // namespace

int main(int argc, char** argv) {
    if (argc != 4) return 2;
    try {
        Input oracle(argv[1]), samples(argv[2]);
        contacts();
        cells(oracle);
        rays(samples);
        Input faces(argv[3]);
        support(faces);
        if (fallbacks) throw std::runtime_error("Vanilla state fell through to the mod registry");
        return 0;
    } catch (const std::exception& ex) {
        std::fprintf(stderr, "FAIL %s\n", ex.what());
        return 1;
    }
}
