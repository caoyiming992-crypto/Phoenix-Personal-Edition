package org.phoenixpersonal.gr.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small bounded reader for profile and color recipe JSON fields, shared by Android and the JVM harness. */
public final class ProfileJson {
    private static final Object OTHER = new Object();
    private final String text;
    private final boolean expanded;
    private int position;

    private ProfileJson(String text, boolean expanded) {
        this.text = text;
        this.expanded = expanded;
    }

    static Map<String, Object> read(String text) {
        return read(text, 16384, false);
    }

    /** Read typed arrays and decimal values for new schemas without changing the legacy Profile reader. */
    public static Map<String, Object> read(String text, int maxLength) {
        return read(text, maxLength, true);
    }

    private static Map<String, Object> read(String text, int maxLength, boolean expanded) {
        if (text == null || text.length() > maxLength) throw new IllegalArgumentException("Invalid JSON profile size");
        ProfileJson reader = new ProfileJson(text, expanded);
        Map<String, Object> root = reader.object(0);
        reader.space();
        if (reader.position != text.length()) throw reader.invalid();
        return root;
    }

    private Map<String, Object> object(int depth) {
        expect('{');
        Map<String, Object> result = new LinkedHashMap<>();
        if (take('}')) return result;
        do {
            String key = string();
            expect(':');
            if (result.containsKey(key)) throw invalid();
            result.put(key, value(depth + 1));
        } while (take(','));
        expect('}');
        return result;
    }

    private Object value(int depth) {
        if (depth > 16) throw invalid();
        space();
        if (position == text.length()) throw invalid();
        switch (text.charAt(position)) {
            case '{': return object(depth);
            case '[': return array(depth);
            case '"': return string();
            case 'n': literal("null"); return null;
            case 't': literal("true"); return Boolean.TRUE;
            case 'f': literal("false"); return Boolean.FALSE;
            default: return number();
        }
    }

    private Object array(int depth) {
        expect('[');
        List<Object> result = expanded ? new ArrayList<>() : null;
        if (!take(']')) {
            do {
                Object item = value(depth + 1);
                if (result != null) result.add(item);
            } while (take(','));
            expect(']');
        }
        return result == null ? OTHER : result;
    }

    private String string() {
        expect('"');
        StringBuilder result = new StringBuilder();
        while (position < text.length()) {
            char current = text.charAt(position++);
            if (current == '"') return result.toString();
            if (current < 0x20) throw invalid();
            result.append(current == '\\' ? escape() : current);
        }
        throw invalid();
    }

    private char escape() {
        if (position == text.length()) throw invalid();
        char escape = text.charAt(position++);
        switch (escape) {
            case '"': case '\\': case '/': return escape;
            case 'b': return '\b';
            case 'f': return '\f';
            case 'n': return '\n';
            case 'r': return '\r';
            case 't': return '\t';
            case 'u':
                int unicode = 0;
                for (int i = 0; i < 4; i++) {
                    if (position == text.length()) throw invalid();
                    char digit = text.charAt(position++);
                    int hex = "0123456789abcdef".indexOf(Character.toLowerCase(digit));
                    if (hex < 0) throw invalid();
                    unicode = (unicode << 4) | hex;
                }
                return (char) unicode;
            default: throw invalid();
        }
    }

    private Object number() {
        int start = position;
        consume('-');
        if (!consume('0')) requireDigits();
        boolean integer = !consume('.');
        if (!integer) requireDigits();
        if (consume('e') || consume('E')) {
            integer = false;
            if (!consume('+')) consume('-');
            requireDigits();
        }
        if (!integer) return expanded ? Double.valueOf(text.substring(start, position)) : OTHER;
        try {
            return Integer.valueOf(text.substring(start, position));
        } catch (NumberFormatException e) {
            return OTHER;
        }
    }

    private void requireDigits() {
        int start = position;
        while (position < text.length()) {
            char character = text.charAt(position);
            if (character < '0' || character > '9') break;
            position++;
        }
        if (start == position) throw invalid();
    }

    private void literal(String token) {
        if (!text.startsWith(token, position)) throw invalid();
        position += token.length();
    }

    private void expect(char symbol) {
        if (!take(symbol)) throw invalid();
    }

    private boolean take(char symbol) {
        space();
        return consume(symbol);
    }

    private boolean consume(char symbol) {
        if (position == text.length() || text.charAt(position) != symbol) return false;
        position++;
        return true;
    }

    private void space() {
        while (position < text.length() && " \t\r\n".indexOf(text.charAt(position)) >= 0) position++;
    }

    private IllegalArgumentException invalid() {
        return new IllegalArgumentException("Malformed profile JSON at offset " + position);
    }
}
