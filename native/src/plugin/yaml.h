// ============================================================================
//  插件生态：plugin.yml 的 YAML 子集解析（完整支持 plugin.yml 实际用到的语法）
//
//  支持范围（插件元数据所需的最小完备子集，不是通用 YAML）：
//    - 嵌套 map，任意深度（上限 MC_YAML_MAX_DEPTH=64，超限**明确报错**带行号）；
//    - 列表：行内 `[a, b]` / `[ a , "b, c" ]`，块列表
//        key:
//          - a
//          - b
//      以及"块列表与父键同缩进"（`key:` 下一行直接 `- a`，Bukkit 常见写法）；
//    - 标量：无引号 / 单引号（'' 转义）/ 双引号（\n \r \t \\ \" \/ \xXX \uXXXX 转义）；
//    - 注释：行首 `#`、值后 ` # ...`（引号内与块标量内容里的 # 不算注释）；
//    - 多行字符串：字面块 `|`、折叠块 `>`，含 chomping 修饰 `|-` `|+` `>-` `>+`；
//      以及普通标量的续行折叠（YAML plain scalar 语义）；
//    - 行内 map `{k: v, k2: v2}`（一层，值为标量或行内列表）；
//    - 类型推断：null / bool(true,false,yes,no,on,off) / int(十进制、0x) /
//      float(小数、指数) / string。每个标量节点同时保留规范化文本（mc_yaml_text），
//      因此上层既能看"推断类型"也能直接拿字符串；
//    - 文档起始 `---` / 结束 `...` / `%YAML` 指令行忽略。
//
//  **明确不支持**（出现即带行号报错，绝不静默编造）：
//    - 缩进含 TAB（YAML 不允许）；
//    - 未闭合的引号 / 行内列表 / 行内 map；
//    - 别名引用 {@code *name}（无法解析就拒绝，不猜测）；
//    - 多行行内列表（跨行的 `[ ... ]`）。
//  锚点 `&name` / 标签 `!tag` 前缀会被跳过（值本身不变），只记录 warning。
//  宽松处理（只记录第一个 warning，不影响解析结果）：
//    - 重复键（忽略后一个，记录行号）；未知/无法识别的杂项行。
//
//  内存模型：全部在调用方提供的 mc_yaml_doc 上就地填写（无 malloc、无递归爆栈：
//  递归深度被 MC_YAML_MAX_DEPTH 卡住）。mc_yaml_doc 约 300 KiB，**不要放栈上**
//  （discovery 用堆分配），也不要放进频繁复制的结构体。
//
//  错误语义：
//    - doc->error_code == 0：解析成功（可能仍有 warning，见 doc->warning）；
//    - doc->error_code < 0：致命错误，doc->error 带 "第 N 行: 原因"，
//      mc_yaml_parse 返回该错误码，上层**必须**把它当解析失败（不返回空/不伪造）。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

enum {
    MC_YAML_OK         = 0,
    MC_YAML_ERR_ARG    = -1, // 参数非法
    MC_YAML_ERR_SYNTAX = -2, // 语法错误（doc->error 带行号）
    MC_YAML_ERR_DEPTH  = -3, // 嵌套深度超过 MC_YAML_MAX_DEPTH
    MC_YAML_ERR_TOO_BIG = -4 // 节点数超限（文档过大）
};

enum {
    MC_YAML_MAX_NODES = 512, // 节点池上限（plugin.yml 正常 < 100）
    MC_YAML_MAX_KEY   = 64,  // map 键长度上限（超出截断）
    MC_YAML_MAX_VALUE = 512, // 标量文本上限（超出截断；多行字符串含换行）
    MC_YAML_MAX_DEPTH = 64,  // 嵌套深度上限（防栈溢出）
    MC_YAML_MAX_ERROR = 160  // 错误/告警文本缓冲区
};

enum {
    MC_YAML_NULL   = 0,
    MC_YAML_BOOL   = 1,
    MC_YAML_INT    = 2,
    MC_YAML_FLOAT  = 3,
    MC_YAML_STRING = 4,
    MC_YAML_MAP    = 5,
    MC_YAML_SEQ    = 6
};

enum { MC_YAML_NO_NODE = 0xFFFFFFFFu };

// 一个节点。map/seq 用 first_child + next_sibling 组成子节点链（指向节点池内部，
// 节点池在解析期间地址不变，因此指针稳定）。
typedef struct mc_yaml_node mc_yaml_node;
struct mc_yaml_node {
    uint8_t  type;               // MC_YAML_*
    uint8_t  quoted;             // 1 = 该标量由引号包裹（quoted 标量不做类型推断）
    uint16_t depth;              // 0 = 根；嵌套每层 +1
    uint32_t line;               // 该节点在源文本中的行号（1-based）
    mc_yaml_node* first_child;   // 第一个子节点；无 = nullptr
    mc_yaml_node* next_sibling;  // 下一个兄弟节点；无 = nullptr
    char     key[MC_YAML_MAX_KEY];     // map 条目键（seq 项为空串）
    char     value[MC_YAML_MAX_VALUE]; // 标量规范化文本（map/seq 为空串）
};

typedef struct mc_yaml_doc {
    mc_yaml_node nodes[MC_YAML_MAX_NODES];
    uint32_t     node_count;  // 已用节点数
    uint32_t     root;        // 根节点下标（文档为空时为 MC_YAML_NO_NODE）
    uint32_t     key_count;   // 根 map 的直接键数（根为 seq 时为项数）
    int          error_code;  // 0 = 成功；否则 MC_YAML_ERR_*
    uint32_t     error_line;  // 第一个致命错误的行号（1-based；0=未知）
    char         error[MC_YAML_MAX_ERROR];   // 第一个致命错误（"第 N 行: 原因"）
    uint32_t     warning_line;               // 第一个 warning 的行号（0=无）
    char         warning[MC_YAML_MAX_ERROR]; // 第一个 warning（不影响解析结果）
} mc_yaml_doc;

// 解析 text[0..len)。成功返回 MC_YAML_OK；致命错误返回 MC_YAML_ERR_*。
// 文档为空/没有任何节点 -> MC_YAML_ERR_SYNTAX（"document is empty"）。
int mc_yaml_parse(const char* text, size_t len, mc_yaml_doc* out);

// ------------------------------------------------------------------ 树访问
// 根节点（空文档返回 nullptr）。
const mc_yaml_node* mc_yaml_root(const mc_yaml_doc* doc);
// node 的第 index 个子节点（越界/非容器返回 nullptr）。
const mc_yaml_node* mc_yaml_child(const mc_yaml_node* node, uint32_t index);
// 子节点个数（map 键数 / seq 项数；标量返回 0）。
uint32_t mc_yaml_count(const mc_yaml_node* node);
// 在 map 节点里按键取子节点（键大小写敏感；非 map / 不存在返回 nullptr）。
const mc_yaml_node* mc_yaml_get(const mc_yaml_node* map, const char* key);
// 节点类型（MC_YAML_*；node==nullptr 返回 MC_YAML_NULL）。
int mc_yaml_type(const mc_yaml_node* node);
// 节点键（map 条目键；其它为空串；node==nullptr 返回 ""）。
const char* mc_yaml_key(const mc_yaml_node* node);
// 标量规范化文本（bool -> "true"/"false"，数字保留源文本）；map/seq/NULL 返回 nullptr。
const char* mc_yaml_text(const mc_yaml_node* node);
// 标量按 bool 取值（接受 bool 节点，或文本为 true/false/yes/no/on/off 的 string）。
// 返回 1 = 成功写入 *out；0 = 不是 bool。
int mc_yaml_bool_value(const mc_yaml_node* node, int* out);
// 标量按整数取值（bool 也接受 1/0）。返回 1 = 成功。
int mc_yaml_int_value(const mc_yaml_node* node, long long* out);
// 标量按浮点取值。返回 1 = 成功。
int mc_yaml_float_value(const mc_yaml_node* node, double* out);

// ------------------------------------------------------------------ 兼容查询
// 以下三个函数保持旧接口语义，只在**根 map**里查顶层键：
//   mc_yaml_scalar  : 顶层标量文本（不存在/是 map/seq/空值 -> nullptr）
//   mc_yaml_item_count : 顶层键对应的子节点数（不存在/标量 -> 0）
//   mc_yaml_item    : 顶层键的第 index 个子节点（若子节点是标量返回其文本；
//                     若是 map/seq 返回 nullptr）。旧语义"列表项"由此覆盖。
const char* mc_yaml_scalar(const mc_yaml_doc* doc, const char* key);
uint32_t mc_yaml_item_count(const mc_yaml_doc* doc, const char* key);
const char* mc_yaml_item(const mc_yaml_doc* doc, const char* key, uint32_t index);

#ifdef __cplusplus
}
#endif
