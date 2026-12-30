#pragma once

#include <array>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <span>
#include <string>
#include <vector>

namespace mc::net::preview {

// A small, explicitly selected sidecar for a single immutable preview. The
// lock is held across load, every replace, and shutdown. No save is writable.
class Store {
public:
    using Fingerprint = std::array<std::uint8_t, 32>;
    static constexpr std::size_t max_payload = 64 * 1024;

    static std::unique_ptr<Store> open(const std::filesystem::path& directory,
                                       std::span<const std::filesystem::path> inputs,
                                       const Fingerprint& fingerprint, std::vector<std::uint8_t>& payload,
                                       std::string& why);
    ~Store();
    Store(const Store&) = delete;
    Store& operator=(const Store&) = delete;

    // The room serializes writers. A failure preserves the committed file.
    bool replace(std::span<const std::uint8_t> payload) const;

private:
    Store() = default;
    std::filesystem::path target_;
    std::filesystem::path scratch_;
    Fingerprint fingerprint_{};
    std::intptr_t lock_ = -1;
};

}  // namespace mc::net::preview
