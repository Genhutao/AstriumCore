// ============================================================================
//  datapack / 最小 JSON 解析器（只读）
//
//  用途：解析 datapack 内所有 JSON（pack.mcmeta / recipe / loot_table / tags ...）。
//  安全模型：**不信任输入字节**。
//    - 解析函数显式接收 (data, len)，不要求 NUL 结尾；
//    - 嵌套深度上限 MC_JSON_MAX_DEPTH（64 层），超出返回错误而不是栈溢出；
//    - 字符串转义严格校验（含 \uXXXX / 代理对），非法转义返回错误；
//    - 截断 / 多余尾随字符 / 超长输入均返回错误，绝不越界读。
//
//  失败约定：mc_json_parse 返回负值时，若 out_doc 被置为非空，则 doc 内保存了
//  错误信息（mc_json_error 可读），调用方仍需 mc_json_free。成功时 error 为空串。
//
//  节点用 int 索引表示（同一 doc 内有效），跨 doc 无意义。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// 单次解析的输入上限（datapack 文件远小于此；防止恶意超大输入耗尽内存）
#define MC_JSON_MAX_BYTES ((size_t)32u * 1024u * 1024u)

// 嵌套容器层数上限（object/array 计一层）
#define MC_JSON_MAX_DEPTH 64

// 返回码（0 = 成功，负值 = 失败）
enum {
    MC_JSON_OK            = 0,
    MC_JSON_ERR_ARG       = -1, // 参数非法
    MC_JSON_ERR_SYNTAX    = -2, // 语法错误（非法 token / 尾随字符 / 数字越界）
    MC_JSON_ERR_TRUNCATED = -3, // 输入意外结束（截断）
    MC_JSON_ERR_DEPTH     = -4, // 嵌套超过 MC_JSON_MAX_DEPTH
    MC_JSON_ERR_ESCAPE    = -5, // 非法字符串转义（含 \uXXXX / 代理对）
    MC_JSON_ERR_MEMORY    = -6, // 内存不足
    MC_JSON_ERR_SIZE      = -7  // 输入超过 MC_JSON_MAX_BYTES
};

// 节点类型
enum {
    MC_JSON_KIND_NULL   = 0,
    MC_JSON_KIND_BOOL   = 1,
    MC_JSON_KIND_NUMBER = 2,
    MC_JSON_KIND_STRING = 3,
    MC_JSON_KIND_ARRAY  = 4,
    MC_JSON_KIND_OBJECT = 5
};

typedef struct mc_json_doc mc_json_doc;

// 解析一段 JSON 文本。成功 *out_doc 非空且返回 MC_JSON_OK；
// 失败返回负错误码（*out_doc 可能非空，含错误串，需 free）。
int mc_json_parse(const char* data, size_t len, mc_json_doc** out_doc);

// 释放文档（可传 NULL）。
void mc_json_free(mc_json_doc* doc);

// 最近一次错误描述（始终非空指针；成功时为空串）。
const char* mc_json_error(const mc_json_doc* doc);

// ---- 只读访问（node 非法时：返回值型为 -1 / 0，指针型为 NULL） ----------------

int         mc_json_root(const mc_json_doc* doc);          // 根节点索引，失败 -1
int         mc_json_kind(const mc_json_doc* doc, int node);
int         mc_json_bool(const mc_json_doc* doc, int node);
double      mc_json_number(const mc_json_doc* doc, int node);
const char* mc_json_string(const mc_json_doc* doc, int node);

int         mc_json_array_size(const mc_json_doc* doc, int node);
int         mc_json_array_at(const mc_json_doc* doc, int node, int index);

int         mc_json_object_size(const mc_json_doc* doc, int node);
const char* mc_json_object_key(const mc_json_doc* doc, int node, int index);
int         mc_json_object_at(const mc_json_doc* doc, int node, int index);
// 按 key 精确查找（大小写敏感；重复 key 返回最后一个）。
int         mc_json_object_get(const mc_json_doc* doc, int node, const char* key);

#ifdef __cplusplus
}
#endif
