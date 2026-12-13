// ============================================================================
//  datapack / 包发现实现
//  见 pack.h 顶部说明。zip 包走 ziprd（独立最小 zip 读取），目录包走
//  std::filesystem 递归；两边最终都以 "data/<ns>/..." 相对路径回调。
// ============================================================================
#include "pack.h"

#include "json.h"
#include "ziprd.h"

#include <algorithm>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace {

namespace fs = std::filesystem;

void set_error(char* err, size_t err_cap, const char* fmt, ...) {
    if (!err || err_cap == 0) return;
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(err, err_cap, fmt, ap);
    va_end(ap);
}

void set_error_first(char* err, size_t err_cap, const char* fmt, ...) {
    if (!err || err_cap == 0 || err[0] != '\0') return;
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(err, err_cap, fmt, ap);
    va_end(ap);
}

std::filesystem::path path_from_utf8(const char* text) {
    const char* src = text ? text : "";
    const size_t len = std::strlen(src);
    std::u8string utf8(len, u8'\0');
    if (len != 0) std::memcpy(utf8.data(), src, len);
    return std::filesystem::path(utf8);
}

std::string to_utf8(const std::filesystem::path& path) {
    const std::u8string utf8 = path.generic_u8string();
    return std::string(reinterpret_cast<const char*>(utf8.data()), utf8.size());
}

std::string to_lower_ascii(std::string text) {
    for (char& c : text) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return text;
}

void copy_truncated(char* dst, size_t dst_cap, const std::string& src) {
    if (!dst || dst_cap == 0) return;
    size_t n = src.size();
    if (n > dst_cap - 1u) n = dst_cap - 1u;
    if (n != 0) std::memcpy(dst, src.data(), n);
    dst[n] = '\0';
}

// 读整个文件到 malloc 缓冲（上限 MC_DP_ZIP_MAX_ENTRY_BYTES）。
bool read_file_alloc(const std::filesystem::path& path, unsigned char** out,
                     size_t* out_len, char* err, size_t err_cap) {
    *out     = nullptr;
    *out_len = 0;
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in) {
        set_error(err, err_cap, "cannot open: %s", to_utf8(path).c_str());
        return false;
    }
    const std::streamoff end = in.tellg();
    if (end < 0) {
        set_error(err, err_cap, "cannot size file: %s", to_utf8(path).c_str());
        return false;
    }
    const uint64_t raw = static_cast<uint64_t>(end);
    if (raw > static_cast<uint64_t>(MC_DP_ZIP_MAX_ENTRY_BYTES)) {
        set_error(err, err_cap, "file too large: %s", to_utf8(path).c_str());
        return false;
    }
    const size_t size = static_cast<size_t>(raw);
    unsigned char* buffer =
        static_cast<unsigned char*>(std::malloc(size != 0 ? size : 1u));
    if (!buffer) {
        set_error(err, err_cap, "out of memory reading: %s", to_utf8(path).c_str());
        return false;
    }
    if (size != 0) {
        in.seekg(0, std::ios::beg);
        in.read(reinterpret_cast<char*>(buffer), static_cast<std::streamsize>(size));
        if (!in) {
            std::free(buffer);
            set_error(err, err_cap, "short read: %s", to_utf8(path).c_str());
            return false;
        }
    }
    *out     = buffer;
    *out_len = size;
    return true;
}

// description 可能是字符串、{"text": ...} 或由两者组成的数组；拼成纯文本。
void append_json_text(const mc_json_doc* doc, int node, std::string& out, int depth) {
    if (depth > 8 || node < 0) return;
    switch (mc_json_kind(doc, node)) {
        case MC_JSON_KIND_STRING: {
            const char* text = mc_json_string(doc, node);
            if (text) out += text;
            break;
        }
        case MC_JSON_KIND_OBJECT: {
            const int text = mc_json_object_get(doc, node, "text");
            if (text >= 0) append_json_text(doc, text, out, depth + 1);
            break;
        }
        case MC_JSON_KIND_ARRAY: {
            const int count = mc_json_array_size(doc, node);
            for (int i = 0; i < count; ++i) {
                append_json_text(doc, mc_json_array_at(doc, node, i), out, depth + 1);
            }
            break;
        }
        default:
            break;
    }
}

// 从数字或 [major, minor] 数组里取第一个整数（新版 pack.mcmeta 用
// min_format/max_format 数组，老版用标量 pack_format）。
int first_integer(const mc_json_doc* doc, int node) {
    if (node < 0) return -1;
    const int kind = mc_json_kind(doc, node);
    if (kind == MC_JSON_KIND_NUMBER) {
        const double value = mc_json_number(doc, node);
        if (value >= 0.0 && value <= 65535.0) return static_cast<int>(value);
        return -1;
    }
    if (kind == MC_JSON_KIND_ARRAY) {
        const int count = mc_json_array_size(doc, node);
        if (count <= 0) return -1;
        return first_integer(doc, mc_json_array_at(doc, node, 0));
    }
    return -1;
}

bool parse_pack_meta(const unsigned char* data, size_t size, mc_datapack_pack* pack,
                     char* err, size_t err_cap) {
    mc_json_doc* doc = nullptr;
    const int rc = mc_json_parse(reinterpret_cast<const char*>(data), size, &doc);
    if (rc != MC_JSON_OK) {
        set_error(err, err_cap, "pack.mcmeta JSON error: %s", mc_json_error(doc));
        mc_json_free(doc);
        return false;
    }
    bool ok = false;
    const int root = mc_json_root(doc);
    if (mc_json_kind(doc, root) != MC_JSON_KIND_OBJECT) {
        set_error(err, err_cap, "pack.mcmeta root is not an object");
    } else {
        const int pack_obj = mc_json_object_get(doc, root, "pack");
        if (pack_obj < 0 || mc_json_kind(doc, pack_obj) != MC_JSON_KIND_OBJECT) {
            set_error(err, err_cap, "pack.mcmeta missing 'pack' object");
        } else {
            int format_value =
                first_integer(doc, mc_json_object_get(doc, pack_obj, "pack_format"));
            if (format_value < 0) { // 1.21.9+ 使用 min_format / max_format
                format_value =
                    first_integer(doc, mc_json_object_get(doc, pack_obj, "min_format"));
            }
            if (format_value >= 0) pack->pack_format = format_value;
            const int desc = mc_json_object_get(doc, pack_obj, "description");
            if (desc >= 0) {
                std::string text;
                append_json_text(doc, desc, text, 0);
                copy_truncated(pack->description, sizeof(pack->description), text);
            }
            ok = true;
        }
    }
    mc_json_free(doc);
    return ok;
}

struct PackCandidate {
    fs::path path;
    bool     is_zip = false;
};

bool candidate_less(const PackCandidate& a, const PackCandidate& b) {
    return to_utf8(a.path.filename()) < to_utf8(b.path.filename());
}

// 从 zip / 目录读取 pack.mcmeta 并解析；成功返回 true 并按需填 pack。
bool load_pack_candidate(const PackCandidate& candidate, mc_datapack_pack* pack,
                         char* err, size_t err_cap) {
    if (candidate.is_zip) {
        mc_dp_zip zip;
        std::memset(&zip, 0, sizeof(zip));
        const std::string path = to_utf8(candidate.path);
        if (mc_dp_zip_open_file(&zip, path.c_str()) != MC_DP_ZIP_OK) {
            set_error(err, err_cap, "%s", mc_dp_zip_error(&zip));
            return false;
        }
        unsigned char* bytes = nullptr;
        size_t size = 0;
        bool ok = false;
        if (mc_dp_zip_read_file(&zip, "pack.mcmeta", &bytes, &size) == MC_DP_ZIP_OK) {
            ok = parse_pack_meta(bytes, size, pack, err, err_cap);
        } else {
            set_error(err, err_cap, "zip has no readable pack.mcmeta: %s",
                      mc_dp_zip_error(&zip));
        }
        std::free(bytes);
        mc_dp_zip_close(&zip);
        return ok;
    }
    const fs::path meta = candidate.path / "pack.mcmeta";
    std::error_code ec;
    if (!fs::is_regular_file(meta, ec)) {
        set_error(err, err_cap, "directory has no pack.mcmeta");
        return false;
    }
    unsigned char* bytes = nullptr;
    size_t size = 0;
    if (!read_file_alloc(meta, &bytes, &size, err, err_cap)) return false;
    const bool ok = parse_pack_meta(bytes, size, pack, err, err_cap);
    std::free(bytes);
    return ok;
}

} // namespace

// ---------------------------------------------------------------------------
//  C ABI
// ---------------------------------------------------------------------------

int mc_datapack_find_packs(const char* world_dir, mc_datapack_packs* out) {
    if (!out) return -1;
    std::memset(out, 0, sizeof(*out));
    if (!world_dir) {
        set_error(out->error, sizeof(out->error), "null world_dir");
        return -1;
    }

    const fs::path world = path_from_utf8(world_dir);
    const fs::path datapacks = world / "datapacks";
    std::error_code ec;
    if (!fs::is_directory(datapacks, ec)) {
        return 0; // 没有 datapacks 目录：0 个包，不算错误
    }

    std::vector<PackCandidate> candidates;
    fs::directory_iterator it(datapacks, fs::directory_options::skip_permission_denied, ec);
    if (ec) {
        set_error(out->error, sizeof(out->error), "cannot list %s: %s",
                  to_utf8(datapacks).c_str(), ec.message().c_str());
        return -1;
    }
    const fs::directory_iterator end;
    for (; it != end; it.increment(ec)) {
        if (ec) break;
        const fs::directory_entry& entry = *it;
        std::error_code type_ec;
        if (entry.is_directory(type_ec)) {
            candidates.push_back(PackCandidate{entry.path(), false});
        } else if (entry.is_regular_file(type_ec) &&
                   to_lower_ascii(to_utf8(entry.path().extension())) == ".zip") {
            candidates.push_back(PackCandidate{entry.path(), true});
        }
    }
    std::sort(candidates.begin(), candidates.end(), candidate_less);

    for (const PackCandidate& candidate : candidates) {
        if (out->count >= MC_DP_MAX_PACKS) {
            set_error(out->error, sizeof(out->error),
                      "too many datapacks (max %d), rest ignored", MC_DP_MAX_PACKS);
            break;
        }
        mc_datapack_pack pack;
        std::memset(&pack, 0, sizeof(pack));
        pack.pack_format = -1;
        char reason_buf[256] = {};
        if (!load_pack_candidate(candidate, &pack, reason_buf, sizeof(reason_buf))) {
            continue; // 非有效 datapack（缺/坏 mcmeta），跳过
        }

        std::string name = to_utf8(candidate.path.filename());
        if (candidate.is_zip) {
            name = to_utf8(candidate.path.stem());
        }
        if (name.empty()) continue;

        std::error_code abs_ec;
        fs::path absolute = fs::absolute(candidate.path, abs_ec);
        if (abs_ec || absolute.empty()) absolute = candidate.path;
        const std::string path = to_utf8(absolute);
        if (path.size() >= MC_DP_PATH_MAX || name.size() >= MC_DP_NAME_MAX) {
            continue; // 路径过长无法安全保存
        }

        copy_truncated(pack.name, sizeof(pack.name), name);
        copy_truncated(pack.path, sizeof(pack.path), path);
        pack.is_zip = candidate.is_zip ? 1 : 0;
        out->packs[out->count] = pack;
        ++out->count;
    }
    return static_cast<int>(out->count);
}

int mc_datapack_visit_files(const mc_datapack_pack* pack, mc_datapack_file_fn fn,
                            void* user, char* err, size_t err_cap) {
    if (err && err_cap != 0) err[0] = '\0';
    if (!pack || !fn || pack->path[0] == '\0') {
        set_error(err, err_cap, "invalid pack or callback");
        return -1;
    }

    if (pack->is_zip) {
        mc_dp_zip zip;
        std::memset(&zip, 0, sizeof(zip));
        if (mc_dp_zip_open_file(&zip, pack->path) != MC_DP_ZIP_OK) {
            set_error(err, err_cap, "cannot open pack zip '%s': %s", pack->name,
                      mc_dp_zip_error(&zip));
            return -1;
        }
        for (uint32_t i = 0; i < zip.entry_count; ++i) {
            const mc_dp_zip_entry& entry = zip.entries[i];
            std::string relative(entry.name);
            for (char& c : relative) {
                if (c == '\\') c = '/';
            }
            while (relative.rfind("./", 0) == 0) relative.erase(0, 2);
            if (!relative.empty() && relative.back() == '/') continue; // 目录条目
            if (relative.empty()) continue;

            unsigned char* bytes = nullptr;
            size_t size = 0;
            if (mc_dp_zip_read_entry(&zip, &entry, &bytes, &size) != MC_DP_ZIP_OK) {
                set_error_first(err, err_cap, "cannot read zip entry '%s': %s",
                                relative.c_str(), mc_dp_zip_error(&zip));
                continue;
            }
            fn(user, relative.c_str(), bytes, size);
            std::free(bytes);
        }
        mc_dp_zip_close(&zip);
        return 0;
    }

    const fs::path root = path_from_utf8(pack->path);
    std::error_code ec;
    if (!fs::is_directory(root, ec)) {
        set_error(err, err_cap, "pack is not a directory: %s", pack->path);
        return -1;
    }
    fs::recursive_directory_iterator it(
        root, fs::directory_options::skip_permission_denied, ec);
    if (ec) {
        set_error(err, err_cap, "cannot list pack directory '%s': %s", pack->name,
                  ec.message().c_str());
        return -1;
    }
    const fs::recursive_directory_iterator end;
    for (; it != end; it.increment(ec)) {
        if (ec) break;
        const fs::directory_entry& entry = *it;
        std::error_code type_ec;
        if (!entry.is_regular_file(type_ec)) continue;
        const fs::path relative_path = entry.path().lexically_relative(root);
        if (relative_path.empty()) continue;
        const std::string relative = to_utf8(relative_path);
        unsigned char* bytes = nullptr;
        size_t size = 0;
        char read_err[256] = {};
        if (!read_file_alloc(entry.path(), &bytes, &size, read_err, sizeof(read_err))) {
            set_error_first(err, err_cap, "%s", read_err);
            continue;
        }
        fn(user, relative.c_str(), bytes, size);
        std::free(bytes);
    }
    return 0;
}
