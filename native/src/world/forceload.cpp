#include "forceload.h"
#include "nbt.h"
#include "save_file.h"
#include "store.h"
#include "worldsave.h"

#include <cstdio>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <memory>
#include <string_view>

namespace mc::tickets {
namespace {
constexpr std::size_t kMaxFile = 8U * 1024U * 1024U;
constexpr std::size_t kMaxForced = 4096; // same as the resident store
constexpr int kEntityTicking = 31;
constexpr int kChunkLimit = 1875000;
using Bytes = std::vector<std::uint8_t>;
using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;

bool fail(std::string& error, const std::string& message) {
    error = message;
    return false;
}

bool valid(int x, int z) noexcept {
    return x >= -kChunkLimit && x < kChunkLimit && z >= -kChunkLimit && z < kChunkLimit;
}

std::string filename(const mc_chunk_store* store) {
    const char* source = mc_store_source_dir(store);
    if (!source || !*source) return {};
    auto dir = std::filesystem::path(source).lexically_normal();
    if (!dir.has_filename()) dir = dir.parent_path();
    return (dir.parent_path() / "data" / "chunks.dat").string();
}

bool read_source(const std::string& path, Bytes& bytes, std::string& error) {
    if (path.empty()) return fail(error, "no world directory for forced chunks");
    std::error_code ec;
    if (!std::filesystem::exists(path, ec)) {
        return !ec || fail(error, "cannot stat " + path);
    }
    std::ifstream file(path, std::ios::binary | std::ios::ate);
    const std::streamoff length = file.tellg();
    if (!file || length < 1 || length > static_cast<std::streamoff>(kMaxFile)) {
        return fail(error, "invalid size or cannot open " + path);
    }
    file.seekg(0);
    bytes.resize(static_cast<std::size_t>(length));
    if (!file.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(length))) {
        return fail(error, "cannot read " + path);
    }
    return true;
}

bool set(mc_nbt_tag* parent, mc_nbt_tag* child) {
    if (!child) return false;
    if (mc_nbt_set(parent, child)) return true;
    mc_nbt_free(child);
    return false;
}

bool append(mc_nbt_tag* list, mc_nbt_tag* entry) {
    if (!entry) return false;
    if (mc_nbt_append(list, entry)) return true;
    mc_nbt_free(entry);
    return false;
}

struct Document {
    Tag root{nullptr, &mc_nbt_free};
    mc_nbt_tag* data = nullptr;
    mc_nbt_tag* tickets = nullptr;
    mc_nbt_tag* legacy = nullptr;
};

// Accept only recognized containers. A broken, ambiguous or future file must
// never be silently replaced by an empty one after a successful world start.
bool open_document(const Bytes& source, Document& doc, std::string& error) {
    if (source.empty()) {
        doc.root.reset(mc_nbt_new_compound(""));
        if (!doc.root || !set(doc.root.get(), mc_nbt_new_int("DataVersion", MC_WS_DEFAULT_DATA_VERSION))
            || !set(doc.root.get(), mc_nbt_new_compound("data"))) return fail(error, "cannot create chunks.dat");
    } else {
        Bytes plain;
        const bool gzip = source[0] == 0x1f;
        if (gzip && !mc_nbt::gzip_decompress(source.data(), source.size(), plain, error)) return false;
        const Bytes& raw = gzip ? plain : source;
        if (raw.size() > kMaxFile) return fail(error, "oversize chunks.dat payload");
        doc.root.reset(mc_nbt_parse(raw.data(), raw.size()));
        if (!doc.root || mc_nbt_serialized_size(doc.root.get()) != raw.size()) return fail(error, "invalid chunks.dat");
        const auto* version = mc_nbt_find(doc.root.get(), "DataVersion");
        if (version && (mc_nbt_type(version) != MC_NBT_INT || mc_nbt_get_int(version, -1) < 0 ||
                        mc_nbt_get_int(version, -1) > MC_WS_DEFAULT_DATA_VERSION)) {
            return fail(error, "unsupported chunks.dat version");
        }
    }
    doc.data = mc_nbt_find(doc.root.get(), "data");
    if (mc_nbt_type(doc.data) != MC_NBT_COMPOUND) return fail(error, "missing chunks.dat data compound");
    doc.legacy = mc_nbt_find(doc.data, "Forced");
    doc.tickets = mc_nbt_find(doc.data, "tickets");
    if ((doc.legacy && doc.tickets) || (doc.legacy && mc_nbt_type(doc.legacy) != MC_NBT_LONG_ARRAY) ||
        (doc.tickets && mc_nbt_type(doc.tickets) != MC_NBT_LIST)) return fail(error, "invalid ticket fields");
    return true;
}

enum class Kind { other, forced, invalid };

Kind decode_ticket(mc_nbt_tag* entry, Chunk& pos) {
    if (mc_nbt_type(entry) != MC_NBT_COMPOUND) return Kind::invalid;
    const char* type = mc_nbt_get_string(mc_nbt_find(entry, "type"));
    if (!type) return Kind::invalid;
    const std::string_view id(type);
    if (id != "minecraft:forced" && id != "forced") return Kind::other;
    const auto* coordinates = mc_nbt_find(entry, "chunk_pos");
    if (mc_nbt_type(coordinates) != MC_NBT_INT_ARRAY || mc_nbt_array_len(coordinates) != 2 ||
        mc_nbt_get_int(mc_nbt_find(entry, "level"), -1) != kEntityTicking) return Kind::invalid;
    pos = {static_cast<int>(mc_nbt_array_at(coordinates, 0, 0)),
           static_cast<int>(mc_nbt_array_at(coordinates, 1, 0))};
    return valid(pos.first, pos.second) ? Kind::forced : Kind::invalid;
}

bool collect(const Document& doc, std::set<Chunk>& output, std::string& error) {
    if (doc.legacy) {
        const auto n = mc_nbt_array_len(doc.legacy);
        if (n > kMaxForced) return fail(error, "too many legacy forced chunks");
        for (std::size_t i = 0; i < n; ++i) {
            const auto key = static_cast<std::uint64_t>(mc_nbt_array_at(doc.legacy, i, 0));
            const int x = static_cast<std::int32_t>(key);
            const int z = static_cast<std::int32_t>(key >> 32);
            if (!valid(x, z)) return fail(error, "invalid legacy forced chunk position");
            output.emplace(x, z);
        }
    }
    for (std::size_t i = 0; i < mc_nbt_count(doc.tickets); ++i) {
        Chunk pos;
        const auto kind = decode_ticket(mc_nbt_at(doc.tickets, i), pos);
        if (kind == Kind::invalid) return fail(error, "invalid ticket in chunks.dat");
        if (kind == Kind::forced) output.insert(pos);
        if (output.size() > kMaxForced) return fail(error, "too many forced chunks");
    }
    return true;
}

bool merge(Document& doc, const std::set<Chunk>& forced) {
    if (doc.legacy) {
        std::vector<std::int64_t> packed;
        packed.reserve(forced.size());
        for (auto [x,z] : forced) {
            const auto bits = (static_cast<std::uint64_t>(static_cast<std::uint32_t>(z)) << 32)
                            | static_cast<std::uint32_t>(x);
            packed.push_back(static_cast<std::int64_t>(bits));
        }
        return set(doc.data, mc_nbt_new_long_array("Forced", packed.data(), packed.size()));
    }
    Tag entries(mc_nbt_new_list("tickets", MC_NBT_COMPOUND), &mc_nbt_free);
    if (!entries) return false;
    auto remaining = forced;
    for (std::size_t i = 0; i < mc_nbt_count(doc.tickets); ++i) {
        auto* old = mc_nbt_at(doc.tickets, i);
        Chunk pos;
        const auto kind = decode_ticket(old, pos);
        if (kind == Kind::invalid) return false;
        if (kind == Kind::forced && !remaining.erase(pos)) continue;
        if (!append(entries.get(), mc_nbt::clone(old))) return false;
    }
    for (const auto& [x,z] : remaining) {
        Tag ticket(mc_nbt_new_compound(nullptr), &mc_nbt_free);
        const std::int32_t coordinates[]{x,z};
        if (!ticket || !set(ticket.get(), mc_nbt_new_int_array("chunk_pos", coordinates, 2)) ||
            !set(ticket.get(), mc_nbt_new_string("type", "minecraft:forced")) ||
            !set(ticket.get(), mc_nbt_new_int("level", kEntityTicking)) ||
            !append(entries.get(), ticket.release())) return false;
    }
    return set(doc.data, entries.release());
}

bool load_chunk(mc_chunk_store* store, int cx, int cz, std::string& error) {
    if (mc_store_has_chunk(store, cx, cz)) return true;
    char message[192]{};
    mc_store_load_chunk(store, cx, cz, message, sizeof(message));
    if (mc_store_has_chunk(store, cx, cz)) return true;
    return fail(error, "cannot load chunk (" + std::to_string(cx) + ", " + std::to_string(cz) + ") " + message);
}
} // namespace

bool restore(mc_chunk_store* store, std::string& error) {
    if (!store) return fail(error, "missing chunk store");
    auto& s = state(store);
    std::lock_guard guard(s.mutex);
    if (s.initialized) return s.available || fail(error, "forced chunk storage is unavailable");
    s.initialized = true;
    s.available = false;
    Document doc;
    std::set<Chunk> pending;
    if (!read_source(filename(store), s.source, error) || !open_document(s.source, doc, error) ||
        !collect(doc, pending, error)) return false;
    for (const auto& [x,z] : pending) {
        if (!load_chunk(store, x, z, error)) return false;
    }
    s.forced.swap(pending);
    s.available = true;
    return true;
}

bool flush(mc_chunk_store* store, std::string& error) {
    if (!store) return fail(error, "missing chunk store");
    auto& s = state(store);
    std::lock_guard guard(s.mutex);
    if (!s.dirty) return true;
    const auto path = filename(store);
    Bytes current;
    if (!read_source(path, current, error)) return false;
    if (s.source != current) return fail(error, "chunks.dat changed outside this server");
    Document doc;
    if (!open_document(current, doc, error)) return false;
    if (!merge(doc, s.forced)) return fail(error, "cannot merge forced chunk tickets");
    Bytes raw, compressed;
    if (!mc_nbt::serialize_to(doc.root.get(), raw) || raw.size() > kMaxFile) {
        return fail(error, "invalid or oversize ticket data");
    }
    if (!mc_nbt::gzip_compress(raw, compressed, error)) return false;
    if (compressed.size() > kMaxFile) return fail(error, "oversize ticket file");
    if (!mc::worldsave::write_data_file(path, compressed, error)) return false;
    s.source.swap(compressed);
    s.dirty = false;
    return true;
}

bool update(mc_chunk_store* store, int cx, int cz, bool force, std::string& error) {
    if (!valid(cx, cz)) return fail(error, "position outside the world");
    if (!restore(store, error)) return false;
    auto& s = state(store);
    std::lock_guard guard(s.mutex);
    const Chunk pos{cx, cz};
    if (force) {
        if (s.forced.contains(pos)) return true;
        if (s.forced.size() >= kMaxForced) return fail(error, "forced chunk limit reached");
        if (!load_chunk(store, cx, cz, error)) return false;
        s.forced.insert(pos);
    } else if (!s.forced.erase(pos)) {
        return true;
    }
    s.dirty = true;
    return true;
}

bool contains(mc_chunk_store* store, int cx, int cz) {
    if (!store) return false;
    auto& s = state(store);
    std::lock_guard guard(s.mutex);
    return s.forced.contains({cx, cz});
}

bool snapshot(mc_chunk_store* store, std::vector<Chunk>& chunks) {
    if (!store) return false;
    auto& s = state(store);
    std::lock_guard guard(s.mutex);
    if (!s.available) return false;
    chunks.assign(s.forced.begin(), s.forced.end());
    return true;
}
} // namespace mc::tickets

// Retain the original primary/TLS C entry points for existing integrations.
extern "C" {
int mc_forceload_add(mc_chunk_store* store, int cx, int cz, char* error, std::size_t size) {
    std::string message;
    if (mc::tickets::update(store, cx, cz, true, message)) return 1;
    if (error && size) std::snprintf(error, size, "%s", message.c_str());
    return 0;
}

int mc_forceload_remove(int cx, int cz) {
    auto* store = mc_store_current();
    if (!store) return 0;
    auto& s = mc::tickets::state(store);
    std::lock_guard guard(s.mutex);
    if (!s.forced.erase({cx, cz})) return 0;
    s.dirty = true;
    return 1;
}

std::uint32_t mc_forceload_count(void) {
    auto* store = mc_store_current();
    if (!store) return 0;
    auto& s = mc::tickets::state(store);
    std::lock_guard guard(s.mutex);
    return static_cast<std::uint32_t>(s.forced.size());
}

int mc_forceload_at(std::uint32_t index, int* cx, int* cz) {
    auto* store = mc_store_current();
    if (!store) return 0;
    auto& s = mc::tickets::state(store);
    std::lock_guard guard(s.mutex);
    if (index >= s.forced.size()) return 0;
    const auto it = std::next(s.forced.begin(), index);
    if (cx) *cx = it->first;
    if (cz) *cz = it->second;
    return 1;
}

void mc_forceload_reset(void) {
    auto* store = mc_store_current();
    if (!store) return;
    auto& s = mc::tickets::state(store);
    std::lock_guard guard(s.mutex);
    if (!s.forced.empty()) {
        s.forced.clear();
        s.dirty = true;
    }
}
} // extern "C"
