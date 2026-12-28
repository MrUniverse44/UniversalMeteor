package me.blueslime.meteor.actions.compiler;

import java.util.*;

/** Legacy type:payload / type=payload and delimited headers with escaped quoted attributes. */
public final class ActionParser {
    public ActionNode parse(String source) {
        if (source == null || source.isBlank() || source.length() > 32768) {
            throw new IllegalArgumentException("Empty or oversized action");
        }
        String s = source.stripLeading();
        char first = s.charAt(0);
        if (first != '<' && first != '[') {
            int i = 0;
            while (i < s.length() && s.charAt(i) != ':' && s.charAt(i) != '=') {
                if (Character.isWhitespace(s.charAt(i))) {
                    throw new IllegalArgumentException("Missing action separator");
                }
                i++;
            }
            if (i == 0) {
                throw new IllegalArgumentException("Missing action type");
            }
            if (i == s.length()) {
                return new ActionNode(s.toLowerCase(Locale.ROOT), Map.of(), "");
            }
            return new ActionNode(
                s.substring(0, i).toLowerCase(Locale.ROOT),
                Map.of(),
                s.substring(i + 1).stripLeading()
            );
        }
        char end = first == '<' ? '>' : ']';
        int i = 1;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        int start = i;
        while (i < s.length() && !Character.isWhitespace(s.charAt(i)) && s.charAt(i) != end) {
            i++;
        }
        String name = s.substring(start, i).toLowerCase(Locale.ROOT);
        var attrs = new LinkedHashMap<String, String>();
        while (i < s.length()) {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
            if (i == s.length()) {
                break;
            }
            if (s.charAt(i) == end) {
                return new ActionNode(name, attrs, s.substring(i + 1).stripLeading());
            }
            int keyStart = i;
            while (i < s.length()
                && (Character.isLetterOrDigit(s.charAt(i))
                    || s.charAt(i) == '_'
                    || s.charAt(i) == '-')) {
                i++;
            }
            if (keyStart == i) {
                throw new IllegalArgumentException("Invalid attribute at " + i);
            }
            String key = s.substring(keyStart, i).toLowerCase(Locale.ROOT);
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
            if (i == s.length()) {
                throw new IllegalArgumentException("Unclosed action header");
            }
            if (s.charAt(i) != '=') {
                if (attrs.putIfAbsent(key, "true") != null || attrs.size() > 64) {
                    throw new IllegalArgumentException("Invalid/duplicate attribute " + key);
                }
                continue;
            }
            i++;
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
            if (i == s.length()) {
                throw new IllegalArgumentException("Missing value");
            }
            var value = new StringBuilder();
            char q = s.charAt(i);
            if (q == '"' || q == '\'') {
                i++;
                boolean closed = false;
                while (i < s.length()) {
                    char c = s.charAt(i++);
                    if (c == q) {
                        closed = true;
                        break;
                    }
                    if (c == '\\') {
                        if (i == s.length()) {
                            throw new IllegalArgumentException("Unfinished escape");
                        }
                        char next = s.charAt(i++);
                        if (next != q && next != '\\') {
                            value.append('\\');
                        }
                        c = next;
                    }
                    value.append(c);
                }
                if (!closed) {
                    throw new IllegalArgumentException("Unclosed attribute " + key);
                }
            } else {
                while (i < s.length()
                    && !Character.isWhitespace(s.charAt(i))
                    && s.charAt(i) != end) {
                    value.append(s.charAt(i++));
                }
            }
            if (attrs.putIfAbsent(key, value.toString()) != null || attrs.size() > 64) {
                throw new IllegalArgumentException("Invalid/duplicate attribute " + key);
            }
        }
        throw new IllegalArgumentException("Unclosed action header");
    }

    /**
     * Split explicit inline chains at an unquoted && followed by an action header/name separator.
     */
    public List<String> splitInline(String source) {
        Objects.requireNonNull(source);
        var lines = new ArrayList<String>();
        char quote = 0;
        boolean escaped = false;
        int start = 0;
        for (int i = 0; i < source.length(); i++) {
            char ch = source.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                escaped = true;
                continue;
            }
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
                continue;
            }
            if (ch == '"' || ch == '\'') {
                quote = ch;
                continue;
            }
            if (ch == '&'
                && i + 1 < source.length()
                && source.charAt(i + 1) == '&'
                && looksLikeAction(source, i + 2)) {
                String part = source.substring(start, i).strip();
                if (!part.isEmpty()) {
                    lines.add(part);
                }
                start = ++i + 1;
            }
        }
        var last = source.substring(start).strip();
        if (!last.isEmpty()) {
            lines.add(last);
        }
        return List.copyOf(lines);
    }

    private boolean looksLikeAction(String source, int at) {
        while (at < source.length() && Character.isWhitespace(source.charAt(at))) {
            at++;
        }
        if (at == source.length()) {
            return false;
        }
        if (source.charAt(at) == '<' || source.charAt(at) == '[') {
            return true;
        }
        int from = at;
        while (at < source.length()
            && (Character.isLetterOrDigit(source.charAt(at))
                || source.charAt(at) == '_'
                || source.charAt(at) == '-')) {
            at++;
        }
        return from < at
            && at < source.length()
            && (source.charAt(at) == ':' || source.charAt(at) == '=');
    }
}
