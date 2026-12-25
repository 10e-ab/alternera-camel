package alternera.pluginhost;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes a written definition's secret values out of what the host says
 * about it: a call's trace and error, its answer headers, the messages of a
 * define or a check, and the host's log ({@link LogScrub}). A {@code
 * {{secret.NAME}}} resolves while Camel builds the route, so its value ends
 * up in endpoint URIs, which the trace labels, Camel's exceptions and a
 * {@code log:} endpoint's logger name quote. Camel normalises a URI, so a
 * value may show percent-encoded there: each value is matched as written
 * and in its encoded forms ({@link #forms}), and every match is replaced by
 * its reference, {@code {{secret.NAME}}}, in one pass, the longest form
 * first, so one value that holds another goes whole.
 *
 * <p>A value shorter than {@value #MIN_BYTES} characters is left as it is:
 * it would match too much ordinary text to read, and is no secret worth
 * the name.
 *
 * <p>The body a route answers is scrubbed too ({@link #scrubBody}), as the
 * backstop of the guard's rule that a secret is written only in an address
 * ({@link WrittenGuard#secretPlaces}): a server that echoes what it was
 * sent would otherwise hand the value back. It finds a value of at least
 * {@value #BODY_MIN_BYTES} characters as written, URL-encoded or escaped
 * as JSON text, not one a server transformed (base64, a hash), and leaves
 * bytes that are not text as they are.
 */
final class Scrubber {
    static final int MIN_BYTES = 4;
    /**
     * The shortest value taken out of a body. A body is the route's data,
     * where a short value is also ordinary text (a number, a word), and
     * replacing it there would change what the caller gets.
     */
    static final int BODY_MIN_BYTES = 8;
    static final String SECRET_PREFIX = "secret.";

    static final Scrubber NONE = new Scrubber(Map.of(), java.util.Set.of());

    // Each form of each secret to the reference that replaces it.
    private final Map<String, String> forms;
    // One alternation of every form, the longest first; null when none.
    private final Pattern pattern;
    // The forms of the values long enough for a body, and their alternation.
    private final java.util.Set<String> bodyForms;
    private final Pattern bodyPattern;

    private Scrubber(Map<String, String> forms, java.util.Set<String> bodyForms) {
        this.forms = forms;
        this.pattern = alternation(forms.keySet());
        this.bodyForms = bodyForms;
        this.bodyPattern = alternation(bodyForms);
    }

    private static Pattern alternation(Collection<String> forms) {
        return forms.isEmpty() ? null : Pattern.compile(forms.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .reduce((a, b) -> a + "|" + b)
                .orElseThrow());
    }

    /** The scrubber of a definition's values: its {@code secret.NAME} keys. */
    static Scrubber of(Map<String, String> values) {
        if (values == null || values.isEmpty()) return NONE;
        Map<String, String> forms = new LinkedHashMap<>();
        java.util.Set<String> bodyForms = new java.util.HashSet<>();
        values.forEach((key, value) -> {
            if (key.startsWith(SECRET_PREFIX) && value != null && value.length() >= MIN_BYTES) {
                String reference = "{{" + key + "}}";
                for (String form : forms(value)) {
                    forms.putIfAbsent(form, reference);
                    if (value.length() >= BODY_MIN_BYTES) bodyForms.add(form);
                }
            }
        });
        return forms.isEmpty() ? NONE : new Scrubber(Map.copyOf(forms), java.util.Set.copyOf(bodyForms));
    }

    /**
     * How a value may show: as written; form-encoded (a space as {@code +});
     * percent-encoded (a space as {@code %20}); each encoded one with
     * lower-case hex digits; and as the inside of a JSON string, when its
     * escapes change it (a body that is JSON text).
     */
    static List<String> forms(String value) {
        List<String> forms = new ArrayList<>();
        forms.add(value);
        String form = URLEncoder.encode(value, StandardCharsets.UTF_8);
        String percent = form.replace("+", "%20");
        for (String encoded : List.of(form, percent, lowerHex(form), lowerHex(percent))) {
            if (!forms.contains(encoded)) forms.add(encoded);
        }
        String json = new String(com.fasterxml.jackson.core.io.JsonStringEncoder.getInstance().quoteAsString(value));
        if (!forms.contains(json)) forms.add(json);
        return forms;
    }

    private static final Pattern HEX = Pattern.compile("%[0-9A-F]{2}");

    private static String lowerHex(String encoded) {
        return HEX.matcher(encoded).replaceAll(m -> m.group().toLowerCase(Locale.ROOT));
    }

    /** Every secret of {@code scrubbers}. */
    static Scrubber union(Collection<Scrubber> scrubbers) {
        Map<String, String> forms = new LinkedHashMap<>();
        java.util.Set<String> bodyForms = new java.util.HashSet<>();
        for (Scrubber scrubber : scrubbers) {
            scrubber.forms.forEach(forms::putIfAbsent);
            bodyForms.addAll(scrubber.bodyForms);
        }
        return forms.isEmpty() ? NONE : new Scrubber(Map.copyOf(forms), java.util.Set.copyOf(bodyForms));
    }

    boolean isEmpty() {
        return pattern == null;
    }

    String scrub(String text) {
        if (text == null || pattern == null) return text;
        return pattern.matcher(text).replaceAll(m -> Matcher.quoteReplacement(forms.get(m.group())));
    }

    /**
     * The body a route answered, its text scrubbed of the values of at
     * least {@value #BODY_MIN_BYTES} characters: a {@code String}; the keys
     * and values of a map and the items of a list, at any depth; bytes, and
     * a stream (read whole, answered as a stream again), when they are text
     * ({@link #scrubBytes}). A number, a boolean and null come back as they
     * are, and so does an object Jackson cannot read as a map or list,
     * which the channel then answers or fails on as it did. Any other
     * object comes back as the maps and lists the channel would write.
     * {@code contentType} is the answer's Content-Type, or null.
     */
    Object scrubBody(Object body, String contentType) throws java.io.IOException {
        if (bodyPattern == null || body == null || body instanceof Number || body instanceof Boolean) return body;
        if (body instanceof String text) return scrubText(text);
        if (body instanceof byte[] bytes) return scrubBytes(bytes, contentType);
        if (body instanceof java.io.InputStream stream) {
            // A stream again: each channel goes on treating it as one.
            try (stream) {
                return new java.io.ByteArrayInputStream(scrubBytes(stream.readAllBytes(), contentType));
            }
        }
        if (body instanceof Map<?, ?> map) {
            Map<Object, Object> scrubbed = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object key = entry.getKey() instanceof String name ? scrubText(name) : entry.getKey();
                scrubbed.put(key, scrubBody(entry.getValue(), null));
            }
            return scrubbed;
        }
        if (body instanceof Collection<?> items) {
            List<Object> scrubbed = new ArrayList<>(items.size());
            for (Object item : items) scrubbed.add(scrubBody(item, null));
            return scrubbed;
        }
        Object read;
        try {
            read = PluginHost.JSON.convertValue(body, Object.class);
        } catch (IllegalArgumentException e) {
            return body;
        }
        // A value Jackson writes as itself (a date as a number, say) is done.
        if (read == null || read.getClass() == body.getClass()) {
            return read instanceof String text ? scrubText(text) : read;
        }
        return scrubBody(read, null);
    }

    private String scrubText(String text) {
        return bodyPattern.matcher(text).replaceAll(m -> Matcher.quoteReplacement(forms.get(m.group())));
    }

    private static final Pattern CHARSET = Pattern.compile("(?i);\\s*charset\\s*=\\s*\"?([A-Za-z0-9._:-]+)");
    private static final Pattern TEXTUAL = Pattern.compile(
            "(?i)\\s*(?:text/.*|[a-z0-9.+-]+/(?:[a-z0-9.+-]*[+.-])?(?:json|xml|x-www-form-urlencoded)\\b.*)");

    /**
     * {@code bytes} scrubbed when they are text, else as they are. Text is
     * bytes that decode, strictly, in the charset {@code contentType}
     * names or else in UTF-8; they are written back in the charset they
     * were read in. Bytes that decode in neither are scrubbed byte for
     * byte (as ISO-8859-1, which keeps every other byte) only under a
     * Content-Type that says text, JSON, XML or a form, where a value in
     * ASCII shows as it is in most charsets; under any other type, or
     * none, they are an image or an archive and pass unharmed.
     */
    byte[] scrubBytes(byte[] bytes, String contentType) {
        if (bodyPattern == null || bytes == null || bytes.length < BODY_MIN_BYTES) return bytes;
        java.nio.charset.Charset declared = null;
        Matcher named = contentType == null ? null : CHARSET.matcher(contentType);
        if (named != null && named.find()) {
            try {
                declared = java.nio.charset.Charset.forName(named.group(1));
            } catch (IllegalArgumentException e) {
                // A charset this JVM does not have: read as none named.
            }
        }
        for (java.nio.charset.Charset charset : declared == null || declared.equals(StandardCharsets.UTF_8)
                ? List.of(StandardCharsets.UTF_8) : List.of(declared, StandardCharsets.UTF_8)) {
            String text = decoded(bytes, charset);
            if (text != null) {
                String scrubbed = scrubText(text);
                return scrubbed.equals(text) ? bytes : scrubbed.getBytes(charset);
            }
        }
        if (contentType == null || !TEXTUAL.matcher(contentType).matches()) return bytes;
        String text = new String(bytes, StandardCharsets.ISO_8859_1);
        String scrubbed = scrubText(text);
        return scrubbed.equals(text) ? bytes : scrubbed.getBytes(StandardCharsets.ISO_8859_1);
    }

    // `bytes` as text in `charset`, null when they are not.
    private static String decoded(byte[] bytes, java.nio.charset.Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return null;
        }
    }

    /** Each value of {@code map} that is text, scrubbed; anything else as it is. */
    Map<String, Object> scrubValues(Map<String, Object> map) {
        if (pattern == null) return map;
        Map<String, Object> scrubbed = new LinkedHashMap<>();
        map.forEach((key, value) -> scrubbed.put(key, value instanceof String text ? scrub(text) : value));
        return scrubbed;
    }

    /** The answer's headers, each value scrubbed. */
    Map<String, String> scrubHeaders(Map<String, String> headers) {
        if (pattern == null) return headers;
        Map<String, String> scrubbed = new LinkedHashMap<>();
        headers.forEach((name, value) -> scrubbed.put(name, scrub(value)));
        return scrubbed;
    }
}
