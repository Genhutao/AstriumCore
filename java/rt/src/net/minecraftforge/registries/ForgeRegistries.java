package net.minecraftforge.registries;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Forge 内置注册表句柄集合（最小实现：只保留注册表身份，不含条目存储）。
 *
 * <p>真实 Forge 的字段类型是 {@code IForgeRegistry<Block>} 等 Minecraft 类型；泛型在运行时
 * 被擦除，因此 mod 的字节码只依赖字段描述符 {@code IForgeRegistry} 与字段名，本实现用
 * {@code IForgeRegistry<Object>} 可正确解析字段访问。方块/物品本体类型来自 Minecraft，
 * 本实现不伪造，见报告"遗留"。</p>
 */
public final class ForgeRegistries {

    public static final IForgeRegistry<Object> BLOCKS = new SimpleRegistry("blocks");
    public static final IForgeRegistry<Object> ITEMS = new SimpleRegistry("items");
    public static final IForgeRegistry<Object> ENTITY_TYPES = new SimpleRegistry("entity_types");
    public static final IForgeRegistry<Object> BLOCK_ENTITY_TYPES = new SimpleRegistry("block_entity_types");
    public static final IForgeRegistry<Object> FLUIDS = new SimpleRegistry("fluids");
    public static final IForgeRegistry<Object> SOUND_EVENTS = new SimpleRegistry("sound_events");
    public static final IForgeRegistry<Object> MOB_EFFECTS = new SimpleRegistry("mob_effects");
    public static final IForgeRegistry<Object> POTIONS = new SimpleRegistry("potions");
    public static final IForgeRegistry<Object> ENCHANTMENTS = new SimpleRegistry("enchantments");
    public static final IForgeRegistry<Object> ATTRIBUTES = new SimpleRegistry("attributes");
    public static final IForgeRegistry<Object> MENU_TYPES = new SimpleRegistry("menu_types");
    public static final IForgeRegistry<Object> RECIPE_SERIALIZERS = new SimpleRegistry("recipe_serializers");
    public static final IForgeRegistry<Object> CREATIVE_MODE_TABS = new SimpleRegistry("creative_mode_tabs");
    public static final IForgeRegistry<Object> PARTICLES = new SimpleRegistry("particles");

    private static final List<IForgeRegistry<?>> ALL;

    static {
        final List<IForgeRegistry<?>> all = new ArrayList<IForgeRegistry<?>>();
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
        all.add(PARTICLES);
        ALL = Collections.unmodifiableList(all);
    }

    private ForgeRegistries() {
    }

    /** 全部内置注册表（按声明顺序，派发 RegisterEvent 的顺序即为该顺序）。 */
    public static List<IForgeRegistry<?>> all() {
        return ALL;
    }

    private static final class SimpleRegistry implements IForgeRegistry<Object> {

        private final String name;

        SimpleRegistry(final String name) {
            this.name = name;
        }

        @Override
        public String registryName() {
            return name;
        }

        @Override
        public String toString() {
            return "IForgeRegistry[" + name + "]";
        }
    }
}
