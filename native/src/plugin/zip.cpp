// ============================================================================
//  插件生态 P1：zip（jar）只读解析实现
//  见 zip.h 顶部说明。关键点：所有偏移/长度都在 uint64 里做加法校验，
//  每次读写前先确认 [off, off+need) 落在已读入的文件字节内。
// ============================================================================
#include "zip.h"

#include "miniz.h"

#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

namespace {

constexpr uint32_t kEocdSig  = 0x06054b50u; // "PK\5\6"
constexpr uint32_t kCenSig   = 0x02014b50u; // "PK\1\2"
constexpr uint32_t kLocSig   = 0x04034b50u; // "PK\3\4"
constexpr size_t   kEocdSize = 22u;
constexpr size_t   kCenSize  = 46u;
constexpr size_t   kLocSize  = 30u;
constexpr size_t   kMaxComment = 65535u;

// ---------------------------------------------------------------- 小工具

void set_error(mc_zip* z, const char* fmt, ...) {
    if (!z) return;
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(z->error, sizeof(z->error), fmt, ap);
    va_end(ap);
}

uint16_t rd16(const unsigned char* p) {
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

uint32_t rd32(const unsigned char* p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) |
           ((uint32_t)p[3] << 24);
}

// 复制条目名（截断到 dst_cap-1）；src 保证至少有 n 字节。
void copy_name(char* dst, size_t dst_cap, const unsigned char* src, size_t n) {
    if (!dst || dst_cap == 0) return;
    if (n > dst_cap - 1) n = dst_cap - 1;
    memcpy(dst, src, n);
    dst[n] = '\0';
}

// 释放内部资源并把结构清零；**保留 error 字符串**（失败路径先写 error 再调这里）。
void release_zip(mc_zip* z) {
    if (!z) return;
    char err[sizeof(z->error)];
    memcpy(err, z->error, sizeof(err));
    free(z->entries);
    free(z->data);
    memset(z, 0, sizeof(*z));
    memcpy(z->error, err, sizeof(err));
}

// 解析已持有所有权的文件字节（成功保留，失败释放并返回负值）。
int parse_owned(mc_zip* z, unsigned char* owned, size_t len) {
    z->data = owned;
    z->size = len;

    if (!z->data || len < kEocdSize) {
        set_error(z, "too small to be a zip (%zu bytes)", len);
        release_zip(z);
        return MC_ZIP_ERR_SIZE;
    }

    // ------------------------------------------------ 1) 从尾部找 EOCD
    // EOCD 固定 22 字节 + 最多 65535 字节注释；从后往前找，并要求
    // "EOCD 偏移 + 22 + 注释长度 == 文件长度"，避免被注释里的假签名骗到。
    uint64_t eocd = 0;
    int found = 0;
    const uint64_t start = (uint64_t)len - kEocdSize;
    const uint64_t lowest =
        (start > kMaxComment) ? (start - kMaxComment) : 0u;
    for (uint64_t i = start + 1; i-- > lowest;) {
        if (i + kEocdSize > len) continue;
        if (rd32(z->data + i) != kEocdSig) continue;
        uint64_t comment = rd16(z->data + i + 20);
        if (i + kEocdSize + comment == len) {
            eocd = i;
            found = 1;
            break;
        }
    }
    if (!found) {
        set_error(z, "EOCD signature not found");
        release_zip(z);
        return MC_ZIP_ERR_FORMAT;
    }

    const unsigned char* e = z->data + eocd;
    const uint16_t disk_no      = rd16(e + 4);
    const uint16_t cd_disk      = rd16(e + 6);
    const uint16_t entries_disk = rd16(e + 8);
    const uint16_t entries_tot  = rd16(e + 10);
    const uint32_t cd_size      = rd32(e + 12);
    const uint32_t cd_offset    = rd32(e + 16);
    const uint16_t comment_len  = rd16(e + 20);

    if (entries_tot == 0xFFFFu || cd_size == 0xFFFFFFFFu ||
        cd_offset == 0xFFFFFFFFu) {
        set_error(z, "zip64 archive is not supported");
        release_zip(z);
        return MC_ZIP_ERR_UNSUPPORTED;
    }
    if (disk_no != 0 || cd_disk != 0 || entries_disk != entries_tot) {
        set_error(z, "multi-disk archive is not supported");
        release_zip(z);
        return MC_ZIP_ERR_UNSUPPORTED;
    }
    // 中央目录必须完整落在 EOCD 之前（且不少于每条 46 字节的下限）。
    if ((uint64_t)cd_offset + (uint64_t)cd_size > eocd) {
        set_error(z, "central directory out of bounds (off=%u size=%u)", cd_offset,
                  cd_size);
        release_zip(z);
        return MC_ZIP_ERR_FORMAT;
    }
    if ((uint64_t)cd_size < (uint64_t)entries_tot * kCenSize) {
        set_error(z, "central directory too small (%u bytes for %u entries)",
                  cd_size, (unsigned)entries_tot);
        release_zip(z);
        return MC_ZIP_ERR_FORMAT;
    }
    (void)comment_len;

    // ------------------------------------------------ 2) 逐条解析中央目录
    if (entries_tot > 0) {
        z->entries = (mc_zip_entry*)calloc(entries_tot, sizeof(mc_zip_entry));
        if (!z->entries) {
            set_error(z, "out of memory (%u entries)", (unsigned)entries_tot);
            release_zip(z);
            return MC_ZIP_ERR_IO;
        }
    }
    z->entry_count = entries_tot;

    const uint64_t cd_end = (uint64_t)cd_offset + (uint64_t)cd_size;
    uint64_t cur = cd_offset;
    for (uint32_t k = 0; k < entries_tot; ++k) {
        if (cur + kCenSize > cd_end) {
            set_error(z, "central directory entry %u truncated", (unsigned)k);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }
        const unsigned char* p = z->data + cur;
        if (rd32(p) != kCenSig) {
            set_error(z, "bad central directory signature at entry %u", (unsigned)k);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }
        const uint16_t flags     = rd16(p + 8);
        const uint16_t method    = rd16(p + 10);
        const uint32_t crc       = rd32(p + 16);
        const uint32_t csize     = rd32(p + 20);
        const uint32_t usize     = rd32(p + 24);
        const uint16_t name_len  = rd16(p + 28);
        const uint16_t extra_len = rd16(p + 30);
        const uint16_t cmt_len   = rd16(p + 32);
        const uint32_t lfh_off   = rd32(p + 42);
        const uint64_t var_len =
            (uint64_t)name_len + (uint64_t)extra_len + (uint64_t)cmt_len;
        if (cur + kCenSize + var_len > cd_end) {
            set_error(z, "entry %u name/extra/comment overruns central directory",
                      (unsigned)k);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }
        if (csize == 0xFFFFFFFFu || usize == 0xFFFFFFFFu ||
            lfh_off == 0xFFFFFFFFu) {
            set_error(z, "entry %u uses zip64 sizes/offset (unsupported)",
                      (unsigned)k);
            release_zip(z);
            return MC_ZIP_ERR_UNSUPPORTED;
        }
        if (method != MC_ZIP_METHOD_STORED && method != MC_ZIP_METHOD_DEFLATE) {
            set_error(z, "entry %u unsupported compression method %u", (unsigned)k,
                      (unsigned)method);
            release_zip(z);
            return MC_ZIP_ERR_UNSUPPORTED;
        }
        if (name_len == 0) {
            set_error(z, "entry %u has empty name", (unsigned)k);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }

        mc_zip_entry* ent = &z->entries[k];
        copy_name(ent->name, sizeof(ent->name), p + kCenSize, name_len);
        ent->flags = flags;
        ent->method = method;
        ent->crc32 = crc;
        ent->compressed_size = csize;
        ent->uncompressed_size = usize;
        ent->lfh_offset = lfh_off;

        // -------------------------------------------- 3) 校验本地文件头
        if ((uint64_t)lfh_off + kLocSize > cd_offset) {
            set_error(z, "entry %u local header offset %u out of bounds",
                      (unsigned)k, lfh_off);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }
        const unsigned char* lp = z->data + lfh_off;
        if (rd32(lp) != kLocSig) {
            set_error(z, "entry %u bad local file header signature", (unsigned)k);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }
        const uint16_t l_method = rd16(lp + 8);
        const uint16_t l_name   = rd16(lp + 26);
        const uint16_t l_extra  = rd16(lp + 28);
        if (l_method != method) {
            set_error(z, "entry %u local/central compression method mismatch",
                      (unsigned)k);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }
        if (l_name != name_len ||
            memcmp(lp + kLocSize, p + kCenSize, name_len) != 0) {
            set_error(z, "entry %u local/central name mismatch", (unsigned)k);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }
        const uint64_t data_off =
            (uint64_t)lfh_off + kLocSize + (uint64_t)l_name + (uint64_t)l_extra;
        if (data_off + (uint64_t)csize > cd_offset) {
            set_error(z, "entry %u data overruns central directory (off=%llu size=%u)",
                      (unsigned)k, (unsigned long long)data_off, csize);
            release_zip(z);
            return MC_ZIP_ERR_FORMAT;
        }
        ent->data_offset = data_off;

        cur += kCenSize + var_len;
    }

    set_error(z, "");
    return MC_ZIP_OK;
}

} // namespace

// ---------------------------------------------------------------- 打开 / 关闭

int mc_zip_open_memory(mc_zip* z, const void* bytes, size_t len) {
    if (!z) return MC_ZIP_ERR_ARG;
    memset(z, 0, sizeof(*z));
    if (!bytes || len == 0) {
        set_error(z, "empty input");
        return MC_ZIP_ERR_ARG;
    }
    if (len > MC_ZIP_MAX_FILE_BYTES) {
        set_error(z, "zip too large (%zu bytes)", len);
        return MC_ZIP_ERR_SIZE;
    }
    unsigned char* copy = (unsigned char*)malloc(len);
    if (!copy) {
        set_error(z, "out of memory (%zu bytes)", len);
        return MC_ZIP_ERR_IO;
    }
    memcpy(copy, bytes, len);
    return parse_owned(z, copy, len);
}

int mc_zip_open_file(mc_zip* z, const char* path) {
    if (!z) return MC_ZIP_ERR_ARG;
    memset(z, 0, sizeof(*z));
    if (!path || !*path) {
        set_error(z, "empty path");
        return MC_ZIP_ERR_ARG;
    }
    FILE* f = fopen(path, "rb");
    if (!f) {
        set_error(z, "cannot open file");
        return MC_ZIP_ERR_IO;
    }
    long fsize = 0;
    if (fseek(f, 0, SEEK_END) != 0) {
        fclose(f);
        set_error(z, "seek end failed");
        return MC_ZIP_ERR_IO;
    }
    fsize = ftell(f);
    if (fsize < 0) {
        fclose(f);
        set_error(z, "tell failed");
        return MC_ZIP_ERR_IO;
    }
    if ((size_t)fsize == 0 || (size_t)fsize > MC_ZIP_MAX_FILE_BYTES) {
        fclose(f);
        set_error(z, "file size %ld out of range", fsize);
        return MC_ZIP_ERR_SIZE;
    }
    if (fseek(f, 0, SEEK_SET) != 0) {
        fclose(f);
        set_error(z, "seek start failed");
        return MC_ZIP_ERR_IO;
    }
    const size_t len = (size_t)fsize;
    unsigned char* buf = (unsigned char*)malloc(len);
    if (!buf) {
        fclose(f);
        set_error(z, "out of memory (%zu bytes)", len);
        return MC_ZIP_ERR_IO;
    }
    const size_t got = fread(buf, 1, len, f);
    fclose(f);
    if (got != len) {
        free(buf);
        set_error(z, "short read (%zu of %zu bytes)", got, len);
        return MC_ZIP_ERR_IO;
    }
    return parse_owned(z, buf, len);
}

void mc_zip_close(mc_zip* z) {
    if (!z) return;
    release_zip(z);
    z->error[0] = '\0';
}

// ---------------------------------------------------------------- 查询

uint32_t mc_zip_entry_count(const mc_zip* z) {
    return (z && z->data) ? z->entry_count : 0u;
}

const mc_zip_entry* mc_zip_entry_at(const mc_zip* z, uint32_t index) {
    if (!z || !z->data || index >= z->entry_count) return nullptr;
    return &z->entries[index];
}

const mc_zip_entry* mc_zip_find(const mc_zip* z, const char* name) {
    if (!z || !z->data || !name) return nullptr;
    for (uint32_t i = 0; i < z->entry_count; ++i) {
        if (strcmp(z->entries[i].name, name) == 0) return &z->entries[i];
    }
    return nullptr;
}

const char* mc_zip_error(const mc_zip* z) {
    return z ? z->error : "";
}

// ---------------------------------------------------------------- 解压

int mc_zip_extract(mc_zip* z, const mc_zip_entry* e, void* out, size_t out_cap,
                   size_t* out_len) {
    if (out_len) *out_len = 0;
    if (!z || !e || !out_len) return MC_ZIP_ERR_ARG;
    if (!z->data || !z->entries || e < z->entries ||
        e >= z->entries + z->entry_count) {
        set_error(z, "extract: entry does not belong to this zip");
        return MC_ZIP_ERR_ARG;
    }
    if (e->flags & 0x0001u) {
        set_error(z, "entry '%s' is encrypted (unsupported)", e->name);
        return MC_ZIP_ERR_UNSUPPORTED;
    }

    const size_t usize = (size_t)e->uncompressed_size;
    const size_t csize = (size_t)e->compressed_size;
    if (usize > out_cap) {
        *out_len = usize;
        set_error(z, "output buffer too small (%zu < %zu)", out_cap, usize);
        return MC_ZIP_ERR_SIZE;
    }
    if (usize == 0) {
        // 空文件：stored 与 deflate 都允许 0 字节结果（crc 应为 0，这里不强制）。
        return MC_ZIP_OK;
    }
    if (!out) {
        set_error(z, "null output buffer");
        return MC_ZIP_ERR_ARG;
    }
    const uint64_t max_data = (uint64_t)z->size;
    if (e->data_offset > max_data || (uint64_t)csize > max_data - e->data_offset) {
        set_error(z, "entry '%s' data out of bounds", e->name);
        return MC_ZIP_ERR_FORMAT;
    }
    const unsigned char* src = z->data + e->data_offset;

    size_t produced = 0;
    if (e->method == MC_ZIP_METHOD_STORED) {
        if (csize != usize) {
            set_error(z, "stored entry '%s' size mismatch (%zu != %zu)", e->name,
                      csize, usize);
            return MC_ZIP_ERR_FORMAT;
        }
        memcpy(out, src, usize);
        produced = usize;
    } else { // MC_ZIP_METHOD_DEFLATE
        const size_t got = tinfl_decompress_mem_to_mem(
            out, out_cap, src, csize, TINFL_FLAG_USING_NON_WRAPPING_OUTPUT_BUF);
        if (got == TINFL_DECOMPRESS_MEM_TO_MEM_FAILED) {
            set_error(z, "deflate decompression failed for '%s'", e->name);
            return MC_ZIP_ERR_FORMAT;
        }
        if (got != usize) {
            set_error(z, "entry '%s' decompressed size mismatch (%zu != %zu)",
                      e->name, got, usize);
            return MC_ZIP_ERR_FORMAT;
        }
        produced = got;
    }

    const mz_ulong crc =
        mz_crc32(MZ_CRC32_INIT, (const unsigned char*)out, produced);
    if ((uint32_t)crc != e->crc32) {
        set_error(z, "entry '%s' CRC32 mismatch (got %08X expect %08X)", e->name,
                  (unsigned)crc, (unsigned)e->crc32);
        return MC_ZIP_ERR_FORMAT;
    }
    *out_len = produced;
    set_error(z, "");
    return MC_ZIP_OK;
}
