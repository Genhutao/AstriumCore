// ============================================================================
//  tools/codegen/gen-tags/data/DumpStaticRegistries.java —— 静态注册表 id 空间导出器
//
//  为什么需要它
//  ------------
//  Update Tags(0x0D) 不只包含动态注册表（Registry Data 下发的 23 个），
//  还包含 **STATIC 层注册表**（客户端/服务端内置、不走 Registry Data 下发）：
//    block / item / entity_type / fluid / game_event / point_of_interest_type
//  1.21.11 起这些注册表的 tag 也由服务端通过 Update Tags 下发（反汇编依据：
//  RegistrySynchronization.networkSafeRegistries = STATIC 层 registries +
//  RegistrySynchronization.networkedRegistries；TagNetworkSerialization.serializeTagsToNetwork
//  只过滤空 payload）。因此包里的 entry id 必须是 **客户端内置注册表 id**。
//
//  客户端与服务端的 block/item/entity_type/... 由同一套 vanilla 代码注册，
//  顺序一致；所以从真实 1.21.11 服务端 Bootstrap 后导出即权威。
//
//  重新导出（需要 JDK21 + _testserver 的 paper jar 与 libraries）
//  --------------------------------------------------------------
//    cd build/tmp
//    python - <<'PY'
//    import glob, os
//    root = os.path.abspath(os.path.join('..', '..'))
//    libs = glob.glob(os.path.join(root, '_testserver/libraries/**/*.jar'), recursive=True)
//    cp = os.pathsep.join([os.path.join(root, '_testserver/versions/1.21.11/paper-1.21.11.jar')] + libs)
//    open('cp.txt', 'w').write(cp)
//    PY
//    javac -proc:none -encoding UTF-8 -cp "$(cat cp.txt)" -d . \
//        tools/codegen/gen-tags/data/DumpStaticRegistries.java
//    java -cp ".;$(cat cp.txt)" DumpStaticRegistries > registries_dump.tsv
//
//  产物 -> tools/codegen/gen-tags/data/static_registries_774.json
//  （block/item 另由生成器直接读 reference/mcdata/blocks.json / items.json）
// ============================================================================
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;

/** 导出 1.21.11 静态注册表 id 顺序：每行 "<registry>\t<id>\t<namespace:path>"，按 id 升序。 */
public final class DumpStaticRegistries {
    private DumpStaticRegistries() {}

    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        try {
            dump("block", BuiltInRegistries.BLOCK);
            dump("item", BuiltInRegistries.ITEM);
            dump("entity_type", BuiltInRegistries.ENTITY_TYPE);
            dump("fluid", BuiltInRegistries.FLUID);
            dump("game_event", BuiltInRegistries.GAME_EVENT);
            dump("point_of_interest_type", BuiltInRegistries.POINT_OF_INTEREST_TYPE);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(2);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void dump(String label, Registry registry) {
        List<Map.Entry> entries = new ArrayList<>(registry.entrySet());
        entries.sort(Comparator.comparingInt(entry -> registry.getId(entry.getValue())));
        StringBuilder builder = new StringBuilder(entries.size() * 40);
        int expected = 0;
        for (Map.Entry entry : entries) {
            int id = registry.getId(entry.getValue());
            String key = ((ResourceKey<?>) entry.getKey()).identifier().toString();
            if (id != expected) {
                System.err.println("[dump] " + label + " 非连续 id：期望 " + expected + " 实际 " + id
                        + " (" + key + ")");
            }
            expected = id + 1;
            builder.append(label).append('\t').append(id).append('\t').append(key).append('\n');
        }
        System.out.print(builder);
        System.err.println("[dump] " + label + " ids=" + entries.size());
    }
}
