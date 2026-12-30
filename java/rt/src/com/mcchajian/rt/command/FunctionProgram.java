package com.mcchajian.rt.command;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import com.mcchajian.rt.inventory.Nbt;

/** An ordered group of functions. The cache holds only source templates, never argument data. */
record FunctionProgram(List<Member> members, int bytes, boolean hasMacros) {
    static final FunctionProgram EMPTY = new FunctionProgram(List.of(), 0, false);
    static final int MAX_LINES = 4 * CommandFunctions.MAX_COMMANDS;

    record Member(String name, List<String> lines, boolean macro) {}

    static FunctionProgram read(String id, boolean required) {
        List<String> ids = id.startsWith("#") ? new FunctionTags().resolve(id, required) : List.of(id);
        if (ids.isEmpty()) {
            if (required) throw new IllegalArgumentException("Empty function tag: " + id);
            return EMPTY;
        }
        List<Member> members = new ArrayList<>(ids.size());
        int remaining = 8 * 1024 * 1024;
        int remainingLines = MAX_LINES;
        int estimate = 128 + 2 * id.length();
        boolean hasMacros = false;
        for (String name : ids) {
            String content = CommandFunctions.readFunction(name);
            if (content == null) throw new IllegalArgumentException("Unknown function: " + name);
            remaining -= content.length();
            if (remaining < 0) throw new IllegalArgumentException("Function group size limit exceeded");
            List<String> lines = CommandFunctions.parseLines(content);
            remainingLines -= lines.size();
            if (remainingLines < 0) throw new IllegalArgumentException("Function group line limit exceeded");
            boolean macro = false;
            estimate += 128 + 2 * name.length();
            for (String line : lines) {
                macro |= line.startsWith("$");
                estimate += 64 + 2 * line.length();
            }
            hasMacros |= macro;
            members.add(new Member(name, List.copyOf(lines), macro));
        }
        return new FunctionProgram(List.copyOf(members), estimate, hasMacros);
    }

    FunctionProgram bind(Nbt.CompoundTag arguments) {
        if (!hasMacros) return this;
        FunctionMacros macros = new FunctionMacros(arguments);
        List<Member> result = new ArrayList<>(members.size());
        int estimate = bytes;
        for (Member member : members) {
            if (!member.macro()) {
                result.add(member);
                continue;
            }
            List<String> lines = new ArrayList<>(member.lines().size());
            for (String line : member.lines()) {
                String expanded = line.startsWith("$") ? macros.expand(member.name(), line) : line;
                estimate += 2 * (expanded.length() - line.length());
                lines.add(expanded);
            }
            result.add(new Member(member.name(), lines, false));
        }
        return new FunctionProgram(result, estimate, false);
    }

    /** Accessed under the CommandFunctions monitor. Upper bounds include estimated string overhead. */
    static final class Cache {
        private static final int MAX_BYTES = 8 * 1024 * 1024;
        private static final int MAX_ENTRIES = 256;
        private final LinkedHashMap<String, FunctionProgram> templates = new LinkedHashMap<>(16, 0.75f, true);
        private int bytes;

        FunctionProgram get(String id) {
            FunctionProgram program = templates.get(id);
            if (program != null) return program;
            program = read(id, true);
            if (program.bytes > MAX_BYTES) return program;
            while (templates.size() >= MAX_ENTRIES || bytes + program.bytes > MAX_BYTES) {
                bytes -= templates.pollFirstEntry().getValue().bytes;
            }
            templates.put(id, program);
            bytes += program.bytes;
            return program;
        }

        void clear() {
            templates.clear();
            bytes = 0;
        }
    }
}
