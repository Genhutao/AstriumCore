// ============================================================================
//  插件生态 P1：plugins 目录扫描 + plugin.yml 元数据提取实现
//  见 discovery.h 顶部说明。zip/yaml 的错误信息会带进 meta.error，便于上层
//  一眼看出是"坏 jar"还是"plugin.yml 缺字段"。
//
//  v2（本轮）：plugin.yml 的 commands: / permissions: 嵌套 map 也由 C++ 解好并
//  序列化进 manifest（c| / p| 行），Java 侧只消费 manifest，不再自己解 YAML。
// ============================================================================
#include "discovery.h"

#include "yaml.h"
#include "zip.h"

#include <algorithm>
#include <charconv>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <memory>
#include <new>
#include <string>
#include <system_error>
#include <utility>
#include <vector>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

namespace {

// plugin.yml 大小上限：正常 < 64 KiB；超出直接拒绝，避免恶意 jar 逼出大分配。
constexpr size_t kMaxPluginYmlBytes = 256u * 1024u;

void set_error(mc_plugin_meta* m, const char* fmt, ...) {
    if (!m) return;
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(m->error, sizeof(m->error), fmt, ap);
    va_end(ap);
}

void set_warning(mc_plugin_meta* m, const char* fmt, ...) {
    if (!m) return;
    if (m->warning[0] != '\0') return; // 只留第一个告警
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(m->warning, sizeof(m->warning), fmt, ap);
    va_end(ap);
}

void copy_trunc(char* dst, size_t cap, const char* src) {
    if (!dst || cap == 0) return;
    const size_t n = src ? strlen(src) : 0u;
    const size_t k = (n < cap - 1) ? n : cap - 1;
    if (k > 0) memcpy(dst, src, k);
    dst[k] = '\0';
}

// 从 YAML 节点拷文本（节点不存在 / 非标量 -> 空串）。
void copy_yaml_text(char* dst, size_t cap, const mc_yaml_node* node) {
    const char* t = mc_yaml_text(node);
    copy_trunc(dst, cap, t ? t : "");
}

// UTF-8 字节 -> std::filesystem::path（Windows 上转 UTF-16，避免 ANSI 代码页丢字符）。
std::filesystem::path path_from_utf8(const char* utf8) {
    if (!utf8) return std::filesystem::path();
#ifdef _WIN32
    const int need = ::MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, utf8, -1,
                                           nullptr, 0);
    if (need > 0) {
        // 先按"含终止符"的长度分配，转换后减去终止符——避免 off-by-one 的宽字符缓冲。
        std::wstring wide((size_t)need, L'\0');
        const int got = ::MultiByteToWideChar(CP_UTF8, 0, utf8, -1, wide.data(), need);
        if (got > 0) {
            wide.resize((size_t)got - 1u);
            return std::filesystem::path(wide);
        }
    }
    return std::filesystem::path(utf8);
#else
    // POSIX 原生路径即 UTF-8 字节。
    return std::filesystem::path(utf8);
#endif
}

// std::filesystem::path -> UTF-8 字符串（'/' 分隔）。
std::string path_to_utf8(const std::filesystem::path& p) {
    const std::u8string u8 = p.generic_u8string();
    return std::string(reinterpret_cast<const char*>(u8.data()), u8.size());
}

bool has_jar_extension(const std::filesystem::path& p) {
    const std::filesystem::path ext = p.extension();
    if (ext.empty()) return false;
    const std::u8string u8 = ext.generic_u8string();
    if (u8.size() != 4) return false; // ".jar"
    char c[4];
    for (size_t i = 0; i < 4; ++i) {
        char ch = (char)u8[i];
        if (ch >= 'A' && ch <= 'Z') ch = (char)(ch - 'A' + 'a');
        c[i] = ch;
    }
    return c[0] == '.' && c[1] == 'j' && c[2] == 'a' && c[3] == 'r';
}

// ---------------------------------------------------------------- plugin.yml 段提取

// commands: 每条命令的 aliases（行内列表 / 块列表 / 单个标量都接受）。
void extract_aliases(const mc_yaml_node* cmd, mc_plugin_command* out) {
    const mc_yaml_node* aliases = mc_yaml_get(cmd, "aliases");
    if (!aliases) return;
    if (mc_yaml_type(aliases) == MC_YAML_SEQ) {
        for (const mc_yaml_node* a = aliases->first_child; a; a = a->next_sibling) {
            if (out->alias_count >= (uint32_t)MC_PLUGIN_ALIAS_MAX) break;
            const char* t = mc_yaml_text(a);
            if (!t || !*t) continue;
            copy_trunc(out->aliases[out->alias_count], MC_PLUGIN_ALIAS_LEN, t);
            ++out->alias_count;
        }
        return;
    }
    if (const char* only = mc_yaml_text(aliases)) {
        if (*only) {
            copy_trunc(out->aliases[0], MC_PLUGIN_ALIAS_LEN, only);
            out->alias_count = 1;
        }
    }
}

// permissions: 每条权限的 children（map -> 名字[+继承值]；列表 -> 名字）。
void extract_children(const mc_yaml_node* perm, mc_plugin_permission* out) {
    const mc_yaml_node* children = mc_yaml_get(perm, "children");
    if (!children) return;
    if (mc_yaml_type(children) == MC_YAML_MAP) {
        for (const mc_yaml_node* c = children->first_child; c; c = c->next_sibling) {
            if (out->child_count >= (uint32_t)MC_PLUGIN_PERM_CHILD_MAX) break;
            if (!c->key[0]) continue;
            int inherit = 1;
            const bool has_bool = mc_yaml_bool_value(c, &inherit) == 1;
            char buf[MC_PLUGIN_PERM_CHILD_LEN];
            if (has_bool && inherit == 0) {
                (void)snprintf(buf, sizeof(buf), "%s=false", c->key);
            } else {
                copy_trunc(buf, sizeof(buf), c->key);
            }
            copy_trunc(out->children[out->child_count], MC_PLUGIN_PERM_CHILD_LEN, buf);
            ++out->child_count;
        }
        return;
    }
    if (mc_yaml_type(children) == MC_YAML_SEQ) {
        for (const mc_yaml_node* c = children->first_child; c; c = c->next_sibling) {
            if (out->child_count >= (uint32_t)MC_PLUGIN_PERM_CHILD_MAX) break;
            const char* t = mc_yaml_text(c);
            if (!t || !*t) continue;
            copy_trunc(out->children[out->child_count], MC_PLUGIN_PERM_CHILD_LEN, t);
            ++out->child_count;
        }
    }
}

// 把 commands: 段搬进 meta。返回 false = 结构非法（meta->error 已写）。
bool extract_commands(const mc_yaml_node* root, mc_plugin_meta* m) {
    const mc_yaml_node* cmds = mc_yaml_get(root, "commands");
    if (!cmds) return true;
    if (mc_yaml_type(cmds) != MC_YAML_MAP) {
        set_error(m, "plugin.yml 第 %u 行: 'commands' 必须是 map（实际类型 %d）",
                  (unsigned)cmds->line, mc_yaml_type(cmds));
        return false;
    }
    uint32_t total = 0;
    for (const mc_yaml_node* c = cmds->first_child; c; c = c->next_sibling) {
        ++total;
        if (m->command_count >= (uint32_t)MC_PLUGIN_CMD_MAX) continue;
        mc_plugin_command* cmd = &m->commands[m->command_count];
        memset(cmd, 0, sizeof(*cmd));
        copy_trunc(cmd->name, sizeof(cmd->name), c->key);
        cmd->line = c->line;
        if (mc_yaml_type(c) == MC_YAML_MAP) {
            copy_yaml_text(cmd->description, sizeof(cmd->description),
                           mc_yaml_get(c, "description"));
            copy_yaml_text(cmd->usage, sizeof(cmd->usage),
                           mc_yaml_get(c, "usage"));
            copy_yaml_text(cmd->permission, sizeof(cmd->permission),
                           mc_yaml_get(c, "permission"));
            copy_yaml_text(cmd->permission_message, sizeof(cmd->permission_message),
                           mc_yaml_get(c, "permission-message"));
            extract_aliases(c, cmd);
        } else if (mc_yaml_type(c) != MC_YAML_NULL) {
            // Bukkit 的 commands 条目必须是 map；这里宽松保留命令名并告警
            // （不静默丢数据，也不因一个坏条目让整个插件加载失败）。
            set_warning(m, "plugin.yml 第 %u 行: 命令 '%s' 不是 map，只保留命令名",
                        (unsigned)c->line, c->key);
        }
        ++m->command_count;
    }
    m->command_total = total;
    if (total > m->command_count) {
        set_warning(m,
                    "plugin.yml: commands 共 %u 条，超过 C++ 搬运上限 %d 条（已截断）",
                    (unsigned)total, (int)MC_PLUGIN_CMD_MAX);
    }
    return true;
}

// 把 permissions: 段搬进 meta。返回 false = 结构非法（meta->error 已写）。
bool extract_permissions(const mc_yaml_node* root, mc_plugin_meta* m,
                         const char* descriptor = "plugin.yml") {
    const mc_yaml_node* perms = mc_yaml_get(root, "permissions");
    if (!perms) return true;
    if (mc_yaml_type(perms) != MC_YAML_MAP) {
        set_error(m, "%s: 'permissions' must be a map (line %u)",
                  descriptor, (unsigned)perms->line);
        return false;
    }
    uint32_t total = 0;
    for (const mc_yaml_node* p = perms->first_child; p; p = p->next_sibling) {
        ++total;
        if (m->permission_count >= (uint32_t)MC_PLUGIN_PERM_MAX) continue;
        mc_plugin_permission* perm = &m->permissions[m->permission_count];
        memset(perm, 0, sizeof(*perm));
        copy_trunc(perm->name, sizeof(perm->name), p->key);
        perm->line = p->line;
        if (mc_yaml_type(p) == MC_YAML_MAP) {
            // default 可能是 bool（true/false）也可能是字符串（op / not op）：
            // mc_yaml_text 对两者都返回规范化文本，Java 侧按 PermissionDefault 解析。
            copy_yaml_text(perm->default_value, sizeof(perm->default_value),
                           mc_yaml_get(p, "default"));
            copy_yaml_text(perm->description, sizeof(perm->description),
                           mc_yaml_get(p, "description"));
            extract_children(p, perm);
        } else if (mc_yaml_type(p) != MC_YAML_NULL) {
            set_warning(m, "plugin.yml 第 %u 行: 权限 '%s' 不是 map，只保留权限名",
                        (unsigned)p->line, p->key);
        }
        ++m->permission_count;
    }
    m->permission_total = total;
    if (total > m->permission_count) {
        set_warning(m,
                    "plugin.yml: permissions 共 %u 条，超过 C++ 搬运上限 %d 条（已截断）",
                    (unsigned)total, (int)MC_PLUGIN_PERM_MAX);
    }
    return true;
}

// PaperPluginMeta 的必填项和运行时能力独立于 Bukkit plugin.yml。
bool read_paper_field(const mc_yaml_node* root, const char* key, char* dst, size_t cap,
                      mc_plugin_meta* out) {
    const char* value = mc_yaml_text(mc_yaml_get(root, key));
    if (!value || !*value) {
        set_error(out, "paper-plugin.yml: missing or invalid required key '%s'", key);
        return false;
    }
    const size_t len = strlen(value);
    if (len >= cap || value[0] == ' ' || value[len - 1] == ' ' ||
        strpbrk(value, "|\r\n\t")) {
        set_error(out, "paper-plugin.yml: invalid or too long value for '%s'", key);
        return false;
    }
    copy_trunc(dst, cap, value);
    return true;
}

// 归档 ApiVersion 接受 major.minor[.patch]，PaperPluginMeta 要求 >= 1.19。
bool parse_paper_api_version(mc_plugin_meta* out) {
    int version[3]{};
    const char* next = out->api_version;
    const char* end = next + strlen(next);
    int count = 0;
    while (next < end && count < 3) {
        const auto parsed = std::from_chars(next, end, version[count]);
        if (parsed.ec != std::errc() || version[count] < 0) break;
        ++count;
        if (parsed.ptr == end) {
            if (count < 2 || version[0] < 1 || (version[0] == 1 && version[1] < 19)) break;
            const int size = snprintf(out->api_version, sizeof(out->api_version), "%d.%d.%d",
                                      version[0], version[1], version[2]);
            if (size > 0 && static_cast<size_t>(size) < sizeof(out->api_version)) return true;
            break;
        }
        if (*parsed.ptr != '.') break;
        next = parsed.ptr + 1;
    }
    set_error(out, "paper-plugin.yml: 'api-version' must be major.minor[.patch] and at least 1.19");
    return false;
}

bool ascii_iequals(const char* a, const char* b) {
    if (!a) return false;
    for (; *a && *b; ++a, ++b) {
        const char lower = (*a >= 'A' && *a <= 'Z') ? static_cast<char>(*a - 'A' + 'a') : *a;
        if (lower != *b) return false;
    }
    return *a == *b;
}

bool validate_paper_identity(const mc_plugin_meta* meta) {
    if (strspn(meta->name, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_.-")
        != strlen(meta->name)) return false;
    for (const char* reserved : {"bukkit", "minecraft", "mojang", "spigot", "paper"}) {
        if (ascii_iequals(meta->name, reserved)) return false;
    }
    return true;
}

// 一个已声明的运行时特性必须兑现。普通 Bukkit depend 只覆盖加载顺序和
// 存在性，无法表达 Paper 的 bootstrap/server、load、required 和 join-classpath。
bool unsupported_paper_field(mc_plugin_meta* out, const char* key) {
    set_error(out, "paper-plugin.yml: '%s' is unsupported by this runtime", key);
    return false;
}

bool validate_paper_runtime_fields(const mc_yaml_node* root, mc_plugin_meta* out) {
    for (const char* key : {"bootstrapper", "loader", "defaultPerm"}) {
        if (mc_yaml_type(mc_yaml_get(root, key)) != MC_YAML_NULL) {
            return unsupported_paper_field(out, key);
        }
    }
    // 包括 LegacyPaperMeta 迁移项和可能误写进 Paper 描述符的 Bukkit 依赖。
    for (const char* key : {"depend", "softdepend", "load-before", "load-after", "loadbefore",
                            "loadAfter", "loadBefore", "provides", "libraries"}) {
        const mc_yaml_node* node = mc_yaml_get(root, key);
        if (mc_yaml_type(node) != MC_YAML_NULL &&
            (mc_yaml_type(node) != MC_YAML_SEQ || mc_yaml_count(node) != 0)) {
            return unsupported_paper_field(out, key);
        }
    }
    const mc_yaml_node* dependencies = mc_yaml_get(root, "dependencies");
    if (mc_yaml_type(dependencies) != MC_YAML_NULL) {
        if (mc_yaml_type(dependencies) != MC_YAML_MAP) {
            // 旧版 Paper 的空 dependencies: [] 也没有运行时影响。
            if (mc_yaml_type(dependencies) != MC_YAML_SEQ || mc_yaml_count(dependencies) != 0) {
                return unsupported_paper_field(out, "dependencies");
            }
        } else {
            for (const mc_yaml_node* phase = dependencies->first_child; phase; phase = phase->next_sibling) {
                const char* key = phase->key;
                if ((strcmp(key, "bootstrap") != 0 && strcmp(key, "server") != 0) ||
                    mc_yaml_type(phase) != MC_YAML_MAP || mc_yaml_count(phase) != 0) {
                    set_error(out, "paper-plugin.yml: 'dependencies.%s' is unsupported by this runtime", key);
                    return false;
                }
            }
        }
    }
    const mc_yaml_node* access = mc_yaml_get(root, "has-open-classloader");
    if (mc_yaml_type(access) != MC_YAML_NULL) {
        int open = 0;
        if (!mc_yaml_bool_value(access, &open) || open) {
            return unsupported_paper_field(out, "has-open-classloader");
        }
    }
    const mc_yaml_node* load = mc_yaml_get(root, "load");
    if (mc_yaml_type(load) != MC_YAML_NULL && !ascii_iequals(mc_yaml_text(load), "postworld")) {
        return unsupported_paper_field(out, "load");
    }
    return true;
}

bool extract_paper_meta(const mc_yaml_node* root, mc_plugin_meta* out) {
    if (!read_paper_field(root, "name", out->name, sizeof(out->name), out) ||
        !read_paper_field(root, "version", out->version, sizeof(out->version), out) ||
        !read_paper_field(root, "main", out->main_class, sizeof(out->main_class), out) ||
        !read_paper_field(root, "api-version", out->api_version, sizeof(out->api_version), out) ||
        !parse_paper_api_version(out)) return false;
    if (!validate_paper_identity(out)) {
        set_error(out, "paper-plugin.yml: invalid or reserved plugin name '%s'", out->name);
        return false;
    }
    for (const char* ns : {"net.minecraft.", "org.bukkit.", "io.papermc.paper.", "com.destroystokoyo.paper."}) {
        if (strncmp(out->main_class, ns, strlen(ns)) == 0) {
            set_error(out, "paper-plugin.yml: invalid namespace for 'main'");
            return false;
        }
    }
    if (!validate_paper_runtime_fields(root, out)) return false;
    // PaperPluginMeta 没有 commands 描述符字段。权限复用公共 manifest 路径。
    return extract_permissions(root, out, "paper-plugin.yml");
}

} // namespace

// ---------------------------------------------------------------- 单 jar 解析

int mc_plugin_parse_jar(const char* jar_path, mc_plugin_meta* out) {
    if (!out) return -1;
    memset(out, 0, sizeof(*out));
    if (!jar_path || !*jar_path) {
        set_error(out, "empty jar path");
        return -1;
    }
    copy_trunc(out->jar_path, sizeof(out->jar_path), jar_path);

    mc_zip zip;
    int rc = mc_zip_open_file(&zip, jar_path);
    if (rc != MC_ZIP_OK) {
        set_error(out, "zip open failed: %s", mc_zip_error(&zip));
        mc_zip_close(&zip);
        return rc;
    }

    // Paper's PluginFileType.guessType checks PAPER before SPIGOT, even for an invalid Paper file.
    const mc_zip_entry* entry = mc_zip_find(&zip, "paper-plugin.yml");
    const bool paper = entry != nullptr;
    const char* descriptor = paper ? "paper-plugin.yml" : "plugin.yml";
    if (!entry) entry = mc_zip_find(&zip, descriptor);
    if (!entry) {
        set_error(out, "paper-plugin.yml or plugin.yml not found in jar root");
        mc_zip_close(&zip);
        return -2;
    }
    if (entry->flags & 0x0001u) {
        set_error(out, "%s is encrypted (unsupported)", descriptor);
        mc_zip_close(&zip);
        return -3;
    }
    if (entry->uncompressed_size == 0) {
        set_error(out, "%s is empty", descriptor);
        mc_zip_close(&zip);
        return -4;
    }
    if (entry->uncompressed_size > kMaxPluginYmlBytes) {
        set_error(out, "%s too large (%u bytes)", descriptor,
                  (unsigned)entry->uncompressed_size);
        mc_zip_close(&zip);
        return -5;
    }

    std::vector<char> text;
    size_t got = 0;
    try {
        text.resize((size_t)entry->uncompressed_size + 1u, '\0');
    } catch (...) {
        set_error(out, "out of memory reading %s", descriptor);
        mc_zip_close(&zip);
        return -6;
    }
    rc = mc_zip_extract(&zip, entry, text.data(), (size_t)entry->uncompressed_size,
                        &got);
    if (rc != MC_ZIP_OK) {
        set_error(out, "%s extract failed: %s", descriptor, mc_zip_error(&zip));
        mc_zip_close(&zip);
        return rc;
    }
    text[got] = '\0';
    mc_zip_close(&zip);

    // mc_yaml_doc 约 300 KiB：必须堆分配（不能放栈上，避免深调用链栈溢出）。
    std::unique_ptr<mc_yaml_doc> doc(new (std::nothrow) mc_yaml_doc());
    if (!doc) {
        set_error(out, "out of memory for yaml doc (%u bytes)",
                  (unsigned)sizeof(mc_yaml_doc));
        return -6;
    }
    const int yr = mc_yaml_parse(text.data(), got, doc.get());
    if (yr != MC_YAML_OK) {
        set_error(out, "%s parse failed: %s", descriptor,
                  doc->error[0] ? doc->error : "syntax error");
        return -7;
    }
    if (doc->warning[0]) {
        if (paper) {
            // A duplicate or unsupported YAML construct may hide a runtime declaration.
            set_error(out, "paper-plugin.yml: ambiguous or unsupported YAML at line %u",
                      (unsigned)doc->warning_line);
            return -7;
        }
        copy_trunc(out->warning, sizeof(out->warning), doc->warning);
    }

    const mc_yaml_node* root = mc_yaml_root(doc.get());
    if (!root || mc_yaml_type(root) != MC_YAML_MAP) {
        set_error(out, "%s: root must be a map (actual type %d)", descriptor, mc_yaml_type(root));
        return -11;
    }
    if (paper) return extract_paper_meta(root, out) ? 0 : -14;

    if (const char* v = mc_yaml_scalar(doc.get(), "name")) {
        copy_trunc(out->name, sizeof(out->name), v);
    }
    if (const char* v = mc_yaml_scalar(doc.get(), "version")) {
        copy_trunc(out->version, sizeof(out->version), v);
    }
    if (const char* v = mc_yaml_scalar(doc.get(), "main")) {
        copy_trunc(out->main_class, sizeof(out->main_class), v);
    }
    if (const char* v = mc_yaml_scalar(doc.get(), "api-version")) {
        copy_trunc(out->api_version, sizeof(out->api_version), v);
    }

    // depend：优先取列表；个别 jar 写成标量时宽松当作 1 项。
    uint32_t nd = mc_yaml_item_count(doc.get(), "depend");
    if (nd > (uint32_t)MC_PLUGIN_DEPEND_MAX) nd = (uint32_t)MC_PLUGIN_DEPEND_MAX;
    for (uint32_t i = 0; i < nd; ++i) {
        const char* it = mc_yaml_item(doc.get(), "depend", i);
        if (it) copy_trunc(out->depend[i], sizeof(out->depend[0]), it);
    }
    out->depend_count = nd;
    if (nd == 0) {
        if (const char* only = mc_yaml_scalar(doc.get(), "depend")) {
            copy_trunc(out->depend[0], sizeof(out->depend[0]), only);
            out->depend_count = 1;
        }
    }

    // commands: / permissions:（本轮新增：C++ 完整解析嵌套 map）
    if (!extract_commands(root, out)) return -12;
    if (!extract_permissions(root, out)) return -13;

    // 必备字段（Bukkit 的 loader 同样要求这三项）。
    if (!out->name[0]) {
        set_error(out, "plugin.yml: missing required key 'name'");
        return -8;
    }
    if (!out->version[0]) {
        set_error(out, "plugin.yml: missing required key 'version'");
        return -9;
    }
    if (!out->main_class[0]) {
        set_error(out, "plugin.yml: missing required key 'main'");
        return -10;
    }

    out->error[0] = '\0';
    return 0;
}

// ---------------------------------------------------------------- 目录扫描

int mc_plugin_scan_dir(const char* plugin_dir, mc_plugin_meta* out, int max_out) {
    if (!plugin_dir || !*plugin_dir || !out || max_out <= 0) return 0;

    try {
        namespace fs = std::filesystem;
        const fs::path root = path_from_utf8(plugin_dir);
        std::error_code ec;
        if (root.empty() || !fs::is_directory(root, ec) || ec) return 0;

        struct jar_entry {
            std::string label; // 用于排序与写入 jar_path
            fs::path path;
        };
        std::vector<jar_entry> jars;
        fs::recursive_directory_iterator it(
            root, fs::directory_options::skip_permission_denied, ec);
        const fs::recursive_directory_iterator end;
        if (ec) return 0;
        while (it != end) {
            std::error_code fec;
            const fs::directory_entry& de = *it;
            if (de.is_regular_file(fec) && !fec && has_jar_extension(de.path())) {
                jar_entry je;
                je.label = path_to_utf8(de.path());
                je.path = de.path();
                jars.push_back(std::move(je));
            }
            it.increment(ec);
            if (ec) break;
        }
        if (jars.empty()) return 0;

        std::sort(jars.begin(), jars.end(),
                  [](const jar_entry& a, const jar_entry& b) {
                      return a.label < b.label;
                  });

        const int total = (int)std::min<size_t>(
            jars.size(), (size_t)max_out);
        std::vector<mc_plugin_meta> results((size_t)total);
        int successes = 0;
        for (int i = 0; i < total; ++i) {
            if (mc_plugin_parse_jar(jars[(size_t)i].label.c_str(),
                                    &results[(size_t)i]) == 0) {
                ++successes;
            }
        }
        // 成功条目排前（out[0..successes-1]），失败条目随后。
        int w = 0;
        for (int i = 0; i < total; ++i) {
            if (results[(size_t)i].error[0] == '\0') out[w++] = results[(size_t)i];
        }
        for (int i = 0; i < total; ++i) {
            if (results[(size_t)i].error[0] != '\0') out[w++] = results[(size_t)i];
        }
        return successes;
    } catch (...) {
        return 0;
    }
}

// ------------------------------------- manifest 文本（task-123 / v2）

namespace {

// 递归收集 root 下 *.jar 路径（规则与 mc_plugin_scan_dir 完全一致），按 UTF-8
// 路径排序后写入 out（最多 cap 个）。仅用于 manifest 序列化。
void collect_jar_paths(const std::filesystem::path& root,
                       std::vector<std::string>* out, int cap) {
    if (!out || cap <= 0) return;
    std::error_code ec;
    std::filesystem::recursive_directory_iterator it(
        root, std::filesystem::directory_options::skip_permission_denied, ec);
    const std::filesystem::recursive_directory_iterator end;
    if (ec) return;
    while (it != end) {
        std::error_code fec;
        if (it->is_regular_file(fec) && !fec && has_jar_extension(it->path())) {
            out->push_back(path_to_utf8(it->path()));
            if ((int)out->size() >= cap) break;
        }
        it.increment(ec);
        if (ec) break;
    }
    std::sort(out->begin(), out->end());
}

// manifest 字段转义：'|' / CR / LF 一律替换为 '_'（列表字段额外把 ',' 也替换，
// 因为列表本身以 ',' 分隔）。避免任何字段内容破坏行格式。
std::string manifest_field(const char* s, bool is_list) {
    std::string r;
    if (s == nullptr) return r;
    for (const char* p = s; *p != '\0'; ++p) {
        const unsigned char c = static_cast<unsigned char>(*p);
        if (c == '|' || c == '\r' || c == '\n' || (is_list && c == ',')) {
            r.push_back('_');
        } else {
            r.push_back(static_cast<char>(c));
        }
    }
    return r;
}

std::string manifest_field(const std::string& s, bool is_list) {
    return manifest_field(s.c_str(), is_list);
}

// v2 扩展行（c|/p|）字段额外做 %XX 转义。
//
// 为什么必须转义：manifest 经**环境变量**交给 Java，而 Windows 的 _putenv_s 会按 ANSI
// 代码页（中文系统 CP936）转换 UTF-8 字节——实测中文描述会与后面的 '|' 组成一个 GBK
// 双字节字符，把分隔符**吃掉**（8 字段变成 7 字段，整行作废）。所以 c|/p| 行必须是
// 纯 ASCII：非 ASCII 字节和 '%' 转义成 %XX，Java 侧 PluginYmlManifest 解码。
std::string meta_field(const char* s, bool is_list) {
    std::string r;
    if (s == nullptr) return r;
    for (const char* p = s; *p != '\0'; ++p) {
        const unsigned char c = static_cast<unsigned char>(*p);
        if (c == '|' || c == '\r' || c == '\n') {
            r.push_back('_');
        } else if (is_list && c == ',') {
            r += "%2C"; // 列表字段以 ',' 分隔；内容里的 ',' 转义保留（Java 解码还原）
        } else if (c == '%' || c >= 0x80u) {
            char esc[4];
            (void)snprintf(esc, sizeof(esc), "%%%02X", (unsigned)c);
            r.append(esc, 3);
        } else {
            r.push_back(static_cast<char>(c));
        }
    }
    return r;
}

// 既有 6 字段成功行（**保持不变**）。
void append_success_row(std::string* text, const mc_plugin_meta& m) {
    *text += manifest_field(m.name, false);
    text->push_back('|');
    *text += manifest_field(m.version, false);
    text->push_back('|');
    *text += manifest_field(m.main_class, false);
    text->push_back('|');
    *text += manifest_field(m.api_version, false);
    text->push_back('|');
    *text += manifest_field(m.jar_path, false);
    text->push_back('|');
    for (uint32_t d = 0; d < m.depend_count; ++d) {
        if (d > 0) text->push_back(',');
        *text += manifest_field(m.depend[d], true);
    }
    text->push_back('\n');
}

// v2 扩展行：c|plugin|cmd|desc|usage|permission|permission-message|aliases
// 字段用 meta_field（%XX 转义非 ASCII，见上方说明）。
void append_command_rows(std::string* text, const mc_plugin_meta& m) {
    for (uint32_t i = 0; i < m.command_count; ++i) {
        const mc_plugin_command& c = m.commands[i];
        *text += "c|";
        *text += meta_field(m.name, true);
        text->push_back('|');
        *text += meta_field(c.name, true);
        text->push_back('|');
        *text += meta_field(c.description, false);
        text->push_back('|');
        *text += meta_field(c.usage, false);
        text->push_back('|');
        *text += meta_field(c.permission, false);
        text->push_back('|');
        *text += meta_field(c.permission_message, false);
        text->push_back('|');
        for (uint32_t a = 0; a < c.alias_count; ++a) {
            if (a > 0) text->push_back(',');
            *text += meta_field(c.aliases[a], true);
        }
        text->push_back('\n');
    }
}

// v2 扩展行：p|plugin|perm|default|description|children
// 字段用 meta_field（%XX 转义非 ASCII，见上方说明）。
void append_permission_rows(std::string* text, const mc_plugin_meta& m) {
    for (uint32_t i = 0; i < m.permission_count; ++i) {
        const mc_plugin_permission& p = m.permissions[i];
        *text += "p|";
        *text += meta_field(m.name, true);
        text->push_back('|');
        *text += meta_field(p.name, true);
        text->push_back('|');
        *text += meta_field(p.default_value, false);
        text->push_back('|');
        *text += meta_field(p.description, false);
        text->push_back('|');
        for (uint32_t c = 0; c < p.child_count; ++c) {
            if (c > 0) text->push_back(',');
            *text += meta_field(p.children[c], true);
        }
        text->push_back('\n');
    }
}

// 失败行：!|jar_path|error
void append_failure_row(std::string* text, const mc_plugin_meta& m) {
    *text += "!|";
    *text += manifest_field(m.jar_path, false);
    text->push_back('|');
    *text += manifest_field(m.error, false);
    text->push_back('\n');
}

// 扫描 + 序列化为 manifest 文本。返回 0 成功、-1 参数非法、-2 dir 不存在/不是目录、
// -4 manifest 超过 MC_PLUGIN_MANIFEST_MAX_BYTES、-5 内存不足。
int build_manifest_text(const char* plugin_dir, std::string* out) {
    if (!plugin_dir || !*plugin_dir || out == nullptr) return -1;

    namespace fs = std::filesystem;
    std::error_code ec;
    const fs::path root = path_from_utf8(plugin_dir);
    if (root.empty() || !fs::is_directory(root, ec) || ec) return -2;

    std::vector<std::string> jars;
    collect_jar_paths(root, &jars, MC_PLUGIN_MANIFEST_MAX);

    // 逐 jar 解析并序列化（不保留全部 meta —— mc_plugin_meta 约 28 KiB，
    // 4096 个同时留在内存要 100+ MiB）。成功行 / 失败行分别累积，保证
    // "成功在前、失败在后"的既有顺序。
    std::string success_text;
    std::string failure_text;
    int successes = 0;
    int failed = 0;

    std::unique_ptr<mc_plugin_meta> meta(new (std::nothrow) mc_plugin_meta());
    if (!meta) return -5;
    for (const std::string& jar : jars) {
        const int rc = mc_plugin_parse_jar(jar.c_str(), meta.get());
        if (rc == 0) {
            ++successes;
            append_success_row(&success_text, *meta);
            append_command_rows(&success_text, *meta);
            append_permission_rows(&success_text, *meta);
        } else {
            if (meta->jar_path[0] != '\0') {
                ++failed;
                append_failure_row(&failure_text, *meta);
            }
        }
    }

    std::string& text = *out;
    text.clear();
    text += "# astrium-plugin-manifest v2\n";
    text += "# source=";
    text += manifest_field(plugin_dir, false);
    text += "\n# entries=";
    text += std::to_string(successes);
    text += " failed=";
    text += std::to_string(failed);
    text.push_back('\n');
    text += success_text;
    text += failure_text;

    if (text.size() > (size_t)MC_PLUGIN_MANIFEST_MAX_BYTES) return -4;
    return 0;
}

} // namespace

int mc_plugin_build_manifest(const char* plugin_dir, char* out_text, size_t cap) {
    if (out_text == nullptr) return -1;

    std::string text;
    const int rc = build_manifest_text(plugin_dir, &text);
    if (rc < 0) return rc;

    const size_t need = text.size();
    if (cap <= need) {
        // 缓冲不足：尽量把"所需字节数"（十进制）写进 out_text，便于调用方诊断。
        if (cap > 0) {
            const std::string need_str = std::to_string(need);
            const size_t k = (need_str.size() < cap) ? need_str.size() : (cap - 1);
            memcpy(out_text, need_str.data(), k);
            out_text[k] = '\0';
        }
        return -3;
    }
    memcpy(out_text, text.data(), need);
    out_text[need] = '\0';
    return static_cast<int>(need);
}

int mc_plugin_write_manifest(const char* plugin_dir, const char* manifest_path) {
    if (!plugin_dir || !*plugin_dir || !manifest_path || !*manifest_path) return -1;

    std::string text;
    const int brc = build_manifest_text(plugin_dir, &text);
    if (brc < 0) return brc;

    try {
        namespace fs = std::filesystem;
        std::error_code ec;
        const fs::path out_path = path_from_utf8(manifest_path);
        const fs::path parent = out_path.parent_path();
        if (!parent.empty()) {
            ec.clear();
            fs::create_directories(parent, ec);
            if (ec) return -3;
        }

        std::ofstream f(out_path, std::ios::binary | std::ios::trunc);
        if (!f) return -4;
        f.write(text.data(), static_cast<std::streamsize>(text.size()));
        f.flush();
        if (!f) return -4;
        f.close();
        if (f.fail()) return -4;
        return 0;
    } catch (...) {
        return -4;
    }
}
