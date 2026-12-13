// ============================================================================
//  datapack / 最小 zip 只读解析实现
//  见 ziprd.h 顶部说明。所有偏移/长度先扩展成 uint64_t 再做区间校验，
//  每次从文件缓冲区读取前都确认 [off, off+need) 落在 size 内。
// ============================================================================
#include "ziprd.h"

#include "miniz.h"

#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>

namespace {

constexpr uint32_t kEocdSig = 0x06054b50u; // "PK\5\6"
constexpr uint32_t kCenSig  = 0x02014b50u; // "PK\1\2"
constexpr uint32_t kLocSig  = 0x04034b50u; // "PK\3\4"
constexpr size_t   kEocdSize = 22u;
constexpr size_t   kCenSize  = 46u;
constexpr size_t   kLocSize  = 30u;

void set_error(mc_dp_zip* z, const char* fmt, ...) {
    if (!z) return;
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(z->error, sizeof(z->error), fmt, ap);
    va_end(ap);
}

uint16_t rd16(const unsigned char* p) {
    return static_cast<uint16_t>(static_cast<uint16_t>(p[0]) |
                                 static_cast<uint16_t>(static_cast<uint16_t>(p[1]) << 8));
}

uint32_t rd32(const unsigned char* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

// 释放 data/entries，保留 error（失败路径先写 error，再调这里）。
void release_keep_error(mc_dp_zip* z) {
    if (!z) return;
    char err[sizeof(z->error)];
    std::memcpy(err, z->error, sizeof(err));
    std::free(z->entries);
    std::free(z->data);
    std::memset(z, 0, sizeof(*z));
    std::memcpy(z->error, err, sizeof(err));
}

std::filesystem::path path_from_utf8(const char* text) {
    const char* src = text ? text : "";
    const size_t len = std::strlen(src);
    std::u8string utf8(len, u8'\0');
    if (len != 0) std::memcpy(utf8.data(), src, len);
    return std::filesystem::path(utf8);
}

bool load_file_bytes(const char* path, unsigned char** out, size_t* out_size,
                     char* err, size_t err_cap) {
    *out      = nullptr;
    *out_size = 0;
    std::ifstream in(path_from_utf8(path), std::ios::binary | std::ios::ate);
    if (!in) {
        std::snprintf(err, err_cap, "cannot open file: %s", path ? path : "(null)");
        return false;
    }
    const std::streamoff end = in.tellg();
    if (end < 0) {
        std::snprintf(err, err_cap, "cannot determine file size: %s", path);
        return false;
    }
    const uint64_t raw_size = static_cast<uint64_t>(end);
    if (raw_size > static_cast<uint64_t>(MC_DP_ZIP_MAX_ARCHIVE_BYTES)) {
        std::snprintf(err, err_cap, "zip file too large (%llu bytes): %s",
                      static_cast<unsigned long long>(raw_size), path);
        return false;
    }
    const size_t size = static_cast<size_t>(raw_size);
    unsigned char* buffer =
        static_cast<unsigned char*>(std::malloc(size != 0 ? size : 1u));
    if (!buffer) {
        std::snprintf(err, err_cap, "out of memory reading %s", path);
        return false;
    }
    if (size != 0) {
        in.seekg(0, std::ios::beg);
        in.read(reinterpret_cast<char*>(buffer), static_cast<std::streamsize>(size));
        if (!in) {
            std::free(buffer);
            std::snprintf(err, err_cap, "short read: %s", path);
            return false;
        }
    }
    *out      = buffer;
    *out_size = size;
    return true;
}

// 在文件末尾附近找 EOCD；要求注释长度与文件结尾精确吻合，避免误命中数据区。
bool find_eocd(const unsigned char* data, size_t size, size_t& eocd_offset) {
    if (size < kEocdSize) return false;
    const size_t window = size < (kEocdSize + 65535u) ? size : (kEocdSize + 65535u);
    const size_t search_start = size - window;
    for (size_t i = size - kEocdSize + 1u; i > search_start;) {
        --i;
        if (rd32(data + i) != kEocdSig) continue;
        const size_t comment_len = rd16(data + i + 20u);
        if (i + kEocdSize + comment_len == size) {
            eocd_offset = i;
            return true;
        }
    }
    return false;
}

void copy_entry_name(char* dst, size_t dst_cap, const unsigned char* src, size_t src_len) {
    if (!dst || dst_cap == 0) return;
    size_t n = src_len;
    if (n > dst_cap - 1u) n = dst_cap - 1u;
    if (n != 0) std::memcpy(dst, src, n);
    dst[n] = '\0';
}

// 解析已读入内存的 zip。成功返回 0；失败返回负值并写 z->error。
int parse_archive(mc_dp_zip* z) {
    const unsigned char* data = z->data;
    const size_t         size = z->size;
    size_t eocd_offset = 0;
    if (!find_eocd(data, size, eocd_offset)) {
        set_error(z, "EOCD (end of central directory) not found (truncated or not a zip)");
        return MC_DP_ZIP_ERR_FORMAT;
    }

    const uint16_t disk_number     = rd16(data + eocd_offset + 4u);
    const uint16_t cd_disk_number  = rd16(data + eocd_offset + 6u);
    const uint16_t entries_on_disk = rd16(data + eocd_offset + 8u);
    const uint16_t entries_total   = rd16(data + eocd_offset + 10u);
    const uint32_t cd_size         = rd32(data + eocd_offset + 12u);
    const uint32_t cd_offset       = rd32(data + eocd_offset + 16u);

    if (disk_number != 0 || cd_disk_number != 0 || entries_on_disk != entries_total) {
        set_error(z, "multi-disk zip archives are not supported");
        return MC_DP_ZIP_ERR_UNSUPPORTED;
    }
    if (entries_total == 0xFFFFu || cd_size == 0xFFFFFFFFu || cd_offset == 0xFFFFFFFFu) {
        set_error(z, "zip64 archives are not supported");
        return MC_DP_ZIP_ERR_UNSUPPORTED;
    }
    if (entries_total > MC_DP_ZIP_MAX_ENTRIES) {
        set_error(z, "too many zip entries (%u > %d)", static_cast<unsigned>(entries_total),
                  static_cast<int>(MC_DP_ZIP_MAX_ENTRIES));
        return MC_DP_ZIP_ERR_SIZE;
    }
    if (static_cast<uint64_t>(cd_offset) + cd_size > size) {
        set_error(z, "central directory overruns file (cd_offset=%u cd_size=%u)",
                  static_cast<unsigned>(cd_offset), static_cast<unsigned>(cd_size));
        return MC_DP_ZIP_ERR_FORMAT;
    }
    if (static_cast<uint64_t>(cd_offset) + cd_size > eocd_offset) {
        set_error(z, "central directory overlaps EOCD");
        return MC_DP_ZIP_ERR_FORMAT;
    }

    const uint32_t count = entries_total;
    if (count != 0) {
        z->entries = static_cast<mc_dp_zip_entry*>(
            std::calloc(count, sizeof(mc_dp_zip_entry)));
        if (!z->entries) {
            set_error(z, "out of memory allocating zip entry table");
            return MC_DP_ZIP_ERR_MEMORY;
        }
    }
    z->entry_count = count;

    size_t pos = cd_offset;
    for (uint32_t k = 0; k < count; ++k) {
        if (static_cast<uint64_t>(pos) + kCenSize > size ||
            static_cast<uint64_t>(pos) + kCenSize > eocd_offset) {
            set_error(z, "central directory entry %u overruns archive", static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_FORMAT;
        }
        if (rd32(data + pos) != kCenSig) {
            set_error(z, "bad central directory signature at entry %u", static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_FORMAT;
        }
        const uint16_t flags       = rd16(data + pos + 8u);
        const uint16_t method      = rd16(data + pos + 10u);
        const uint32_t crc         = rd32(data + pos + 16u);
        const uint32_t comp_size   = rd32(data + pos + 20u);
        const uint32_t uncomp_size = rd32(data + pos + 24u);
        const uint16_t name_len    = rd16(data + pos + 28u);
        const uint16_t extra_len   = rd16(data + pos + 30u);
        const uint16_t comment_len = rd16(data + pos + 32u);
        const uint16_t disk_start  = rd16(data + pos + 34u);
        const uint32_t lfh_offset  = rd32(data + pos + 42u);

        const uint64_t entry_total = static_cast<uint64_t>(kCenSize) + name_len +
                                     extra_len + comment_len;
        if (static_cast<uint64_t>(pos) + entry_total > size ||
            static_cast<uint64_t>(pos) + entry_total > eocd_offset) {
            set_error(z, "central directory entry %u lengths overrun archive",
                      static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_FORMAT;
        }
        if ((flags & 0x0001u) != 0) {
            set_error(z, "encrypted zip entries are not supported (entry %u)",
                      static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_UNSUPPORTED;
        }
        if (disk_start != 0) {
            set_error(z, "multi-disk entry is not supported (entry %u)",
                      static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_UNSUPPORTED;
        }
        if (comp_size == 0xFFFFFFFFu || uncomp_size == 0xFFFFFFFFu) {
            set_error(z, "zip64 entry is not supported (entry %u)",
                      static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_UNSUPPORTED;
        }
        if (static_cast<uint64_t>(comp_size) > MC_DP_ZIP_MAX_ENTRY_BYTES ||
            static_cast<uint64_t>(uncomp_size) > MC_DP_ZIP_MAX_ENTRY_BYTES) {
            set_error(z, "zip entry declared size too large (entry %u)", static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_SIZE;
        }

        mc_dp_zip_entry& entry = z->entries[k];
        copy_entry_name(entry.name, sizeof(entry.name), data + pos + kCenSize, name_len);
        entry.flags             = flags;
        entry.method            = method;
        entry.crc32             = crc;
        entry.compressed_size   = comp_size;
        entry.uncompressed_size = uncomp_size;
        entry.lfh_offset        = lfh_offset;

        // 本地文件头：重新计算数据起点（local 的 name/extra 长度可能与 CD 不同）。
        if (static_cast<uint64_t>(lfh_offset) + kLocSize > size) {
            set_error(z, "local file header offset out of range (entry %u)",
                      static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_FORMAT;
        }
        if (rd32(data + lfh_offset) != kLocSig) {
            set_error(z, "bad local file header signature (entry %u)", static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_FORMAT;
        }
        const uint16_t local_name_len  = rd16(data + lfh_offset + 26u);
        const uint16_t local_extra_len = rd16(data + lfh_offset + 28u);
        const uint64_t data_offset = static_cast<uint64_t>(lfh_offset) + kLocSize +
                                     local_name_len + local_extra_len;
        if (data_offset > size ||
            data_offset + static_cast<uint64_t>(comp_size) > size) {
            set_error(z, "entry data overruns archive (entry %u)", static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_FORMAT;
        }
        if (data_offset + static_cast<uint64_t>(comp_size) > cd_offset) {
            set_error(z, "entry data overlaps central directory (entry %u)",
                      static_cast<unsigned>(k));
            return MC_DP_ZIP_ERR_FORMAT;
        }
        entry.data_offset = data_offset;

        pos += static_cast<size_t>(entry_total);
    }
    return MC_DP_ZIP_OK;
}

int open_owned_buffer(mc_dp_zip* z, unsigned char* data, size_t size) {
    z->data  = data;
    z->size  = size;
    const int rc = parse_archive(z);
    if (rc != MC_DP_ZIP_OK) release_keep_error(z);
    return rc;
}

} // namespace

// ---------------------------------------------------------------------------
//  C ABI
// ---------------------------------------------------------------------------

int mc_dp_zip_open_file(mc_dp_zip* z, const char* path) {
    if (!z) return MC_DP_ZIP_ERR_ARG;
    std::memset(z, 0, sizeof(*z));
    if (!path) {
        set_error(z, "null path");
        return MC_DP_ZIP_ERR_ARG;
    }
    unsigned char* data = nullptr;
    size_t size = 0;
    char err[sizeof(z->error)] = {};
    if (!load_file_bytes(path, &data, &size, err, sizeof(err))) {
        set_error(z, "%s", err);
        return MC_DP_ZIP_ERR_IO;
    }
    return open_owned_buffer(z, data, size);
}

int mc_dp_zip_open_memory(mc_dp_zip* z, const void* bytes, size_t len) {
    if (!z) return MC_DP_ZIP_ERR_ARG;
    std::memset(z, 0, sizeof(*z));
    if (!bytes || len == 0) {
        set_error(z, "empty or null memory buffer");
        return MC_DP_ZIP_ERR_ARG;
    }
    if (len > MC_DP_ZIP_MAX_ARCHIVE_BYTES) {
        set_error(z, "memory buffer too large for zip reader");
        return MC_DP_ZIP_ERR_SIZE;
    }
    unsigned char* copy = static_cast<unsigned char*>(std::malloc(len));
    if (!copy) {
        set_error(z, "out of memory copying zip buffer");
        return MC_DP_ZIP_ERR_MEMORY;
    }
    std::memcpy(copy, bytes, len);
    return open_owned_buffer(z, copy, len);
}

void mc_dp_zip_close(mc_dp_zip* z) {
    if (!z) return;
    std::free(z->entries);
    std::free(z->data);
    std::memset(z, 0, sizeof(*z));
}

uint32_t mc_dp_zip_entry_count(const mc_dp_zip* z) {
    return (z && z->data) ? z->entry_count : 0u;
}

const mc_dp_zip_entry* mc_dp_zip_find(const mc_dp_zip* z, const char* name) {
    if (!z || !z->data || !name) return nullptr;
    for (uint32_t i = 0; i < z->entry_count; ++i) {
        if (std::strcmp(z->entries[i].name, name) == 0) return &z->entries[i];
    }
    return nullptr;
}

int mc_dp_zip_read_entry(mc_dp_zip* z, const mc_dp_zip_entry* entry,
                         unsigned char** out, size_t* out_len) {
    if (out) *out = nullptr;
    if (out_len) *out_len = 0;
    if (!z || !entry || !out || !out_len) return MC_DP_ZIP_ERR_ARG;
    if (!z->data) {
        set_error(z, "zip archive is not open");
        return MC_DP_ZIP_ERR_ARG;
    }
    const uint64_t data_offset = entry->data_offset;
    const uint64_t comp_size   = entry->compressed_size;
    if (data_offset > z->size || data_offset + comp_size > z->size) {
        set_error(z, "entry data range out of bounds");
        return MC_DP_ZIP_ERR_FORMAT;
    }
    if (static_cast<uint64_t>(entry->uncompressed_size) > MC_DP_ZIP_MAX_ENTRY_BYTES) {
        set_error(z, "entry uncompressed size exceeds limit");
        return MC_DP_ZIP_ERR_SIZE;
    }

    const size_t comp = static_cast<size_t>(comp_size);
    const size_t uncomp = static_cast<size_t>(entry->uncompressed_size);
    size_t produced = 0;
    unsigned char* buffer = nullptr;

    if (entry->method == MC_DP_ZIP_METHOD_STORED) {
        if (comp != uncomp) {
            set_error(z, "stored entry sizes mismatch (compressed=%zu uncompressed=%zu)",
                      comp, uncomp);
            return MC_DP_ZIP_ERR_FORMAT;
        }
        buffer = static_cast<unsigned char*>(std::malloc(uncomp != 0 ? uncomp : 1u));
        if (!buffer) {
            set_error(z, "out of memory extracting stored entry");
            return MC_DP_ZIP_ERR_MEMORY;
        }
        if (uncomp != 0) {
            std::memcpy(buffer, z->data + static_cast<size_t>(data_offset), uncomp);
        }
        produced = uncomp;
    } else if (entry->method == MC_DP_ZIP_METHOD_DEFLATE) {
        const size_t capacity = uncomp != 0 ? uncomp : 1u;
        buffer = static_cast<unsigned char*>(std::malloc(capacity));
        if (!buffer) {
            set_error(z, "out of memory extracting deflate entry");
            return MC_DP_ZIP_ERR_MEMORY;
        }
        produced = tinfl_decompress_mem_to_mem(
            buffer, capacity, z->data + static_cast<size_t>(data_offset), comp, 0);
        if (produced == TINFL_DECOMPRESS_MEM_TO_MEM_FAILED) {
            std::free(buffer);
            set_error(z, "deflate decompression failed (corrupt or truncated entry)");
            return MC_DP_ZIP_ERR_FORMAT;
        }
        if (produced != uncomp) {
            std::free(buffer);
            set_error(z, "deflate size mismatch (declared=%zu actual=%zu)", uncomp, produced);
            return MC_DP_ZIP_ERR_FORMAT;
        }
    } else {
        set_error(z, "unsupported zip compression method %u",
                  static_cast<unsigned>(entry->method));
        return MC_DP_ZIP_ERR_UNSUPPORTED;
    }

    const mz_ulong actual_crc = mz_crc32(MZ_CRC32_INIT, buffer, produced);
    if (static_cast<uint32_t>(actual_crc) != entry->crc32) {
        std::free(buffer);
        set_error(z, "CRC32 mismatch (declared=%08X actual=%08X)",
                  static_cast<unsigned>(entry->crc32),
                  static_cast<unsigned>(static_cast<uint32_t>(actual_crc)));
        return MC_DP_ZIP_ERR_FORMAT;
    }

    *out     = buffer;
    *out_len = produced;
    return MC_DP_ZIP_OK;
}

int mc_dp_zip_read_file(mc_dp_zip* z, const char* name,
                        unsigned char** out, size_t* out_len) {
    if (out) *out = nullptr;
    if (out_len) *out_len = 0;
    if (!z || !name) return MC_DP_ZIP_ERR_ARG;
    const mc_dp_zip_entry* entry = mc_dp_zip_find(z, name);
    if (!entry) {
        set_error(z, "zip entry not found: %s", name);
        return MC_DP_ZIP_ERR_FORMAT;
    }
    return mc_dp_zip_read_entry(z, entry, out, out_len);
}

const char* mc_dp_zip_error(const mc_dp_zip* z) {
    return z ? z->error : "";
}
