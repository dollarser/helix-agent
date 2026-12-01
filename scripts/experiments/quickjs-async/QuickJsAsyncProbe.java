import app.cash.zipline.QuickJs;
import app.cash.zipline.internal.bridge.CallChannel;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

/** Desktop JVM probe, JDK 17+. Only the main thread may enter QuickJs. */
final class QuickJsAsyncProbe {
    static Object eval(QuickJs js, String source) {
        return js.evaluate(source, "async-probe.js");
    }

    private static native int executeOneJob(long context);

    // A finite slice lets the owner observe cancellation or deadlines between microtasks.
    static boolean drain(QuickJs js, int limit) {
        for (int i = 0; i < limit; i++) {
            if (executeOneJob(js.getContext$zipline()) == 0) return true;
        }
        return false;
    }

    static void checkpoint(QuickJs js) {
        if (!drain(js, 64)) throw new AssertionError("Expected an idle job queue");
    }

    static void expect(QuickJs js, String expression, String expected) {
        Object actual = eval(js, expression);
        if (!expected.equals(actual)) throw new AssertionError(expression + ": " + actual);
    }

    public static void main(String[] args) throws Exception {
        boolean pump = List.of(args).contains("pump");
        var workers = Executors.newFixedThreadPool(2);
        var started = new CountDownLatch(2);
        var gates = Map.of("A", new CountDownLatch(1), "B", new CountDownLatch(1));
        var completed = new LinkedBlockingQueue<String>();
        try (QuickJs js = QuickJs.create()) {
            js.initOutboundChannel$zipline(new CallChannel() {
                public String call(String id) {
                    var gate = gates.get(id);
                    if (gate == null) throw new AssertionError(id);
                    workers.execute(() -> {
                        started.countDown();
                        try {
                            if (gate.await(10, TimeUnit.SECONDS)) completed.add(id);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
                    return id;
                }
                public boolean disconnect(String name) { return false; }
            });
            eval(js, """
                globalThis.trace = [];
                globalThis.resolveCall = new Map();
                function request(id) {
                    return new Promise(resolve => {
                        resolveCall.set(id, resolve);
                        app_cash_zipline_outboundChannel.call(id);
                    });
                }
                Promise.resolve(1).then(() => trace.push('microtask'));
                globalThis.rootState = 'pending';
                (async () => {
                    const values = await Promise.all([request('A'), request('B')]);
                    trace.push('await:' + values.join(''));
                    return {values};
                })().then(result => rootState = JSON.stringify(result), () => rootState = 'rejected');
                'submitted';
                """);
            if (!started.await(5, TimeUnit.SECONDS) || !completed.isEmpty()) {
                throw new AssertionError("Both workers must be live before either completes");
            }
            System.out.println("owner returned with A and B in flight");
            if (pump) {
                checkpoint(js);
                expect(js, "trace.join(',')", "microtask");
            }
            for (String id : List.of("B", "A")) {
                gates.get(id).countDown();
                if (!id.equals(completed.poll(5, TimeUnit.SECONDS))) throw new AssertionError(id);
                eval(js, "trace.push('delivery:" + id + "'); resolveCall.get('" + id + "')('" + id + "');");
                if (pump) {
                    checkpoint(js);
                    if (id.equals("B")) {
                        expect(js, "trace.join(',')", "microtask,delivery:B");
                        expect(js, "rootState", "pending");
                    }
                }
            }
            if (!pump) {
                for (int i = 0; i < 32; i++) eval(js, "0");
                expect(js, "trace.join(',')", "delivery:B,delivery:A");
                System.out.println("Stock Zipline: deliveries occurred; queued continuations did not run");
                return;
            }
            expect(js, "trace.join(',')", "microtask,delivery:B,delivery:A,await:AB");
            expect(js, "rootState", "{\"values\":[\"A\",\"B\"]}");
            System.out.println(eval(js, "trace.join(',') + ' root=' + rootState"));
            eval(js, """
                globalThis.outcome = 'pending';
                globalThis.failCall = null;
                (async () => {
                    try { await new Promise((_, reject) => { failCall = reject; }); }
                    catch (error) { outcome = error.message; }
                })();
                failCall(new Error('child refused'));
                'delivered';
                """);
            expect(js, "outcome", "pending");
            checkpoint(js);
            expect(js, "outcome", "child refused");
            eval(js, "Promise.resolve().then(() => { for (;;) {} }).catch(() => { outcome = 'interrupted'; }); 0;");
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50);
            js.setInterruptHandler(() -> System.nanoTime() >= deadline);
            try {
                if (executeOneJob(js.getContext$zipline()) != 1) throw new AssertionError("Expected spinning job");
            } finally {
                js.setInterruptHandler(null);
            }
            checkpoint(js);
            expect(js, "outcome", "interrupted");
            System.out.println("Engine interrupt stopped a non-yielding continuation; rejection observed");
            eval(js, "globalThis.count = 0; function again() { count++; Promise.resolve().then(again); } again(); 0;");
            if (drain(js, 32)) throw new AssertionError("Runaway queue unexpectedly idle");
            expect(js, "String(count)", "33");
            System.out.println("Rejection resumed catch; owner regained control after exactly 32 runaway jobs");
        } finally {
            workers.shutdownNow();
            if (!workers.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Workers still active");
        }
    }
}
