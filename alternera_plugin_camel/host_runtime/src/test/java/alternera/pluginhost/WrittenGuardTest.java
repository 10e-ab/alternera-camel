package alternera.pluginhost;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.apache.camel.model.ToDynamicDefinition;
import org.apache.camel.support.DefaultComponent;
import org.apache.camel.support.DefaultEndpoint;
import org.apache.camel.support.DefaultExchange;
import org.apache.camel.support.DefaultProducer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The guard against what Camel itself makes of a URI: a component whose
 * one option, {@code dataSource}, Camel binds from the registry when its
 * value is a {@code #name} reference.
 */
class WrittenGuardTest {
    /** A bean a written route may name, and one it may not. */
    private static final Object ALLOWED = new Object();
    private static final Object SECRET = new Object();

    private CamelContext context;
    private WrittenGuard.Rules rules;

    @BeforeEach
    void start() throws Exception {
        context = new DefaultCamelContext();
        context.getRegistry().bind("allowedDs", ALLOWED);
        context.getRegistry().bind("secretDs", SECRET);
        context.addComponent("probe", new ProbeComponent());
        context.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from("direct:dynamic").toD("probe:x?dataSource=${header.ds}");
            }
        });
        context.start();
        rules = WrittenGuard.Rules.parse("{\"components\":[\"probe\"],\"beans\":[\"allowedDs\"]}");
    }

    @AfterEach
    void stop() {
        context.stop();
    }

    // What Camel binds dataSource to for this URI.
    private Object bound(String uri) {
        return ((ProbeEndpoint) context.getEndpoint(uri)).getDataSource();
    }

    private void check(String uri, boolean dynamic) throws WrittenGuard.Refused {
        WrittenGuard.endpoint("to", uri, dynamic, List.of(), rules);
    }

    @Test
    void aListedBeanWrittenOutPasses() {
        assertSame(ALLOWED, bound("probe:x?dataSource=#allowedDs"));
        assertDoesNotThrow(() -> check("probe:x?dataSource=#allowedDs", false));
        assertDoesNotThrow(() -> check("probe:x?dataSource=#bean:allowedDs", false));
    }

    @Test
    void anUnlistedBeanWrittenOutIsRefused() {
        assertThrows(WrittenGuard.Refused.class, () -> check("probe:x?dataSource=#secretDs", false));
    }

    // Camel decodes an option's value and unwraps RAW(…) before it looks for
    // a reference, so each of these names secretDs as much as #secretDs does.
    @ParameterizedTest
    @ValueSource(strings = {
        "probe:x?dataSource=%23secretDs",
        "probe:x?dataSource=%23bean:secretDs",
        "probe:x?dataSource=RAW(#secretDs)",
        "probe:x?dataSource=RAW{#secretDs}",
        "probe:x?dataSource=#secret%44s",
    })
    void aReferenceCamelDecodesIsRefused(String uri) {
        assertSame(SECRET, bound(uri), "Camel binds the unlisted bean");
        assertThrows(WrittenGuard.Refused.class, () -> check(uri, false));
        assertThrows(WrittenGuard.Refused.class, () -> check(uri, true));
    }

    // Even a listed bean is named as written: WrittenRoutes rewrites a
    // document's own bean names in that form only.
    @Test
    void anEncodedListedBeanIsRefused() {
        assertThrows(WrittenGuard.Refused.class, () -> check("probe:x?dataSource=%23allowedDs", false));
    }

    @Test
    void anEncodedHashInADynamicValueNamesABean() {
        Object body = context.createProducerTemplate()
                .requestBodyAndHeader("direct:dynamic", "", "ds", "%23secretDs");
        assertSame(SECRET, body, "Camel binds the unlisted bean from the header's value");
    }

    @ParameterizedTest
    @ValueSource(strings = {"%23secretDs", "%23bean:secretDs", "a%26dataSource", "a%3Fb", "a%3fb"})
    void theDynamicCheckRefusesAnEncodedSeparator(String value) {
        DynamicUriCheck check = new DynamicUriCheck(context,
                new ToDynamicDefinition("probe:x?dataSource=${header.ds}"), rules);
        Exchange exchange = new DefaultExchange(context);
        exchange.getMessage().setHeader("ds", value);
        assertThrows(IllegalArgumentException.class, () -> check.process(exchange));
    }

    @Test
    void theDynamicCheckLetsAPlainValueThrough() {
        DynamicUriCheck check = new DynamicUriCheck(context,
                new ToDynamicDefinition("probe:x?dataSource=${header.ds}"), rules);
        Exchange exchange = new DefaultExchange(context);
        exchange.getMessage().setHeader("ds", "100%");
        assertDoesNotThrow(() -> check.process(exchange));
    }

    @Test
    void aJdbcPatternsStarStopsAtParameters() throws Exception {
        WrittenGuard.Rules jdbc = WrittenGuard.Rules.parse(
                "{\"jdbc_urls\":[\"jdbc:postgresql://db:5432/*\", \"jdbc:postgresql://db:5432/app?sslmode=*\"]}");
        assertTrue(matches(jdbc, "jdbc:postgresql://db:5432/app"));
        assertTrue(matches(jdbc, "jdbc:postgresql://db:5432/app?sslmode=require"));
        assertFalse(matches(jdbc, "jdbc:postgresql://db:5432/app?socketFactory=x"));
        assertFalse(matches(jdbc, "jdbc:postgresql://db:5432/app?sslmode=require&socketFactory=x"));
        assertFalse(matches(jdbc, "jdbc:postgresql://db:5432/app;serverName=other"));
    }

    private static boolean matches(WrittenGuard.Rules rules, String url) {
        return rules.jdbcUrls().stream().anyMatch(p -> p.matcher(url).matches());
    }

    /** A component with one bean option, bound by Camel's own property binding. */
    static final class ProbeComponent extends DefaultComponent {
        @Override
        protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters)
                throws Exception {
            ProbeEndpoint endpoint = new ProbeEndpoint(uri, this);
            setProperties(endpoint, parameters);
            return endpoint;
        }
    }

    public static final class ProbeEndpoint extends DefaultEndpoint {
        private Object dataSource;

        ProbeEndpoint(String uri, ProbeComponent component) {
            super(uri, component);
        }

        public Object getDataSource() {
            return dataSource;
        }

        public void setDataSource(Object dataSource) {
            this.dataSource = dataSource;
        }

        @Override
        public Producer createProducer() {
            return new DefaultProducer(this) {
                @Override
                public void process(Exchange exchange) {
                    exchange.getMessage().setBody(dataSource);
                }
            };
        }

        @Override
        public Consumer createConsumer(Processor processor) {
            throw new UnsupportedOperationException();
        }
    }
}
