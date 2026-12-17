#include "modblocks.h"

#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>

namespace mc::modblocks {
namespace {

constexpr const char* kHeader = "# mcchajian-modblocks-v1";
constexpr std::size_t kMaxNameLen = 255;

bool parse_line(const std::string& line, Entry& out) {
    // 格式：cx cz x y z name（name 不含空白）。
    int cx = 0, cz = 0, x = 0, y = 0, z = 0;
    char name[kMaxNameLen + 1] = {};
    if (std::sscanf(line.c_str(), "%d %d %d %d %d %255s", &cx, &cz, &x, &y, &z, name) != 6) {
        return false;
    }
    if (name[0] == '\0' || std::strchr(name, ':') == nullptr) {
        return false;
    }
    out.cx = cx;
    out.cz = cz;
    out.x = x;
    out.y = y;
    out.z = z;
    out.name = name;
    return true;
}

} // namespace

std::string sidecar_path_for_region_dir(const std::string& region_dir) {
    std::filesystem::path p(region_dir);
    if (p.filename() == "region") {
        p = p.parent_path();
    }
    if (p.empty()) {
        p = ".";
    }
    return (p / "modblocks.dat").string();
}

bool load(const std::string& path, std::vector<Entry>& out, std::string& err) {
    out.clear();
    err.clear();
    std::error_code ec;
    if (!std::filesystem::exists(path, ec)) {
        return true; // 无侧车：合法（尚无模组方块）
    }
    std::ifstream in(path, std::ios::binary);
    if (!in) {
        err = "cannot open " + path;
        return false;
    }
    std::string line;
    int line_no = 0;
    int bad_lines = 0;
    while (std::getline(in, line)) {
        ++line_no;
        if (!line.empty() && line.back() == '\r') {
            line.pop_back();
        }
        if (line.empty() || line[0] == '#') {
            continue;
        }
        Entry entry;
        if (!parse_line(line, entry)) {
            ++bad_lines;
            continue;
        }
        out.push_back(std::move(entry));
    }
    if (in.bad()) {
        err = "read error on " + path;
        return false;
    }
    if (bad_lines > 0) {
        err = "skipped " + std::to_string(bad_lines) + " malformed line(s) in " + path;
    }
    return true;
}

bool save(const std::string& path, const std::vector<Entry>& entries, std::string& err) {
    err.clear();
    std::error_code ec;
    const std::filesystem::path target(path);
    const std::filesystem::path parent = target.parent_path();
    if (!parent.empty()) {
        std::filesystem::create_directories(parent, ec);
        if (ec) {
            err = "cannot create directory " + parent.string() + ": " + ec.message();
            return false;
        }
    }
    const std::filesystem::path tmp = target.string() + ".tmp";
    {
        std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
        if (!out) {
            err = "cannot open " + tmp.string() + " for writing";
            return false;
        }
        out << kHeader << "\n";
        for (const auto& entry : entries) {
            out << entry.cx << ' ' << entry.cz << ' ' << entry.x << ' ' << entry.y << ' '
                << entry.z << ' ' << entry.name << "\n";
        }
        out.flush();
        if (!out.good()) {
            err = "write failed on " + tmp.string();
            out.close();
            std::filesystem::remove(tmp, ec);
            return false;
        }
    }
    // 原子替换：先尝试直接 rename（MSVC/POSIX 覆盖已存在目标）；失败再删除目标重试。
    std::filesystem::rename(tmp, target, ec);
    if (ec) {
        std::error_code rm_ec;
        std::filesystem::remove(target, rm_ec);
        ec.clear();
        std::filesystem::rename(tmp, target, ec);
        if (ec) {
            err = "cannot replace " + path + ": " + ec.message();
            std::error_code tmp_ec;
            std::filesystem::remove(tmp, tmp_ec);
            return false;
        }
    }
    return true;
}

} // namespace mc::modblocks
