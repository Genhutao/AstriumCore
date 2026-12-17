package net.minecraft;

/**
 * Real {@code FileToIdConverter} path math.
 *
 * <p>Generated {@code idToFile}/{@code fileToId}/{@code registry} were ABI-dispatch stubs; the
 * mod's datapack loader calls idToFile on every listed resource while initializing (moderner-beta
 * dynamic registries). Real bodies (1.21.11):
 * <pre>
 *   idToFile(id) = new Identifier(id.namespace, prefix + "/" + id.path + extension)
 *   fileToId(file) = new Identifier(file.namespace, file.path[prefix.length()+1 .. len-extension.length()])
 *   registry(key) = json(key.identifier.path)   // elements dir path, e.g. "worldgen/biome"
 * </pre>
 * The listing helpers return an empty map: the host has no datapack resource manager wired, so
 * mods see no extra server data to merge (init continues; the same trade-off as the empty
 * registry-backed datapack state elsewhere).
 */
public final class ShadowFilePath {
    private ShadowFilePath() {}

    private static String prefix(class_7654 self) {
        final String slot = self.getField_39966();
        return slot != null ? slot : self.field_39966;
    }

    private static String extension(class_7654 self) {
        final String slot = self.getField_39967();
        return slot != null ? slot : self.field_39967;
    }

    public static class_2960 idToFile(class_7654 self, class_2960 id) {
        return new class_2960(id.method_12836(),
                prefix(self) + "/" + id.method_12832() + extension(self));
    }

    public static class_2960 fileToId(class_7654 self, class_2960 file) {
        final String path = file.method_12832();
        final String pre = prefix(self);
        final String ext = extension(self);
        final int end = path.length() - ext.length();
        final int start = pre.length() + 1;
        if (start < 0 || end < start || end > path.length()) {
            return file;
        }
        return new class_2960(file.method_12836(), path.substring(start, end));
    }

    public static class_7654 registry(class_5321 registryKey) {
        final Object loc = registryKey == null ? null : registryKey.method_29177();
        final String path = loc instanceof class_2960 ? ((class_2960) loc).method_12832() : "unknown";
        return new class_7654(path, ".json");
    }

    public static java.util.Map listMatchingResources(class_7654 self, Object resourceManager) {
        return new java.util.HashMap();
    }

    public static java.util.Map listMatchingResourceStacks(class_7654 self, Object resourceManager) {
        return new java.util.HashMap();
    }
}
