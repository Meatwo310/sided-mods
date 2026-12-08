package net.meatwo310.sidedmods;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Matches mod files against a list of user supplied entries.
 * <p>
 * An entry that is a valid mod id (for example {@code jei}) matches every mod file that declares that mod id.
 * Any other entry is a file name pattern, where {@code *} matches any run of characters and {@code ?} matches a
 * single character (for example {@code jei-*.jar}). File name patterns are case-insensitive.
 */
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
                entries.add(new Entry(value, value, null));
            } else {
                entries.add(new Entry(value, null, globToPattern(value)));
            }
        }
        return new ModSelector(List.copyOf(entries));
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * @return the first entry matching the given file, if any.
     */
    public Optional<String> match(String fileName, Collection<String> modIds) {
        for (var entry : entries) {
            if (entry.modId != null ? modIds.contains(entry.modId) : entry.fileName.matcher(fileName).matches()) {
                return Optional.of(entry.raw);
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

    private record Entry(String raw, String modId, Pattern fileName) {}
}
