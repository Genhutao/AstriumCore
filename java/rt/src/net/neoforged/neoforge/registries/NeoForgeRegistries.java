package net.neoforged.neoforge.registries;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 注册表句柄集合（本站扩展）。
 *
 * <p>真实 NeoForge 用 {@code BuiltInRegistries.BLOCK}（Minecraft 类）与
 * {@code NeoForgeRegistries.Keys}；本实现没有 Minecraft 类，故提供同名风格的句柄供
 * {@link DeferredRegister#create(Object, String)} 使用。真实 mod 的
 * {@code DeferredRegister.create(BuiltInRegistries.BLOCK, ...)} 会因缺
 * {@code net.minecraft.core.registries.BuiltInRegistries} 明确报错（见报告"遗留"）。</p>
 */
public final class NeoForgeRegistries {

    public static final RegistryHandle BLOCKS = new RegistryHandle("blocks");
    public static final RegistryHandle ITEMS = new RegistryHandle("items");
    public static final RegistryHandle ENTITY_TYPES = new RegistryHandle("entity_types");
    public static final RegistryHandle BLOCK_ENTITY_TYPES = new RegistryHandle("block_entity_types");
    public static final RegistryHandle FLUIDS = new RegistryHandle("fluids");
    public static final RegistryHandle SOUND_EVENTS = new RegistryHandle("sound_events");
    public static final RegistryHandle MOB_EFFECTS = new RegistryHandle("mob_effects");
    public static final RegistryHandle POTIONS = new RegistryHandle("potions");
    public static final RegistryHandle ENCHANTMENTS = new RegistryHandle("enchantments");
    public static final RegistryHandle ATTRIBUTES = new RegistryHandle("attributes");
    public static final RegistryHandle MENU_TYPES = new RegistryHandle("menu_types");
    public static final RegistryHandle RECIPE_SERIALIZERS = new RegistryHandle("recipe_serializers");
    public static final RegistryHandle CREATIVE_MODE_TABS = new RegistryHandle("creative_mode_tabs");

    private static final List<RegistryHandle> ALL;

    static {
        final List<RegistryHandle> all = new ArrayList<RegistryHandle>();
        all.add(BLOCKS);
        all.add(ITEMS);
        all.add(ENTITY_TYPES);
        all.add(BLOCK_ENTITY_TYPES);
        all.add(FLUIDS);
        all.add(SOUND_EVENTS);
        all.add(MOB_EFFECTS);
        all.add(POTIONS);
        all.add(ENCHANTMENTS);
        all.add(ATTRIBUTES);
        all.add(MENU_TYPES);
        all.add(RECIPE_SERIALIZERS);
        all.add(CREATIVE_MODE_TABS);
        ALL = Collections.unmodifiableList(all);
    }

    private NeoForgeRegistries() {
    }

    public static List<RegistryHandle> all() {
        return ALL;
    }
}
