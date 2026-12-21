package de.schliweb.sambalite.desktop.core;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON as the app keeps and exchanges it: objects become {@link Map}s in their order, arrays
 * {@link List}s, numbers {@link BigDecimal}, and {@code true}, {@code false}, {@code null} what
 * they are.
 */
public final class Json {

    /** How deep objects and arrays may lie in one another. */
    private static final int DEPTH = 64;

    private final String text;
    private int at;

    private Json(String text) {
        this.text = text;
    }

    /** Reads one value, with nothing but white space after it. */
    public static Object parse(String text) throws FormatException {
        Json json = new Json(text);
        json.space();
        Object value = json.value(0);
        json.space();
        if (json.at < text.length()) {
            throw json.wrong("more after the end");
        }
        return value;
    }

    /** Thrown for text that is not JSON. */
    public static final class FormatException extends Exception {
        private static final long serialVersionUID = 1L;

        FormatException(String message) {
            super(message);
        }
    }

    private FormatException wrong(String what) {
        return new FormatException(what + " at " + at);
    }

    private void space() {
        while (at < text.length()) {
            char c = text.charAt(at);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return;
            }
            at++;
        }
    }

    private Object value(int depth) throws FormatException {
        if (depth > DEPTH) {
            throw wrong("too deep");
        }
        if (at >= text.length()) {
            throw wrong("unexpected end");
        }
        char c = text.charAt(at);
        switch (c) {
            case '{' -> {
                return object(depth);
            }
            case '[' -> {
                return array(depth);
            }
            case '"' -> {
                return string();
            }
            case 't' -> {
                return word("true", Boolean.TRUE);
            }
            case 'f' -> {
                return word("false", Boolean.FALSE);
            }
            case 'n' -> {
                return word("null", null);
            }
            default -> {
                return number();
            }
        }
    }

    private Object word(String word, Object value) throws FormatException {
        if (!text.startsWith(word, at)) {
            throw wrong("unknown word");
        }
        at += word.length();
        return value;
    }

    private Map<String, Object> object(int depth) throws FormatException {
        Map<String, Object> map = new LinkedHashMap<>();
        at++;
        space();
        if (at < text.length() && text.charAt(at) == '}') {
            at++;
            return map;
        }
        while (true) {
            space();
            if (at >= text.length() || text.charAt(at) != '"') {
                throw wrong("name expected");
            }
            String name = string();
            space();
            expect(':');
            space();
            map.put(name, value(depth + 1));
            space();
            if (at < text.length() && text.charAt(at) == ',') {
                at++;
                continue;
            }
            expect('}');
            return map;
        }
    }

    private List<Object> array(int depth) throws FormatException {
        List<Object> list = new ArrayList<>();
        at++;
        space();
        if (at < text.length() && text.charAt(at) == ']') {
            at++;
            return list;
        }
        while (true) {
            space();
            list.add(value(depth + 1));
            space();
            if (at < text.length() && text.charAt(at) == ',') {
                at++;
                continue;
            }
            expect(']');
            return list;
        }
    }

    private void expect(char c) throws FormatException {
        if (at >= text.length() || text.charAt(at) != c) {
            throw wrong("'" + c + "' expected");
        }
        at++;
    }

    private String string() throws FormatException {
        at++;
        StringBuilder out = new StringBuilder();
        while (true) {
            if (at >= text.length()) {
                throw wrong("string not closed");
            }
            char c = text.charAt(at++);
            if (c == '"') {
                return out.toString();
            }
            if (c < 0x20) {
                throw wrong("control character in string");
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (at >= text.length()) {
                throw wrong("string not closed");
            }
            char e = text.charAt(at++);
            switch (e) {
                case '"', '\\', '/' -> out.append(e);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    if (at + 4 > text.length()) {
                        throw wrong("short \\u");
                    }
                    try {
                        out.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                    } catch (NumberFormatException x) {
                        throw wrong("bad \\u");
                    }
                    at += 4;
                }
                default -> throw wrong("bad escape");
            }
        }
    }

    private BigDecimal number() throws FormatException {
        int start = at;
        if (at < text.length() && text.charAt(at) == '-') {
            at++;
        }
        int digits = at;
        while (at < text.length() && Character.isDigit(text.charAt(at)) && text.charAt(at) < 128) {
            at++;
        }
        if (at == digits || (text.charAt(digits) == '0' && at - digits > 1)) {
            throw wrong("not a value");
        }
        if (at < text.length() && text.charAt(at) == '.') {
            at++;
            int fraction = at;
            while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') {
                at++;
            }
            if (at == fraction) {
                throw wrong("digits expected");
            }
        }
        if (at < text.length() && (text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
            at++;
            if (at < text.length() && (text.charAt(at) == '+' || text.charAt(at) == '-')) {
                at++;
            }
            int exponent = at;
            while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') {
                at++;
            }
            if (at == exponent || at - exponent > 4) {
                throw wrong("bad exponent");
            }
        }
        return new BigDecimal(text.substring(start, at));
    }

    // ---- Writing

    /** Writes a value with two spaces of indentation and a line end at the end. */
    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, "");
        return out.append('\n').toString();
    }

    private static void write(StringBuilder out, Object value, String indent) {
        switch (value) {
            case null -> out.append("null");
            case String s -> quote(out, s);
            case Boolean b -> out.append(b);
            case BigDecimal d -> out.append(d.toPlainString());
            case Integer i -> out.append(i);
            case Long l -> out.append(l);
            case Map<?, ?> map -> {
                if (map.isEmpty()) {
                    out.append("{}");
                    return;
                }
                String inner = indent + "  ";
                out.append("{\n");
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) {
                        out.append(",\n");
                    }
                    first = false;
                    out.append(inner);
                    quote(out, (String) entry.getKey());
                    out.append(": ");
                    write(out, entry.getValue(), inner);
                }
                out.append('\n').append(indent).append('}');
            }
            case List<?> list -> {
                if (list.isEmpty()) {
                    out.append("[]");
                    return;
                }
                String inner = indent + "  ";
                out.append("[\n");
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        out.append(",\n");
                    }
                    out.append(inner);
                    write(out, list.get(i), inner);
                }
                out.append('\n').append(indent).append(']');
            }
            default -> throw new IllegalArgumentException("Not JSON: " + value.getClass());
        }
    }

    private static void quote(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    // ---- Reading values out of an object, leniently, as the Android app's org.json does

    /** A string, with numbers and booleans as their text; {@code null} if missing or null. */
    public static String string(Map<String, Object> object, String key) {
        Object v = object.get(key);
        return switch (v) {
            case null -> null;
            case String s -> s;
            case BigDecimal d -> d.toPlainString();
            case Boolean b -> b.toString();
            default -> null;
        };
    }

    /** A whole number, also from a string; {@code otherwise} if missing or not one. */
    public static long number(Map<String, Object> object, String key, long otherwise) {
        Object v = object.get(key);
        try {
            if (v instanceof BigDecimal d) {
                return d.longValue();
            }
            if (v instanceof String s) {
                return new BigDecimal(s.trim()).longValue();
            }
        } catch (NumberFormatException | ArithmeticException e) {
            return otherwise;
        }
        return otherwise;
    }

    /** A boolean, also from "true" or "false"; {@code otherwise} if missing or not one. */
    public static boolean bool(Map<String, Object> object, String key, boolean otherwise) {
        Object v = object.get(key);
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof String s) {
            if (s.equalsIgnoreCase("true")) {
                return true;
            }
            if (s.equalsIgnoreCase("false")) {
                return false;
            }
        }
        return otherwise;
    }

    /** An object inside an object, or {@code null}. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(Object value) {
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : null;
    }
}
