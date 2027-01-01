// Round-trip the actual header and miniz implementation in an isolated world.
// Run ender_eye_storage_self_test.ps1 from an MSVC developer shell.
#include "../../native/src/world/ender_eye_storage.h"

#include <array>
#include <bit>
#include <cstdio>
#include <cstdlib>
#include <iterator>
#include <limits>
#include <system_error>

namespace {
using namespace mc::ender_eye;
namespace fs = std::filesystem;
using Bytes = std::vector<std::uint8_t>;
using Rows = std::vector<Flight>;
unsigned checks = 0;
void check(bool ok,const char* expr,int line) {
    ++checks;
    if (!ok) {
        std::fprintf(stderr,"FAIL %d %s\n",line,expr);
        std::exit(1);
    }
}
#define CHECK(expr) check(static_cast<bool>(expr),#expr,__LINE__)

Flight sample(int age, bool survives) {
    Flight f;
    CHECK(launch(f,-12.375,68.25,9.625,21,-34,-14,survives?4:0));
    f.yaw=-78.5f;
    f.pitch=36.25f;
    for (int i=0;i<age;++i) {
        const auto result = step(f);
        CHECK(result==(i<80 ? Result::flying : survives ? Result::drop : Result::shatter));
    }
    return f;
}

bool equal(const Flight& a, const Flight& b) {
    return a.x==b.x && a.y==b.y && a.z==b.z && a.vx==b.vx && a.vy==b.vy && a.vz==b.vz &&
           a.tx==b.tx && a.ty==b.ty && a.tz==b.tz && a.pitch==b.pitch && a.yaw==b.yaw &&
           a.life==b.life && a.survives==b.survives;
}

Bytes read_file(const fs::path& path) {
    std::ifstream stream(path,std::ios::binary);
    CHECK(stream.good());
    return Bytes(std::istreambuf_iterator<char>(stream),std::istreambuf_iterator<char>());
}

void write_file(const fs::path& path,const Bytes& data) {
    std::ofstream stream(path,std::ios::binary|std::ios::trunc);
    CHECK(stream.write(reinterpret_cast<const char*>(data.data()),static_cast<std::streamsize>(data.size())));
    stream.close();
    CHECK(stream.good());
}

template<class T>
void put(Bytes& data, std::size_t offset, T value) {
    CHECK(offset+sizeof(value)<=data.size());
    std::memcpy(data.data()+offset,&value,sizeof(value));
}

// Independent byte-at-a-time IEEE CRC32. Recompute after targeted field
// mutations so validation is tested even on a correctly checksummed file.
std::uint32_t checksum(const Bytes& bytes) {
    std::uint32_t crc=0xffffffffu;
    for (std::size_t i=0;i<bytes.size()-4;++i) {
        crc^=bytes[i];
        for (int bit=0;bit<8;++bit) crc=(crc>>1)^((crc&1)?0xedb88320u:0u);
    }
    return ~crc;
}

void roundtrip(const fs::path& world) {
    const auto root=world.string();
    const auto path=world/"ender-eyes.dat";
    Rows restored{sample(26,true)};
    CHECK(!load(nullptr,restored) && !load("",restored));
    CHECK(restored.size()==1 && restored.front().life==26);
    CHECK(!save(nullptr,restored) && !save("",restored));
    CHECK(load(root.c_str(),restored) && restored.empty());
    CHECK(!fs::exists(path));
    Rows rows;
    for (int age=0;age<=81;++age) {
        rows.push_back(sample(age,true));
        rows.push_back(sample(age,false));
    }
    CHECK(save(root.c_str(),rows));
    CHECK(fs::exists(path) && !fs::exists(world/"ender-eyes.dat.tmp"));
    const auto bytes=read_file(path);
    CHECK(bytes.size()==16+82*rows.size() && !std::memcmp(bytes.data(),"MCEYES1\n",8));
    std::uint32_t count{},trailer{};
    std::memcpy(&count,bytes.data()+8,4);
    std::memcpy(&trailer,bytes.data()+bytes.size()-4,4);
    CHECK(count==rows.size() && trailer==checksum(bytes));
    CHECK(load(root.c_str(),restored));
    CHECK(restored.size()==rows.size()-1);
    CHECK(restored.back().life==81 && restored.back().survives);
    CHECK(step(restored.back())==Result::invalid);
    for (std::size_t i=0;i<restored.size();++i) {
        CHECK(equal(restored[i],rows[i]));
        auto resumed=restored[i],original=rows[i];
        while (original.life<81) {
            CHECK(step(resumed)==step(original));
            CHECK(equal(resumed,original));
        }
    }
    // Save an outstanding return again while the item pool remains full.
    CHECK(save(root.c_str(),{restored.back()}));
    CHECK(load(root.c_str(),restored) && restored.size()==1 && equal(restored[0],rows[162]));
    CHECK(save(root.c_str(),{}));
    CHECK(load(root.c_str(),restored) && restored.empty() && fs::file_size(path)==16);
    CHECK(save(root.c_str(),{rows.back()}));
    CHECK(load(root.c_str(),restored) && restored.empty());
    rows.clear();
    for (int i=0;i<256;++i) rows.push_back(sample(i%82,true));
    CHECK(save(root.c_str(),rows) && fs::file_size(path)==21008);
    CHECK(load(root.c_str(),restored) && restored.size()==256);
    for (std::size_t i=0;i<restored.size();++i) CHECK(equal(restored[i],rows[i]));
    const auto full=read_file(path);
    rows.push_back(rows.front());
    CHECK(!save(root.c_str(),rows) && read_file(path)==full);
    write_file(path,Bytes(21009,0));
    CHECK(!load(root.c_str(),restored) && restored.size()==256);
}

void failures(const fs::path& world) {
    const auto root=world.string();
    const auto path=world/"ender-eyes.dat", temp=world/"ender-eyes.dat.tmp";
    Rows original{sample(1,false),sample(80,true)};
    CHECK(save(root.c_str(),original));
    const auto validFile=read_file(path);
    auto invalid=original;
    const auto reject_save=[&] {
        CHECK(!save(root.c_str(),invalid));
        CHECK(read_file(path)==validFile);
        invalid=original;
    };
    invalid.back().life=-1; reject_save();
    invalid.back().life=82; reject_save();
    invalid.back().y=2049; reject_save();
    invalid.back().vy=17; reject_save();
    invalid.back().tx+=100; reject_save();
    invalid.back().tz=std::numeric_limits<double>::quiet_NaN(); reject_save();
    invalid.back().pitch=std::numeric_limits<float>::infinity(); reject_save();
    CHECK(!fs::exists(temp));
    CHECK(fs::create_directory(temp));
    CHECK(!save(root.c_str(),{}));
    CHECK(read_file(path)==validFile && fs::remove(temp));
    std::error_code ec;
    fs::create_hard_link(path,temp,ec);
    if (!ec) {
        CHECK(!save(root.c_str(),{}));
        CHECK(read_file(path)==validFile && fs::remove(temp));
    }
    // Only a committed generation may be loaded. A plain, stale temporary
    // file from an interrupted write must not block the next valid save.
    write_file(temp,Bytes{1,2,3});
    Rows restored;
    CHECK(load(root.c_str(),restored) && restored.size()==2);
    CHECK(save(root.c_str(),original) && !fs::exists(temp));
    const auto before=sample(40,true);
    restored={before};
    const auto reject_load=[&](Bytes data, bool repair_crc=true) {
        if (repair_crc) put(data,data.size()-4,checksum(data));
        write_file(path,data);
        CHECK(!load(root.c_str(),restored));
        CHECK(restored.size()==1 && equal(restored[0],before));
        CHECK(read_file(path)==data);
    };
    for (std::size_t n=0;n<validFile.size();++n) {
        auto data=validFile;
        data.resize(n);
        reject_load(data,false);
    }
    auto data=validFile;
    data.push_back(0);
    reject_load(data);
    for (std::size_t i=0;i<validFile.size();++i) {
        data=validFile;
        data[i]^=1;
        reject_load(data,false);
    }
    data=validFile;
    data[6]='2';
    reject_load(data);
    for (std::uint32_t count:{0u,1u,3u,257u,0xffffffffu}) {
        data=validFile;
        put(data,8,count);
        reject_load(data);
    }
    constexpr std::size_t second=12+82;
    for (int i=0;i<9;++i) {
        data=validFile;
        put(data,second+8*i,std::numeric_limits<double>::quiet_NaN());
        reject_load(data);
    }
    for (int i=0;i<2;++i) {
        data=validFile;
        put(data,second+72+4*i,std::numeric_limits<float>::infinity());
        reject_load(data);
    }
    data=validFile;
    put(data,second,30000001.);
    reject_load(data);
    data=validFile;
    put(data,second+24,-17.);
    reject_load(data);
    data=validFile;
    put(data,second+48,-123456.);
    reject_load(data);
    data=validFile;
    data[second+80]=82;
    reject_load(data);
    data=validFile;
    data[second+81]=2;
    reject_load(data);
}

} // namespace
int main(int argc,char** argv) {
    CHECK(argc==2);
    const fs::path root(argv[1]);
    CHECK(fs::create_directories(root));
    roundtrip(root/"roundtrip");
    failures(root/"failures");
    std::printf("PASS ender-eyes.dat checks=%u record_bytes=82 max=256\n",checks);
}
