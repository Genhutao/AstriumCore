#pragma once

#include <bit>
#include <cstdint>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <vector>
#include "ender_eye.h"
#include "miniz.h"

namespace mc::ender_eye {

inline constexpr std::size_t kStorageCapacity = 256;

namespace storage {
// MCEYES1: 8-byte signature, u32 count, fixed-size rows, CRC32 of everything
// before the checksum. No process-specific wire IDs, slots or struct padding.
static_assert(std::endian::native == std::endian::little);
static_assert(sizeof(float)==4 && sizeof(double)==8 && kLifetime<=255);
inline constexpr std::uint8_t magic[] = {'M','C','E','Y','E','S','1','\n'};
inline constexpr std::size_t header = sizeof(magic)+sizeof(std::uint32_t);
inline constexpr std::size_t overhead = header+sizeof(std::uint32_t);
inline constexpr std::size_t row_bytes = 9*sizeof(double)+2*sizeof(float)+2;
inline constexpr char filename[] = "ender-eyes.dat";
using Bytes = std::vector<std::uint8_t>;

inline std::uint32_t crc(const Bytes& bytes) noexcept {
    return static_cast<std::uint32_t>(mz_crc32(MZ_CRC32_INIT,bytes.data(),bytes.size()-4));
}

// The total buffer length is checked against the count before reading rows.
// Each record is independent of compiler layout, including the bool field.
template<class T>
inline T read(const std::uint8_t*& p) noexcept {
    T value;
    std::memcpy(&value,p,sizeof(T));
    p += sizeof(T);
    return value;
}

template<class T>
inline void write(std::uint8_t*& p, const T& value) noexcept {
    std::memcpy(p,&value,sizeof(T));
    p += sizeof(T);
}

inline bool persistable(const Flight& f) noexcept {
    return f.life>=0 && f.life<=kLifetime && detail::bounded(f);
}

inline bool decode(const Bytes& bytes, std::vector<Flight>& rows) {
    if (bytes.size()<overhead || std::memcmp(bytes.data(),magic,sizeof(magic))) return false;
    const auto* p = bytes.data()+sizeof(magic);
    const auto count = read<std::uint32_t>(p);
    if (count>kStorageCapacity || bytes.size()!=overhead+count*row_bytes) return false;
    const auto* checksum = bytes.data()+bytes.size()-4;
    if (read<std::uint32_t>(checksum)!=crc(bytes)) return false;
    std::vector<Flight> staged;
    staged.reserve(count);
    for (std::uint32_t i=0;i<count;++i) {
        Flight f;
        for (auto* field : {&f.x,&f.y,&f.z,&f.vx,&f.vy,&f.vz,&f.tx,&f.ty,&f.tz})
            *field = read<double>(p);
        f.yaw = read<float>(p);
        f.pitch = read<float>(p);
        f.life = read<std::uint8_t>(p);
        const auto survives = read<std::uint8_t>(p);
        if (survives>1 || !persistable(f)) return false;
        f.survives = survives!=0;
        // A completed shatter has no pending item. Never replay its effects.
        if (f.life<kLifetime || f.survives) staged.push_back(f);
    }
    rows.swap(staged);
    return true;
}
} // namespace storage

// Single writer: the host tick saves a complete generation. Missing files
// are a fresh world. A bad generation leaves the caller's rows untouched.
inline bool load(const char* root, std::vector<Flight>& rows) noexcept {
    if (!root || !*root) return false;
    try {
        const auto path = std::filesystem::path(root)/storage::filename;
        if (!std::filesystem::exists(path)) {
            rows.clear();
            return true;
        }
        if (!std::filesystem::is_regular_file(path)) return false;
        const auto size = std::filesystem::file_size(path);
        if (size<storage::overhead || size>storage::overhead+kStorageCapacity*storage::row_bytes)
            return false;
        storage::Bytes bytes(static_cast<std::size_t>(size));
        std::ifstream input(path,std::ios::binary);
        if (!input.read(reinterpret_cast<char*>(bytes.data()),static_cast<std::streamsize>(size)) ||
            input.peek()!=std::char_traits<char>::eof()) return false;
        return storage::decode(bytes,rows);
    } catch (...) {
        return false;
    }
}

inline bool save(const char* root, const std::vector<Flight>& rows) noexcept {
    if (!root || !*root || rows.size()>kStorageCapacity) return false;
    try {
        storage::Bytes bytes(storage::overhead+rows.size()*storage::row_bytes);
        std::memcpy(bytes.data(),storage::magic,sizeof(storage::magic));
        auto* p = bytes.data()+sizeof(storage::magic);
        storage::write(p,static_cast<std::uint32_t>(rows.size()));
        for (const auto& f : rows) {
            if (!storage::persistable(f)) return false;
            for (const double value : {f.x,f.y,f.z,f.vx,f.vy,f.vz,f.tx,f.ty,f.tz})
                storage::write(p,value);
            storage::write(p,f.yaw);
            storage::write(p,f.pitch);
            storage::write(p,static_cast<std::uint8_t>(f.life));
            storage::write(p,static_cast<std::uint8_t>(f.survives));
        }
        storage::write(p,storage::crc(bytes));
        const auto path = std::filesystem::path(root)/storage::filename;
        std::filesystem::create_directories(path.parent_path());
        auto tmp = path;
        tmp += ".tmp";
        // A stale alias must never truncate the last good generation.
        if (std::filesystem::is_symlink(tmp) || (std::filesystem::exists(tmp) &&
            (!std::filesystem::is_regular_file(tmp) || std::filesystem::hard_link_count(tmp)!=1))) return false;
        std::ofstream output(tmp,std::ios::binary|std::ios::trunc);
        if (!output.write(reinterpret_cast<const char*>(bytes.data()),
                          static_cast<std::streamsize>(bytes.size()))) return false;
        output.close();
        if (!output) return false;
        std::filesystem::rename(tmp,path);
        return true;
    } catch (...) {
        return false;
    }
}

} // namespace mc::ender_eye
