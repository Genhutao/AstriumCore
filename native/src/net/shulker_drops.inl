// A portable container is a single drop. Read it outside the repository lock,
// reserve a complete encoded stack, then let apply_block recheck the revision.
static bool reserve_shulker(const ManagedPlacement& request, const mc::containers::Snapshot& snapshot,
                            mc_itemdrop_batch& drops) {
    if (!g_do_tile_drops.load(std::memory_order_relaxed)) return true;
    if (request.creative && std::none_of(snapshot.slots.begin(), snapshot.slots.end(),
            [](const auto& stack) { return stack.count > 0; })) return true;
    const auto item = inventory_network_item_id_of_state(static_cast<int>(request.before));
    if (item <= 0 || !inventory_jni_ensure()) return false;
    auto& jni = inventory_jni();
    if (!jni.shulker_drop) return false;
    bool attached = false;
    auto* env = inventory_attach(jni, attached);
    if (!env) return false;
    struct Release {
        InventoryJni& jni;
        bool attached;
        JNIEnv* env;
        jbyteArray patch = nullptr;
        ~Release() {
            if (patch) env->DeleteLocalRef(patch);
            inventory_detach(jni, attached);
        }
    } release{jni, attached, env};
    const auto dim = mc_store_dimension(request.store);
    const auto [x, y, z] = request.position;
    release.patch = static_cast<jbyteArray>(env->CallStaticObjectMethod(jni.cls, jni.shulker_drop,
            dim, x, y, z, static_cast<jint>(request.before), static_cast<jlong>(snapshot.revision)));
    if (env->ExceptionCheck()) {
        inventory_jni_note_exception(env, "shulkerDrop");
        return false;
    }
    if (!release.patch) return false;
    const auto size = env->GetArrayLength(release.patch);
    if (size < 2 || static_cast<std::uint32_t>(size) > mc::drops::kMaxPatchBytes) return false;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(size));
    env->GetByteArrayRegion(release.patch, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) {
        inventory_jni_note_exception(env, "shulkerDrop.patch");
        return false;
    }
    if (size == 2 && bytes[0] == 0 && bytes[1] == 0) bytes.clear();
    const mc_itemdrop_batch_entry entry{item, 1, bytes.empty() ? nullptr : bytes.data(),
                                        static_cast<std::uint32_t>(bytes.size())};
    return drops.reserve(x + .5, y + .25, z + .5, &entry, 1, registered_drop_extension, dim) == MC_ITEMDROP_OK;
}
