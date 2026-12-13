// ============================================================================
//  插件生态 P1：纯 C++ zip（jar）只读解析
//  契约：本目录 discovery.h（plugin.yml 元数据）/ docs/真实可用服务端-四柱计划.md
//
//  流程：文件末尾找 End of Central Directory(EOCD) -> 中央目录(Central Directory)
//        -> 每条目的 Local File Header -> 压缩数据区。
//  安全模型：**不信任 zip 内任何长度字段**。打开阶段逐条校验
//    CD 区域 / 条目数 / 名字+extra+comment 长度 / LFH 偏移与首部 / 数据区边界；
//    任何一处越界立即失败（返回负错误码，error 写明原因），绝不越界读。
//  解压：method 0（stored）直接拷贝；method 8（deflate）用 vendored miniz
//    （tinfl_decompress_mem_to_mem，raw deflate），解压后校验 CRC32 与声明长度。
//
//  约定：
//  - 只读；打开成功后数据在内存里（mc_zip 自持，close 释放）；
//  - 不支持 zip64 / 多卷 / 加密条目（列表可见，解压返回 MC_ZIP_ERR_UNSUPPORTED）；
//  - 条目名按 UTF-8 字节原样保存，超过 MC_ZIP_NAME_MAX-1 截断（不影响查找）；
//  - 所有函数线程安全（除同一 mc_zip 句柄本身不可并发写）。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// 返回码（0 = 成功，负数 = 失败）
enum {
    MC_ZIP_OK             = 0,
    MC_ZIP_ERR_ARG        = -1,  // 参数非法（空指针等）
    MC_ZIP_ERR_IO         = -2,  // 文件读失败 / 内存分配失败
    MC_ZIP_ERR_FORMAT     = -3,  // 结构非法（签名 / 长度 / 越界 / CRC / 解压失败）
    MC_ZIP_ERR_SIZE       = -4,  // 尺寸超限或输出缓冲不足
    MC_ZIP_ERR_UNSUPPORTED = -5  // zip64 / 多卷 / 加密 / 未知压缩方法
};

enum {
    MC_ZIP_METHOD_STORED  = 0,
    MC_ZIP_METHOD_DEFLATE = 8
};

enum {
    MC_ZIP_NAME_MAX  = 256,
    MC_ZIP_MAX_ENTRIES = 65535
};

// 单文件上限（防止一上来就把超大文件读进内存；插件 jar 远小于此）
#define MC_ZIP_MAX_FILE_BYTES ((size_t)1024u * 1024u * 1024u)

typedef struct mc_zip_entry {
    char     name[MC_ZIP_NAME_MAX]; // 中央目录里的条目名（NUL 结尾，可能截断）
    uint16_t flags;                 // 通用标志位（bit0 = 加密）
    uint16_t method;                // 0 = stored，8 = deflate
    uint32_t crc32;                 // 中央目录声明的 CRC32
    uint32_t compressed_size;       // CD 声明
    uint32_t uncompressed_size;     // CD 声明
    uint32_t lfh_offset;            // 本地文件头相对文件起点
    uint64_t data_offset;           // 已解析/校验后的压缩数据起点
} mc_zip_entry;

typedef struct mc_zip {
    unsigned char* data;        // 文件内容私有副本（open 成功才非空）
    size_t         size;
    mc_zip_entry*  entries;     // entry_count 个，open 成功才非空
    uint32_t       entry_count;
    char           error[128];  // 最近一次失败原因（成功时为空串）
} mc_zip;

// 从磁盘打开。成功返回 MC_ZIP_OK，失败返回负值并写 error。
int mc_zip_open_file(mc_zip* z, const char* path);

// 从内存打开（内部拷贝一份 bytes，调用方随后可释放自己的缓冲区）。
int mc_zip_open_memory(mc_zip* z, const void* bytes, size_t len);

// 释放（可对未 open 成功的结构调用；调用后结构清零）。
void mc_zip_close(mc_zip* z);

// 条目总数 / 按索引取条目（越界返回 nullptr）。
uint32_t mc_zip_entry_count(const mc_zip* z);
const mc_zip_entry* mc_zip_entry_at(const mc_zip* z, uint32_t index);

// 按名字精确查找（大小写敏感，名字为 jar 内 UTF-8 路径，如 "plugin.yml"）。
const mc_zip_entry* mc_zip_find(const mc_zip* z, const char* name);

// 解压一个条目到 out（容量 out_cap）。成功返回 MC_ZIP_OK 且 *out_len = 解压字节数；
// 失败返回负值并写 z->error。缓冲不足时返回 MC_ZIP_ERR_SIZE 且 *out_len = 需要的字节数。
int mc_zip_extract(mc_zip* z, const mc_zip_entry* e, void* out, size_t out_cap, size_t* out_len);

// 最近一次失败原因（始终非空；成功时为空串）。
const char* mc_zip_error(const mc_zip* z);

#ifdef __cplusplus
}
#endif
