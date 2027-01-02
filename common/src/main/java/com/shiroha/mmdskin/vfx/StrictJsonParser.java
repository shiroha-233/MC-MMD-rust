package com.shiroha.mmdskin.vfx;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict RFC 8259 UTF-8 JSON parser enforcing byte-size limits, nesting depth limits,
 * duplicate object-key rejection, finite-number checks, and no comments/trailing commas.
 */
public final class StrictJsonParser {
    private final String input;
    private final int length;
    private final int maxDepth;
    private int pos;

    private StrictJsonParser(String input, int maxDepth) {
        this.input = input;
        this.length = input.length();
        this.maxDepth = maxDepth;
    }

    public static JsonValue parseUtf8(byte[] bytes, int maxBytes, int maxDepth) throws ParseException {
        if (bytes == null) {
            throw new ParseException("$", VfxDiagnostic.Code.BAD_SCHEMA, "JSON input is null");
        }
        if (bytes.length > maxBytes) {
            throw new ParseException("$", VfxDiagnostic.Code.BAD_SCHEMA,
                    "JSON byte size " + bytes.length + " exceeds limit " + maxBytes);
        }
        String text = decodeStrictUtf8(bytes);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            throw new ParseException("$", VfxDiagnostic.Code.BAD_SCHEMA, "UTF-8 BOM is not allowed");
        }
        return parseString(text, maxDepth);
    }

    public static JsonValue parseString(String text, int maxDepth) throws ParseException {
        if (text == null) {
            throw new ParseException("$", VfxDiagnostic.Code.BAD_SCHEMA, "JSON input is null");
        }
        if (maxDepth < 1) {
            throw new IllegalArgumentException("maxDepth must be >= 1");
        }
        StrictJsonParser parser = new StrictJsonParser(text, maxDepth);
        parser.skipWhitespace();
        JsonValue value = parser.parseValue("$", 0);
        parser.skipWhitespace();
        if (parser.pos != parser.length) {
            throw parser.error("$", "Unexpected trailing content at offset " + parser.pos);
        }
        return value;
    }

    private static String decodeStrictUtf8(byte[] bytes) throws ParseException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new ParseException("$", VfxDiagnostic.Code.BAD_SCHEMA, "Invalid UTF-8 encoding: " + e.getMessage());
        }
    }

    private JsonValue parseValue(String path, int depth) throws ParseException {
        if (pos >= length) {
            throw error(path, "Unexpected end of JSON input");
        }
        char ch = input.charAt(pos);
        return switch (ch) {
            case '{' -> parseObject(path, depth + 1);
            case '[' -> parseArray(path, depth + 1);
            case '"' -> new JsonString(parseQuotedString(path));
            case 't' -> parseLiteral(path, "true", JsonBool.TRUE);
            case 'f' -> parseLiteral(path, "false", JsonBool.FALSE);
            case 'n' -> parseLiteral(path, "null", JsonNull.INSTANCE);
            default -> {
                if (ch == '-' || (ch >= '0' && ch <= '9')) {
                    yield parseNumber(path);
                }
                throw error(path, "Unexpected character '" + describeChar(ch) + "' at offset " + pos);
            }
        };
    }

    private JsonObject parseObject(String path, int depth) throws ParseException {
        checkDepth(path, depth);
        pos++; // '{'
        skipWhitespace();
        Map<String, JsonValue> members = new LinkedHashMap<>();
        if (peek() == '}') {
            pos++;
            return new JsonObject(members);
        }
        while (true) {
            skipWhitespace();
            if (peek() != '"') {
                throw error(path, "Expected object key string at offset " + pos);
            }
            String key = parseQuotedString(path);
            String childPath = path + "." + key;
            if (members.containsKey(key)) {
                throw new ParseException(childPath, VfxDiagnostic.Code.DUPLICATE_ID,
                        "Duplicate JSON object key '" + key + "'");
            }
            skipWhitespace();
            expect(path, ':');
            skipWhitespace();
            JsonValue value = parseValue(childPath, depth);
            members.put(key, value);
            skipWhitespace();
            char next = peek();
            if (next == ',') {
                pos++;
                continue;
            }
            if (next == '}') {
                pos++;
                return new JsonObject(members);
            }
            throw error(path, "Expected ',' or '}' in object at offset " + pos);
        }
    }

    private JsonArray parseArray(String path, int depth) throws ParseException {
        checkDepth(path, depth);
        pos++; // '['
        skipWhitespace();
        List<JsonValue> items = new ArrayList<>();
        if (peek() == ']') {
            pos++;
            return new JsonArray(items);
        }
        int index = 0;
        while (true) {
            skipWhitespace();
            String childPath = path + "[" + index + "]";
            items.add(parseValue(childPath, depth));
            index++;
            skipWhitespace();
            char next = peek();
            if (next == ',') {
                pos++;
                continue;
            }
            if (next == ']') {
                pos++;
                return new JsonArray(items);
            }
            throw error(path, "Expected ',' or ']' in array at offset " + pos);
        }
    }

    private String parseQuotedString(String path) throws ParseException {
        pos++; // opening '"'
        StringBuilder sb = new StringBuilder();
        while (pos < length) {
            char ch = input.charAt(pos++);
            if (ch == '"') {
                return sb.toString();
            }
            if (ch < 0x20) {
                throw error(path, "Unescaped control character in JSON string");
            }
            if (ch == '\\') {
                if (pos >= length) {
                    throw error(path, "Unterminated escape sequence in JSON string");
                }
                char esc = input.charAt(pos++);
                switch (esc) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (pos + 4 > length) {
                            throw error(path, "Incomplete unicode escape in JSON string");
                        }
                        int codeUnit = parseHex4(path, pos);
                        pos += 4;
                        sb.append((char) codeUnit);
                    }
                    default -> throw error(path, "Invalid escape '\\" + describeChar(esc) + "' in JSON string");
                }
            } else {
                sb.append(ch);
            }
        }
        throw error(path, "Unterminated JSON string");
    }

    private int parseHex4(String path, int start) throws ParseException {
        int val = 0;
        for (int i = 0; i < 4; i++) {
            int digit = Character.digit(input.charAt(start + i), 16);
            if (digit < 0) {
                throw error(path, "Invalid hex digit in unicode escape");
            }
            val = (val << 4) | digit;
        }
        return val;
    }

    private JsonNumber parseNumber(String path) throws ParseException {
        int start = pos;
        if (peek() == '-') {
            pos++;
        }
        if (pos >= length) {
            throw error(path, "Incomplete JSON number");
        }
        char firstDigit = input.charAt(pos);
        if (firstDigit == '0') {
            pos++;
            if (pos < length && isDigit(input.charAt(pos))) {
                throw error(path, "Leading zeros are not allowed in JSON numbers");
            }
        } else if (firstDigit >= '1' && firstDigit <= '9') {
            pos++;
            while (pos < length && isDigit(input.charAt(pos))) {
                pos++;
            }
        } else {
            throw error(path, "Invalid JSON number syntax");
        }

        boolean isInteger = true;
        if (pos < length && input.charAt(pos) == '.') {
            isInteger = false;
            pos++;
            if (pos >= length || !isDigit(input.charAt(pos))) {
                throw error(path, "Expected digit after decimal point in JSON number");
            }
            while (pos < length && isDigit(input.charAt(pos))) {
                pos++;
            }
        }
        if (pos < length && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
            isInteger = false;
            pos++;
            if (pos < length && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) {
                pos++;
            }
            if (pos >= length || !isDigit(input.charAt(pos))) {
                throw error(path, "Expected digit in JSON number exponent");
            }
            while (pos < length && isDigit(input.charAt(pos))) {
                pos++;
            }
        }
        String raw = input.substring(start, pos);
        double doubleVal;
        try {
            doubleVal = Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            throw error(path, "Invalid JSON number '" + raw + "'");
        }
        if (!Double.isFinite(doubleVal)) {
            throw error(path, "Non-finite JSON number '" + raw + "'");
        }
        float floatVal = (float) doubleVal;
        if (!Float.isFinite(floatVal)) {
            throw error(path, "JSON number overflows float32: '" + raw + "'");
        }
        return new JsonNumber(raw, doubleVal, isInteger);
    }

    private JsonValue parseLiteral(String path, String literal, JsonValue value) throws ParseException {
        if (input.startsWith(literal, pos)) {
            pos += literal.length();
            return value;
        }
        throw error(path, "Invalid token at offset " + pos);
    }

    private void checkDepth(String path, int depth) throws ParseException {
        if (depth > maxDepth) {
            throw error(path, "JSON nesting depth exceeds maximum " + maxDepth);
        }
    }

    private void skipWhitespace() {
        while (pos < length) {
            char ch = input.charAt(pos);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                pos++;
            } else {
                break;
            }
        }
    }

    private void expect(String path, char expected) throws ParseException {
        if (pos >= length || input.charAt(pos) != expected) {
            throw error(path, "Expected '" + expected + "' at offset " + pos);
        }
        pos++;
    }

    private char peek() {
        return pos < length ? input.charAt(pos) : '\0';
    }

    private static boolean isDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }

    private static String describeChar(char ch) {
        return ch < 0x20 || ch == 0x7f ? String.format("\\u%04x", (int) ch) : String.valueOf(ch);
    }

    private ParseException error(String path, String message) {
        return new ParseException(path, VfxDiagnostic.Code.BAD_SCHEMA, message);
    }

    public static final class ParseException extends Exception {
        private final String fieldPath;
        private final VfxDiagnostic.Code code;

        public ParseException(String fieldPath, VfxDiagnostic.Code code, String message) {
            super(message);
            this.fieldPath = fieldPath;
            this.code = code;
        }

        public String fieldPath() {
            return fieldPath;
        }

        public VfxDiagnostic.Code code() {
            return code;
        }
    }

    public sealed interface JsonValue permits JsonObject, JsonArray, JsonString, JsonNumber, JsonBool, JsonNull {
    }

    public record JsonObject(Map<String, JsonValue> members) implements JsonValue {
        public JsonObject {
            members = Collections.unmodifiableMap(new LinkedHashMap<>(members));
        }

        public JsonValue get(String key) {
            return members.get(key);
        }

        public boolean containsKey(String key) {
            return members.containsKey(key);
        }
    }

    public record JsonArray(List<JsonValue> items) implements JsonValue {
        public JsonArray {
            items = List.copyOf(items);
        }

        public int size() {
            return items.size();
        }

        public JsonValue get(int index) {
            return items.get(index);
        }
    }

    public record JsonString(String value) implements JsonValue { }

    public record JsonNumber(String raw, double value, boolean isInteger) implements JsonValue {
        public boolean fitsInt() {
            if (!isInteger) {
                return false;
            }
            try {
                Integer.parseInt(raw);
                return true;
            } catch (NumberFormatException e) {
                return false;
            }
        }

        public int intValueExact() {
            return Integer.parseInt(raw);
        }
    }

    public enum JsonBool implements JsonValue {
        TRUE(true),
        FALSE(false);

        private final boolean value;

        JsonBool(boolean value) {
            this.value = value;
        }

        public boolean value() {
            return value;
        }
    }

    public enum JsonNull implements JsonValue {
        INSTANCE
    }
}
