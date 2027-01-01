package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.advancement.AdvancementService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.entity.Player;

/** Parse advancements={id=true,other={criterion=false}} into read-only live progress checks. */
final class AdvancementSelector {
    private record Test(Advancement advancement, boolean done, Map<String, Boolean> criteria) {
        boolean matches(Player player) {
            var progress = player.getAdvancementProgress(advancement);
            if (criteria == null) return progress.isDone() == done;
            for (var criterion : criteria.entrySet()) {
                if ((progress.getDateAwarded(criterion.getKey()) != null) != criterion.getValue()) return false;
            }
            return true;
        }
    }

    private final List<Test> tests = new ArrayList<>();

    static AdvancementSelector read(String text) {
        Parser parser = new Parser(text);
        var result = new AdvancementSelector();
        var keys = new HashSet<String>();
        parser.expect('{');
        if (!parser.take('}')) {
            do {
                String id = CommandResources.id(parser.name(), "advancement");
                if (!keys.add(id)) throw invalid("duplicate advancement " + id);
                Advancement advancement = AdvancementService.getAdvancement(NamespacedKey.fromString(id));
                if (advancement == null) throw invalid("unknown or unsupported advancement " + id);
                parser.expect('=');
                if (!parser.take('{')) {
                    result.tests.add(new Test(advancement, parser.flag(), null));
                    continue;
                }
                var criteria = new LinkedHashMap<String, Boolean>();
                if (!parser.take('}')) {
                    do {
                        String criterion = parser.name();
                        if (!advancement.getCriteria().contains(criterion)) {
                            throw invalid("unknown criterion " + criterion + " for " + id);
                        }
                        parser.expect('=');
                        if (criteria.put(criterion, parser.flag()) != null) throw invalid("duplicate criterion " + criterion);
                    } while (parser.take(','));
                    parser.expect('}');
                }
                result.tests.add(new Test(advancement, false, Map.copyOf(criteria)));
            } while (parser.take(','));
            parser.expect('}');
        }
        if (!parser.end()) throw invalid("trailing text");
        return result.tests.isEmpty() ? null : result;
    }

    boolean matches(Player player) {
        try {
            for (Test test : tests) if (!test.matches(player)) return false;
            return true;
        } catch (UnsupportedOperationException | IllegalStateException unavailable) {
            throw new IllegalArgumentException("Advancement progress unavailable for " + player.getName(), unavailable);
        }
    }

    private static IllegalArgumentException invalid(String error) {
        return new IllegalArgumentException("Invalid advancements selector: " + error);
    }

    private static final class Parser {
        final String source;
        int offset, terms;

        Parser(String source) {
            this.source = source;
        }

        boolean end() {
            while (offset < source.length() && Character.isWhitespace(source.charAt(offset))) ++offset;
            return offset == source.length();
        }

        boolean take(char c) {
            if (end() || source.charAt(offset) != c) return false;
            ++offset;
            return true;
        }

        void expect(char c) {
            if (!take(c)) throw invalid("expected '" + c + "'");
        }

        String name() {
            if (++terms > 64) throw invalid("too many conditions");
            if (end()) throw invalid("missing key");
            int start = offset;
            while (offset < source.length()) {
                char c = source.charAt(offset);
                if (c == '=' || c == ',' || c == '{' || c == '}' || Character.isWhitespace(c)) break;
                ++offset;
            }
            if (start == offset) throw invalid("missing key");
            return source.substring(start, offset);
        }

        boolean flag() {
            if (end()) throw invalid("missing boolean");
            if (source.startsWith("true", offset)) {
                offset += 4;
                return true;
            }
            if (source.startsWith("false", offset)) {
                offset += 5;
                return false;
            }
            throw invalid("expected true or false");
        }
    }
}
