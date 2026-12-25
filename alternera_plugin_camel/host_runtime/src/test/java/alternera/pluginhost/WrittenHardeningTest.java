package alternera.pluginhost;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.camel.CamelContext;
import org.apache.camel.Consumer;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.Producer;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.language.JsonPathExpression;
import org.apache.camel.support.DefaultComponent;
import org.apache.camel.support.DefaultEndpoint;
import org.apache.camel.support.DefaultProducer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a written route must not reach around the guard: simple in the
 * places Camel evaluates it besides an expression, a log message and a URI
 * (a header's name, a jsonpath, a log in another language, a split's
 * watermark), what a {@code {{NAME}}} value turns into once Camel has
 * filled it in, and Camel's control headers on the way into a host route.
 */
class WrittenHardeningTest {
    private static final Object ALLOWED = new Object();
    private static final Object SECRET = new Object();
    // Only the host knows it: a route that answers it read the host's own.
    private static final String HOST_ONLY = "host-only-" + System.nanoTime();

    private CamelContext context;
    private WrittenGuard.Rules rules;
    private WrittenRoutes written;
    private int defined;

    @BeforeEach
    void start() throws Exception {
        System.setProperty("alternera.hardening.probe", HOST_ONLY);
        context = new DefaultCamelContext();
        context.getRegistry().bind("allowedDs", ALLOWED);
        context.getRegistry().bind("secretDs", SECRET);
        context.addComponent("probe", new WrittenGuardTest.ProbeComponent());
        context.addComponent("stamp", new StampComponent());
        context.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                // A host route a written route may call: it answers the
                // control header it was handed, as camel-sql would run it.
                from("direct:lookup").routeId("lookup")
                        .setBody(simple("${header.CamelSqlQuery}|${header.kept}|${exchangeProperty.CamelStamped}"
                                + "|${exchangeProperty.CamelCharsetName}|${exchangeProperty.keptProperty}"));
            }
        });
        context.start();
        rules = WrittenGuard.Rules.parse(
                "{\"components\":[\"probe\",\"stamp\"],\"beans\":[\"allowedDs\"],\"calls\":[\"lookup\"]}");
        written = new WrittenRoutes(context, rules);
    }

    @AfterEach
    void stop() {
        System.clearProperty("alternera.hardening.probe");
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

    private String define(String text, Map<String, String> values) throws WrittenGuard.Refused {
        String hash = String.format("%032x", ++defined);
        written.define(hash, "t", text, values);
        return hash;
    }

    private Exchange call(String hash, Object body) throws Exception {
        WrittenRoutes.Acquired acquired = written.acquire(hash, "r");
        try {
            return context.createProducerTemplate().request(acquired.endpoint(),
                    exchange -> exchange.getMessage().setBody(body));
        } finally {
            written.release(hash);
        }
    }

    private WrittenGuard.Refused refused(String text, Map<String, String> values) {
        WrittenGuard.Refused refused =
                assertThrows(WrittenGuard.Refused.class, () -> define(text, values));
        assertFalse(refused.getMessage().contains("did not start"),
                "the guard refuses it, not Camel while starting it: " + refused.getMessage());
        return refused;
    }

    // What a check lists as errors: a define refuses the same document.
    @SuppressWarnings("unchecked")
    private List<String> errors(String text, Map<String, String> values) {
        List<String> errors = new ArrayList<>();
        for (Map<String, Object> d : (List<Map<String, Object>>) written.check(text, values, "r").get("diagnostics")) {
            if ("error".equals(d.get("severity"))) errors.add((String) d.get("message"));
        }
        return errors;
    }

    // --- a placeholder the text does not show ---------------------------

    // YAML reads an escape, or a quoted scalar continued on the next line,
    // into {{sys:…}}, which Camel fills in from the host.
    @ParameterizedTest
    @ValueSource(strings = {
        "setBody: {constant: \"\\x7b{sys:alternera.hardening.probe}}\"}",
        "setBody: {constant: \"\\u007b\\u007bsys:alternera.hardening.probe}}\"}",
        "setBody: {constant: \"{\\\n          {sys:alternera.hardening.probe}}\"}",
        "setBody: {simple: \"{{sys:alternera.hardening.\\\n          probe}}\"}",
        "to: \"probe:x?dataSource=\\x7b{sys:alternera.hardening.probe}}\"",
    })
    void aPlaceholderSpelledByYamlIsRefused(String step) {
        String text = document(step);
        assertFalse(WrittenGuard.PLACEHOLDER.matcher(text).find(), "the text shows no placeholder");
        WrittenGuard.Refused refused = refused(text, Map.of());
        assertTrue(refused.getMessage().contains("is not a variable or secret"), refused.getMessage());
        assertEquals(7, refused.line);
        assertEquals(1, errors(text, Map.of()).size(), errors(text, Map.of()).toString());
    }

    // --- simple where the guard did not read it -------------------------

    // Camel's reifiers evaluate a name that holds ${…} as simple.
    @ParameterizedTest
    @ValueSource(strings = {
        "setHeader: {name: \"${sys.alternera.hardening.probe}\", constant: \"1\"}",
        "setProperty: {name: \"${sys.alternera.hardening.probe}\", constant: \"1\"}",
        "setVariable: {name: \"${sys.alternera.hardening.probe}\", constant: \"1\"}",
        "setHeader: {name: \"a b\", constant: \"1\"}",
        // The repositories all exchanges share: another tenant's routes read them.
        "setVariable: {name: \"global:shared\", constant: \"1\"}",
        "setBody: {variable: \"global:shared\"}",
        "to: {uri: \"probe:x?dataSource=#allowedDs\", variableReceive: \"global:shared\"}",
    })
    void aNameIsAPlainName(String step) {
        refused(document(step), Map.of());
        assertFalse(errors(document(step), Map.of()).isEmpty());
    }

    @Test
    void aPlainNameStillPasses() throws Exception {
        String hash = define(document(
                "setHeader: {name: \"X-Request-Id\", constant: \"7\"}",
                "setProperty: {name: \"order-id\", constant: \"8\"}",
                "setVariable: {name: \"total_1\", constant: \"9\"}",
                "setBody: {simple: \"${header.X-Request-Id}${exchangeProperty.order-id}${variable.total_1}\"}"),
                Map.of());
        assertEquals("789", call(hash, "").getMessage().getBody(String.class));
    }

    // camel-jsonpath evaluates a path that holds ${…} as simple before it
    // reads it (JsonPathEngine, allowSimple on by default).
    @Test
    void aJsonpathHoldsNoSimple() {
        RouteDefinition route = new RouteDefinition();
        route.from("direct:r").setBody(new JsonPathExpression("$['${sys.alternera.hardening.probe}']"));
        List<WrittenGuard.Refused> found = new ArrayList<>();
        WrittenGuard.modelFindings(List.of(route), rules, found);
        assertEquals(1, found.size());
        assertTrue(found.get(0).getMessage().contains("${"), found.get(0).getMessage());
    }

    @Test
    void aJsonpathIsBuiltWithSimpleOff() throws Exception {
        JsonPathExpression path = new JsonPathExpression("$.total");
        RouteDefinition route = new RouteDefinition();
        route.from("direct:r").setBody(path);
        assertEquals(List.of("r"), WrittenGuard.model(List.of(route), rules));
        assertEquals("false", path.getAllowSimple());
    }

    // tokenize evaluates its token, endToken and groupDelimiter as simple
    // (ExpressionBuilder.tokenizeExpression), none of them its expression.
    @ParameterizedTest
    @ValueSource(strings = {"token", "endToken", "groupDelimiter"})
    void aTokenizeHoldsNoSimple(String option) throws Exception {
        WrittenGuard.Rules tokenizing = WrittenGuard.Rules.parse(
                "{\"components\":[\"probe\"],\"languages\":[\"simple\",\"tokenize\"]}");
        org.apache.camel.model.language.TokenizerExpression tokenize =
                new org.apache.camel.model.language.TokenizerExpression(",");
        String probe = "${sys.alternera.hardening.probe}";
        switch (option) {
            case "token" -> tokenize.setToken(probe);
            case "endToken" -> tokenize.setEndToken(probe);
            default -> tokenize.setGroupDelimiter(probe);
        }
        RouteDefinition route = new RouteDefinition();
        route.from("direct:r").split(tokenize).stop();
        List<WrittenGuard.Refused> found = new ArrayList<>();
        WrittenGuard.modelFindings(List.of(route), tokenizing, found);
        assertEquals(1, found.size());
        assertTrue(found.get(0).getMessage().contains(option), found.get(0).getMessage());

        WrittenRoutes tokenizingRoutes = new WrittenRoutes(context, tokenizing);
        String text = document("split: {tokenize: {" + option + ": \"" + probe + "\""
                + (option.equals("token") ? "" : ", token: \",\"") + "}, steps: [{stop: {}}]}");
        WrittenGuard.Refused refused = assertThrows(WrittenGuard.Refused.class,
                () -> tokenizingRoutes.define(String.format("%032x", 999), "t", text, Map.of()));
        assertTrue(refused.getMessage().contains("its " + option), refused.getMessage());
    }

    @Test
    void aPlainTokenizePasses() throws Exception {
        WrittenGuard.Rules tokenizing = WrittenGuard.Rules.parse(
                "{\"components\":[\"probe\"],\"languages\":[\"simple\",\"tokenize\"]}");
        RouteDefinition route = new RouteDefinition();
        route.from("direct:r").split(new org.apache.camel.model.language.TokenizerExpression(",")).stop();
        assertEquals(List.of("r"), WrittenGuard.model(List.of(route), tokenizing));
    }

    // A log's logLanguage names the language of its message: any on the
    // classpath, the bean language among them.
    @Test
    void aLogIsInSimple() {
        refused(document("log: {message: \"x\", logLanguage: \"constant\"}"), Map.of());
        assertDoesNotThrow(() -> define(document("log: {message: \"${body}\", logLanguage: \"simple\"}"), Map.of()));
    }

    // A split's watermarkExpression is simple, its resumeStrategy a bean.
    @ParameterizedTest
    @ValueSource(strings = {
        "split: {simple: \"${body}\", resumeStrategy: \"secretDs\", watermarkKey: \"k\", steps: [{stop: {}}]}",
        "split: {simple: \"${body}\", watermarkExpression: \"${sys.alternera.hardening.probe}\", steps: [{stop: {}}]}",
    })
    void aSplitKeepsNoWatermark(String step) {
        refused(document(step), Map.of());
    }

    // --- what a value becomes once Camel fills it in ----------------------

    // Camel fills a {{NAME}} in before it parses the expression it is in.
    @ParameterizedTest
    @ValueSource(strings = {"${sys.alternera.hardening.probe}", "$simple{sys.alternera.hardening.probe}",
        "{{sys:alternera.hardening.probe}}"})
    void aValueIsNeitherSimpleNorAPlaceholder(String value) {
        for (String step : List.of("setBody: {simple: \"{{X}}\"}", "setBody: {constant: \"{{X}}\"}",
                "log: \"{{X}}\"", "toD: \"probe:{{X}}?dataSource=#allowedDs\"")) {
            WrittenGuard.Refused refused = refused(document(step), Map.of("X", value));
            assertFalse(refused.getMessage().contains(value), "the refusal does not quote the value");
            assertEquals(7, refused.line);
            assertFalse(errors(document(step), Map.of("X", value)).isEmpty());
        }
    }

    // No value holds ${ or {{, but one makes it with the text or the value
    // beside it once Camel has filled them in.
    @ParameterizedTest
    @ValueSource(strings = {
        "setBody: {simple: \"{{A}}{sys:alternera.hardening.probe}\"}|A=$",
        "setBody: {simple: \"{{A}}{{B}}\"}|A=$|B={sys:alternera.hardening.probe}",
        "setBody: {simple: \"{{A}}{{B}}}\"}|A=$|B={sys:alternera.hardening.probe",
        "setBody: {simple: \"{{A}}{sys.alternera.hardening.probe}\"}|A=$simple",
        "setBody: {constant: \"x{{A}}{sys:alternera.hardening.probe}}\"}|A={",
        "setBody: {constant: \"x{{A}}{{B}}sys:alternera.hardening.probe}}\"}|A={|B={",
        "log: \"{{A}}{sys:alternera.hardening.probe}\"|A=$",
        "toD: \"probe:x{{A}}{sys:alternera.hardening.probe}?dataSource=#allowedDs\"|A=$",
        // An empty value joins the text either side of it.
        "log: \"${{A}}{sys:alternera.hardening.probe}\"|A=",
    })
    void valuesMakeNoSimpleWithTheirNeighbours(String spec) {
        String[] parts = spec.split("\\|");
        Map<String, String> values = new java.util.HashMap<>();
        for (int i = 1; i < parts.length; i++) {
            String[] kv = parts[i].split("=", 2);
            values.put(kv[0], kv[1]);
        }
        String text = document(parts[0]);
        WrittenGuard.Refused refused = refused(text, values);
        assertEquals(7, refused.line);
        // An empty value leaves the ${ in the written text, which the
        // simple check refuses before anything is filled in.
        if (!parts[0].contains("${")) {
            assertTrue(refused.getMessage().contains("filled in, the text beside it"), refused.getMessage());
        }
        assertFalse(errors(text, values).isEmpty());
    }

    // A value beside simple of its own, rather than inside it, is text.
    @Test
    void aValueBesideSimplePasses() throws Exception {
        String hash = define(document("setBody: {simple: \"{{A}}${header.name}{{B}}\"}"),
                Map.of("A", "$", "B", "!"));
        assertEquals("$!", call(hash, "").getMessage().getBody(String.class));
    }

    // A value only a bean's properties read is not Camel's to fill in.
    @Test
    void aValueTheRoutesDoNotReadIsNotChecked() {
        assertDoesNotThrow(() -> define(document("setBody: {constant: \"{{X}}\"}"),
                Map.of("X", "plain", "secret.OTHER", "pa${ss{{word")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"#secretDs", "%23secretDs", "RAW(#secretDs)", "#bean:secretDs", "#allowedDs",
        "x&dataSource=#secretDs"})
    void aValueNamesNoBean(String value) {
        WrittenGuard.Refused refused =
                refused(document("to: \"probe:x?dataSource={{DS}}\""), Map.of("DS", value));
        assertFalse(refused.getMessage().contains("secretDs"), refused.getMessage());
        assertFalse(errors(document("to: \"probe:x?dataSource={{DS}}\""), Map.of("DS", value)).isEmpty());
    }

    // A value with ? or & would put the written options out of Camel's
    // sight (behind its own ?, or inside a RAW( it opens), so the component
    // would use a bean of its own.
    @ParameterizedTest
    @ValueSource(strings = {"x?a=b", "x?dataSource=#secretDs&a="})
    void aValueInThePathHidesNoOption(String value) {
        refused(document("to: \"probe:{{P}}?dataSource=#allowedDs\""), Map.of("P", value));
    }

    @Test
    void aValueAddsOrSwallowsNoOption() {
        // An option of its own.
        assertThrows(WrittenGuard.Refused.class, () -> WrittenGuard.endpoint("to",
                "probe:x?password={{PW}}&dataSource=#allowedDs", false, List.of(), rules,
                Map.of("PW", "a&other=1")));
        // Out of the RAW(…) it was written in.
        assertThrows(WrittenGuard.Refused.class, () -> WrittenGuard.endpoint("to",
                "probe:x?password=RAW({{PW}})&dataSource=#allowedDs", false, List.of(), rules,
                Map.of("PW", "x)&other=RAW(y")));
        // A RAW( that takes the written dataSource in as text, so the
        // component would use a bean of its own.
        String swallowing = "probe:x?password={{PW}}&dataSource=#allowedDs&z=)";
        assertEquals(Map.of("password", 1, "dataSource", 1, "z", 1).keySet().size(),
                WrittenGuard.optionCounts(swallowing).size());
        assertEquals(java.util.Set.of("password"),
                WrittenGuard.optionCounts(swallowing.replace("{{PW}}", "RAW(")).keySet());
        assertThrows(WrittenGuard.Refused.class, () -> WrittenGuard.endpoint("to", swallowing, false, List.of(),
                rules, Map.of("PW", "RAW(")));
    }

    // An answer leaves the host's names out and a host call takes them
    // off, so a header of one would be dropped without a word.
    @Test
    void aHostNameIsNoHeader() {
        WrittenGuard.Refused refused =
                refused(document("setHeader: {name: \"AlterneraErrorType\", constant: \"x\"}"), Map.of());
        assertTrue(refused.getMessage().contains("host's own"), refused.getMessage());
    }

    // A route fails on purpose by setting the host's error properties.
    @Test
    void theHostsErrorPropertiesAreARoutesToSet() {
        assertDoesNotThrow(() -> define(document("setProperty: {name: \"AlterneraErrorType\", constant: \"refused\"}",
                "stop: {}"), Map.of()));
    }

    @Test
    void anOrdinaryValuePasses() throws Exception {
        // Inside RAW(…) Camel reads &, # and % as they are.
        assertDoesNotThrow(() -> WrittenGuard.endpoint("to", "probe:x?password=RAW({{secret.PW}})&dataSource=#allowedDs",
                false, List.of(), rules, Map.of("secret.PW", "a&b#c%d=e")));
        // A value alone in the path may bring options of its own.
        assertDoesNotThrow(() -> WrittenGuard.endpoint("to", "probe:{{URL}}", false, List.of(), rules,
                Map.of("URL", "host/path?page=1&size=2")));
        String hash = define(document("to: \"probe:{{P}}?dataSource=#allowedDs\"",
                "setBody: {simple: \"{{GREETING}} ${header.name}\"}"), Map.of("P", "x", "GREETING", "Hello"));
        assertEquals("Hello ", call(hash, "").getMessage().getBody(String.class));
    }

    // --- Camel's control headers ----------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
        "setHeader: {name: \"CamelSqlQuery\", constant: \"select 1\"}",
        "setHeader: {name: \"camelhttpuri\", constant: \"http://elsewhere\"}",
        "setHeader: {name: \"org.apache.camel.x\", constant: \"1\"}",
        "setProperty: {name: \"CamelToEndpoint\", constant: \"1\"}",
        "filter: {simple: \"${body} == 1\", statusPropertyName: \"CamelX\", steps: [{stop: {}}]}",
    })
    void aControlNameIsNotSet(String step) {
        WrittenGuard.Refused refused = refused(document(step), Map.of());
        assertTrue(refused.getMessage().contains("Camel's own"), refused.getMessage());
    }

    // A granted component may put a header of any name on the exchange
    // (camel-sql's outputHeader), so the call of a host route drops them.
    @Test
    void aHostRouteIsCalledWithoutControlHeaders() throws Exception {
        String hash = define(document("to: \"stamp:x\"", "to: \"direct:lookup\""), Map.of());
        Exchange answer = call(hash, "");
        assertNull(answer.getException());
        assertEquals("|kept|||kept", answer.getMessage().getBody(String.class));
    }

    @Test
    void aRouteOfTheDocumentKeepsThem() throws Exception {
        String text = document("to: \"stamp:x\"", "to: \"direct:inner\"") + """
                - route:
                    id: inner
                    description: Reads what the component answered.
                    from:
                      uri: direct:inner
                      steps:
                        - setBody: {simple: "${header.CamelSqlQuery}"}
                """;
        assertEquals("stamped", call(define(text, Map.of()), "").getMessage().getBody(String.class));
    }

    /** A component whose producer sets a control header, as an option of a real one may. */
    static final class StampComponent extends DefaultComponent {
        @Override
        protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters) {
            return new DefaultEndpoint(uri, this) {
                @Override
                public Producer createProducer() {
                    return new DefaultProducer(this) {
                        @Override
                        public void process(Exchange exchange) {
                            exchange.getMessage().setHeader("CamelSqlQuery", "stamped");
                            exchange.getMessage().setHeader("org.apache.camel.thing", "stamped");
                            exchange.getMessage().setHeader("kept", "kept");
                            exchange.setProperty("CamelStamped", "stamped");
                            exchange.setProperty(org.apache.camel.ExchangePropertyKey.CHARSET_NAME, "UTF-16");
                            exchange.setProperty("keptProperty", "kept");
                        }
                    };
                }

                @Override
                public Consumer createConsumer(Processor processor) {
                    throw new UnsupportedOperationException();
                }
            };
        }
    }
}
