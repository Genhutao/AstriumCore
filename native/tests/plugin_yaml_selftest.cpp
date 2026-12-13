// ============================================================================
//  C++ 单元测试：native/src/plugin/yaml.{h,cpp} 的 plugin.yml YAML 子集解析器
//
//  覆盖：嵌套 map（任意深度）、行内列表、块列表、单/双引号与转义、注释、
//        多行字符串（| / >，含 -/+ chomping）、类型推断（bool/int/float/string/null）、
//        行内 map、紧凑 map 项（- key: value）、BOM、文档标记、深度上限、坏 YAML 行号报错。
//
//  构建（本机，MSVC）：
//    cmd /c "call <vsbt>\VC\Auxiliary\Build\vcvars64.bat && cl /nologo /std:c++20
//           /W4 /permissive- /utf-8 /EHsc native\tests\plugin_yaml_selftest.cpp
//           native\src\plugin\yaml.cpp /Fe:build\plugin-yaml-selftest.exe"
//  运行：build\plugin-yaml-selftest.exe   （退出码 0 = 全部 PASS）
//
//  说明：native/CMakeLists.txt 由架构冻结（不得改），因此本测试暂未进 ctest；
//        需要 lead 在 CMakeLists 里加 add_executable + add_test 才能纳入门禁。
// ============================================================================
#include "../src/plugin/yaml.h"

#include <stdio.h>
#include <string.h>

#include <string>

namespace {

int g_pass = 0;
int g_fail = 0;

void check(bool cond, const char* name, const char* detail) {
    if (cond) {
        ++g_pass;
        std::printf("[PASS] %s%s%s\n", name, (detail && *detail) ? " | " : "",
                    detail ? detail : "");
    } else {
        ++g_fail;
        std::printf("[FAIL] %s%s%s\n", name, (detail && *detail) ? " | " : "",
                    detail ? detail : "");
    }
}

// 便捷断言：节点文本 == 期望
void check_text(const mc_yaml_node* n, const char* expect, const char* name) {
    const char* got = mc_yaml_text(n);
    char detail[512];
    (void)snprintf(detail, sizeof(detail), "got=%s expect=%s", got ? got : "<null>",
                   expect ? expect : "<null>");
    check(got != nullptr && expect != nullptr && strcmp(got, expect) == 0, name, detail);
}

void check_type(const mc_yaml_node* n, int expect, const char* name) {
    char detail[128];
    (void)snprintf(detail, sizeof(detail), "got=%d expect=%d", mc_yaml_type(n), expect);
    check(mc_yaml_type(n) == expect, name, detail);
}

// 复杂 plugin.yml（覆盖所有支持的语法）
const char* kComplexYml =
    "# 复杂 plugin.yml（注释行）\n"
    "---\n"
    "name: ComplexPlugin          # 行尾注释（引号外）\n"
    "version: \"1.2.3\"            # 双引号\n"
    "main: 'com.example.Main'     # 单引号\n"
    "api-version: 1.21            # float 类型推断\n"
    "folia-supported: false       # bool 类型推断\n"
    "max-players: 100             # int 类型推断\n"
    "author: 'It''s me'           # 单引号内 '' 转义\n"
    "escaped: \"a\\tb\\nc\\\\d\\\"e\\u4e2d\"  # 双引号转义\n"
    "website: ''                  # 空字符串\n"
    "nullish: ~                   # null\n"
    "description: |              # 字面块\n"
    "  第一行\n"
    "  第二行 \"引号\" # 不是注释\n"
    "folded: >-                  # 折叠块（strip）\n"
    "  折叠 a\n"
    "  折叠 b\n"
    "  折叠 c\n"
    "commands:\n"
    "  foo:\n"
    "    description: \"foo 命令\"\n"
    "    usage: /foo <a>\n"
    "    permission: foo.use\n"
    "    permission-message: '没有权限'\n"
    "    aliases: [f, fo, \"f o\"]   # 行内列表\n"
    "  bar:\n"
    "    description: bar 命令\n"
    "    aliases:                  # 块列表\n"
    "      - b\n"
    "      - bb\n"
    "    hidden: true\n"
    "  baz:\n"
    "    description: 无参数\n"
    "permissions:\n"
    "  foo.use:\n"
    "    description: 使用 foo\n"
    "    default: true\n"
    "  foo.admin:\n"
    "    description: 管理 foo\n"
    "    default: op\n"
    "    children:\n"
    "      foo.use: true\n"
    "      foo.other: false\n"
    "  'quoted.perm':\n"
    "    default: 'not op'\n"
    "depend:\n"                     // 块列表与父键同缩进（Bukkit 常见）
    "- OtherPlugin\n"
    "- Foo\n"
    "nested:\n"
    "  level1:\n"
    "    level2:\n"
    "      level3:\n"
    "        a: 1\n"
    "        b: [x, y]\n"
    "  simpler: ok\n"
    "flow: {k1: v1, k2: 2, k3: [p, q]}\n"
    "list:\n"
    "  - name: n1\n"
    "    value: 1\n"
    "  - name: n2\n"
    "    value: 2\n";

void test_complex() {
    std::printf("---- 1) 复杂 plugin.yml 全语法 ----\n");
    static mc_yaml_doc doc;
    const int rc = mc_yaml_parse(kComplexYml, strlen(kComplexYml), &doc);
    char detail[512];
    (void)snprintf(detail, sizeof(detail), "rc=%d error='%s' warning='%s'", rc,
                   doc.error, doc.warning);
    check(rc == MC_YAML_OK, "parse complex yml", detail);
    if (rc != MC_YAML_OK) return;

    const mc_yaml_node* root = mc_yaml_root(&doc);
    check_type(root, MC_YAML_MAP, "root is map");

    // 顶层标量 + 类型推断
    check_text(mc_yaml_get(root, "name"), "ComplexPlugin", "name（行尾注释剥离）");
    check_type(mc_yaml_get(root, "version"), MC_YAML_STRING, "version 是引号字符串");
    check_text(mc_yaml_get(root, "version"), "1.2.3", "version 去双引号");
    check_text(mc_yaml_get(root, "main"), "com.example.Main", "main 去单引号");
    check_type(mc_yaml_get(root, "api-version"), MC_YAML_FLOAT, "api-version 推断 float");
    check_text(mc_yaml_get(root, "api-version"), "1.21", "api-version 文本保留源写法");
    check_type(mc_yaml_get(root, "folia-supported"), MC_YAML_BOOL,
               "folia-supported 推断 bool");
    check_text(mc_yaml_get(root, "folia-supported"), "false", "bool 规范化 false");
    check_type(mc_yaml_get(root, "max-players"), MC_YAML_INT, "max-players 推断 int");
    long long mol = 0;
    check(mc_yaml_int_value(mc_yaml_get(root, "max-players"), &mol) == 1 && mol == 100,
          "max-players int 值 == 100", nullptr);
    check_text(mc_yaml_get(root, "author"), "It's me", "单引号 '' 转义");
    check_text(mc_yaml_get(root, "escaped"), "a\tb\nc\\d\"e中", "双引号转义 \\t \\n \\\\ \\\" \\u");
    check_text(mc_yaml_get(root, "website"), "", "空字符串（引号）");
    check_type(mc_yaml_get(root, "nullish"), MC_YAML_NULL, "~ 推断 null");
    check(mc_yaml_text(mc_yaml_get(root, "nullish")) == nullptr, "null 文本为 nullptr",
          nullptr);

    // 多行块标量
    check_text(mc_yaml_get(root, "description"), "第一行\n第二行 \"引号\" # 不是注释\n",
               "字面块 | 保留换行/#/引号");
    check_text(mc_yaml_get(root, "folded"), "折叠 a 折叠 b 折叠 c",
               "折叠块 >- 折叠为空格且 strip 尾换行");

    // commands 嵌套 map
    const mc_yaml_node* commands = mc_yaml_get(root, "commands");
    check_type(commands, MC_YAML_MAP, "commands 是嵌套 map");
    check(mc_yaml_count(commands) == 3, "commands 有 3 条命令", nullptr);
    const mc_yaml_node* foo = mc_yaml_get(commands, "foo");
    check_text(mc_yaml_get(foo, "description"), "foo 命令", "commands.foo.description");
    check_text(mc_yaml_get(foo, "usage"), "/foo <a>", "commands.foo.usage");
    check_text(mc_yaml_get(foo, "permission"), "foo.use", "commands.foo.permission");
    check_text(mc_yaml_get(foo, "permission-message"), "没有权限",
               "commands.foo.permission-message");
    const mc_yaml_node* aliases = mc_yaml_get(foo, "aliases");
    check_type(aliases, MC_YAML_SEQ, "commands.foo.aliases 是列表");
    check(mc_yaml_count(aliases) == 3, "行内列表 3 项", nullptr);
    check_text(mc_yaml_child(aliases, 0), "f", "aliases[0]=f");
    check_text(mc_yaml_child(aliases, 1), "fo", "aliases[1]=fo");
    check_text(mc_yaml_child(aliases, 2), "f o", "aliases[2] 引号内逗号不被切分");
    const mc_yaml_node* bar = mc_yaml_get(commands, "bar");
    const mc_yaml_node* bar_aliases = mc_yaml_get(bar, "aliases");
    check_type(bar_aliases, MC_YAML_SEQ, "块列表是 SEQ");
    check(mc_yaml_count(bar_aliases) == 2, "块列表 2 项", nullptr);
    check_text(mc_yaml_child(bar_aliases, 0), "b", "块列表[0]=b");
    check_text(mc_yaml_child(bar_aliases, 1), "bb", "块列表[1]=bb");
    check_text(mc_yaml_get(bar, "hidden"), "true", "块列表后的同级键 hidden=true");
    check_text(mc_yaml_get(mc_yaml_get(commands, "baz"), "description"), "无参数",
               "commands.baz.description");

    // permissions
    const mc_yaml_node* perms = mc_yaml_get(root, "permissions");
    check_type(perms, MC_YAML_MAP, "permissions 是嵌套 map");
    check(mc_yaml_count(perms) == 3, "permissions 有 3 条", nullptr);
    const mc_yaml_node* p_use = mc_yaml_get(perms, "foo.use");
    check_type(mc_yaml_get(p_use, "default"), MC_YAML_BOOL, "permissions.default bool");
    check_text(mc_yaml_get(p_use, "default"), "true", "foo.use default=true");
    const mc_yaml_node* p_admin = mc_yaml_get(perms, "foo.admin");
    check_type(mc_yaml_get(p_admin, "default"), MC_YAML_STRING,
               "default: op 是字符串（不是 bool）");
    check_text(mc_yaml_get(p_admin, "default"), "op", "foo.admin default=op");
    const mc_yaml_node* children = mc_yaml_get(p_admin, "children");
    check_type(children, MC_YAML_MAP, "permissions.children 是嵌套 map");
    check(mc_yaml_count(children) == 2, "children 2 项", nullptr);
    check_text(mc_yaml_get(children, "foo.use"), "true", "children.foo.use=true");
    check_text(mc_yaml_get(children, "foo.other"), "false", "children.foo.other=false");
    check_text(mc_yaml_get(mc_yaml_get(perms, "quoted.perm"), "default"), "not op",
               "引号键 'quoted.perm' + 值 'not op'");

    // 同缩进块列表
    const mc_yaml_node* dep = mc_yaml_get(root, "depend");
    check_type(dep, MC_YAML_SEQ, "同缩进块列表 depend 是 SEQ");
    check(mc_yaml_count(dep) == 2, "depend 2 项", nullptr);
    check_text(mc_yaml_child(dep, 0), "OtherPlugin", "depend[0]");

    // 任意深度嵌套
    const mc_yaml_node* level1 = mc_yaml_get(mc_yaml_get(root, "nested"), "level1");
    const mc_yaml_node* level2 = mc_yaml_get(level1, "level2");
    const mc_yaml_node* level3 = mc_yaml_get(level2, "level3");
    check_type(level3, MC_YAML_MAP, "嵌套 3 层 map");
    check_type(mc_yaml_get(level3, "a"), MC_YAML_INT, "深层 a 是 int");
    check(mc_yaml_count(mc_yaml_get(level3, "b")) == 2, "深层 b 是 2 项列表", nullptr);
    check_text(mc_yaml_get(mc_yaml_get(root, "nested"), "simpler"), "ok",
               "深层同 map 的第二个键");

    // 行内 map
    const mc_yaml_node* flow = mc_yaml_get(root, "flow");
    check_type(flow, MC_YAML_MAP, "行内 map {..}");
    check_text(mc_yaml_get(flow, "k1"), "v1", "flow.k1");
    check_type(mc_yaml_get(flow, "k2"), MC_YAML_INT, "flow.k2 int");
    check(mc_yaml_count(mc_yaml_get(flow, "k3")) == 2, "flow.k3 行内列表 2 项", nullptr);

    // 序列中的紧凑 map 项
    const mc_yaml_node* list = mc_yaml_get(root, "list");
    check_type(list, MC_YAML_SEQ, "list 是 SEQ");
    check(mc_yaml_count(list) == 2, "list 2 项", nullptr);
    const mc_yaml_node* item0 = mc_yaml_child(list, 0);
    check_type(item0, MC_YAML_MAP, "紧凑 map 项是 map");
    check_text(mc_yaml_get(item0, "name"), "n1", "紧凑 map item0.name");
    check_text(mc_yaml_get(item0, "value"), "1", "紧凑 map item0.value");

    // 兼容查询
    const char* ver = mc_yaml_scalar(&doc, "version");
    check(ver != nullptr && strcmp(ver, "1.2.3") == 0, "旧接口 mc_yaml_scalar", nullptr);
    check(mc_yaml_item_count(&doc, "depend") == 2, "旧接口 mc_yaml_item_count", nullptr);
    const char* dep0 = mc_yaml_item(&doc, "depend", 0);
    check(dep0 != nullptr && strcmp(dep0, "OtherPlugin") == 0, "旧接口 mc_yaml_item",
          nullptr);
}

void test_depth_limit() {
    std::printf("---- 2) 深度超限明确报错 ----\n");
    std::string yml;
    for (int i = 0; i < 70; ++i) {
        yml.append((size_t)i * 2, ' ');
        yml += "k";
        yml += std::to_string(i);
        yml += ":\n";
    }
    yml.append(140, ' ');
    yml += "leaf: 1\n";
    static mc_yaml_doc doc;
    const int rc = mc_yaml_parse(yml.c_str(), yml.size(), &doc);
    char detail[512];
    (void)snprintf(detail, sizeof(detail), "rc=%d(expect %d) line=%u error='%s'", rc,
                   MC_YAML_ERR_DEPTH, (unsigned)doc.error_line, doc.error);
    check(rc == MC_YAML_ERR_DEPTH, "70 层嵌套 -> MC_YAML_ERR_DEPTH", detail);
    check(strstr(doc.error, "第 ") != nullptr && strstr(doc.error, "行") != nullptr,
          "深度错误带行号", doc.error);
    check(strstr(doc.error, "深度") != nullptr, "深度错误含'深度'说明", doc.error);
}

void test_bad_yaml() {
    std::printf("---- 3) 坏 YAML 带行号报错 ----\n");
    {
        static mc_yaml_doc doc;
        const char* bad = "name: Demo\nversion: \"1.0\nmain: X\n";
        const int rc = mc_yaml_parse(bad, strlen(bad), &doc);
        char detail[512];
        (void)snprintf(detail, sizeof(detail), "rc=%d line=%u error='%s'", rc,
                       (unsigned)doc.error_line, doc.error);
        check(rc == MC_YAML_ERR_SYNTAX && doc.error_line == 2,
              "未闭合双引号 -> 第 2 行报错", detail);
    }
    {
        static mc_yaml_doc doc;
        const char* bad = "name: Demo\n\tversion: 1\n";
        const int rc = mc_yaml_parse(bad, strlen(bad), &doc);
        char detail[512];
        (void)snprintf(detail, sizeof(detail), "rc=%d line=%u error='%s'", rc,
                       (unsigned)doc.error_line, doc.error);
        check(rc == MC_YAML_ERR_SYNTAX && doc.error_line == 2, "TAB 缩进 -> 第 2 行报错",
              detail);
    }
    {
        static mc_yaml_doc doc;
        const char* bad = "name: Demo\ncommands:\n  foo: bar\n  baz\n";
        const int rc = mc_yaml_parse(bad, strlen(bad), &doc);
        char detail[512];
        (void)snprintf(detail, sizeof(detail), "rc=%d line=%u error='%s'", rc,
                       (unsigned)doc.error_line, doc.error);
        check(rc == MC_YAML_ERR_SYNTAX && doc.error_line == 4,
              "嵌套 map 内缺 ':' -> 第 4 行报错", detail);
    }
    {
        static mc_yaml_doc doc;
        const char* bad = "name: Demo\ndepend: [A, B\n";
        const int rc = mc_yaml_parse(bad, strlen(bad), &doc);
        char detail[512];
        (void)snprintf(detail, sizeof(detail), "rc=%d line=%u error='%s'", rc,
                       (unsigned)doc.error_line, doc.error);
        check(rc == MC_YAML_ERR_SYNTAX && doc.error_line == 2,
              "行内列表缺 ']' -> 第 2 行报错", detail);
    }
    {
        static mc_yaml_doc doc;
        const char* bad = "name: Demo\nx: *alias\n";
        const int rc = mc_yaml_parse(bad, strlen(bad), &doc);
        char detail[512];
        (void)snprintf(detail, sizeof(detail), "rc=%d line=%u error='%s'", rc,
                       (unsigned)doc.error_line, doc.error);
        check(rc == MC_YAML_ERR_SYNTAX && doc.error_line == 2,
              "YAML 别名 *alias -> 第 2 行明确报错（拒绝猜测）", detail);
    }
    {
        static mc_yaml_doc doc;
        const char* empty = "# only comments\n\n";
        const int rc = mc_yaml_parse(empty, strlen(empty), &doc);
        check(rc == MC_YAML_ERR_SYNTAX, "空文档（只有注释）-> ERR_SYNTAX", doc.error);
    }
}

void test_bom_and_markers() {
    std::printf("---- 4) BOM / 文档标记 / CRLF ----\n");
    const char* with_bom = "\xEF\xBB\xBFname: BomPlugin\r\nversion: '1.0'\r\n";
    static mc_yaml_doc doc;
    const int rc = mc_yaml_parse(with_bom, strlen(with_bom), &doc);
    char detail[512];
    (void)snprintf(detail, sizeof(detail), "rc=%d error='%s'", rc, doc.error);
    check(rc == MC_YAML_OK, "UTF-8 BOM + CRLF 可解析", detail);
    check_text(mc_yaml_get(mc_yaml_root(&doc), "name"), "BomPlugin", "BOM 后 name 正确");
    check_text(mc_yaml_get(mc_yaml_root(&doc), "version"), "1.0", "CRLF 行尾正确处理");

    const char* quoted_key = "'commands':\n  'foo.bar':\n    description: x\n";
    static mc_yaml_doc doc2;
    const int rc2 = mc_yaml_parse(quoted_key, strlen(quoted_key), &doc2);
    check(rc2 == MC_YAML_OK, "引号键可解析", doc2.error);
    const mc_yaml_node* cmds = mc_yaml_get(mc_yaml_root(&doc2), "commands");
    check(cmds != nullptr && mc_yaml_get(cmds, "foo.bar") != nullptr,
          "引号键 'commands'/'foo.bar' 去引号后可查", nullptr);
}

} // namespace

int main() {
    std::printf("==== plugin.yml YAML 子集解析器单元测试 ====\n");
    test_complex();
    test_depth_limit();
    test_bad_yaml();
    test_bom_and_markers();
    std::printf("==== 合计: PASS=%d FAIL=%d ====\n", g_pass, g_fail);
    if (g_fail != 0) {
        std::printf("RESULT: FAIL\n");
        return 1;
    }
    std::printf("RESULT: PASS (%d/%d)\n", g_pass, g_pass);
    return 0;
}
