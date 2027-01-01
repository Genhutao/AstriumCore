// MSVC C++20 or equivalent. Uses only the production flight algorithm.
#include "../../native/src/world/ender_eye.h"

#include <array>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <limits>
#include <random>

namespace {
using namespace mc::ender_eye;
unsigned checks = 0;
void check(bool ok, const char* expr, int line) {
    ++checks;
    if (!ok) {
        std::fprintf(stderr,"FAIL %d %s\n",line,expr);
        std::exit(1);
    }
}
#define CHECK(expr) check(static_cast<bool>(expr),#expr,__LINE__)

bool same(const Flight& a, const Flight& b) {
    return a.x==b.x && a.y==b.y && a.z==b.z && a.vx==b.vx && a.vy==b.vy && a.vz==b.vz &&
           a.tx==b.tx && a.ty==b.ty && a.tz==b.tz && a.yaw==b.yaw && a.pitch==b.pitch &&
           a.life==b.life && a.survives==b.survives;
}

struct Throw {
    double x,y,z;
    int tx,ty,tz;
};
constexpr Throw throws[] = {
    {0,64.9,0,300,8,400},           // far diagonal, ignore the destination altitude
    {-12.375,68.25,9.625,-5,14,12}, // negative fractional origin, lower target
    {16,0,22,28,0,22},              // exactly twelve, same Y
    {20.2,67.32,24.9,20,63,25}      // inside the damping radius
};
struct Sample {
    int probe,tick;
    double x,y,z,vx,vy,vz;
};
// Reference samples taken from the vanilla 1.21.11 server JAR. After the
// signalTo target selection, invoke ddx.a(ftm,ftm,ftm) (EyeOfEnder's static
// updateDeltaMovement) on old velocity, advanced position and target.
constexpr Sample reference[] = {
    {0,1, 0, 64.9, 0,
           0.018, 0.015, 0.024000000000000004},
    {0,2, 0.018, 64.915, 0.024000000000000004,
           0.03591, 0.029775, 0.04788000000000001},
    {0,16, 2.031326350284437, 66.57992732293619, 2.708435133712583,
           0.2535273300184945, 0.21480109015595708, 0.3380364400246594},
    {0,32, 6.991119492263669, 71.2640071122863, 9.32149265635156,
           0.2217276263478459, 0.25318011006702507, 0.29563683513046185},
    {0,40, 7.2317115898173565, 72.56261588247972, 9.64228211975622,
           -0.03681834392909732, 0.09787505078601627, -0.04909112523849807},
    {0,64, 7.200155105220942, 72.99907092108434, 9.600206806961252,
           -0.00016857437577499064, 0.005346582601838774, -0.00022476583435957528},
    {0,80, 7.199994623123635, 72.99978371221691, 9.59999283083153,
           0.000004648393194828334, -0.024804529118262288, 0.000006197857580307045},
    {0,81, 7.1999992715168295, 72.97497918309865, 9.59999902868911,
           0.000003710874735252347, -0.034545968945190686, 0.000004947832971287746},
    {1,1, -12.375, 68.25, 9.625,
           0.0184375, -0.015, 0.0059375},
    {1,2, -12.3565625, 68.235, 9.6309375,
           0.0367828125, -0.029775, 0.011845312499999998},
    {1,16, -10.294301134257259, 66.57007267706382, 10.295055566934105,
           0.2596894526231106, -0.21480109015595708, 0.08362880677693386},
    {1,32, -5.341376812010515, 62.01098907375297, 11.890065094437292,
           0.18230609417445628, -0.20977092005362002, 0.05870874219177409},
    {1,40, -4.995355439746885, 60.886699868891085, 12.001495705844224,
           -0.030275495741582274, -0.09142160862290205, -0.009749735916785737},
    {1,64, -4.999990215438043, 59.09142163195352, 12.00000315096063,
           -0.00013859615041683833, -0.07082262239213878, -0.000044632658607959404},
    {1,80, -5.000000910691653, 57.959032930975184, 11.999999706726413,
           0.000003823002635276075, -0.07075621778472944, 0.0000012311364572249065},
    {1,81, -4.999997087689017, 57.88827671319046, 12.00000093786287,
           -0.0000030565807250585575, -0.0707558996143668, -9.843226181612977e-7},
    {2,1, 16, 0, 22,
           0.03, -0.015, 0},
    {2,2, 16.03, -0.015, 22,
           0.059849999999999993, -0.029775, 0},
    {2,16, 19.385543917140723, 0.07756433585770833, 22,
           0.42254555003082434, -0.06116346503786563, 0},
    {2,32, 27.651865820439447, 0.07649839206172476, 22,
           0.3695460439130771, 0.08365650931646187, 0},
    {2,40, 28.052852649695385, 0.1305343742939702, 22,
           -0.061363906548256825, -0.04779911891677414, 0},
    {2,64, 28.000258508701567, -0.011875602889684082, 22,
           -0.00028095729295265614, 0.04239179624616056, 0},
    {2,80, 27.999991038539402, 0.07931548237061106, 22,
           0.00000774732198114724, 0.023059286170977987, 0},
    {2,81, 27.999998785861383, 0.10237476854158906, 22,
           0.0000061847912181898995, 0.003170717502730654, 0},
    {3,1, 20.2, 67.32, 24.9,
           -0.00039999999999999866, -0.015, 0.00020000000000000288},
    {3,2, 20.1996, 67.30499999999999, 24.900199999999998,
           -0.0007183999999999995, -0.02682, 0.00035920000000000613},
    {3,16, 20.17857591561944, 66.5142968857402, 24.91071204219028,
           -0.0017781513276803826, -0.06919093977692276, 0.0008890756638401913},
    {3,32, 20.15154223283628, 65.38943469499948, 24.924228883581865,
           -0.0015628207209974238, -0.07072015533989116, 0.000781410360498657},
    {3,40, 20.139474607274796, 64.82353574935307, 24.930262696362607,
           -0.0014399316009493708, -0.07074957886285017, 0.0007199658004746304},
    {3,64, 20.10871922015008, 63.12544669857908, 24.945640389924968,
           -0.00112270502677831, -0.07075470009876585, 0.0005613525133890817},
    {3,80, 20.092082322833758, 63.08790866056556, 24.953958838583127,
           -0.0009509034075893385, -0.03279663603989809, 0.0004754517037946142},
    {3,81, 20.09113141942617, 63.05511202452566, 24.954434290286923,
           -0.0009410837581086366, -0.0408437491994397, 0.00047054187905424497},
};

void compare() {
    int next = 0;
    for (int i=0; i<4; ++i) {
        const auto& row = throws[i];
        Flight eye;
        CHECK(launch(eye,row.x,row.y,row.z,row.tx,row.ty,row.tz,i));
        CHECK(eye.life==0 && !eye.vx && !eye.vy && !eye.vz);
        if (!i) {
            CHECK(std::abs(eye.tx-7.2)<1e-12 && eye.ty==row.y+8 && std::abs(eye.tz-9.6)<1e-12);
        } else {
            CHECK(eye.tx==row.tx && eye.ty==row.ty && eye.tz==row.tz);
        }
        for (int tick=1; tick<=81; ++tick) {
            CHECK(valid(eye));
            const auto result = step(eye);
            CHECK(result==(tick<81 ? Result::flying : i ? Result::drop : Result::shatter));
            CHECK(eye.life==tick && !eye.yaw && !eye.pitch);
            const auto& ex = reference[next];
            if (ex.probe==i && ex.tick==tick) {
                CHECK(std::abs(eye.x-ex.x)<1e-11 && std::abs(eye.y-ex.y)<1e-11 && std::abs(eye.z-ex.z)<1e-11);
                CHECK(std::abs(eye.vx-ex.vx)<1e-11 && std::abs(eye.vy-ex.vy)<1e-11 && std::abs(eye.vz-ex.vz)<1e-11);
                ++next;
            }
        }
        const auto expired = eye;
        CHECK(!valid(eye) && step(eye)==Result::invalid && same(expired,eye));
    }
    CHECK(next==static_cast<int>(std::size(reference)));
}

void limits() {
    Flight eye;
    CHECK(!valid(eye) && step(eye)==Result::invalid);
    CHECK(launch(eye,-.01,70,0,12,-60,0,4) && eye.ty==78 && eye.survives);
    CHECK(step(eye)==Result::flying);
    const auto saved = eye;
    const double nan = std::numeric_limits<double>::quiet_NaN();
    const double inf = std::numeric_limits<double>::infinity();
    for (int bad : {-1,5,2147483647}) CHECK(!launch(eye,0,0,0,1,0,1,bad) && same(eye,saved));
    CHECK(!launch(eye,nan,70,1,5,6,7,0) && same(eye,saved));
    CHECK(!launch(eye,1,-inf,0,5,6,7,0) && same(eye,saved));
    CHECK(!launch(eye,1,70,30000001,5,6,7,0) && same(eye,saved));
    CHECK(!launch(eye,1,70,0,-30000001,6,7,0) && same(eye,saved));
    CHECK(!launch(eye,1,70,0,1,2049,7,0) && same(eye,saved));
    CHECK(!launch(eye,1,2048,0,1200,0,15,0) && same(eye,saved));
    for (auto member : {&Flight::x,&Flight::y,&Flight::z,&Flight::vx,&Flight::vy,&Flight::vz,
                        &Flight::tx,&Flight::ty,&Flight::tz}) {
        eye = saved;
        eye.*member = nan;
        CHECK(!valid(eye) && step(eye)==Result::invalid && eye.life==1);
        eye.*member = -inf;
        CHECK(!valid(eye) && step(eye)==Result::invalid && eye.life==1);
    }
    eye = saved;
    eye.vx = 16.1;
    CHECK(!valid(eye));
    eye = saved;
    eye.tz = 18;
    CHECK(!valid(eye));
    eye = saved;
    eye.pitch = std::numeric_limits<float>::infinity();
    CHECK(!valid(eye));
    eye = saved;
    eye.life = 81;
    CHECK(!valid(eye));
    CHECK(launch(eye,30000000,64,0,29999999,64,0,1));
    eye.vx = 1;
    const auto before = eye;
    CHECK(step(eye)==Result::invalid && same(eye,before));

    // Vanilla divides by zero directly over the target. Our guard must keep
    // the eye finite, vertical and able to finish normally.
    int drops = 0;
    for (int roll=0; roll<5; ++roll) {
        CHECK(launch(eye,-3,65.5,9,-3,roll%2?80:30,9,roll));
        for (int tick=1;tick<=81;++tick) {
            const auto result=step(eye);
            CHECK(result==(tick<81 ? Result::flying : roll ? Result::drop : Result::shatter));
            CHECK(eye.x==-3 && eye.z==9 && !eye.vx && !eye.vz && std::isfinite(eye.y));
            if (tick==1) CHECK(eye.vy==(roll%2 ? .015 : -.015));
            drops += result==Result::drop;
        }
        CHECK(step(eye)==Result::invalid);
    }
    CHECK(drops==4);
}

void spread() {
    // Exercise the clipped vector in all quadrants, including positions
    // where the coordinate ULP exceeds the final horizontal displacement.
    std::mt19937 engine(774);
    for (int n=0; n<4096; ++n) {
        const auto coordinate = [&]() { return static_cast<int>(engine()%59980000)-29990000; };
        const int x=coordinate(), z=coordinate(), y=static_cast<int>(engine()%384)-64;
        const int range = n%2 ? 13 : 4096;
        const auto offset = [&]() { return static_cast<int>(engine()%(2*range+1))-range; };
        const int tx=x+offset(), tz=z+offset();
        Flight eye;
        CHECK(launch(eye,x+.5,y+.9,z+.5,tx,-28,tz,n%5));
        for (int i=1;i<=81;++i) {
            CHECK(step(eye)==(i<81 ? Result::flying : n%5 ? Result::drop : Result::shatter));
            CHECK(std::abs(eye.vx)<1 && std::abs(eye.vy)<1 && std::abs(eye.vz)<1);
        }
    }
}
} // namespace

int main() {
    compare();
    limits();
    spread();
    std::printf("PASS EyeOfEnder checks=%u vanilla_samples=%zu spread=4096\n",checks,std::size(reference));
}
