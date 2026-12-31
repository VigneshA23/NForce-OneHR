package com.nforce.onehr.service.revert;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * State snapshots for the revert journal: plain JSON maps of field -> value (ids and raw values, never display
 * names). Every snapshot, stored or freshly read, goes through the same JSON round trip, so values compare
 * reliably (an Instant, LocalDate or UUID becomes its ISO/string form; numbers compare by value, so 1.5 == 1.50).
 */
public final class RevertStates {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};

    private RevertStates() {}

    /** An insertion-ordered map that accepts null values (Map.of does not). */
    public static Map<String, Object> state(Object... keyValues) {
        if (keyValues.length % 2 != 0) throw new IllegalArgumentException("state() takes key/value pairs");
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) out.put((String) keyValues[i], keyValues[i + 1]);
        return out;
    }

    public static String write(Object value) {
        if (value == null) return null;
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not record state: " + e.getOriginalMessage(), e);
        }
    }

    public static Map<String, Object> read(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            return MAPPER.readValue(json, MAP);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Recorded state is unreadable: " + e.getOriginalMessage(), e);
        }
    }

    /** The JSON round trip every comparison goes through. */
    public static Map<String, Object> normalize(Map<String, ?> state) {
        return state == null ? new LinkedHashMap<>() : read(write(state));
    }

    /** Equality after normalisation; numbers by value. */
    public static boolean same(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (a instanceof Number x && b instanceof Number y) return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString())) == 0;
        if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
            if (!x.keySet().equals(y.keySet())) return false;
            for (Object k : x.keySet()) if (!same(x.get(k), y.get(k))) return false;
            return true;
        }
        if (a instanceof List<?> x && b instanceof List<?> y) {
            if (x.size() != y.size()) return false;
            for (int i = 0; i < x.size(); i++) if (!same(x.get(i), y.get(i))) return false;
            return true;
        }
        return a.equals(b) || a.toString().equals(b.toString());
    }

    /** Fields of {@code expected} whose value in {@code current} differs (both normalised first). */
    public static List<String> differingFields(Map<String, ?> expected, Map<String, ?> current) {
        Map<String, Object> e = normalize(expected);
        Map<String, Object> c = normalize(current);
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Object> f : e.entrySet()) if (!same(f.getValue(), c.get(f.getKey()))) out.add(f.getKey());
        return out;
    }

    /** SHA-256 over the parts' JSON, so a preview can tell whether anything changed before it is acted on. */
    public static String hash(Object... parts) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            for (Object p : parts) {
                d.update(String.valueOf(p instanceof Map<?, ?> m ? write(new TreeMap<>(m)) : p).getBytes(StandardCharsets.UTF_8));
                d.update((byte) 0);
            }
            return HexFormat.of().formatHex(d.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A timestamp as journaled: truncated to milliseconds, so the in-memory value recorded at decision time equals
     * the value read back from the database later (which keeps microseconds at most).
     */
    public static java.time.LocalDateTime time(java.time.LocalDateTime t) {
        return t == null ? null : t.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }

    /** Reads back a journaled {@link #time} value. */
    public static java.time.LocalDateTime localDateTime(Object v) {
        return v == null ? null : java.time.LocalDateTime.parse(v.toString());
    }

    /** An instant as journaled: truncated to milliseconds (see {@link #time}). */
    public static java.time.Instant instant(java.time.Instant t) {
        return t == null ? null : t.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }

    /** Reads back a journaled {@link #instant} value. */
    public static java.time.Instant instantOf(Object v) {
        return v == null ? null : java.time.Instant.parse(v.toString());
    }

    public static UUID uuid(Object v) {
        return v == null ? null : UUID.fromString(v.toString());
    }

    public static String string(Object v) {
        return v == null ? null : v.toString();
    }

    /** "managerUserId" -> "Manager user id": a readable default label for a field with no explicit label. */
    public static String humanize(String field) {
        String spaced = field.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' ').toLowerCase(Locale.ROOT);
        return spaced.isEmpty() ? field : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }
}
