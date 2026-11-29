package lwspe.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class EventTest {

    @Test
    void latencyComponentsAreDerivedFromTimestamps() {
        Event<String> e = Event.of(7, "k", "p", EventPriority.HIGH, 1000L, 100L);
        e.markIngested(150L);
        e.markDequeued(400L);
        e.markCompleted(1000L);
        assertEquals(50L, e.ingestionLatencyNanos());
        assertEquals(250L, e.queueingLatencyNanos());
        assertEquals(600L, e.processingLatencyNanos());
        assertEquals(900L, e.endToEndLatencyNanos());
        assertEquals(850L, e.inEngineLatencyNanos());
        assertEquals(e.endToEndLatencyNanos(),
                e.ingestionLatencyNanos() + e.queueingLatencyNanos() + e.processingLatencyNanos());
    }

    @Test
    void withPayloadKeepsMetadataAndTimestamps() {
        Event<String> e = Event.of(3, "key", "a", EventPriority.CRITICAL, 42L, 10L);
        e.markIngested(20L);
        e.markDequeued(30L);
        Event<Integer> d = e.withPayload(5);
        assertEquals(5, d.payload());
        assertEquals(3, d.sequence());
        assertEquals("key", d.key());
        assertEquals(EventPriority.CRITICAL, d.priority());
        assertEquals(42L, d.eventTimeMillis());
        assertEquals(10L, d.createdNanos());
        assertEquals(20L, d.ingestNanos());
        assertEquals(30L, d.dequeueNanos());
        assertEquals("a", e.payload(), "original must be unchanged");
    }

    @Test
    void withPriorityReturnsSameInstanceWhenUnchanged() {
        Event<String> e = Event.of(1, null, "x", EventPriority.LOW, 0L);
        assertSame(e, e.withPriority(EventPriority.LOW));
        assertEquals(EventPriority.HIGH, e.withPriority(EventPriority.HIGH).priority());
    }

    @Test
    void priorityIsMandatory() {
        assertThrows(NullPointerException.class, () -> Event.of(1, "k", "x", null, 0L));
    }

    @Test
    void priorityParsingAndOrder() {
        assertEquals(EventPriority.CRITICAL, EventPriority.parse(" critical "));
        assertEquals(EventPriority.LOW, EventPriority.ofLevel(3));
        assertEquals(4, EventPriority.COUNT);
    }
}
