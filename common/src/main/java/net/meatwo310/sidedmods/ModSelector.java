package net.meatwo310.sidedmods;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

public final class ModSelector {
    private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_]{1,63}");

    private final List<Entry> entries;

    private ModSelector(List<Entry> entries) {
        this.entries = entries;
    }

    public static ModSelector of(Collection<String> rawEntries) {
        var entries = new ArrayList<Entry>();
        for (var raw : rawEntries) {
            var value = raw.trim();
            if (value.isEmpty()) continue;
            if (MOD_ID.matcher(value).matches()) {
                entries.add(new ModIdEntry(value, value));
            } else {
                entries.add(new GlobEntry(value, globToPattern(value)));
            }
        }
        return new ModSelector(List.copyOf(entries));
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public Optional<String> match(String fileName, Collection<String> modIds) {
        for (var entry : entries) {
            if (entry.matches(fileName, modIds)) {
                return Optional.of(entry.raw());
            }
        }
        return Optional.empty();
    }

    private static Pattern globToPattern(String glob) {
        var regex = new StringBuilder();
        var literal = new StringBuilder();
        for (char c : glob.toCharArray()) {
            if (c == '*' || c == '?') {
                if (!literal.isEmpty()) {
                    regex.append(Pattern.quote(literal.toString()));
                    literal.setLength(0);
                }
                regex.append(c == '*' ? ".*" : ".");
            } else {
                literal.append(c);
            }
        }
        if (!literal.isEmpty()) regex.append(Pattern.quote(literal.toString()));
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private sealed interface Entry {
        String raw();

        boolean matches(String fileName, Collection<String> modIds);
    }

    private record ModIdEntry(String raw, String modId) implements Entry {
        @Override
        public boolean matches(String fileName, Collection<String> modIds) {
            return modIds.contains(modId);
        }
    }

    private record GlobEntry(String raw, Pattern pattern) implements Entry {
        @Override
        public boolean matches(String fileName, Collection<String> modIds) {
            return pattern.matcher(fileName).matches();
        }
    }
}
