package com.mcchajian.rt.command;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

import com.mcchajian.rt.inventory.Nbt;

/** Expand a function or function tag into single command lines before dispatching any of them. */
final class FunctionMacros {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]+");
    private static final int MAX_LINE = 32767;

    private final Nbt.CompoundTag arguments;
    private final Map<String, String> values = new HashMap<>();
    private int substitutionsLeft = 65536;
    private int charactersLeft = 8 * 1024 * 1024;

    FunctionMacros(Nbt.CompoundTag arguments) {
        this.arguments = arguments;
    }

    String expand(String function, String line) {
        int start = 1;
        int open = line.indexOf("$(", start);
        if (open < 0) throw new IllegalArgumentException("Missing macro placeholder in function " + function);
        StringBuilder command = new StringBuilder();
        do {
            int close = line.indexOf(')', open + 2);
            if (close < 0) throw new IllegalArgumentException("Unclosed macro placeholder in function " + function);
            if (close - open > MAX_LINE || !NAME.matcher(line).region(open + 2, close).matches()) {
                throw new IllegalArgumentException("Invalid macro parameter name in function " + function);
            }
            if (--substitutionsLeft < 0) throw new IllegalArgumentException("Function macro substitution limit exceeded");
            String name = line.substring(open + 2, close);
            String value = values.get(name);
            if (value == null) {
                if (arguments == null || arguments.get(name) == null) {
                    throw new IllegalArgumentException("Missing macro argument '" + name + "' in function " + function);
                }
                value = render(arguments.get(name));
                if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("Macro argument '" + name + "' contains an invalid control character");
                }
                values.put(name, value);
            }
            checkLength(command.length() + (open - start) + value.length());
            command.append(line, start, open).append(value);
            start = close + 1;
            open = line.indexOf("$(", start);
        } while (open >= 0);
        checkLength(command.length() + (line.length() - start));
        command.append(line, start, line.length());
        charactersLeft -= command.length();
        String result = command.toString();
        if (result.isBlank()) throw new IllegalArgumentException("Empty macro command in function " + function);
        return result;
    }

    private void checkLength(int length) {
        if (length > MAX_LINE || length > charactersLeft) {
            throw new IllegalArgumentException("Function macro expansion limit exceeded");
        }
    }

    /** Bare scalar values use their argument text. Nested NBT retains numeric types and quoting. */
    private static String render(Nbt.Tag value) {
        return switch (value) {
            case Nbt.StringTag s -> s.value();
            case Nbt.ByteTag b -> Byte.toString(b.value());
            case Nbt.ShortTag s -> Short.toString(s.value());
            case Nbt.IntTag i -> Integer.toString(i.value());
            case Nbt.LongTag l -> Long.toString(l.value());
            case Nbt.FloatTag f -> new BigDecimal(Float.toString(f.value())).stripTrailingZeros().toPlainString();
            case Nbt.DoubleTag d -> BigDecimal.valueOf(d.value()).stripTrailingZeros().toPlainString();
            default -> Snbt.stringify(value, MAX_LINE);
        };
    }
}
