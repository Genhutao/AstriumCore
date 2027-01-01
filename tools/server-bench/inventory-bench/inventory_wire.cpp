// Build only for the isolated benchmark. The host never loads this library.
#include "inventory_frame.h"
#include <jni.h>
#include <array>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using namespace mc::net;

struct InventoryAccess {
    JNIEnv* env;
    jclass bridge;
    jmethodID ids, counts, patches, image, selected;
    using Items = std::array<PlayInventoryItem, kPlayInventorySyncSlots>;
    std::vector<std::uint8_t> bytes;
    jlong acknowledged = 0;
    static constexpr int player = 2048;

    InventoryAccess(JNIEnv* e, jclass c) : env(e), bridge(c),
        ids(method("networkItemId", "(II)I")), counts(method("itemCount", "(II)I")),
        patches(method("itemComponents", "(II)[B")), image(method("inventorySnapshot", "(IIJ)[B")),
        selected(method("heldSlot", "(I)I")) {}

    jmethodID method(const char* name, const char* signature) {
        auto result = env->GetStaticMethodID(bridge, name, signature);
        if (!result) throw std::runtime_error(name);
        return result;
    }

    void check() {
        if (env->ExceptionCheck()) throw std::runtime_error("Java bridge call");
    }

    void read(jobject result, std::vector<std::uint8_t>& data) {
        check();
        auto array = static_cast<jbyteArray>(result);
        if (!array) throw std::runtime_error("null image");
        auto n = env->GetArrayLength(array);
        data.resize(static_cast<std::size_t>(n));
        if (n) env->GetByteArrayRegion(array, 0, n, reinterpret_cast<jbyte*>(data.data()));
        env->DeleteLocalRef(array);
        check();
    }

    int legacy(Items& items, bool poll) {
        for (int i = 0; i < static_cast<int>(kPlayInventoryLocalSlots); ++i) {
            auto& item = items[static_cast<std::size_t>(play_inventory_menu_slot(i))];
            item.item_registry_id = env->CallStaticIntMethod(bridge, ids, player, i);
            check();
            item.count = env->CallStaticIntMethod(bridge, counts, player, i);
            check();
            if (poll || !item.count) continue;
            read(env->CallStaticObjectMethod(bridge, patches, player, i), bytes);
            item.components.emplace();
            if (bytes.size() != 2 || bytes[0] || bytes[1]) *item.components = bytes;
        }
        if (poll) return 0;
        int held = env->CallStaticIntMethod(bridge, selected, player);
        check();
        return held;
    }

    int snapshot(Items& items, bool poll) {
        read(env->CallStaticObjectMethod(bridge, image, player, inventory_frame::all,
                                         poll ? acknowledged : jlong{0}), bytes);
        if (poll) {
            if (!bytes.empty()) throw std::runtime_error("acknowledgement missed");
            return 0;
        }
        int held;
        std::int64_t revision;
        if (!inventory_frame::decode(bytes, inventory_frame::all, items.data(), held, revision))
            throw std::runtime_error("malformed frame");
        acknowledged = revision;
        return held;
    }

    void verify() {
        Items old, current;
        // Both readers use bytes. Sequence them so mutation tests always start
        // with the whole frame, never the last legacy item's component patch.
        const int old_held = legacy(old, false);
        const int new_held = snapshot(current, false);
        if (old_held != new_held || old != current)
            throw std::runtime_error("mismatching ID, count, selection or component");
        auto reject = [](const auto& encoded) {
            Items scratch;
            int h;
            std::int64_t rev;
            if (inventory_frame::decode(encoded, inventory_frame::all, scratch.data(), h, rev))
                throw std::runtime_error("accepted invalid image");
        };
        if (bytes.size() < 17) throw std::runtime_error("short frame header");
        auto truncated = bytes;
        while (!truncated.empty()) {
            truncated.pop_back();
            reject(truncated);
        }
        auto bad = bytes;
        bad.push_back(0);
        reject(bad);
        bad = bytes;
        bad.at(8) = 9;
        reject(bad);
        bad = bytes;
        bad.at(9) = 1;
        reject(bad);
        bad = bytes;
        bad.at(0) |= 128;
        reject(bad);
        if (bytes.size() > 29) {
            bad = bytes;
            bad.at(25) = 127;
            reject(bad);
        }
        snapshot(current, true);
    }
};
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_mcchajian_rt_inventory_InventoryWireBench_run(JNIEnv* env, jclass, jclass bridge,
                                                       jint rounds, jboolean bulk, jboolean poll) {
    try {
        InventoryAccess access(env, bridge);
        if (!rounds) {
            access.verify();
            return 0;
        }
        InventoryAccess::Items expected;
        if (poll) access.snapshot(expected, false);
        jlong check = 0;
        for (int i = 0; i < rounds; ++i) {
            InventoryAccess::Items slots;
            int held = bulk ? access.snapshot(slots, poll) : access.legacy(slots, poll);
            if (poll) {
                if (!bulk) for (std::size_t j = 0; j < slots.size(); ++j) {
                    if (expected[j].item_registry_id != slots[j].item_registry_id ||
                        expected[j].count != slots[j].count) throw std::runtime_error("unexpected edit");
                }
                ++check;
                continue;
            }
            check += held;
            for (auto& item : slots) {
                check += item.item_registry_id + item.count;
                if (item.components) for (auto b : *item.components) check += b;
            }
        }
        return check;
    } catch (const std::exception& ex) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/AssertionError"), ex.what());
        return -1;
    }
}
