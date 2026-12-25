package alternera.pluginhost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.camel.CamelContext;
import org.apache.camel.Consumer;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.Producer;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultComponent;
import org.apache.camel.support.DefaultEndpoint;
import org.apache.camel.support.DefaultProducer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Written definitions against a real Camel context. */
class WrittenRoutesTest {
    private static final String FAST = "0".repeat(32);
    private static final String SLOW = "1".repeat(32);
    private static final String STUCK = "2".repeat(32);

    // An endpoint of the slow component is created once this opens: a
    // route that takes it starts slowly, as one whose connection is slow.
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch creating = new CountDownLatch(1);
    // A producer of the stopping component stops once this opens: a route
    // that takes it is removed slowly.
    private final CountDownLatch stopped = new CountDownLatch(1);
    private final CountDownLatch stopping = new CountDownLatch(1);

    private CamelContext context;
    private WrittenRoutes written;

    @BeforeEach
    void start() throws Exception {
        context = new DefaultCamelContext();
        context.addComponent("slow", new SlowComponent());
        context.addComponent("stopping", new StoppingComponent());
        context.start();
        written = written(200);
    }

    private WrittenRoutes written(int maxDefinitions) throws Exception {
        return new WrittenRoutes(context, WrittenGuard.Rules.parse(
                "{\"components\":[\"slow\",\"stopping\"],\"max_definitions\":" + maxDefinitions + "}"));
    }

    @AfterEach
    void stop() {
        release.countDown();
        stopped.countDown();
        context.stop();
    }

    private CompletableFuture<Map<String, Object>> defineAsync(String hash, String text) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return written.define(hash, "t", text, Map.of());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static String document(String name, String step) {
        return """
                - route:
                    id: %s
                    description: A test route.
                    from:
                      uri: direct:%s
                      steps:
                        - %s
                """.formatted(name, name, step);
    }

    @Test
    void aCallIsNotHeldUpByAnotherDocumentsDefine() throws Exception {
        written.define(FAST, "t", document("fast", "setBody: {constant: hi}"), Map.of());

        CompletableFuture<Map<String, Object>> slow = CompletableFuture.supplyAsync(() -> {
            try {
                return written.define(SLOW, "t", document("slow", "to: slow:x"), Map.of());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        assertTrue(creating.await(10, TimeUnit.SECONDS), "the slow route is starting");

        CompletableFuture<WrittenRoutes.Acquired> call = CompletableFuture.supplyAsync(() -> {
            try {
                return written.acquire(FAST, "fast");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        WrittenRoutes.Acquired acquired = call.get(2, TimeUnit.SECONDS);
        assertEquals("direct:" + FAST + ".fast", acquired.endpoint());
        written.release(FAST);

        release.countDown();
        assertEquals(java.util.List.of("slow"), slow.get(10, TimeUnit.SECONDS).get("routes"));
    }

    @Test
    void twoDefinesOfOneDocumentDefineItOnce() throws Exception {
        Runnable define = () -> {
            try {
                written.define(SLOW, "t", document("slow", "to: slow:x"), Map.of());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        CompletableFuture<Void> first = CompletableFuture.runAsync(define);
        assertTrue(creating.await(10, TimeUnit.SECONDS));
        CompletableFuture<Void> second = CompletableFuture.runAsync(define);
        Thread.sleep(200);
        release.countDown();
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);
        assertEquals(1, written.size());
    }

    @Test
    void theLimitHoldsWhileADefineStarts() throws Exception {
        written = written(1);
        written.define(FAST, "t", document("fast", "setBody: {constant: hi}"), Map.of());

        CompletableFuture<Map<String, Object>> slow = defineAsync(SLOW, document("slow", "to: slow:x"));
        assertTrue(creating.await(10, TimeUnit.SECONDS), "the slow route is starting");
        // The one the limit leaves room for is the define under way.
        assertNull(context.getRoute(FAST + ".fast"), "the idle definition is evicted before the start");
        assertEquals(0, written.size());

        release.countDown();
        slow.get(10, TimeUnit.SECONDS);
        assertEquals(1, written.size());
    }

    @Test
    void aDocumentDefinedAgainWhileItsEvictionRemovesItKeepsWhatItHolds() throws Exception {
        written = written(1);
        String stuck = document("stuck", "to: \"stopping:x?key=RAW({{secret.PW}})\"");
        Map<String, String> values = Map.of("secret.PW", "hunter2-in-the-log");
        written.define(STUCK, "t", stuck, values);

        // Evicts STUCK, whose removal waits on its producer's stop.
        CompletableFuture<Map<String, Object>> fast = defineAsync(FAST, document("fast", "setBody: {constant: hi}"));
        assertTrue(stopping.await(10, TimeUnit.SECONDS), "the eviction is removing the routes");
        CompletableFuture<Map<String, Object>> again = CompletableFuture.supplyAsync(() -> {
            try {
                return written.define(STUCK, "t", stuck, values);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        Thread.sleep(200);
        stopped.countDown();

        fast.get(10, TimeUnit.SECONDS);
        again.get(10, TimeUnit.SECONDS);
        assertNotNull(context.getRoute(STUCK + ".stuck"), "the define of it again kept its routes");
        assertFalse(LogScrub.scrub("pw hunter2-in-the-log").contains("hunter2"),
                "the define of it again keeps its values out of the log");
        WrittenRoutes.Acquired acquired = written.acquire(STUCK, "stuck");
        assertEquals("direct:" + STUCK + ".stuck", acquired.endpoint());
        written.release(STUCK);
    }

    private final class StoppingComponent extends DefaultComponent {
        @Override
        protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters) {
            // Its options are a test's own (a key to connect with).
            parameters.clear();
            return new DefaultEndpoint(uri, this) {
                @Override
                public Producer createProducer() {
                    return new DefaultProducer(this) {
                        @Override
                        public void process(Exchange exchange) {}

                        @Override
                        protected void doStop() throws Exception {
                            stopping.countDown();
                            stopped.await();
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

    private final class SlowComponent extends DefaultComponent {
        @Override
        protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters)
                throws Exception {
            creating.countDown();
            release.await();
            return new DefaultEndpoint(uri, this) {
                @Override
                public Producer createProducer() {
                    return new DefaultProducer(this) {
                        @Override
                        public void process(Exchange exchange) {}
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
