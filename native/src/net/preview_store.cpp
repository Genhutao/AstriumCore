#include "preview_store.h"

#include <algorithm>
#include <fstream>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <cerrno>
#include <fcntl.h>
#include <sys/file.h>
#include <unistd.h>
#endif

#include "sha256_bytes.h"

namespace mc::net::preview {
namespace {
namespace fs = std::filesystem;
constexpr std::array<std::uint8_t, 8> kMagic{'A', 'S', 'T', 'R', 'P', 'R', 'V', 1};
constexpr std::size_t kPrefix = kMagic.size() + Store::Fingerprint{}.size();
constexpr std::size_t kOverhead = kPrefix + Store::Fingerprint{}.size();

bool contains_path(const fs::path& parent, fs::path child) {
    // Compare file identities too: a case variant, short name or junction
    // can name the same directory on Windows.
    for (;;) {
        if (fs::equivalent(parent, child)) return true;
        const auto next = child.parent_path();
        if (next == child) return false;
        child = next;
    }
}

bool link_or_reparse_point(const fs::path& path) {
#ifdef _WIN32
    const auto attrs = GetFileAttributesW(path.c_str());
    return attrs == INVALID_FILE_ATTRIBUTES || (attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0;
#else
    return fs::is_symlink(fs::symlink_status(path));
#endif
}

bool check_directory(const fs::path& requested, std::span<const fs::path> inputs, fs::path& directory) {
    if (inputs.empty() || requested.empty()) return false;
    const auto path = fs::absolute(requested);
    const auto leaf = path.filename();
    if (leaf.empty() || leaf == "." || leaf == "..") return false;
#ifdef _WIN32
    if (leaf.native().find_first_of(L":") != std::wstring::npos ||
        leaf.native().back() == L' ' || leaf.native().back() == L'.') return false;
#endif
    const auto parent = fs::canonical(path.parent_path());
    directory = parent / leaf;
    const auto existing = fs::exists(fs::symlink_status(directory));
    if (existing && (!fs::is_directory(directory) || link_or_reparse_point(directory))) return false;
    for (const auto& input : inputs) {
        const auto source = fs::canonical(input);
        if (contains_path(source, parent) ||
            (existing && (contains_path(source, directory) || contains_path(directory, source)))) return false;
    }
    if (!existing && !fs::create_directory(directory)) return false;
    return !link_or_reparse_point(directory);
}

bool only_store_files(const fs::path& directory) {
    for (const auto& file : fs::directory_iterator(directory)) {
        const auto name = file.path().filename();
        if (name != "preview.lock" && name != "preview.dat" && name != "preview.pending") return false;
        if (link_or_reparse_point(file.path()) || !file.is_regular_file() ||
            file.hard_link_count() != 1 || (name == "preview.lock" && file.file_size() != 0)) return false;
    }
    return true;
}

std::intptr_t exclusive_lock(const fs::path& file) {
#ifdef _WIN32
    const auto handle = CreateFileW(file.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_ALWAYS,
                                    FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    return reinterpret_cast<std::intptr_t>(handle);
#else
    const int fd = ::open(file.c_str(), O_RDWR | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0 || ::flock(fd, LOCK_EX | LOCK_NB) == 0) return fd;
    ::close(fd);
    return -1;
#endif
}

bool write_file(const fs::path& scratch, const fs::path& target, std::span<const std::uint8_t> data) {
#ifdef _WIN32
    const auto handle = CreateFileW(scratch.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW,
                                    FILE_ATTRIBUTE_NORMAL, nullptr);
    if (handle == INVALID_HANDLE_VALUE) return false;
    DWORD written = 0;
    const auto length = static_cast<DWORD>(data.size());
    bool ok = WriteFile(handle, data.data(), length, &written, nullptr) && written == length &&
              FlushFileBuffers(handle);
    if (!CloseHandle(handle)) ok = false;
    if (ok && MoveFileExW(scratch.c_str(), target.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) {
        return true;
    }
    DeleteFileW(scratch.c_str());
    return false;
#else
    const int fd = ::open(scratch.c_str(), O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return false;
    while (!data.empty()) {
        const auto written = ::write(fd, data.data(), data.size());
        if (written < 0 && errno == EINTR) continue;
        if (written <= 0) break;
        data = data.subspan(static_cast<std::size_t>(written));
    }
    bool ok = data.empty() && ::fsync(fd) == 0;
    if (::close(fd) != 0) ok = false;
    if (ok && ::rename(scratch.c_str(), target.c_str()) == 0) {
        const auto directory = ::open(target.parent_path().c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
        if (directory >= 0) {
            ::fsync(directory);
            ::close(directory);
        }
        return true;
    }
    ::unlink(scratch.c_str());
    return false;
#endif
}

}  // namespace

Store::~Store() {
    if (lock_ == -1) return;
#ifdef _WIN32
    CloseHandle(reinterpret_cast<HANDLE>(lock_));
#else
    ::close(static_cast<int>(lock_));
#endif
}

std::unique_ptr<Store> Store::open(const fs::path& directory, std::span<const fs::path> inputs,
                                   const Fingerprint& fingerprint, std::vector<std::uint8_t>& payload,
                                   std::string& why) {
    try {
        why = "preview build directory must be empty or dedicated, outside the save and registry";
        fs::path root;
        if (!check_directory(directory, inputs, root) || !only_store_files(root)) return {};
        const auto marker = root / "preview.lock";
        const bool had_lock = fs::exists(marker);
        auto store = std::unique_ptr<Store>(new Store);
        store->target_ = root / "preview.dat";
        store->scratch_ = root / "preview.pending";
        if (!had_lock && fs::exists(store->scratch_)) return {};
        store->fingerprint_ = fingerprint;
        store->lock_ = exclusive_lock(marker);
        if (store->lock_ == -1) {
            why = "cannot lock preview build directory";
            return {};
        }
        payload.clear();
        if (fs::exists(store->target_)) {
            why = "corrupt preview build store or mismatched terrain fingerprint";
            const auto length = fs::file_size(store->target_);
            if (length <= kOverhead || length > max_payload + kOverhead) return {};
            std::vector<std::uint8_t> bytes(static_cast<std::size_t>(length));
            std::ifstream in(store->target_, std::ios::binary);
            if (!in.read(reinterpret_cast<char*>(bytes.data()), static_cast<std::streamsize>(length)) ||
                !std::equal(kMagic.begin(), kMagic.end(), bytes.begin()) ||
                !std::equal(fingerprint.begin(), fingerprint.end(), bytes.begin() + kMagic.size())) return {};
            const auto hash = sha256_bytes(std::span(bytes).first(bytes.size() - fingerprint.size()));
            if (!std::equal(hash.begin(), hash.end(), bytes.end() - hash.size())) return {};
            payload.assign(bytes.begin() + kPrefix, bytes.end() - hash.size());
        }
        // A terminated writer can leave a partial pending file. Never promote
        // it to committed state, even if all bytes happen to be present.
        if (had_lock && fs::exists(store->scratch_)) fs::remove(store->scratch_);
        why.clear();
        return store;
    } catch (const fs::filesystem_error&) {
        why = "cannot validate or open preview build directory";
        return {};
    }
}

bool Store::replace(std::span<const std::uint8_t> payload) const {
    if (lock_ == -1 || payload.empty() || payload.size() > max_payload) return false;
    std::vector<std::uint8_t> bytes;
    bytes.reserve(payload.size() + kOverhead);
    bytes.insert(bytes.end(), kMagic.begin(), kMagic.end());
    bytes.insert(bytes.end(), fingerprint_.begin(), fingerprint_.end());
    bytes.insert(bytes.end(), payload.begin(), payload.end());
    const auto hash = sha256_bytes(bytes);
    bytes.insert(bytes.end(), hash.begin(), hash.end());
    return write_file(scratch_, target_, bytes);
}

}  // namespace mc::net::preview
