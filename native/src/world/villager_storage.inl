// Included in mob_storage.cpp after the MCMOB14 base record decoder.
// MCMOB15 adds an extension only for villager rows and one table of visited
// houses. A failed parse publishes neither the villagers nor their ledger.
bool read_villager(Reader& reader, Record& record) {
    if (record.name != "villager") return record.net_type != villager::type;
    if (record.net_type != villager::type) return false;
    auto value = std::make_shared<villager::Profile>();
    auto& v = *value;
    auto point = [&](villager::Site& site) {
        return reader.next(site.x) && reader.next(site.y) && reader.next(site.z);
    };
    std::uint32_t length{};
    if (!reader.next(v.id) || !reader.next(v.kind) || !reader.next(v.job) || !reader.next(v.level) ||
        !reader.next(v.xp) || !reader.next(v.restocks) || !reader.next(v.work_day) ||
        !reader.next(v.restock_after) || !point(v.station) || !point(v.bed) ||
        !reader.next(length) || length > villager::max_book || length > reader.remaining || !v.valid()) return false;
    if (length) {
        v.book = std::make_shared<const villager::Bytes>(reader.current, reader.current + length);
        reader.current += length;
        reader.remaining -= length;
    }
    record.state.villager_data = std::move(value);
    return true;
}

void write_villager(Bytes& bytes, const villager::Profile& v) {
    append(bytes,v.id);
    append(bytes,v.kind);
    append(bytes,v.job);
    append(bytes,v.level);
    append(bytes,v.xp);
    append(bytes,v.restocks);
    append(bytes,v.work_day);
    append(bytes,v.restock_after);
    for (auto point : {v.station, v.bed}) {
        append(bytes,point.x);
        append(bytes,point.y);
        append(bytes,point.z);
    }
    append(bytes,static_cast<std::uint32_t>(v.book ? v.book->size() : 0));
    if (v.book) bytes.insert(bytes.end(),v.book->begin(),v.book->end());
}

bool read_houses(Reader& reader, villager::Settlements& settlements) {
    std::uint32_t count{};
    if (!reader.next(settlements.last_id) || !reader.next(count) || count > villager::max_sites ||
        count > reader.remaining / 9) return false;
    for (std::uint32_t i=0; i<count; ++i) {
        std::pair<int,int> chunk;
        std::uint8_t mask{};
        if (!reader.next(chunk.first) || !reader.next(chunk.second) || !reader.next(mask) ||
            !settlements.houses.emplace(chunk,mask).second) return false;
    }
    return true;
}

void write_houses(Bytes& bytes, const villager::Settlements& settlements) {
    append(bytes,settlements.last_id);
    append(bytes,static_cast<std::uint32_t>(settlements.houses.size()));
    for (const auto& [chunk,mask] : settlements.houses) {
        append(bytes,chunk.first);
        append(bytes,chunk.second);
        append(bytes,mask);
    }
}

bool valid_villagers(const std::vector<Record>& records, int dimension, const villager::Settlements& villages) {
    if (!villages.valid(dimension)) return false;
    std::set<std::uint64_t> seen;
    for (const auto& row : records) {
        const auto& profile = row.state.villager_data;
        if ((row.name == "villager") != !!profile || (row.net_type == villager::type) != !!profile) return false;
        if (profile && (!profile->valid() || profile->id > villages.last_id || !seen.insert(profile->id).second))
            return false;
    }
    return true;
}
