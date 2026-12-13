#include "modern778.h"

#include <cstdlib>
#include <fstream>
#include <iostream>
#include <map>
#include <string_view>

namespace {

using mc::net::CodecError;
using mc::net::FrameStatus;
using mc::net::PacketView;
using mc::net::Reader;
using mc::net::WriteBuffer;
namespace protocol = mc::net::modern778;
using Bytes = std::vector<std::uint8_t>;
using Fixtures = std::map<std::string, Bytes>;

constexpr protocol::Uuid kProfileId = {
    0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
    0x88, 0x99, 0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff,
};
constexpr protocol::Uuid kSessionId = {
    0xff, 0xee, 0xdd, 0xcc, 0xbb, 0xaa, 0x99, 0x88,
    0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11, 0x00,
};

void check(bool condition, std::string_view context) {
    if (!condition) {
        std::cerr << "modern778: " << context << '\n';
        std::exit(1);
    }
}

Bytes unhex(std::string_view text) {
    constexpr std::string_view digits = "0123456789abcdef";
    check(text.size() % 2 == 0, "odd fixture hex length");
    Bytes bytes;
    for (std::size_t offset = 0; offset < text.size(); offset += 2) {
        const auto high = digits.find(text[offset]);
        const auto low = digits.find(text[offset + 1]);
        check(high != digits.npos && low != digits.npos, "invalid fixture hex");
        bytes.push_back(static_cast<std::uint8_t>(high * 16 + low));
    }
    return bytes;
}

Fixtures read_fixtures(const char* path) {
    std::ifstream stream(path);
    check(stream.is_open(), "open pinned fixture");
    Fixtures fixtures;
    std::string name;
    std::string bytes;
    while (stream >> name >> bytes) {
        check(fixtures.emplace(name, unhex(bytes)).second, "duplicate fixture name");
    }
    check(fixtures.size() == 11, "fixture count");
    return fixtures;
}

PacketView view(const Bytes& bytes) {
    Reader reader(bytes);
    PacketView packet;
    check(mc::net::packet_next(reader, packet) == FrameStatus::ok && reader.empty(), "frame");
    return packet;
}

void test_login_start(const Fixtures& fixtures) {
    const auto start = view(fixtures.at("start"));
    protocol::LoginStart decoded;
    check(protocol::parse_login_start(start, decoded) == CodecError::none, "decode Login Start");
    check(decoded.name == "Codec778" && decoded.profile_id == kProfileId, "Login Start fields");

    const auto wide_start = view(fixtures.at("start_utf16_limit"));
    check(protocol::parse_login_start(wide_start, decoded) == CodecError::none, "UTF-16 boundary");
    const std::string wide_name = "名名名名名名名名名名名名名名🙂";
    check(decoded.name == wide_name && decoded.profile_id == kProfileId, "Unicode Login Start fields");

    for (std::size_t length = 0; length < start.length; ++length) {
        check(protocol::parse_login_start({start.id, start.payload, length}, decoded) ==
              CodecError::truncated, "truncated Login Start");
    }
    Bytes payload(start.payload, start.payload + start.length);
    payload.push_back(0);
    check(protocol::parse_login_start({start.id, payload.data(), payload.size()}, decoded) ==
          CodecError::invalid, "Login Start trailing data");
    payload.pop_back();
    payload[1] = 0xff;
    check(protocol::parse_login_start({start.id, payload.data(), payload.size()}, decoded) ==
          CodecError::invalid, "malformed Login Start UTF-8");
    check(protocol::parse_login_start({0x01, start.payload, start.length}, decoded) ==
          CodecError::invalid, "wrong Login Start ID");
    check(protocol::parse_login_start({start.id, nullptr, 1}, decoded) ==
          CodecError::invalid, "invalid Login Start view");

    WriteBuffer too_wide;
    too_wide.append_string(wide_name + "a");
    too_wide.append(kProfileId.data(), kProfileId.size());
    check(protocol::parse_login_start({start.id, too_wide.data(), too_wide.size()}, decoded) ==
          CodecError::invalid, "Login Start exceeds UTF-16 limit");
    check(decoded.name == wide_name && decoded.profile_id == kProfileId, "failed parser preserves output");
}

void test_key_request(const Fixtures& fixtures) {
    const auto key = unhex("302a300506032b656e032100"
                           "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a");
    protocol::KeyRequest request{-81985529216486896LL, "server", key, true};
    WriteBuffer out;
    check(protocol::append_key_request(out, request), "append Key Request");
    check(out.raw() == fixtures.at("key_authenticate"), "Key Request shouldAuthenticate=true");

    out.clear();
    request.server_id.clear();
    request.should_authenticate = false;
    check(protocol::append_key_request(out, request), "append Key Request without authentication");
    check(out.raw() == fixtures.at("key_no_authentication"), "Key Request shouldAuthenticate=false");

    request.server_id.assign(21, 'x');
    check(!protocol::append_key_request(out, request), "reject 21-unit server ID");
    request.server_id.clear();
    const Bytes oversized_key(385);
    request.public_key = oversized_key;
    check(!protocol::append_key_request(out, request), "reject oversized encoded key");
    request.public_key = {};
    check(!protocol::append_key_request(out, request), "reject empty encoded key");
    check(out.raw() == fixtures.at("key_no_authentication"), "failed Key Request preserves output");
}

void test_success(const Fixtures& fixtures) {
    protocol::LoginSuccess success{
        {kProfileId, "Codec778", {{"textures", "offline-value", "offline-signature"},
                                  {"textures", "unsigned", std::nullopt},
                                  {"cosmetic", "雪", ""}}},
        kSessionId,
        {0x83},
    };
    WriteBuffer out;
    check(protocol::append_login_success(out, success), "append Login Success");
    check(out.raw() == fixtures.at("success"), "Login Success properties, session and options");
    check(success.options.encryption() && success.options.compression(), "both option bits");

    out.clear();
    success.game_profile.properties.clear();
    success.options = {};
    check(protocol::append_login_success(out, success), "append Login Success with empty properties");
    check(out.raw() == fixtures.at("success_empty_properties"), "Login Success empty properties");
    check(!success.options.encryption() && !success.options.compression(), "no option bits");

    auto& properties = success.game_profile.properties;
    properties.resize(17);
    check(!protocol::append_login_success(out, success), "reject 17 profile properties");
    properties.resize(1);
    properties[0].name.assign(65, 'x');
    check(!protocol::append_login_success(out, success), "reject 65-unit property name");
    properties[0].name = "textures";
    properties[0].value.assign(32768, 'x');
    check(!protocol::append_login_success(out, success), "reject 32768-unit property value");
    properties[0].value.clear();
    properties[0].signature = std::string(1025, 'x');
    check(!protocol::append_login_success(out, success), "reject 1025-unit property signature");
    properties[0].signature.reset();
    success.game_profile.name.assign(17, 'x');
    check(!protocol::append_login_success(out, success), "reject 17-unit profile name");
    check(out.raw() == fixtures.at("success_empty_properties"), "failed Login Success preserves output");
}

void test_control(const Fixtures& fixtures) {
    WriteBuffer out;
    protocol::append_set_compression(out, 256);
    check(out.raw() == fixtures.at("set_compression"), "Set Compression positive VarInt");
    out.clear();
    protocol::append_set_compression(out, -1);
    check(out.raw() == fixtures.at("set_compression_negative"), "Set Compression negative VarInt");

    out.clear();
    const protocol::ConnectionOptions options{0x81};
    protocol::append_apply_options(out, options);
    check(out.raw() == fixtures.at("apply_options"), "Apply Options preserves raw byte");
    check(options.encryption() && !options.compression(), "encryption bit and unknown flag");

    auto applied = view(fixtures.at("options_applied"));
    auto acknowledged = view(fixtures.at("login_acknowledged"));
    check(protocol::parse_options_applied(applied) == CodecError::none, "Options Applied ID");
    check(protocol::parse_login_acknowledged(acknowledged) == CodecError::none, "Login Acknowledged ID");
    check(protocol::parse_options_applied(acknowledged) == CodecError::invalid, "reject wrong options ID");
    check(protocol::parse_login_acknowledged(applied) == CodecError::invalid, "reject wrong login ack ID");
    const std::uint8_t extra = 0;
    applied.payload = acknowledged.payload = &extra;
    applied.length = acknowledged.length = 1;
    check(protocol::parse_options_applied(applied) == CodecError::invalid, "reject Options Applied payload");
    check(protocol::parse_login_acknowledged(acknowledged) == CodecError::invalid,
          "reject Login Acknowledged payload");
}

}  // namespace

int main(int argc, char** argv) {
    check(argc == 2, "usage: modern778_selftest <fixture>");
    const auto fixtures = read_fixtures(argv[1]);
    test_login_start(fixtures);
    test_key_request(fixtures);
    test_success(fixtures);
    test_control(fixtures);
    std::cout << "modern778 LOGIN selftest passed\n";
}
