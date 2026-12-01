// SPDX-License-Identifier: MPL-2.0
// Copyright (c) 2026 ZCT Studio

package io.github.zct_studio.barusikozako_web.util;

import java.io.IOException;
import java.io.Writer;
import java.util.List;
import java.util.Map;

public final class Json {
    private static final int MAX_DEPTH = 24;

    private Json() {}

    public static final class ParseException extends Exception {
        public ParseException(String message) { super(message); }
    }

    public static void write(Object value, Appendable out) throws IOException {
        if (value == null) { out.append("null"); return; }
        if (value instanceof String s) { writeString(s, out); return; }
        if (value instanceof Boolean b) { out.append(b.toString()); return; }
        if (value instanceof Number n) { writeNumber(n, out); return; }
        if (value instanceof Map<?, ?> map) { writeObject(map, out); return; }
        if (value instanceof List<?> list) { writeArray(list, out); return; }
        if (value instanceof Character c) { writeString(c.toString(), out); return; }
        if (value instanceof Enum<?> e) { writeString(e.name(), out); return; }
        writeString(String.valueOf(value), out);
    }

    private static void writeNumber(Number n, Appendable out) throws IOException {
        if (n instanceof Double d && !Double.isFinite(d)) { out.append("null"); return; }
        if (n instanceof Float f && !Float.isFinite(f)) { out.append("null"); return; }
        out.append(n.toString());
    }

    private static void writeObject(Map<?, ?> map, Appendable out) throws IOException {
        out.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!first) out.append(',');
            first = false;
            writeString(String.valueOf(entry.getKey()), out);
            out.append(':');
            write(entry.getValue(), out);
        }
        out.append('}');
    }

    private static void writeArray(List<?> list, Appendable out) throws IOException {
        out.append('[');
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) out.append(',');
            write(list.get(i), out);
        }
        out.append(']');
    }

    public static void writeString(String value, Appendable out) throws IOException {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7f) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else if (Character.isHighSurrogate(c) || Character.isLowSurrogate(c)) {
                        // Preserve surrogate pairs verbatim; a lone surrogate is replaced.
                        if (i + 1 < value.length()
                            && Character.isHighSurrogate(c) && Character.isLowSurrogate(value.charAt(i + 1))) {
                            out.append(c).append(value.charAt(++i));
                        } else {
                            out.append('\uFFFD');
                        }
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    public static void writeArray(Writer out, Iterable<?> items, int elementBudget) throws IOException {
        out.write('[');
        int written = 0;
        for (Object item : items) {
            if (written >= elementBudget) break;
            if (written > 0) out.write(',');
            write(item, out);
            written++;
        }
        out.write(']');
    }

    /* ---------------------------------------------------------------- parsing */

    public static Object parse(String text, int maxChars) throws ParseException {
        if (text == null) throw new ParseException("missing body");
        if (text.length() > maxChars) throw new ParseException("body exceeds limit");
        Parser parser = new Parser(text);
        parser.skipWhitespace();
        Object value = parser.readValue(0);
        parser.skipWhitespace();
        if (!parser.atEnd()) throw new ParseException("trailing content at " + parser.index);
        return value;
    }

    private static final class Parser {
        private final String text;
        private int index;

        private Parser(String text) { this.text = text; }

        private boolean atEnd() { return index >= text.length(); }

        private void skipWhitespace() {
            while (index < text.length()) {
                char c = text.charAt(index);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') index++;
                else break;
            }
        }

        private Object readValue(int depth) throws ParseException {
            if (depth > MAX_DEPTH) throw new ParseException("nesting too deep");
            skipWhitespace();
            if (atEnd()) throw new ParseException("unexpected end of input");
            char c = text.charAt(index);
            return switch (c) {
                case '{' -> readObject(depth);
                case '[' -> readArray(depth);
                case '"' -> readString();
                case 't' -> readLiteral("true", Boolean.TRUE);
                case 'f' -> readLiteral("false", Boolean.FALSE);
                case 'n' -> readLiteral("null", null);
                default -> readNumber();
            };
        }

        private Object readLiteral(String literal, Object value) throws ParseException {
            if (!text.startsWith(literal, index)) throw new ParseException("invalid literal at " + index);
            index += literal.length();
            return value;
        }

        private Map<String, Object> readObject(int depth) throws ParseException {
            index++; // {
            Map<String, Object> map = new java.util.LinkedHashMap<>();
            skipWhitespace();
            if (!atEnd() && text.charAt(index) == '}') { index++; return map; }
            while (true) {
                skipWhitespace();
                if (atEnd() || text.charAt(index) != '"') throw new ParseException("expected key at " + index);
                String key = readString();
                skipWhitespace();
                if (atEnd() || text.charAt(index) != ':') throw new ParseException("expected ':' at " + index);
                index++;
                if (map.containsKey(key)) throw new ParseException("duplicate key: " + key);
                map.put(key, readValue(depth + 1));
                skipWhitespace();
                if (atEnd()) throw new ParseException("unterminated object");
                char c = text.charAt(index);
                if (c == ',') { index++; continue; }
                if (c == '}') { index++; return map; }
                throw new ParseException("unexpected character at " + index);
            }
        }

        private List<Object> readArray(int depth) throws ParseException {
            index++; // [
            List<Object> list = new java.util.ArrayList<>();
            skipWhitespace();
            if (!atEnd() && text.charAt(index) == ']') { index++; return list; }
            while (true) {
                list.add(readValue(depth + 1));
                skipWhitespace();
                if (atEnd()) throw new ParseException("unterminated array");
                char c = text.charAt(index);
                if (c == ',') { index++; continue; }
                if (c == ']') { index++; return list; }
                throw new ParseException("unexpected character at " + index);
            }
        }

        private String readString() throws ParseException {
            index++; // quote
            StringBuilder out = new StringBuilder();
            while (true) {
                if (atEnd()) throw new ParseException("unterminated string");
                char c = text.charAt(index++);
                if (c == '"') return out.toString();
                if (c != '\\') {
                    if (c < 0x20) throw new ParseException("control character in string");
                    out.append(c);
                    continue;
                }
                if (atEnd()) throw new ParseException("unterminated escape");
                char esc = text.charAt(index++);
                switch (esc) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (index + 4 > text.length()) throw new ParseException("truncated unicode escape");
                        String hex = text.substring(index, index + 4);
                        try {
                            out.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException e) {
                            throw new ParseException("invalid unicode escape");
                        }
                        index += 4;
                    }
                    default -> throw new ParseException("invalid escape \\" + esc);
                }
            }
        }

        private Number readNumber() throws ParseException {
            int start = index;
            if (!atEnd() && (text.charAt(index) == '-' || text.charAt(index) == '+')) index++;
            while (!atEnd()) {
                char c = text.charAt(index);
                if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '-' || c == '+') index++;
                else break;
            }
            if (start == index) throw new ParseException("unexpected character at " + start);
            String raw = text.substring(start, index);
            try {
                if (raw.contains(".") || raw.contains("e") || raw.contains("E")) return Double.parseDouble(raw);
                return Long.parseLong(raw);
            } catch (NumberFormatException e) {
                throw new ParseException("invalid number: " + raw);
            }
        }
    }
}
