package lwspe.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

class PipelineTest {

    private static Event<Integer> ev(int v) {
        return Event.of(v, "k", v, EventPriority.NORMAL, v);
    }

    @Test
    void chainsFilterMapAndSink() {
        List<String> out = Collections.synchronizedList(new ArrayList<>());
        Pipeline<Integer> p = Pipeline.<Integer>builder("t")
                .filter("even", x -> x % 2 == 0)
                .map("square", x -> x * x)
                .map("str", x -> "v" + x)
                .sink("collect", e -> out.add(e.payload()));
        for (int i = 0; i < 6; i++) {
            p.process(ev(i));
        }
        assertEquals(List.of("v0", "v4", "v16"), out);
        List<Pipeline.OperatorStats> stats = p.operatorStats();
        assertEquals(4, stats.size());
        assertEquals(6, stats.get(0).in());
        assertEquals(3, stats.get(0).out(), "filter selectivity");
        assertEquals(3, stats.get(3).in());
    }

    @Test
    void mapReturningNullDropsEvent() {
        List<Integer> out = new ArrayList<>();
        Pipeline<Integer> p = Pipeline.<Integer>builder("t")
                .<Integer>map("maybe", x -> x > 2 ? x : null)
                .sink("s", e -> out.add(e.payload()));
        for (int i = 0; i < 5; i++) {
            p.process(ev(i));
        }
        assertEquals(List.of(3, 4), out);
    }

    @Test
    void operatorFailureIsAttributedToFailingOperator() {
        Pipeline<Integer> p = Pipeline.<Integer>builder("t")
                .map("ok", x -> x + 1)
                .map("boom", x -> {
                    if (x == 3) {
                        throw new IllegalStateException("bad value");
                    }
                    return x;
                })
                .sink("s", e -> { });
        p.process(ev(1));
        OperatorException ex = assertThrows(OperatorException.class, () -> p.process(ev(2)));
        assertEquals("boom", ex.operatorName());
        assertTrue(ex.getCause() instanceof IllegalStateException);
    }

    @Test
    void sinkFailureIsWrapped() {
        Pipeline<Integer> p = Pipeline.<Integer>builder("t")
                .sink("sink", e -> {
                    throw new java.io.IOException("disk full");
                });
        OperatorException ex = assertThrows(OperatorException.class, () -> p.process(ev(1)));
        assertEquals("sink", ex.operatorName());
    }

    @Test
    void flushTraversesDownstreamOperators() {
        List<String> out = new ArrayList<>();
        Operator<Integer, Integer> buffering = new Operator<>() {
            private final List<Integer> buf = new ArrayList<>();

            @Override
            public String name() {
                return "buffer";
            }

            @Override
            public void process(Event<Integer> event, Collector<Integer> o) {
                buf.add(event.payload());
            }

            @Override
            public void flush(Collector<Integer> o) {
                for (Integer i : buf) {
                    o.emit(Event.of(i, "k", i, EventPriority.NORMAL, i));
                }
            }
        };
        Pipeline<Integer> p = Pipeline.<Integer>builder("t")
                .then(buffering)
                .map("str", x -> "x" + x)
                .sink("s", e -> out.add(e.payload()));
        p.process(ev(1));
        p.process(ev(2));
        assertTrue(out.isEmpty());
        p.flush();
        assertEquals(List.of("x1", "x2"), out);
    }
}
