package alternera.pluginhost;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.camel.CamelContext;
import org.apache.camel.Consumer;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.Producer;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.support.DefaultComponent;
import org.apache.camel.support.DefaultEndpoint;
import org.apache.camel.support.DefaultProducer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A written route uses a secret to connect and cannot make it data: a
 * {@code {{secret.NAME}}} is refused anywhere but an address or a bean's
 * properties ({@link WrittenGuard#secretPlaces}), and what a server echoes
 * back is scrubbed from the answer's body ({@link Scrubber#scrubBody}).
 */
class WrittenSecretPlacesTest {
    private static final String VALUE = "hunter2 & co/50%";
    private static final Map<String, String> VALUES = Map.of("secret.PW", VALUE, "GREETING", "Hello there");

    private CamelContext context;
    private WrittenGuard.Rules rules;
    private WrittenRoutes written;
    private int defined;

    @BeforeEach
    void start() throws Exception {
        context = new DefaultCamelContext();
        context.addComponent("echo", new EchoComponent());
        context.start();
        rules = WrittenGuard.Rules.parse("{\"components\":[\"echo\"]}");
        written = new WrittenRoutes(context, rules);
    }

    @AfterEach
    void stop() {
        context.stop();
    }

    private static String document(String... steps) {
        StringBuilder text = new StringBuilder("""
                - route:
                    id: r
                    description: A test route.
                    from:
                      uri: direct:r
                      steps:
                """);
        for (String step : steps) text.append("        - ").append(step).append('\n');
        return text.toString();
    }

    private String define(String text) throws WrittenGuard.Refused {
        String hash = String.format("%032x", ++defined);
        written.define(hash, "t", text, VALUES);
        return hash;
    }

    private Exchange call(String hash) throws Exception {
        WrittenRoutes.Acquired acquired = written.acquire(hash, "r");
        try {
            return context.createProducerTemplate().request(acquired.endpoint(), exchange -> { });
        } finally {
            written.release(hash);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> errors(String text) {
        List<Map<String, Object>> errors = new ArrayList<>();
        for (Map<String, Object> d : (List<Map<String, Object>>) written.check(text, VALUES, "r").get("diagnostics")) {
            if ("error".equals(d.get("severity"))) errors.add(d);
        }
        return errors;
    }

    // --- where a secret is refused ---------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
        "setBody: {constant: \"{{secret.PW}}\"}",
        "setBody: {simple: \"key {{secret.PW}}\"}",
        "setHeader: {name: x, simple: \"{{secret.PW}}\"}",
        "setHeader: {name: x, constant: \"{{secret.PW}}\"}",
        "setProperty: {name: x, constant: \"{{secret.PW}}\"}",
        "setVariable: {name: x, constant: \"{{secret.PW}}\"}",
        "transform: {constant: \"{{secret.PW}}\"}",
        "log: \"connecting with {{secret.PW}}\"",
        "log: {message: \"connecting with {{secret.PW}}\"}",
        "filter: {simple: \"${body} == '{{secret.PW}}'\", steps: [{stop: {}}]}",
        "choice: {when: [{simple: \"${body} == '{{secret.PW}}'\", steps: [{stop: {}}]}]}",
        "split: {simple: \"{{secret.PW}}\", steps: [{stop: {}}]}",
        "to: {uri: \"echo:x\", id: \"{{secret.PW}}\"}",
        "to: {uri: \"echo:x\", description: \"{{secret.PW}}\"}",
        "toD: {uri: \"echo:x\", id: \"{{secret.PW}}\"}",
    })
    void aSecretOutsideAnAddressIsRefused(String step) {
        String text = document(step);
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class, () -> define(text));
        assertTrue(refused.getMessage().contains("{{secret.PW}} is not in an address"), refused.getMessage());
        assertTrue(refused.getMessage().contains("RAW("), "it says what to do instead: " + refused.getMessage());
        assertFalse(refused.getMessage().contains("hunter2"));
        assertEquals(7, refused.line);
        assertEquals(text.split("\n")[6].indexOf("{{secret.") + 1, refused.column);

        // The check lists it once, where it is written.
        List<Map<String, Object>> errors = errors(text);
        assertEquals(1, errors.size(), errors.toString());
        assertEquals(7, errors.get(0).get("line"));
        assertEquals(refused.column, errors.get(0).get("column"));
    }

    @Test
    void theRefusalNamesTheLineAndColumn() {
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class,
                () -> define(document("setBody: {constant: hi}", "setBody: {constant: \"{{secret.PW}}\"}")));
        assertEquals(8, refused.line);
        assertEquals(32, refused.column);
    }

    @Test
    void everyMisplacedSecretIsListed() {
        String text = document("setBody: {constant: \"{{secret.PW}}\"}", "to: \"echo:x?key=RAW({{secret.PW}})\"",
                "log: \"{{secret.PW}}\"");
        List<Map<String, Object>> errors = errors(text);
        assertEquals(List.of(7, 9), errors.stream().map(e -> e.get("line")).toList(), errors.toString());
    }

    @Test
    void aRoutesOwnIdAndDescriptionHoldNoSecret() {
        String text = document("setBody: {constant: hi}").replace("A test route.", "With {{secret.PW}}.");
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class, () -> define(text));
        assertEquals(3, refused.line);
        assertTrue(refused.secret);
    }

    // A parameter's value is part of the address; its name is not.
    @Test
    void aParametersNameHoldsNoSecret() {
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class,
                () -> define(document("to: {uri: \"echo:x\", parameters: {\"{{secret.PW}}\": \"1\"}}")));
        assertTrue(refused.secret, refused.getMessage());
    }

    // The scalar is what Camel gets: the text spells no placeholder here.
    @Test
    void aSecretSpelledWithAYamlEscapeIsRefused() {
        String text = document("to: \"echo:x?key=RAW({{secret.PW}})\"", "setBody: {constant: \"\\x7b{secret.PW}}\"}");
        assertFalse(text.split("\n")[7].contains("{{"));
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class, () -> define(text));
        assertTrue(refused.secret, refused.getMessage());
        assertEquals(8, refused.line);
    }

    // An address named once and used again as an expression.
    @Test
    void anAliasOfAnAddressIsReadWhereItIsUsed() {
        String text = document("to: &address \"echo:x?key=RAW({{secret.PW}})\"", "setBody: {constant: *address}");
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class, () -> define(text));
        assertTrue(refused.secret, refused.getMessage());
    }

    // The model's own look, for what the YAML nodes would not show.
    @Test
    void theModelIsCheckedToo() {
        RouteDefinition route = new RouteDefinition();
        route.from("direct:r").setBody(new org.apache.camel.model.language.ConstantExpression("{{secret.PW}}"));
        List<WrittenGuard.Refused> found = new ArrayList<>();
        WrittenGuard.modelFindings(List.of(route), rules, VALUES, found);
        assertEquals(1, found.size(), found.toString());
        assertTrue(found.get(0).secret, found.get(0).getMessage());
        assertTrue(found.get(0).getMessage().startsWith("route r, setBody: {{secret.PW}} is not in an address"));

        RouteDefinition logged = new RouteDefinition();
        logged.from("direct:r").log("with {{secret.PW}}");
        assertThrows(WrittenGuard.Refused.class, () -> WrittenGuard.model(List.of(logged), rules, VALUES));
    }

    // --- where it is allowed ---------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
        "to: \"echo:x?key=RAW({{secret.PW}})\"",
        "to: {uri: \"echo:x?key=RAW({{secret.PW}})\"}",
        "to: {uri: \"echo:x\", parameters: {key: \"RAW({{secret.PW}})\"}}",
        "toD: \"echo:x?key=RAW({{secret.PW}})\"",
        "toD: {uri: \"echo:${header.path}?key=RAW({{secret.PW}})\"}",
    })
    void aSecretInAnAddressConnects(String step) throws Exception {
        String text = document("setHeader: {name: path, constant: x}", step, "setBody: {constant: done}");
        assertEquals(List.of(), errors(text));
        Exchange exchange = call(define(text));
        assertNull(exchange.getException());
        assertEquals(VALUE, exchange.getProperty("echoed"), "the endpoint got the secret's value");
        assertEquals("done", exchange.getMessage().getBody());
    }

    @Test
    void aPlainVariableIsStillReadAnywhere() throws Exception {
        String text = document("setBody: {simple: \"{{GREETING}}, ${header.who}\"}", "log: \"{{GREETING}}\"");
        assertEquals(List.of(), errors(text));
        assertEquals("Hello there, ", call(define(text)).getMessage().getBody());
    }

    @Test
    void aBeansPropertiesMayReadASecretItsNameAndTypeNot() {
        String beans = """
                - beans:
                    - name: crm
                      type: com.example.Pool
                      properties:
                        username: "{{GREETING}}"
                        password: "{{secret.PW}}"
                """;
        assertEquals(List.of(), WrittenGuard.secretPlaces(beans + document("setBody: {constant: hi}")));
        List<WrittenGuard.Refused> found = WrittenGuard.secretPlaces(
                beans.replace("com.example.Pool", "\"{{secret.PW}}\"") + document("setBody: {constant: hi}"));
        assertEquals(1, found.size());
        assertEquals(3, found.get(0).line);
    }

    // --- the answer's body -----------------------------------------------

    // The server echoes what it was sent: the secret is the route's body.
    @Test
    void anEchoedSecretIsScrubbedFromTheBody() throws Exception {
        String hash = define(document("to: \"echo:x?key=RAW({{secret.PW}})&answer=true\""));
        WrittenRoutes.Acquired acquired = written.acquire(hash, "r");
        written.release(hash);
        Exchange exchange = call(hash);
        assertEquals("sent " + VALUE, exchange.getMessage().getBody());
        assertEquals("sent {{secret.PW}}", acquired.scrubber().scrubBody(exchange.getMessage().getBody(), null));
    }

    @Test
    void aBodyIsScrubbedInEveryShapeItHas() throws Exception {
        Scrubber scrubber = Scrubber.of(VALUES);
        assertEquals("a {{secret.PW}} b", scrubber.scrubBody("a " + VALUE + " b", null));
        assertEquals("Hello there", scrubber.scrubBody("Hello there", null), "a plain variable is no secret");

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("auth", VALUE);
        map.put(VALUE, List.of(1, true, "x" + VALUE));
        map.put("none", null);
        Map<String, Object> scrubbed = new LinkedHashMap<>();
        scrubbed.put("auth", "{{secret.PW}}");
        scrubbed.put("{{secret.PW}}", List.of(1, true, "x{{secret.PW}}"));
        scrubbed.put("none", null);
        assertEquals(scrubbed, scrubber.scrubBody(map, null));

        assertArrayEquals("got {{secret.PW}}".getBytes(StandardCharsets.UTF_8),
                (byte[]) scrubber.scrubBody(("got " + VALUE).getBytes(StandardCharsets.UTF_8), null));
        // A stream stays a stream: the channel treats it as it did.
        Object stream = scrubber.scrubBody(
                new ByteArrayInputStream(("got " + VALUE).getBytes(StandardCharsets.UTF_8)), null);
        assertArrayEquals("got {{secret.PW}}".getBytes(StandardCharsets.UTF_8),
                ((java.io.InputStream) stream).readAllBytes());
        assertEquals(Map.of("name", "{{secret.PW}}"), scrubber.scrubBody(new Named(VALUE), null));
        assertEquals(42, scrubber.scrubBody(42, null));
        assertNull(scrubber.scrubBody(null, null));
        assertSame(map, Scrubber.NONE.scrubBody(map, null));
    }

    @Test
    void theEncodedFormsOfASecretAreScrubbedFromABody() throws Exception {
        Scrubber scrubber = Scrubber.of(VALUES);
        for (String form : List.of("hunter2+%26+co%2F50%25", "hunter2%20%26%20co%2F50%25", "hunter2+%26+co%2f50%25",
                "hunter2%20%26%20co%2f50%25")) {
            assertEquals("?key={{secret.PW}}&x=1", scrubber.scrubBody("?key=" + form + "&x=1", null), form);
        }
        // JSON text a server made: the value escaped inside a string.
        Scrubber quoted = Scrubber.of(Map.of("secret.Q", "pa\"ss\\word"));
        assertEquals("{\"auth\":\"{{secret.Q}}\"}", quoted.scrubBody("{\"auth\":\"pa\\\"ss\\\\word\"}", null));
        // Too short to be told from ordinary text.
        assertEquals("abc", Scrubber.of(Map.of("secret.S", "abc")).scrubBody("abc", null));
    }

    @Test
    void bytesThatAreNotTextPassUnharmed() throws Exception {
        Scrubber scrubber = Scrubber.of(VALUES);
        byte[] secret = VALUE.getBytes(StandardCharsets.UTF_8);
        // An image or an archive: not UTF-8, though the value's bytes are in it.
        byte[] binary = new byte[secret.length + 4];
        binary[0] = (byte) 0xff;
        binary[1] = (byte) 0xd8;
        System.arraycopy(secret, 0, binary, 2, secret.length);
        binary[binary.length - 2] = (byte) 0xc3;
        binary[binary.length - 1] = (byte) 0x28;
        assertSame(binary, scrubber.scrubBody(binary, null));
        assertSame(binary, scrubber.scrubBytes(binary, null));

        byte[] plain = "nothing to hide, in UTF-8: åäö".getBytes(StandardCharsets.UTF_8);
        assertSame(plain, scrubber.scrubBody(plain, null));
    }

    // A body is the route's data: a short value is ordinary text there.
    @Test
    void aShortSecretIsLeftInABodyAndTakenOutElsewhere() throws Exception {
        Scrubber scrubber = Scrubber.of(Map.of("secret.PIN", "1234", "secret.KEY", "long-enough-key"));
        assertEquals("{\"order\":\"A-12345\",\"total\":\"1234.50\"}",
                scrubber.scrubBody("{\"order\":\"A-12345\",\"total\":\"1234.50\"}", null));
        assertEquals("pin {{secret.PIN}}", scrubber.scrub("pin 1234"), "a label, a header and an error lose it");
        assertEquals("k {{secret.KEY}} 1234", scrubber.scrubBody("k long-enough-key 1234", null));
        assertEquals(Map.of("x", "1234"), Scrubber.of(Map.of("secret.PIN", "1234")).scrubBody(Map.of("x", "1234"), null));
    }

    @Test
    void textInAnotherCharsetIsScrubbedByItsContentType() throws Exception {
        Scrubber scrubber = Scrubber.of(Map.of("secret.KEY", "hunter2-nyckel-åäö"));
        java.nio.charset.Charset latin1 = StandardCharsets.ISO_8859_1;
        byte[] body = "clé: hunter2-nyckel-åäö".getBytes(latin1);
        assertArrayEquals("clé: {{secret.KEY}}".getBytes(latin1),
                scrubber.scrubBytes(body, "text/plain; charset=ISO-8859-1"));
        byte[] wide = "clé: hunter2-nyckel-åäö".getBytes(StandardCharsets.UTF_16LE);
        assertArrayEquals("clé: {{secret.KEY}}".getBytes(StandardCharsets.UTF_16LE),
                scrubber.scrubBytes(wide, "text/plain;charset=\"utf-16le\""));

        // No charset named: an ASCII value is found byte for byte under a
        // type that says text, and the bytes around it are kept.
        Scrubber ascii = Scrubber.of(Map.of("secret.KEY", "hunter2-key"));
        byte[] page = "clé: hunter2-key".getBytes(latin1);
        for (String type : List.of("text/html", "application/json", "application/problem+json", "application/xml",
                "application/x-www-form-urlencoded")) {
            assertArrayEquals("clé: {{secret.KEY}}".getBytes(latin1), ascii.scrubBytes(page, type), type);
        }
        for (String type : new String[] {"application/octet-stream", "image/jpeg", "application/x-tar", null}) {
            assertSame(page, ascii.scrubBytes(page, type), String.valueOf(type));
        }
    }

    // --- an address's path -----------------------------------------------

    // Before the ? a secret is what the endpoint runs or names, which a
    // route can answer: sql:select '{{secret.PW}}'.
    @ParameterizedTest
    @ValueSource(strings = {
        "to: \"echo:{{secret.PW}}\"",
        "to: \"echo:select-{{secret.PW}}?key=1\"",
        "to: {uri: \"echo:{{secret.PW}}?key=RAW({{secret.PW}})\"}",
        "toD: \"echo:${header.path}-{{secret.PW}}?key=1\"",
        "toD: {uri: \"echo:{{secret.PW}}\"}",
    })
    void aSecretInAnAddressesPathIsRefused(String step) {
        String text = document(step);
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class, () -> define(text));
        assertTrue(refused.getMessage().contains("{{secret.PW}} is in an address's path"), refused.getMessage());
        assertEquals(7, refused.line);
        assertEquals(text.split("\n")[6].indexOf("{{secret.") + 1, refused.column);
        assertEquals(1, errors(text).size(), errors(text).toString());
    }

    @Test
    void theModelRefusesAPathAndTheOtherTextsToo() {
        RouteDefinition path = new RouteDefinition();
        path.from("direct:r").to("echo:{{secret.PW}}?key=1");
        WrittenGuard.Refused refused =
                assertThrows(WrittenGuard.Refused.class, () -> WrittenGuard.model(List.of(path), rules, VALUES));
        assertTrue(refused.secret, refused.getMessage());

        RouteDefinition removed = new RouteDefinition();
        removed.from("direct:r").removeHeaders("{{secret.PW}}*");
        assertTrue(assertThrows(WrittenGuard.Refused.class,
                () -> WrittenGuard.model(List.of(removed), rules, VALUES)).secret);
    }

    // In another charset the bytes would not be text the body's scrub reads.
    @Test
    void convertBodyToConvertsInUtf8Only() {
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class,
                () -> define(document("convertBodyTo: {type: \"byte[]\", charset: UTF-16}")));
        assertTrue(refused.getMessage().contains("UTF-8 only"), refused.getMessage());
        assertEquals(List.of(), errors(document("convertBodyTo: {type: \"byte[]\", charset: utf-8}")));
    }

    /** A body that is an object of the route's. */
    public record Named(String name) {}

    /**
     * {@code echo:<path>?key=…}: keeps the key it was built with on the
     * exchange and, with {@code answer=true}, answers it, as a server that
     * echoes its request.
     */
    static final class EchoComponent extends DefaultComponent {
        @Override
        protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters) {
            EchoEndpoint endpoint = new EchoEndpoint(uri, this);
            endpoint.key = (String) parameters.remove("key");
            endpoint.answer = "true".equals(parameters.remove("answer"));
            return endpoint;
        }
    }

    static final class EchoEndpoint extends DefaultEndpoint {
        String key;
        boolean answer;

        EchoEndpoint(String uri, EchoComponent component) {
            super(uri, component);
        }

        @Override
        public Producer createProducer() {
            return new DefaultProducer(this) {
                @Override
                public void process(Exchange exchange) {
                    exchange.setProperty("echoed", key);
                    if (answer) exchange.getMessage().setBody("sent " + key);
                }
            };
        }

        @Override
        public Consumer createConsumer(Processor processor) {
            throw new UnsupportedOperationException();
        }
    }
}
