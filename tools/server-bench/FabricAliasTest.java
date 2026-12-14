package com.mcchajian.rt.mod;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public class FabricAliasTest {
    static ModMetadata mod(String id) {
        return new ModMetadata(ModLoaderType.FABRIC, Path.of(id + ".jar"), "fabric.mod.json",
                id, "1.2.0", id, "", "*", "", "");
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        var provider = mod("fabric-api");
        provider.provides.add("fabric");
        var consumer = mod("consumer");
        consumer.depends.put("fabric", List.of(">=1.0.0"));
        var mods = List.of(consumer, provider);
        check(ModDependencyResolver.resolve(mods, Map.of()).order.equals(List.of("fabric-api", "consumer")));
        consumer.depends.put("fabric", List.of(">=2.0.0"));
        check(ModDependencyResolver.resolve(mods, Map.of()).failures.containsKey("consumer"));
        consumer.depends.put("fabric", List.of("*"));
        provider.depends.put("fabricloader", List.of(">=0.17.3"));
        check(ModDependencyResolver.resolve(mods, Map.of("fabricloader", "0.16.9")).failures.size() == 2);
        provider.depends.clear();
        provider.depends.put("consumer", List.of("*"));
        check(ModDependencyResolver.resolve(mods, Map.of()).failures.size() == 2);
        provider.depends.clear();
        var other = mod("other");
        other.provides.add("fabric");
        check(ModDependencyResolver.resolve(List.of(provider, consumer, other), Map.of()).failures.containsKey("consumer"));
        check(ModDependencyResolver.resolve(List.of(consumer, provider, other, mod("fabric")), Map.of()).failures.isEmpty());
        check(consumer.dependencyId("fabric").equals("fabric"));
        check(ModDependencyResolver.resolve(List.of(consumer), Map.of()).failures.containsKey("consumer"));
        System.out.println("Fabric alias tests passed");
    }
}
