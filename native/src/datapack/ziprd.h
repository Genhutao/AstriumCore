// ============================================================================
//  datapack / 最小 zip 只读解析（独立实现，不依赖 src/plugin）
//
//  流程：文件末尾找 End of Central Directory(EOCD) -> 中央目录(Central Directory)
//        -> 逐条解析 Local File Header -> 压缩数据区。
//  安全模型：**不信任 zip 内任何长度/偏移字段**。
//    - 打开阶段校验 EOCD / 中央目录区域 / 条目数 / 名字+extra+comment 长度 /
//      LFH 偏移与签名 / 数据区边界；
//    - 解压前限制声明解压尺寸（MC_DP_ZIP_MAX_ENTRY_BYTES），解压后校验实际
//      长度与 CRC32，deflate 用 vendored miniz（raw deflate，非 zlib 头）；
//    - 任何越界/截断/损坏都返回负错误码并写 error，绝不越界读。
//  限制：不支持 zip64 / 多卷 / 加密条目（打开或解压返回对应的负错误码）。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// 返回码（0 = 成功，负值 = 失败）
enum {
    MC_DP_ZIP_OK            = 0,
    MC_DP_ZIP_ERR_ARG       = -1, // 参数非法
    MC_DP_ZIP_ERR_IO        = -2, // 文件读失败
    MC_DP_ZIP_ERR_FORMAT    = -3, // zip 结构非法（签名 / 长度 / 越界 / CRC / inflate）
    MC_DP_ZIP_ERR_SIZE      = -4, // 尺寸超限或解压缓冲不足
    MC_DP_ZIP_ERR_UNSUPPORTED = -5, // zip64 / 多卷 / 加密 / 未知压缩方法
    MC_DP_ZIP_ERR_MEMORY    = -6  // 内存不足
};

enum {
    MC_DP_ZIP_METHOD_STORED  = 0,
    MC_DP_ZIP_METHOD_DEFLATE = 8
};

enum {
    MC_DP_ZIP_NAME_MAX    = 512,
    MC_DP_ZIP_MAX_ENTRIES = 4096
};

// 压缩包整体上限与单条目解压上限（datapack 远小于此；防 zip 炸弹/超大恶意包）
#define MC_DP_ZIP_MAX_ARCHIVE_BYTES ((size_t)64u * 1024u * 1024u)
#define MC_DP_ZIP_MAX_ENTRY_BYTES   ((size_t)16u * 1024u * 1024u)

typedef struct mc_dp_zip_entry {
    char     name[MC_DP_ZIP_NAME_MAX]; // 中央目录条目名（NUL 结尾；超长截断）
    uint16_t flags;                    // 通用标志位（bit0 = 加密）
    uint16_t method;                   // 0 = stored，8 = deflate
    uint32_t crc32;                    // 中央目录声明的 CRC32
    uint32_t compressed_size;          // CD 声明
    uint32_t uncompressed_size;        // CD 声明
    uint32_t lfh_offset;               // 本地文件头相对文件起点
    uint64_t data_offset;              // 已校验的压缩数据起点
} mc_dp_zip_entry;

typedef struct mc_dp_zip {
    unsigned char*    data;        // 文件内容私有副本（open 成功才非空）
    size_t            size;
    mc_dp_zip_entry*  entries;     // entry_count 个（open 成功才非空）
    uint32_t          entry_count;
    char              error[256];  // 最近一次失败原因（成功时为空串）
} mc_dp_zip;

// 从磁盘打开（成功返回 MC_DP_ZIP_OK；失败返回负值并写 error）。
int mc_dp_zip_open_file(mc_dp_zip* z, const char* path);

// 从内存打开（内部拷贝一份 bytes，调用方随后可释放自己的缓冲区）。
int mc_dp_zip_open_memory(mc_dp_zip* z, const void* bytes, size_t len);

// 释放（可对未成功 open 的结构调用；调用后结构清零）。
void mc_dp_zip_close(mc_dp_zip* z);

// 条目数量 / 按名字精确查找（大小写敏感；找不到返回 NULL）。
uint32_t mc_dp_zip_entry_count(const mc_dp_zip* z);
const mc_dp_zip_entry* mc_dp_zip_find(const mc_dp_zip* z, const char* name);

// 解压一个条目：成功 *out 非空（malloc，调用方 free），*out_len = 字节数。
// 失败返回负值并写 z->error；*out NULL / *out_len 0。
int mc_dp_zip_read_entry(mc_dp_zip* z, const mc_dp_zip_entry* entry,
                         unsigned char** out, size_t* out_len);

// 按名字解压（内部查找）。
int mc_dp_zip_read_file(mc_dp_zip* z, const char* name,
                        unsigned char** out, size_t* out_len);

// 最近一次失败原因（始终非空；成功时为空串）。
const char* mc_dp_zip_error(const mc_dp_zip* z);

#ifdef __cplusplus
}
#endif
