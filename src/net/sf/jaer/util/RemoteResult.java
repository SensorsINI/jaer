package net.sf.jaer.util;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Structured result of one remote-control command.
 * JSON mode sends {@link #toJson()}. Text mode still uses the legacy string.
 */
public final class RemoteResult {

    /** Largest JSON or help payload placed in one UDP datagram. */
    public static final int MAX_JSON_BYTES = 60000;

    private final boolean ok;
    private final Object value;
    private final String error;
    private final boolean truncated;

    private RemoteResult(boolean ok, Object value, String error, boolean truncated) {
        this.ok = ok;
        this.value = value;
        this.error = error;
        this.truncated = truncated;
    }

    public static RemoteResult ok(Object value) {
        return new RemoteResult(true, value, null, false);
    }

    public static RemoteResult fail(String error) {
        return new RemoteResult(false, null, error == null ? "" : error, false);
    }

    public RemoteResult withTruncated(boolean truncated) {
        return new RemoteResult(ok, value, error, truncated);
    }

    public boolean isOk() {
        return ok;
    }

    public Object getValue() {
        return value;
    }

    public String getError() {
        return error;
    }

    public boolean isTruncated() {
        return truncated;
    }

    /**
     * Maps a legacy handler string onto ok/value or ok false.
     * A null reply is success with a null value.
     */
    public static RemoteResult fromLegacy(String text) {
        if (text == null) {
            return ok(null);
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return ok("");
        }
        if (isFailure(trimmed)) {
            return fail(trimmed);
        }
        return ok(trimmed);
    }

    static boolean isFailure(String trimmed) {
        if (trimmed.equals("?") || trimmed.startsWith("?")) {
            return true;
        }
        String lower = trimmed.toLowerCase();
        return lower.contains("unknown command")
                || lower.contains("not enough arguments")
                || lower.contains("couldn't")
                || lower.contains("could not")
                || lower.contains("error:")
                || lower.contains("failed");
    }

    /** Text shown to a netcat client. Null means prompt only. */
    public String legacyText() {
        if (!ok) {
            return error == null ? "" : error;
        }
        if (value == null) {
            return null;
        }
        return String.valueOf(value);
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":").append(ok ? "true" : "false");
        if (ok) {
            sb.append(",\"value\":");
            appendValue(sb, value);
        } else {
            sb.append(",\"error\":");
            appendValue(sb, error == null ? "" : error);
        }
        if (truncated) {
            sb.append(",\"truncated\":true");
        }
        sb.append('}');
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void appendValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (value instanceof Integer || value instanceof Long
                || value instanceof Short || value instanceof Byte) {
            sb.append(value.toString());
        } else if (value instanceof Float f) {
            sb.append(jsonNumber(f.doubleValue()));
        } else if (value instanceof Double d) {
            sb.append(jsonNumber(d));
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendString(sb, String.valueOf(e.getKey()));
                sb.append(':');
                appendValue(sb, e.getValue());
            }
            sb.append('}');
        } else if (value instanceof List<?> list) {
            sb.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendValue(sb, item);
            }
            sb.append(']');
        } else {
            appendString(sb, String.valueOf(value));
        }
    }

    private static String jsonNumber(double d) {
        if (Double.isFinite(d)) {
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return Long.toString((long) d);
            }
            return Double.toString(d);
        }
        return "null";
    }

    private static void appendString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    public static String truncateUtf8(String s, int maxBytes) {
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        if (raw.length <= maxBytes) {
            return s;
        }
        int n = maxBytes;
        while (n > 0 && (raw[n] & 0xc0) == 0x80) {
            n--;
        }
        return new String(raw, 0, n, StandardCharsets.UTF_8);
    }
}
