package net.minecraft;

/**
 * Real behaviour for the BlockBehaviour description-id chain, which the generator left as stubs.
 *
 * <p>bigglobe's {@code BigGlobeBlocks.register(String, Block)} validates
 * {@code block.getDescriptionId().equals(Util.makeDescriptionId("block", id))} and threw
 * {@code IllegalArgumentException: Name mismatch}. The generated
 * {@code BlockBehaviour.getDescriptionId()} returned a synthetic
 * {@code "block." + identityHashCode} placeholder instead of {@code properties.effectiveDescriptionId()}.
 *
 * <p>Real implementation (decompiled):
 * <pre>
 *   BlockBehaviour(Properties properties) { this.descriptionId = properties.effectiveDescriptionId(); }
 *   BlockBehaviour.getDescriptionId() = this.descriptionId;
 *   effectiveDescriptionId() = this.descriptionId.get(Objects.requireNonNull(this.id, "Block id not set"));
 *   Properties.descriptionId default = key -&gt; Util.makeDescriptionId("block", key.identifier());
 *   Properties.overrideDescription(String s) { this.descriptionId = DependantName.fixed(s); return this; }
 * </pre>
 * We compute the same thing lazily from the retained Properties: a fixed override wins, otherwise
 * {@code "block." + namespace + "." + path} from the block key set via {@code setId}.
 *
 * <p>All three properties fields are slot-backed: setters write only the ShadowMemory slot, not the
 * plain Java field, so they must be read through getField_* accessors.
 *
 * <p>Mapping facts (verified on the generated tree): BlockBehaviour=class_4970 (inherited property
 * field {@code field_23155}=properties, descriptionId slot {@code field_54005}), Properties=
 * class_4970.class_2251 (descriptionId slot {@code field_54008}=DependantName, id slot
 * {@code field_54006}=ResourceKey), DependantName=class_10162, ResourceKey.identifier()=
 * class_5321.method_29177(), ResourceLocation.getNamespace()=class_2960.method_12836(),
 * getPath()=method_12832().
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class ShadowBlockBehaviour {
    private ShadowBlockBehaviour() {}

    /** {@code DependantName.fixed(Object)}. */
    public static class_10162 fixedName(Object value) {
        return new FixedName(value);
    }

    /** Holder for {@code DependantName.fixed(value)}. */
    static final class FixedName implements class_10162 {
        final Object value;

        FixedName(Object value) {
            this.value = value;
        }

        @Override
        public Object get(class_5321 key) {
            return value;
        }
    }

    /** {@code BlockBehaviour.getDescriptionId()}. */
    public static String descriptionId(class_4970 self) {
        final String direct = self.getField_54005();
        if (direct != null) {
            return direct;
        }
        final class_4970.class_2251 props = self.field_23155;
        if (props != null) {
            final Object dn = props.getField_54008();
            if (dn instanceof FixedName) {
                final Object fixed = ((FixedName) dn).value;
                if (fixed instanceof String) {
                    return (String) fixed;
                }
            }
            final Object key = props.getField_54006();
            if (key instanceof class_5321) {
                final Object loc = ((class_5321) key).method_29177();
                if (loc instanceof class_2960) {
                    return "block." + ((class_2960) loc).method_12836() + "."
                            + ((class_2960) loc).method_12832();
                }
            }
        }
        return "block.unknown";
    }

    /** {@code BlockBehaviour.Properties.overrideDescription(String)}. */
    public static class_4970.class_2251 overrideDescription(class_4970.class_2251 props,
                                                            String description) {
        props.setField_54008(fixedName(description));
        return props;
    }
}
