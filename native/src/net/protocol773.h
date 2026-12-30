#pragma once

#include <array>
#include <cstdint>
#include <filesystem>
#include <memory>
#include <span>
#include <string>
#include <utility>
#include <vector>

#include "packet.h"

namespace mc::net::protocol773 {

// The regular world, gameplay, player storage, menus and plugin API use
// 774 IDs. Only this connection's wire view speaks protocol 773.
enum class Registry : unsigned {
    item, entity, sound, component, stat, effect, damage, enchantment, count
};

class Tables {
public:
    static std::shared_ptr<const Tables> open(const std::filesystem::path& directory, std::string& why);
    void append_configuration(WriteBuffer& frames, bool matching_pack) const;
    // A negative result is unrepresentable. In particular, 1.21.11-only
    // items are never mapped to air or to another player's property.
    int backend(Registry key, std::int32_t id) const;
    int client(Registry key, std::int32_t id) const;

private:
    struct Table {
        std::vector<int> backend;
        std::vector<int> client;
    };
    std::array<Table, static_cast<unsigned>(Registry::count)> tables_;
    std::vector<std::uint8_t> full_, matching_, tags_;
};

inline constexpr const char* kCore = "1.21.10";
void append_known_packs(WriteBuffer& frames);

class Client {
public:
    explicit Client(std::shared_ptr<const Tables> tables) : tables_(std::move(tables)) {}

    // Assigned before PLAY is published. The owner thread uses incoming()
    // and the ordered socket writer uses outgoing(), with separate storage.
    bool incoming(PacketView& packet, std::string& why);
    bool outgoing(const std::uint8_t*& data, std::size_t& length, std::string& why);

private:
    std::shared_ptr<const Tables> tables_;
    WriteBuffer incoming_, outgoing_, payload_;
};

}  // namespace mc::net::protocol773
