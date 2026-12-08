package alternera.pluginhost;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Sources against a real Camel context: seda routes into {@code
 * alternera:source:<name>}, settled by a {@link GenericSource} whose broker
 * calls the test controls.
 */
class SourcesTest {
    // A requeue of the body "block" waits for this, as a nack on a blocked
    // broker channel would.
    private final CountDownLatch unblock = new CountDownLatch(1);
    // Every delivery's channel closed: the broker took them back.
    private final AtomicBoolean dead = new AtomicBoolean();

    private CamelContext context;
    private Sources sources;
    private ProducerTemplate template;

    @BeforeEach
    void start() throws Exception {
        sources = new Sources(TestKind::new);
        context = new DefaultCamelContext();
        context.addComponent(Sources.SCHEME, new SourceComponent(sources));
        context.getPropertiesComponent().addPropertiesFunction(sources.function());
        context.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from("seda:a?concurrentConsumers=4").routeId("a").autoStartup(false).to("alternera:source:a");
                from("seda:b?concurrentConsumers=4").routeId("b").autoStartup(false).to("alternera:source:b");
                // Starts on its own, and takes the open's prefetch.
                from("seda:c?concurrentConsumers={{alternera:source:prefetch}}").routeId("c")
                        .to("alternera:source:c");
            }
        });
        context.start();
        sources.attach(context);
        template = context.createProducerTemplate();
    }

    @AfterEach
    void stop() {
        unblock.countDown();
        sources.closeAll("test over");
        sources.stop();
        context.getShutdownStrategy().setTimeout(1);
        context.stop();
    }

    /** A {@link GenericSource} whose requeue and channel the test controls. */
    private final class TestKind implements SourceKind {
        private final GenericSource generic;

        TestKind(String scheme) {
            generic = new GenericSource(scheme);
        }

        @Override
        public void requeue(Exchange exchange) {
            if ("block".equals(exchange.getMessage().getBody(String.class))) {
                try {
                    unblock.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            generic.requeue(exchange);
        }

        @Override
        public boolean alive(Exchange exchange) {
            return !dead.get();
        }

        @Override public String scheme() { return generic.scheme(); }
        @Override public String refusal(java.util.function.Function<String, Object> o) { return generic.refusal(o); }
        @Override public int prefetch(java.util.function.Function<String, Object> o) { return generic.prefetch(o); }
        @Override public void ack(Exchange e) { generic.ack(e); }
        @Override public void reject(Exchange e) { generic.reject(e); }
        @Override public boolean rejectWaits() { return generic.rejectWaits(); }
        @Override public void giveBack(Exchange e) { generic.giveBack(e); }
        @Override public boolean closesToGiveBack() { return generic.closesToGiveBack(); }
        @Override public String id(Exchange e) { return generic.id(e); }
        @Override public Integer receiveCount(Exchange e) { return generic.receiveCount(e); }
        @Override public Long sentAt(Exchange e) { return generic.sentAt(e); }
        @Override public Map<String, String> facts(Exchange e) { return generic.facts(e); }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> status(String name) {
        return (Map<String, Object>) sources.status().get(name);
    }

    private String receiveOne(String name, String session) throws Exception {
        List<?> messages = (List<?>) sources.receive(name, session, 1, 5_000, 60_000).get("messages");
        assertEquals(1, messages.size(), "one message from " + name);
        return (String) ((Map<?, ?>) messages.get(0)).get("handle");
    }

    private static boolean within(long ms, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return true;
            Thread.sleep(20);
        }
        return condition.getAsBoolean();
    }

    @Test
    void aBlockingSettleOfOneSourceHoldsUpNoOther() throws Exception {
        String a = (String) sources.open("a", 4, "t1", null).get("session");
        String b = (String) sources.open("b", 4, "t2", null).get("session");
        template.sendBody("seda:a", "block");
        template.sendBody("seda:b", "x");

        sources.settle("a", List.of(new Sources.Verdict(receiveOne("a", a), "retry", 0)));
        Thread.sleep(300); // a's requeue is now waiting on its broker

        sources.settle("b", List.of(new Sources.Verdict(receiveOne("b", b), "retry", 0)));
        assertTrue(within(2_000, () -> status("b").get("retrying").equals(0)),
                "b's retry ran while a's requeue was blocked");
    }

    @Test
    void anOpenParksEveryMessageOfARouteThatStartsOnItsOwn() throws Exception {
        assertEquals(org.apache.camel.ServiceStatus.Stopped,
                context.getRouteController().getRouteStatus("c"), "scan stopped it");
        int count = 50;
        for (int i = 0; i < count; i++) template.sendBody("seda:c", "m" + i);

        String session = (String) sources.open("c", 8, "t", null).get("session");
        int received = 0;
        long deadline = System.currentTimeMillis() + 5_000;
        while (received < count && System.currentTimeMillis() < deadline) {
            received += ((List<?>) sources.receive("c", session, count, 200, 60_000).get("messages")).size();
        }
        assertEquals(count, received, "every message parked under the open's session");
    }

    @Test
    void aDeliveryWhoseChannelClosedLeavesRetrying() throws Exception {
        String a = (String) sources.open("a", 4, "t", null).get("session");
        template.sendBody("seda:a", "x");
        sources.settle("a", List.of(new Sources.Verdict(receiveOne("a", a), "retry", 600_000)));
        assertEquals(1, status("a").get("retrying"));

        dead.set(true);
        assertTrue(within(3_000, () -> status("a").get("retrying").equals(0)),
                "the sweep drops a retrying delivery the broker took back");
    }

    @Test
    void timersRunOffTheCallersThread() throws Exception {
        // Guard for the test's own kind: a blocked requeue must not stall the
        // caller of settle either.
        String a = (String) sources.open("a", 4, "t", null).get("session");
        template.sendBody("seda:a", "block");
        long started = System.nanoTime();
        sources.settle("a", List.of(new Sources.Verdict(receiveOne("a", a), "retry", 0)));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_000);
    }
}
