#include "packet_light_cache.h"
#include "store.h"
#include "chunk_metadata.h"

#include <cstdlib>
#include <cstring>
#include <new>
#include <utility>

namespace mc::lighting {

bool LightStamp::read(const mc_chunk_store* store, int cx, int cz, bool allow_saved) {
    revisions(store, cx, cz, chunks);
    if (!chunks[4]) return false;
    const int rx = (cx - 1) >> 5, rz = (cz - 1) >> 5;
    unsigned checked = 0;
    for (int i = 0; i < 9; ++i) {
        if (chunks[i] && !(i == 4 && allow_saved && mc::metadata::has_saved_record(store, cx, cz)))
            continue;
        const int ax = (cx + i % 3 - 1) >> 5;
        const int az = (cz + i / 3 - 1) >> 5;
        const unsigned slot = static_cast<unsigned>((az - rz) * 2 + ax - rx);
        if (checked & (1U << slot)) continue;
        if (!mc::anvil::region_file_version_at(mc_store_source_dir(store), ax, az, files[slot]))
            return false;
        checked |= 1U << slot;
    }
    return true;
}

PacketLightCache::PacketLightCache() {
    const char* lite = std::getenv("ASTRIUM_LITE");
    auto mib = lite && std::strcmp(lite, "1") == 0 ? 2UL : 8UL;
    if (const char* value = std::getenv("MCCHAJIAN_PACKET_LIGHT_CACHE_MIB")) {
        char* end = nullptr;
        const auto requested = std::strtoul(value, &end, 10);
        if (end != value && *end == '\0' && requested <= 64) mib = requested;
    }
    shard_limit_ = (mib << 20) / shards_.size();
}

void PacketLightCache::clear() noexcept {
    // Called only during quiescent store clear / reload.
    for (auto& shard : shards_) {
        shard.entries.clear();
        shard.used = 0;
    }
}

int PacketLightCache::sample(const mc_chunk_store* store, int x, int y, int z, bool allow_saved) {
    if (!shard_limit_) return -1;
    const int cx=x>>4, cz=z>>4;
    const auto key=static_cast<std::uint32_t>(cx)*0x9e3779b1U ^
                   static_cast<std::uint32_t>(cz)*0x85ebca77U;
    auto& shard=shards_[key>>27];
    std::unique_lock lock(shard.mutex,std::try_to_lock);
    if (!lock) return -2;
    for (const auto& entry:shard.entries) {
        if (entry.cx!=cx || entry.cz!=cz || entry.allow_saved!=allow_saved) continue;
        LightStamp stamp;
        if (!stamp.read(store,cx,cz,allow_saved) || entry.stamp!=stamp) return -1;
        return entry.light.sample(x,y,z);
    }
    return -1;
}

bool PacketLightCache::prepare(mc_light_chunk* light, mc_chunk_store* store, int cx, int cz,
                               bool allow_saved, Build build) {
    if (!shard_limit_) {
        build(light, store, cx, cz, allow_saved);
        return false;
    }
    const auto key = static_cast<std::uint32_t>(cx) * 0x9e3779b1U ^
                     static_cast<std::uint32_t>(cz) * 0x85ebca77U;
    auto& shard = shards_[key >> 27];
    std::lock_guard<std::mutex> lock(shard.mutex);
    auto& list = shard.entries;
    LightStamp stamp;
    if (!stamp.read(store, cx, cz, allow_saved)) {
        build(light, store, cx, cz, allow_saved);
        return false;
    }
    for (auto it = list.begin(); it != list.end(); ++it) {
        if (it->cx != cx || it->cz != cz) continue;
        if (it->stamp == stamp && it->allow_saved == allow_saved) {
            it->light.restore(*light, cx, cz);
            list.splice(list.begin(), list, it);
            return true;
        }
        shard.used -= it->bytes();
        list.erase(it);
        break;
    }
    build(light, store, cx, cz, allow_saved);
    LightStamp after;
    if (!PacketLight::reusable(*light) || !after.read(store, cx, cz, allow_saved) || stamp != after)
        return false;
    try {
        Entry next{cx, cz, allow_saved, stamp, PacketLight(*light)};
        const auto size = next.bytes();
        if (size > shard_limit_) return false;
        while (list.size() >= 32 || shard.used > shard_limit_ - size) {
            shard.used -= list.back().bytes();
            list.pop_back();
        }
        list.push_front(std::move(next));
        shard.used += size;
    } catch (const std::bad_alloc&) {
        // The computed chunk is still valid and ready to send.
    }
    return false;
}

}  // namespace mc::lighting
