import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.ai.attributes.RangedAttribute;
import org.bukkit.entity.EntityType;

/** Capture Bukkit type metadata plus geometry and base attributes from the same server. */
@SuppressWarnings({"deprecation", "unchecked", "removal"})
public final class EntityProbe {
    private static final int ATTRIBUTES = 35;

    private static AttributeSupplier values(net.minecraft.world.entity.EntityType<?> type) {
        if (!DefaultAttributes.hasSupplier(type)) return null;
        return DefaultAttributes.getSupplier((net.minecraft.world.entity.EntityType<? extends LivingEntity>) type);
    }

    private static void writeModifiers(Path output) throws IOException {
        var registry = BuiltInRegistries.ATTRIBUTE;
        int samples = 0;
        var random = new java.util.Random(741331L);
        var ops = AttributeModifier.Operation.values();
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(output)))) {
            out.writeInt(registry.size());
            for (var attr : registry) {
                var key = registry.getKey(attr);
                out.writeUTF(key.toString());
                out.writeDouble(attr.getDefaultValue());
                out.writeInt(150);
                for (int i = 0; i < 150; i++) {
                    var inst = new AttributeInstance(registry.wrapAsHolder(attr), ignored -> {});
                    var base = switch (i) {
                        case 0 -> 20.0;
                        case 1 -> attr.getDefaultValue();
                        case 2 -> Double.MAX_VALUE;
                        case 3 -> -Double.MAX_VALUE;
                        default -> random.nextInt(-1024, 8193) / 64.0;
                    };
                    inst.setBaseValue(base);
                    out.writeDouble(base);
                    int count = i == 0 ? 3 : i <= 3 ? 0 : random.nextInt(10);
                    out.writeByte(count);
                    for (int j = 0; j < count; j++) {
                        var modifier = i == 0 ? switch (j) {
                            case 0 -> AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL;
                            case 1 -> AttributeModifier.Operation.ADD_VALUE;
                            default -> AttributeModifier.Operation.ADD_MULTIPLIED_BASE;
                        } : ops[random.nextInt(ops.length)];
                        double magnitude = i == 0 ? new double[] {0.2, 5, 0.5}[j]
                                : random.nextInt(-100, 241) / 64.0;
                        inst.addTransientModifier(new AttributeModifier(Identifier.parse("test:m" + j), magnitude, modifier));
                        out.writeByte(modifier.ordinal());
                        out.writeDouble(magnitude);
                    }
                    double value = inst.getValue();
                    if (i == 0 && key.getPath().equals("max_health") && value != 45.0)
                        throw new IllegalStateException("Unexpected max health " + value);
                    out.writeDouble(value);
                    samples++;
                }
            }
        }
        System.out.println("modifier samples=" + samples);
    }

    public static void main(String[] args) throws IOException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (args.length > 1) writeModifiers(Path.of(args[1]));
        var types = BuiltInRegistries.ENTITY_TYPE;
        var attrs = BuiltInRegistries.ATTRIBUTE;
        EntityType[] entries = EntityType.values();
        if (types.size() != entries.length - 1 || attrs.size() != ATTRIBUTES) {
            throw new IllegalStateException("Unexpected registry size " + types.size() + "/" + attrs.size());
        }
        int total = 0, living = 0, suppliers = 0;
        try (var out = new DataOutputStream(new BufferedOutputStream(
                new GZIPOutputStream(Files.newOutputStream(Path.of(args[0])))))) {
            out.writeInt(0x454E5432);
            out.writeInt(entries.length);
            out.writeInt(attrs.size());
            for (var attribute : attrs) {
                out.writeUTF(attrs.getKey(attribute).getPath());
                out.writeUTF(attribute.getDescriptionId());
                out.writeUTF(attribute.sentiment.name());
                if (!(attribute instanceof RangedAttribute range)) throw new IllegalStateException("Missing range " + attribute);
                out.writeInt(attrs.getId(attribute));
                out.writeDouble(attribute.getDefaultValue());
                out.writeDouble(range.getMinValue());
                out.writeDouble(range.getMaxValue());
            }
            for (EntityType api : entries) {
                out.writeUTF(api.name());
                out.writeUTF(api.getName() == null ? "" : api.getName());
                out.writeUTF(api.getEntityClass() == null ? "" : api.getEntityClass().getName());
                out.writeShort(api.getTypeId());
                out.writeBoolean(api.isSpawnable());
                out.writeBoolean(api.isAlive());
                if (api.isAlive()) living++;
                if (api == EntityType.UNKNOWN) continue;
                Identifier key = Identifier.parse(api.getKey().toString());
                if (!types.containsKey(key)) throw new IllegalArgumentException("Missing " + key);
                var type = types.getValue(key);
                out.writeUTF(type.getDescriptionId());
                var size = type.getDimensions();
                out.writeFloat(size.width());
                out.writeFloat(size.height());
                out.writeFloat(size.eyeHeight());
                var supplier = values(type);
                if (supplier != null) {
                    suppliers++;
                    int index = 0;
                    for (var attr : attrs) {
                        var holder = attrs.wrapAsHolder(attr);
                        if (supplier.hasAttribute(holder)) {
                            if (!supplier.getAttributeInstance(holder).getModifiers().isEmpty()) {
                                throw new IllegalStateException("Unexpected default modifiers on " + api);
                            }
                            out.writeByte(index);
                            out.writeDouble(supplier.getBaseValue(holder));
                            out.writeDouble(supplier.getValue(holder));
                            total++;
                        }
                        index++;
                    }
                }
                out.writeByte(255);
            }
        }
        System.out.println("types=" + entries.length + " living=" + living + " suppliers="
                + suppliers + " attributes=" + total);
    }
}
