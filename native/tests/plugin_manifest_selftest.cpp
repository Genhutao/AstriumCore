// ============================================================================
//  C++ 单元测试：native/src/plugin/discovery.{h,cpp} 的 manifest v2 序列化
//
//  覆盖：
//   1) mc_plugin_scan_dir 能把 plugin.yml 的 commands:/permissions: 搬进 mc_plugin_meta
//      （嵌套 map / aliases 行内列表 / children）；
//   2) mc_plugin_build_manifest 输出 v2 文本：既有 6 字段行保持不变，新增 c|/p| 行；
//   3) 打印 manifest **原文**（判据要求"贴原文"）；
//   4) 断言字段数正确（6 字段行 = 6、c| = 8、p| = 6）、header v2、行数与 meta 计数一致。
//
//  构建（本机，MSVC）见 build/plugin-yaml-selftest/run-manifest.bat
//  运行：plugin-manifest-selftest.exe  <plugins 目录>（默认 "plugins"）
// ============================================================================
#include "../src/plugin/discovery.h"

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

int count_fields(const char* line, size_t len) {
    int n = 1;
    for (size_t i = 0; i < len; ++i) {
        if (line[i] == '|') ++n;
    }
    return n;
}

bool starts_with(const char* line, size_t len, const char* prefix) {
    const size_t p = strlen(prefix);
    return len >= p && memcmp(line, prefix, p) == 0;
}

} // namespace

int main(int argc, char** argv) {
    const char* dir = (argc > 1) ? argv[1] : "plugins";
    std::printf("==== manifest v2 序列化单元测试（dir=%s）====\n", dir);

    // ---- 1) 扫描：验证 commands/permissions 已由 C++ 解析 ----
    static mc_plugin_meta metas[16];
    const int ok = mc_plugin_scan_dir(dir, metas, 16);
    std::printf("[scan] dir=%s 解析成功=%d\n", dir, ok);
    unsigned total_cmds = 0;
    unsigned total_perms = 0;
    for (int i = 0; i < ok; ++i) {
        const mc_plugin_meta& m = metas[i];
        total_cmds += m.command_count;
        total_perms += m.permission_count;
        std::printf("[scan] plugin=%s cmd=%u/%u perm=%u/%u warning='%s'\n", m.name,
                    (unsigned)m.command_count, (unsigned)m.command_total,
                    (unsigned)m.permission_count, (unsigned)m.permission_total,
                    m.warning);
        for (uint32_t c = 0; c < m.command_count; ++c) {
            const mc_plugin_command& cmd = m.commands[c];
            std::printf("[scan]   cmd=%s desc='%s' usage='%s' perm='%s' aliases=%u",
                        cmd.name, cmd.description, cmd.usage, cmd.permission,
                        (unsigned)cmd.alias_count);
            for (uint32_t a = 0; a < cmd.alias_count; ++a) {
                std::printf(",%s", cmd.aliases[a]);
            }
            std::printf("\n");
        }
        for (uint32_t p = 0; p < m.permission_count; ++p) {
            const mc_plugin_permission& perm = m.permissions[p];
            std::printf("[scan]   perm=%s default='%s' children=%u",
                        perm.name, perm.default_value, (unsigned)perm.child_count);
            for (uint32_t c = 0; c < perm.child_count; ++c) {
                std::printf(",%s", perm.children[c]);
            }
            std::printf("\n");
        }
    }
    char detail[256];
    (void)snprintf(detail, sizeof(detail), "成功=%d 命令合计=%u 权限合计=%u", ok,
                   total_cmds, total_perms);
    check(ok > 0, "扫描到插件", detail);
    check(total_cmds > 0, "C++ 解析出 commands 段", detail);
    check(total_perms > 0, "C++ 解析出 permissions 段", detail);

    // ---- 2) manifest 原文 ----
    static char buf[65536];
    const int n = mc_plugin_build_manifest(dir, buf, sizeof(buf));
    (void)snprintf(detail, sizeof(detail), "bytes=%d", n);
    check(n > 0, "mc_plugin_build_manifest 成功", detail);
    if (n <= 0) {
        std::printf("RESULT: FAIL\n");
        return 1;
    }
    std::printf("---- manifest 原文（%d 字节）----\n", n);
    (void)fwrite(buf, 1, (size_t)n, stdout);
    std::printf("---- manifest 原文结束 ----\n");

    // 可选：把 manifest 原文落盘（供 Java 侧兼容性测试用）。
    if (argc > 2 && argv[2] != nullptr && *argv[2]) {
        if (std::FILE* f = std::fopen(argv[2], "wb")) {
            const size_t written = std::fwrite(buf, 1, (size_t)n, f);
            std::fclose(f);
            std::printf("[manifest] wrote %u bytes -> %s\n", (unsigned)written, argv[2]);
        }
    }

    // ---- 3) 逐行断言 ----
    const std::string text(buf, (size_t)n);
    int entry_rows = 0;
    int command_rows = 0;
    int permission_rows = 0;
    int failure_rows = 0;
    int bad_field_rows = 0;
    size_t pos = 0;
    while (pos < text.size()) {
        size_t end = text.find('\n', pos);
        if (end == std::string::npos) end = text.size();
        const char* line = text.data() + pos;
        const size_t len = end - pos;
        pos = end + 1;
        if (len == 0 || line[0] == '#') continue;
        if (starts_with(line, len, "c|")) {
            ++command_rows;
            if (count_fields(line, len) != 8) ++bad_field_rows;
        } else if (starts_with(line, len, "p|")) {
            ++permission_rows;
            if (count_fields(line, len) != 6) ++bad_field_rows;
        } else if (starts_with(line, len, "!|")) {
            ++failure_rows;
            if (count_fields(line, len) != 3) ++bad_field_rows;
        } else {
            ++entry_rows;
            if (count_fields(line, len) != 6) ++bad_field_rows;
        }
    }
    (void)snprintf(detail, sizeof(detail), "entry=%d c=%d p=%d fail=%d", entry_rows,
                   command_rows, permission_rows, failure_rows);
    check(starts_with(buf, text.size(), "# astrium-plugin-manifest v2"),
          "header 是 v2", buf);
    check(entry_rows == ok, "6 字段条目行数 == 解析成功数", detail);
    check((unsigned)command_rows == total_cmds, "c| 行数 == 命令总数", detail);
    check((unsigned)permission_rows == total_perms, "p| 行数 == 权限总数", detail);
    (void)snprintf(detail, sizeof(detail), "bad_field_rows=%d", bad_field_rows);
    check(bad_field_rows == 0, "所有行字段数正确（6/8/6/3）", detail);

    std::printf("==== 合计: PASS=%d FAIL=%d ====\n", g_pass, g_fail);
    if (g_fail != 0) {
        std::printf("RESULT: FAIL\n");
        return 1;
    }
    std::printf("RESULT: PASS (%d/%d)\n", g_pass, g_pass);
    return 0;
}
