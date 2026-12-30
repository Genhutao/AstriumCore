package com.mcchajian.rt.bukkit;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;

/** Replay a local server's attributes including range clipping and mixed operation order. */
public final class AttributeParity {
    public static void main(String[] args) throws Exception {
        var ops = AttributeModifier.Operation.values();
        int checks = 0;
        try (var data = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(args[0]))))) {
            int size = data.readInt();
            if (size != Attribute.values().length) throw new AssertionError("Attribute count " + size);
            for (int i = 0; i < size; i++) {
                var key = data.readUTF();
                var attr = AttributeInstanceImpl.parseAttribute(key);
                var instance = new AttributeInstanceImpl(attr, ignored -> {});
                if (instance.getDefaultValue() != data.readDouble())
                    throw new AssertionError("Missing or incorrect default for " + key);
                int cases = data.readInt();
                for (int sample = 0; sample < cases; sample++) {
                    instance.setBaseValue(data.readDouble());
                    int count = data.readUnsignedByte();
                    for (int m = 0; m < count; m++) {
                        var op = ops[data.readUnsignedByte()];
                        instance.addTransientModifier(new AttributeModifier(
                                new NamespacedKey("test", "m" + m), data.readDouble(), op));
                    }
                    double expected = data.readDouble();
                    double value = instance.getValue();
                    if (Double.doubleToLongBits(value) != Double.doubleToLongBits(expected))
                        throw new AssertionError(key + " sample=" + sample + " expected=" + expected + " got=" + value);
                    for (var modifier : instance.getModifiers()) instance.removeModifier(modifier);
                    checks++;
                }
            }
            if (checks != size * 150 || data.read() != -1) throw new AssertionError("Bad sample count " + checks);
            System.out.println("PASS attributes=" + size + " modifier samples=" + checks);
        }
    }
}
