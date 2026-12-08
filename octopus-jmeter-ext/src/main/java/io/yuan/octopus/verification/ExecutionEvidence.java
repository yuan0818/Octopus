package io.yuan.octopus.verification;

import com.google.gson.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redacts and bounds runtime evidence before it reaches disk. It never changes the executed request or oracle.
 * Order is fixed: parse, redact, then truncate, so a secret can never be split by truncation and escape matching.
 */
public final class ExecutionEvidence {
    /**
     * Capture limits, passed to JMeter as properties by the scenario runner. Capture types match an exact media type
     * ({@code application/json}), a structured suffix ({@code +json}) or a prefix ending in "/" ({@code text/}).
     */
    public record Policy(long maxBodyBytes, long maxRunBytes, List<String> captureTypes) {
        public static final long DEFAULT_MAX_BODY_BYTES = 256L * 1024, DEFAULT_MAX_RUN_BYTES = 16L * 1024 * 1024;
        public static final List<String> DEFAULT_CAPTURE_TYPES = List.of("application/json", "+json", "application/xml", "+xml",
                "text/", "application/x-www-form-urlencoded");
        public static final String MAX_BODY_PROPERTY = "octopus.evidence.maxBodyBytes", MAX_RUN_PROPERTY = "octopus.evidence.maxRunBytes",
                TYPES_PROPERTY = "octopus.evidence.captureTypes";
        public Policy {
            if (maxBodyBytes < 1024 || maxBodyBytes > 16L * 1024 * 1024) throw new IllegalArgumentException("Evidence body limit must be 1 KiB..16 MiB");
            if (maxRunBytes < maxBodyBytes || maxRunBytes > 256L * 1024 * 1024) throw new IllegalArgumentException("Evidence run limit must be between the body limit and 256 MiB");
            captureTypes = captureTypes == null ? List.of() : captureTypes.stream().filter(Objects::nonNull)
                    .map(t -> t.trim().toLowerCase(Locale.ROOT)).filter(t -> !t.isEmpty()).distinct().toList();
            if (captureTypes.isEmpty() || captureTypes.stream().anyMatch(t -> t.length() > 100 || !t.matches("[a-z0-9.+/*_-]+")))
                throw new IllegalArgumentException("Evidence capture types must be media types, +suffixes or type/ prefixes");
        }
        public static Policy defaults() { return new Policy(DEFAULT_MAX_BODY_BYTES, DEFAULT_MAX_RUN_BYTES, DEFAULT_CAPTURE_TYPES); }
        public static List<String> types(String csv) { return csv == null ? List.of() : Arrays.stream(csv.split(",")).toList(); }
        /** Lenient on the JMeter side: an invalid property must never break execution, so defaults apply. */
        public static Policy from(Properties properties) {
            if (properties == null) return defaults();
            try {
                return new Policy(Long.parseLong(properties.getProperty(MAX_BODY_PROPERTY, String.valueOf(DEFAULT_MAX_BODY_BYTES)).trim()),
                        Long.parseLong(properties.getProperty(MAX_RUN_PROPERTY, String.valueOf(DEFAULT_MAX_RUN_BYTES)).trim()),
                        properties.getProperty(TYPES_PROPERTY) == null ? DEFAULT_CAPTURE_TYPES : types(properties.getProperty(TYPES_PROPERTY)));
            } catch (RuntimeException invalid) { return defaults(); }
        }
        public Map<String, String> properties() {
            return Map.of(MAX_BODY_PROPERTY, String.valueOf(maxBodyBytes), MAX_RUN_PROPERTY, String.valueOf(maxRunBytes),
                    TYPES_PROPERTY, String.join(",", captureTypes));
        }
        public boolean captures(String contentType) {
            String type = mediaType(contentType);
            if (type.isEmpty()) return false;
            for (String pattern : captureTypes) {
                if (pattern.startsWith("+") ? type.endsWith(pattern) : pattern.endsWith("/") ? type.startsWith(pattern) : type.equals(pattern)) return true;
            }
            return false;
        }
    }
    /** Bytes already written per evidence file; one JMeter process serves one run. */
    private static final Map<String, AtomicLong> RUN_USAGE = new ConcurrentHashMap<>();
    private static final Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping()
            .setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    private static final String MASK = "[REDACTED]";
    private final Set<String> secrets = new HashSet<>();
    private boolean redacted;
    private int masks;
    public ExecutionEvidence(Map<?, ?> context, Collection<?> sensitiveKeys, Map<?, ?> environmentNames) {
        if (sensitiveKeys != null) sensitiveKeys.forEach(key -> remember(context == null ? null : context.get(key)));
        if (environmentNames != null) environmentNames.values().forEach(name -> remember(System.getenv(String.valueOf(name))));
    }
    public void remember(Object value) {
        if (value instanceof Map<?, ?> map) map.values().forEach(this::remember);
        else if (value instanceof Collection<?> list) list.forEach(this::remember);
        else if (value != null && !value.toString().isEmpty()) secrets.add(value.toString());
    }
    public boolean redacted() { return redacted; }
    public static boolean sensitive(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).matches(".*(password|passwd|secret|token|authorization|cookie|api[-_]?key|credential|signature|private[-_]?key).*|sign|x-sign");
    }
    /** Number of values masked so far; callers compare before/after to flag one request or response. */
    public int masks() { return masks; }
    private String mask() { redacted = true; masks++; return MASK; }
    public String text(String value) {
        if (value == null) return "";
        if (secrets.contains(value)) return mask();
        var variants = new HashSet<String>();
        for (String secret : secrets) {
            variants.add(secret);
            variants.add(URLEncoder.encode(secret, StandardCharsets.UTF_8));
            variants.add(URLEncoder.encode(secret, StandardCharsets.UTF_8).replace("+", "%20"));
            String escaped = JSON.toJson(secret); variants.add(escaped.substring(1, escaped.length() - 1));
        }
        String result = value;
        for (String variant : variants.stream().filter(s -> s.length() >= 4).sorted(Comparator.comparingInt(String::length).reversed()).toList())
            if (result.contains(variant)) result = result.replace(variant, mask());
        return result;
    }
    public Object clean(Object value) {
        if (value instanceof Map<?, ?> map) {
            var result = new LinkedHashMap<String, Object>();
            boolean sensitiveCheck = sensitive(Objects.toString(map.get("path"), "")) || Boolean.TRUE.equals(map.get("sensitive"));
            map.forEach((key, child) -> result.put(String.valueOf(key), sensitive(String.valueOf(key))
                    || sensitiveCheck && ("actual".equals(key) || "expected".equals(key) || "value".equals(key)) ? mask() : clean(child)));
            return result;
        }
        if (value instanceof Collection<?> list) return list.stream().map(this::clean).toList();
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            String safe = text(value.toString());
            return safe.equals(value.toString()) ? value : safe;
        }
        return value;
    }
    public String body(String body, boolean jsonRequired) {
        if (body == null || body.isEmpty()) return "";
        try {
            Object value = JSON.fromJson(body, Object.class);
            Object safe = clean(value);
            return Objects.equals(value, safe) ? body : JSON.toJson(safe);
        } catch (JsonParseException ignored) {
            return jsonRequired ? mask() : text(body);
        }
    }
    public String headers(String headers) {
        if (headers == null) return "";
        return String.join("\n", headers.lines().map(line -> {
            int colon = line.indexOf(':');
            if (colon <= 0) return text(line);
            String name = line.substring(0, colon);
            return name + ": " + (sensitive(name) ? mask() : text(line.substring(colon + 1).trim()));
        }).toList());
    }
    /** Value of the first header with this name in JMeter's "Name: value" header text, or null. */
    public static String header(String headers, String name) {
        if (headers == null || name == null) return null;
        for (String line : headers.split("\\r?\\n")) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase(name)) return line.substring(colon + 1).trim();
        }
        return null;
    }
    static String mediaType(String contentType) {
        if (contentType == null) return "";
        int semicolon = contentType.indexOf(';');
        return (semicolon < 0 ? contentType : contentType.substring(0, semicolon)).trim().toLowerCase(Locale.ROOT);
    }
    /** URL-encoded form: mask values of sensitive keys and known secrets, keep the rest readable. */
    public String form(String body) {
        if (body == null || body.isEmpty()) return "";
        return text(String.join("&", Arrays.stream(body.split("&", -1)).map(pair -> {
            String[] parts = pair.split("=", 2);
            String key = decode(parts[0]);
            return sensitive(key) || parts.length == 2 && secrets.contains(decode(parts[1])) ? parts[0] + "=" + mask() : pair;
        }).toList()));
    }
    private static String decode(String value) {
        try { return URLDecoder.decode(value, StandardCharsets.UTF_8); } catch (IllegalArgumentException malformed) { return value; }
    }

    /**
     * Captures one request or response body within the policy. Returns a map with body, bodyEncoding, contentType,
     * bodyBytes (original size), sha256 (of the original bytes), truncated, redacted and captureStatus
     * (CAPTURED, TYPE_EXCLUDED or RUN_BUDGET_EXCEEDED). An untyped body is captured only as valid JSON when
     * {@code untypedMustBeJson}; otherwise it is masked as a whole.
     */
    public Map<String, Object> capture(String file, Policy policy, String text, byte[] raw, String contentType,
                                       boolean binary, boolean untypedMustBeJson) {
        if (policy == null) policy = Policy.defaults();
        byte[] original = raw != null ? raw : text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        String type = mediaType(contentType);
        var result = new LinkedHashMap<String, Object>();
        result.put("body", "");
        result.put("bodyEncoding", "text");
        result.put("contentType", contentType == null || contentType.isBlank() ? null : contentType);
        result.put("bodyBytes", (long) original.length);
        result.put("sha256", original.length == 0 ? null : sha256(original));
        result.put("truncated", false);
        result.put("redacted", false);
        result.put("captureStatus", "CAPTURED");
        if (original.length == 0) return result;
        if (!(policy.captures(type) || type.isEmpty() && !binary)) {
            result.put("body", null);
            result.put("captureStatus", "TYPE_EXCLUDED");
            return result;
        }
        int before = masks;
        String stored;
        boolean truncated;
        if (binary) {
            // Binary content cannot be redacted; it is stored only when an administrator allows its type.
            byte[] slice = Arrays.copyOf(original, (int) Math.min(original.length, policy.maxBodyBytes()));
            stored = Base64.getEncoder().encodeToString(slice);
            truncated = slice.length < original.length;
            result.put("bodyEncoding", "base64");
        } else {
            String decoded = text != null ? text : new String(original, StandardCharsets.UTF_8);
            String safe = type.isEmpty() ? body(decoded, untypedMustBeJson)
                    : type.equals("application/json") || type.endsWith("+json") ? body(decoded, true)
                    : type.equals("application/x-www-form-urlencoded") ? form(decoded) : text(decoded);
            stored = truncate(safe, policy.maxBodyBytes());
            truncated = stored.length() < safe.length();
        }
        result.put("redacted", masks > before);
        if (!charge(file, policy, stored.getBytes(StandardCharsets.UTF_8).length)) {
            result.put("body", null);
            result.put("captureStatus", "RUN_BUDGET_EXCEEDED");
            return result;
        }
        result.put("body", stored);
        result.put("truncated", truncated);
        return result;
    }

    /** Redacts check values and bounds each expected/actual value; marks valueCapture when a value was cut or dropped. */
    public List<Object> checks(String file, Policy policy, List<?> checks) {
        if (checks == null) return List.of();
        if (policy == null) policy = Policy.defaults();
        var bounded = new ArrayList<Object>();
        for (Object item : (List<?>) clean(checks)) {
            if (!(item instanceof Map<?, ?> map)) { bounded.add(item); continue; }
            var row = new LinkedHashMap<String, Object>();
            map.forEach((key, value) -> row.put(String.valueOf(key), value));
            String capture = null;
            for (String key : List.of("expected", "actual")) {
                Object value = row.get(key);
                if (value == null) continue;
                String json = JSON.toJson(value);
                if (json.getBytes(StandardCharsets.UTF_8).length > policy.maxBodyBytes()) {
                    value = truncate(json, policy.maxBodyBytes());
                    row.put(key, value);
                    capture = "TRUNCATED";
                    json = (String) value;
                }
                if (!charge(file, policy, json.getBytes(StandardCharsets.UTF_8).length)) {
                    row.put(key, null);
                    capture = "RUN_BUDGET_EXCEEDED";
                }
            }
            if (capture != null) row.put("valueCapture", capture);
            bounded.add(row);
        }
        return bounded;
    }

    /** Captures one actual SQL/Redis attempt, including retries, without retaining connection credentials. */
    public Map<String,Object> datastoreAttempt(String file,Policy policy,Map<String,Object> attempt) {
        var row=new LinkedHashMap<String,Object>();
        for(String key:List.of("startedAt","elapsedMillis","status","errorType","resultPresent"))if(attempt.containsKey(key))row.put(key,attempt.get(key));
        row.put("query",capture(file,policy,JSON.toJson(attempt.get("query")),null,"application/json",false,false));
        if(Boolean.TRUE.equals(attempt.get("resultPresent"))) {
            Object result=attempt.get("result");String raw=result instanceof String text?text:JSON.toJson(result);
            String contentType="application/json";
            try {JsonParser.parseString(raw);}catch(JsonParseException invalid){contentType="text/plain";}
            var query=(Map<?,?>)attempt.get("query");
            if("REDIS".equals(query.get("kind")) && (sensitive(Objects.toString(query.get("key"),"")) || sensitive(Objects.toString(query.get("field"),"")))) {
                remember(raw); // Scalar tokens must be masked even when the key, rather than a JSON property, identifies them.
            }
            row.put("result",capture(file,policy,raw,null,contentType,false,false));
        }
        return row;
    }

    /** Cuts text to at most maxBytes of UTF-8 without splitting a character. */
    public static String truncate(String value, long maxBytes) {
        if (value == null) return "";
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) return value;
        int end = (int) maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }
    private static boolean charge(String file, Policy policy, long bytes) {
        var used = RUN_USAGE.computeIfAbsent(file == null ? "" : file, key -> new AtomicLong());
        if (used.addAndGet(bytes) <= policy.maxRunBytes()) return true;
        used.addAndGet(-bytes);
        return false;
    }
    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    public String url(String url) {
        if (url == null || url.isEmpty()) return "";
        URI uri = URI.create(url);
        String authority = uri.getRawAuthority();
        if (uri.getRawUserInfo() != null) authority = mask() + "@" + authority.substring(authority.lastIndexOf('@') + 1);
        String path = String.join("/", Arrays.stream(uri.getRawPath().split("/", -1))
                .map(p -> secrets.contains(URLDecoder.decode(p.replace("+", "%2B"), StandardCharsets.UTF_8)) ? mask() : p).toList());
        String query = uri.getRawQuery();
        if (query != null) query = String.join("&", Arrays.stream(query.split("&", -1)).map(pair -> {
            String[] parts = pair.split("=", 2);
            return sensitive(URLDecoder.decode(parts[0], StandardCharsets.UTF_8)) || parts.length == 2 && secrets.contains(URLDecoder.decode(parts[1], StandardCharsets.UTF_8))
                    ? parts[0] + "=" + mask() : pair;
        }).toList());
        return text(uri.getScheme() + "://" + authority + path + (query == null ? "" : "?" + query));
    }
    public void write(String file, String label, long timestamp, String threadName, Map<String, ?> evidence) {
        if (file == null || file.isEmpty()) return;
        try {
            var row = new LinkedHashMap<String, Object>();
            row.put("label", label); row.put("timestamp", timestamp); row.put("threadName", threadName);
            row.putAll(evidence);
            synchronized (file.intern()) {
                Files.writeString(Path.of(file), JSON.toJson(row) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (Exception ignored) { /* Evidence I/O cannot change the business verdict. */ }
    }
}
