package net.minecraft;

/**
 * Description-id chain for {@code Item} / {@code Item.Properties}, the item counterpart of
 * {@link ShadowBlockBehaviour}.
 *
 * <p>bigglobe's {@code BigGlobeItems.register} validates
 * {@code item.getDescriptionId().equals(Util.makeDescriptionId(item instanceof BlockItem ? "block"
 * : "item", id))}. The generated {@code Item(Properties)} ctor runs {@code ShadowStacks.initItem}
 * but never stored the description id, and subclasses (BlockItem, ...) call
 * {@code super(shadowBytes)} directly and never run {@code Item(Properties)} at all.
 *
 * <p>Real implementation (decompiled):
 * <pre>
 *   Item(Properties) { this.descriptionId = properties.effectiveDescriptionId(); }
 *   Item.getDescriptionId() = this.descriptionId;
 *   effectiveDescriptionId() = descriptionId.get(Objects.requireNonNull(id, "Item id not set"));
 *   Item.Properties.descriptionId default = key -&gt; Util.makeDescriptionId("item", key.identifier());
 *   useBlockDescriptionPrefix() -> "block" prefix; useItemDescriptionPrefix() -> "item" prefix;
 *   overrideDescription(s) -> DependantName.fixed(s); setId(key) stores field_54117 (id).
 * </pre>
 *
 * <p>Mapping facts: Item=class_1792 (descriptionId field_8014 = descriptionId, getter
 * method_7876), Properties=class_1792$class_1793 (id field_54117, descriptionId field_54118,
 * setId method_63686, useBlockDescriptionPrefix method_63685, useItemDescriptionPrefix
 * method_63687, overrideDescription method_63684, effectiveDescriptionId method_63689).
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class ShadowItemBehaviour {
    private ShadowItemBehaviour() {}

    /** DependantName adding a "item." / "block." prefix to the key identifier. */
    static final class PrefixName implements class_10162 {
        final String prefix;

        PrefixName(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public Object get(class_5321 key) {
            if (key == null) {
                return prefix + ".unknown";
            }
            final Object loc = key.method_29177();
            if (loc instanceof class_2960) {
                return prefix + "." + ((class_2960) loc).method_12836() + "."
                        + ((class_2960) loc).method_12832();
            }
            return prefix + ".unknown";
        }
    }

    /** {@code Item.Properties.effectiveDescriptionId()}. */
    public static String effectiveDescriptionId(class_1792.class_1793 props) {
        if (props == null) {
            return "item.unknown";
        }
        final Object dn = props.getField_54118();
        if (dn instanceof ShadowBlockBehaviour.FixedName) {
            final Object fixed = ((ShadowBlockBehaviour.FixedName) dn).value;
            if (fixed instanceof String) {
                return (String) fixed;
            }
        }
        final String prefix = dn instanceof PrefixName ? ((PrefixName) dn).prefix : "item";
        final Object key = props.getField_54117();
        if (key instanceof class_5321) {
            final Object loc = ((class_5321) key).method_29177();
            if (loc instanceof class_2960) {
                return prefix + "." + ((class_2960) loc).method_12836() + "."
                        + ((class_2960) loc).method_12832();
            }
        }
        return prefix + ".unknown";
    }

    /** {@code Item.getDescriptionId()}. */
    public static String descriptionId(class_1792 self) {
        final String direct = self.getField_8014();
        if (direct != null) {
            return direct;
        }
        return self.field_8014 != null ? self.field_8014 : "item.unknown";
    }

    public static class_1792.class_1793 setId(class_1792.class_1793 props, class_5321 key) {
        props.setField_54117(key);
        props.field_54117 = key;
        return props;
    }

    public static class_1792.class_1793 overrideDescription(class_1792.class_1793 props,
                                                            String description) {
        final class_10162 name = ShadowBlockBehaviour.fixedName(description);
        props.setField_54118(name);
        props.field_54118 = name;
        return props;
    }

    public static class_1792.class_1793 useBlockDescriptionPrefix(class_1792.class_1793 props) {
        final class_10162 name = new PrefixName("block");
        props.setField_54118(name);
        props.field_54118 = name;
        return props;
    }

    public static class_1792.class_1793 useItemDescriptionPrefix(class_1792.class_1793 props) {
        final class_10162 name = new PrefixName("item");
        props.setField_54118(name);
        props.field_54118 = name;
        return props;
    }
}
