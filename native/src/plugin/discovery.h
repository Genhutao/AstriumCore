// ============================================================================
//  插件生态 P1：C++ 扫描 plugins 目录下的 *.jar，优先查找 paper-plugin.yml。
//  计划：docs/真实可用服务端-四柱计划.md（P1）
//
//  纯 C++ / 零 Java 依赖：zip 用本目录 zip.cpp（miniz 解压），两个描述符都用 yaml.cpp。
//  Paper 子集携带 name/version/main/api-version 和 permissions。解析失败不回退到
//  plugin.yml。bootstrapper、loader 和非空依赖等未支持的运行时特性会明确拒绝。
//
//  语义：
//  - 递归扫描（jar 可能在 plugins/<项目>/build/libs/ 下），扩展名 .jar 不区分大小写；
//  - out[0 .. 返回值-1] 一定是**解析成功**的条目（name/version/main 齐全）；
//    若扫描到的 jar 多于成功数且未超过 max_out，失败的条目按扫描顺序接在成功条目
//    之后（error 非空），便于上层展示"哪个 jar 坏了"；
//  - 最多写 max_out 个条目（扫描也因此最多处理 max_out 个 jar）；
//  - 目录不存在 / 参数非法 -> 返回 0（不崩溃、不报错）。
//
//  mc_plugin_meta 除 6 个基础字段外，还携带 plugin.yml 的 **commands:** 与
//  **permissions:** 段（嵌套 map）——这是"能 C++ 搬运的尽可能搬运"铁律的要求：
//  Java 只消费 manifest，不再自己解 jar 内 YAML。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MC_PLUGIN_NAME_LEN    64
#define MC_PLUGIN_VERSION_LEN 32
#define MC_PLUGIN_MAIN_LEN    256
#define MC_PLUGIN_API_LEN     16
#define MC_PLUGIN_DEPEND_MAX  8
#define MC_PLUGIN_DEPEND_LEN  64
#define MC_PLUGIN_PATH_LEN    512
#define MC_PLUGIN_ERROR_LEN   160
// manifest 落盘时最多处理的 jar 数（防止恶意目录把内存/文件撑爆）。
#define MC_PLUGIN_MANIFEST_MAX 4096
// manifest 文本安全上限（Windows 环境变量上限 32767；留余量）。
#define MC_PLUGIN_MANIFEST_MAX_BYTES 30000

// ---- plugin.yml commands: 段 ----
#define MC_PLUGIN_CMD_MAX        24  // 每插件最多搬运的命令数（超出告警，不静默丢）
#define MC_PLUGIN_CMD_DESC_LEN   96
#define MC_PLUGIN_CMD_USAGE_LEN  96
#define MC_PLUGIN_CMD_PERM_LEN   64
#define MC_PLUGIN_CMD_MSG_LEN    96
#define MC_PLUGIN_ALIAS_MAX      4
#define MC_PLUGIN_ALIAS_LEN      48

// ---- plugin.yml permissions: 段 ----
#define MC_PLUGIN_PERM_MAX         32 // 每插件最多搬运的权限数
#define MC_PLUGIN_PERM_DEFAULT_LEN 16
#define MC_PLUGIN_PERM_DESC_LEN    96
#define MC_PLUGIN_PERM_CHILD_MAX   4
#define MC_PLUGIN_PERM_CHILD_LEN   48

// plugin.yml commands: 下的一条命令。
typedef struct mc_plugin_command {
    char     name[MC_PLUGIN_NAME_LEN];              // 命令名（键）
    char     description[MC_PLUGIN_CMD_DESC_LEN];
    char     usage[MC_PLUGIN_CMD_USAGE_LEN];
    char     permission[MC_PLUGIN_CMD_PERM_LEN];
    char     permission_message[MC_PLUGIN_CMD_MSG_LEN];
    char     aliases[MC_PLUGIN_ALIAS_MAX][MC_PLUGIN_ALIAS_LEN];
    uint32_t alias_count;
    uint32_t line;                                  // plugin.yml 行号（诊断）
} mc_plugin_command;

// plugin.yml permissions: 下的一条权限。
typedef struct mc_plugin_permission {
    char     name[MC_PLUGIN_NAME_LEN];              // 权限名（键）
    // "true" / "false" / "op" / "not op"（规范化文本；plugin.yml 未写时为空串）
    char     default_value[MC_PLUGIN_PERM_DEFAULT_LEN];
    char     description[MC_PLUGIN_PERM_DESC_LEN];
    char     children[MC_PLUGIN_PERM_CHILD_MAX][MC_PLUGIN_PERM_CHILD_LEN];
    uint32_t child_count;
    uint32_t line;                                  // plugin.yml 行号（诊断）
} mc_plugin_permission;

typedef struct mc_plugin_meta {
    char     name[MC_PLUGIN_NAME_LEN];        // plugin.yml: name
    char     version[MC_PLUGIN_VERSION_LEN];  // plugin.yml: version（去引号）
    char     main_class[MC_PLUGIN_MAIN_LEN];  // plugin.yml: main
    char     api_version[MC_PLUGIN_API_LEN];  // plugin.yml: api-version
    char     depend[MC_PLUGIN_DEPEND_MAX][MC_PLUGIN_DEPEND_LEN]; // plugin.yml: depend
    uint32_t depend_count;                    // <= MC_PLUGIN_DEPEND_MAX
    char     jar_path[MC_PLUGIN_PATH_LEN];    // 扫描到的 jar 路径（'/' 分隔）

    // plugin.yml commands: / permissions:（嵌套 map，C++ 已解好）
    mc_plugin_command    commands[MC_PLUGIN_CMD_MAX];
    uint32_t             command_count;       // 实际搬运条数
    uint32_t             command_total;       // plugin.yml 里出现的总数（> count 表示被截断）
    mc_plugin_permission permissions[MC_PLUGIN_PERM_MAX];
    uint32_t             permission_count;
    uint32_t             permission_total;

    char     error[MC_PLUGIN_ERROR_LEN];      // 空 = 解析成功
    char     warning[MC_PLUGIN_ERROR_LEN];    // 空 = 无告警（截断/重复键等，不致命）
} mc_plugin_meta;

// 解析单个 jar（用于自测 / 自定义扫描）。
// 成功返回 0，并把 jar_path 填好、error 置空；失败返回负值，error 写原因
// （jar_path 仍会填，便于定位）。注意：即使返回非 0，结构里已解析出的字段仍保留。
int mc_plugin_parse_jar(const char* jar_path, mc_plugin_meta* out);

// 扫目录下所有 *.jar（递归），解析 plugin.yml；返回**解析成功的数量**。
// 成功条目在前（out[0..返回值-1]），失败条目随后（若未超 max_out）。
int mc_plugin_scan_dir(const char* plugin_dir, mc_plugin_meta* out, int max_out);

// ----------------------------------------------------------------------------
//  扫描结果 → manifest 文本（task-123 / v2）：把 mc_plugin_scan_dir 的结果序列化
//  成内存字符串，由宿主经**环境变量**交给 Java 侧 PluginLoader（0 JNI、0 文件）。
//
//  为什么不落盘：宿主进程在受限 token 下对 plugins/ 可能只读（实测 ACL
//  "Access is denied"）；环境变量原子、无清理、无路径权限问题。
//
//  文本格式（UTF-8，行尾 '\n'；字段以 '|' 分隔，字段内的 '|'/CR/LF 替换为 '_'）：
//      # astrium-plugin-manifest v2
//      # source=<plugin_dir>
//      # entries=<解析成功数> failed=<失败数>
//      name|version|main|api|jar_path|depend1,depend2      <- 既有 6 字段行（不变）
//      c|pluginName|cmdName|description|usage|permission|permission-message|aliases
//      p|pluginName|permName|default|description|children
//      ...
//      !|jar_path|error
//  说明：
//   - 成功行**恰好 6 个字段**；api 可为空串；第 6 个字段为空串 = 无 depend；
//   - 命令行（首字段 `c`）**恰好 8 个字段**，aliases 以 ',' 分隔（无别名时为空串）；
//   - 权限行（首字段 `p`）**恰好 6 个字段**，children 以 ',' 分隔；子权限继承值
//     为 true 时只写名字，为 false 时写 `name=false`（默认 true）；
//   - **c|/p| 行的字段是纯 ASCII**：非 ASCII 字节（UTF-8）与 '%' 写成 `%XX`；
//     列表字段（aliases/children）里内容自带的 ',' 写成 `%2C` 以区别于分隔符
//     （原因：manifest 走 Windows 环境变量，_putenv_s 按 ANSI 代码页转换会吃掉
//     '|' 分隔符；实测中文描述会让 8 字段行变成 7 字段）。Java 侧
//     `PluginYmlManifest` 负责 %XX 解码；6 字段行保持原样（路径/名字按 ASCII 设计）；
//   - 失败行（坏 jar / plugin.yml 缺字段）首字段为 '!'，**恰好 3 个字段**；
//   - 读取方忽略空行与首字符为 '#' 的注释行；**未知行类型必须跳过**（向后兼容）；
//   - 每个成功插件行后紧跟该插件的 c|/p| 扩展行（顺序 = 命令/权限在 plugin.yml 的
//     出现顺序）；扩展行对旧消费者只是"未知行"，旧解析器忽略即可（v2 只增不改）；
//   - jar_path 为 '/' 分隔的 UTF-8 路径（与 mc_plugin_meta.jar_path 一致）；
//   - 最多处理 MC_PLUGIN_MANIFEST_MAX 个 jar；manifest 超过
//     MC_PLUGIN_MANIFEST_MAX_BYTES 字节 -> 明确失败（-4），不静默截断
//     （Windows 环境变量上限 32767，超了 _putenv_s 也会失败）。
//
//  返回 >= 0 = 写入 out_text 的字节数（不含终止 NUL；即使 0 个插件也写 header，故 > 0）；
//  负值 = 失败：-1 参数非法（含 out_text==nullptr）、-2 plugin_dir 不存在/不是目录、
//  -3 缓冲不足（out_text 在 cap>0 时写入"所需字节数"的十进制串便于诊断）、
//  -4 manifest 超过 MC_PLUGIN_MANIFEST_MAX_BYTES（避免环境变量静默失败）。
int mc_plugin_build_manifest(const char* plugin_dir, char* out_text, size_t cap);

// 调试辅助：同格式落盘（插到可写目录，如 build/plugin-manifest/manifest.txt）。
// **生产路径不要用**：受限 token 下 plugins/ 可能不可写，改用
// mc_plugin_build_manifest + 环境变量。返回 0 成功；-1 参数/-2 dir/-3 建父目录/-4 写文件。
int mc_plugin_write_manifest(const char* plugin_dir, const char* manifest_path);

#ifdef __cplusplus
}
#endif
