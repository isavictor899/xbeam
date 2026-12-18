package app.beam.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Live speed/progress for everything moving, plus lifetime stats and history. */
public final class TransferTracker {

    public static final String IN = "in";   // laptop -> phone
    public static final String OUT = "out"; // phone -> laptop

    public final class Transfer {
        public final String id, name, dir, kind;
        public final long size;
        final AtomicLong done = new AtomicLong();
        final long startedAt = System.currentTimeMillis();
        volatile long lastBytesAt = System.currentTimeMillis();
        long lastSampleBytes;
        double bps;

        Transfer(String id, String name, String dir, String kind, long size, long already) {
            this.id = id; this.name = name; this.dir = dir; this.kind = kind; this.size = size;
            done.set(already);
            lastSampleBytes = already;
        }

        public void add(long n) {
            done.addAndGet(n);
            lastBytesAt = System.currentTimeMillis();
            AtomicLong total = OUT.equals(dir) ? totalOut : totalIn;
            total.addAndGet(n);
        }

        public long done() { return done.get(); }

        Map<String, Object> toMap() {
            return Json.obj("id", id, "name", name, "dir", dir, "kind", kind, "size", size,
                    "done", Math.min(done.get(), size), "bps", Math.round(bps), "startedAt", startedAt);
        }
    }

    private final Platform platform;
    private final EventHub events;
    private final Map<String, Transfer> active = new ConcurrentHashMap<>();
    private final AtomicLong totalIn = new AtomicLong(), totalOut = new AtomicLong();
    private volatile long fastestBps, transferCount;
    private final List<Map<String, Object>> history = new ArrayList<>();
    private ScheduledExecutorService sampler;
    private boolean wasActive;
    private long lastPersist;
    private final double[] graph = new double[120]; // last 30s at 4 Hz, shared with new clients
    private int graphPos;

    public TransferTracker(Platform platform, EventHub events) {
        this.platform = platform;
        this.events = events;
        load();
    }

    public void start() {
        sampler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "beam-sampler");
            t.setDaemon(true);
            return t;
        });
        sampler.scheduleWithFixedDelay(this::sample, 250, 250, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        if (sampler != null) sampler.shutdownNow();
        persist();
    }

    public Transfer begin(String id, String name, String dir, String kind, long size, long already) {
        Transfer t = active.get(id);
        if (t != null) return t;
        t = new Transfer(id, name, dir, kind, size, already);
        active.put(id, t);
        return t;
    }

    public Transfer get(String id) { return active.get(id); }

    /** Marks a transfer finished and records it. */
    public void finish(String id, boolean ok) {
        Transfer t = active.remove(id);
        if (t == null || !ok) return;
        long ms = Math.max(1, System.currentTimeMillis() - t.startedAt);
        long avg = (long) (t.size * 1000.0 / ms);
        synchronized (history) {
            history.add(0, Json.obj("name", t.name, "dir", t.dir, "kind", t.kind, "size", t.size,
                    "ms", ms, "bps", avg, "at", System.currentTimeMillis()));
            while (history.size() > 100) history.remove(history.size() - 1);
            transferCount++;
            // only trust averages from transfers big enough to be meaningful
            if (t.size >= 8L * 1024 * 1024 && avg > fastestBps) fastestBps = avg;
        }
        events.broadcast("finished", t.toMap(), false);
        persist();
    }

    public void forget(String id) { active.remove(id); }

    private void sample() {
        try {
            long now = System.currentTimeMillis();
            double sum = 0;
            long done = 0, total = 0;
            List<Map<String, Object>> list = new ArrayList<>();
            for (Transfer t : active.values()) {
                long d = t.done.get();
                double inst = (d - t.lastSampleBytes) * 4.0; // per second at 4 Hz
                t.lastSampleBytes = d;
                t.bps = t.bps == 0 ? inst : t.bps * 0.6 + inst * 0.4;
                if (now - t.lastBytesAt > 20_000) { // stalled: paused by the client or the link dropped
                    active.remove(t.id);
                    continue;
                }
                sum += t.bps;
                done += Math.min(d, t.size);
                total += t.size;
                list.add(t.toMap());
            }
            graph[graphPos] = sum;
            graphPos = (graphPos + 1) % graph.length;
            boolean isActive = !list.isEmpty();
            if (isActive || wasActive) {
                events.broadcast("transfers", Json.obj("items", list, "bps", Math.round(sum),
                        "totalIn", totalIn.get(), "totalOut", totalOut.get()), false);
                String label = list.size() == 1 ? String.valueOf(list.get(0).get("name")) : list.size() + " files";
                platform.onActivity(isActive, list.size(), sum, done, total, label);
            }
            wasActive = isActive;
            if (isActive && now - lastPersist > 10_000) persist();
        } catch (Exception e) {
            platform.log("sampler", e);
        }
    }

    public List<Double> graph() {
        List<Double> out = new ArrayList<>(graph.length);
        for (int i = 0; i < graph.length; i++) out.add(graph[(graphPos + i) % graph.length]);
        return out;
    }

    public List<Map<String, Object>> activeList() {
        List<Map<String, Object>> l = new ArrayList<>();
        for (Transfer t : active.values()) l.add(t.toMap());
        return l;
    }

    public Map<String, Object> stats() {
        synchronized (history) {
            return Json.obj("totalIn", totalIn.get(), "totalOut", totalOut.get(), "fastestBps", fastestBps,
                    "transfers", transferCount, "history", new ArrayList<>(history),
                    "active", activeList(), "graph", graph());
        }
    }

    @SuppressWarnings("unchecked")
    private void load() {
        try {
            Map<String, Object> s = Json.parseObject(platform.store().get("stats"));
            totalIn.set(Json.num(s, "totalIn", 0));
            totalOut.set(Json.num(s, "totalOut", 0));
            fastestBps = Json.num(s, "fastestBps", 0);
            transferCount = Json.num(s, "transfers", 0);
            Object h = Json.parse(platform.store().get("history"));
            if (h instanceof List) for (Object o : (List<Object>) h) if (o instanceof Map) history.add((Map<String, Object>) o);
        } catch (Exception e) {
            platform.log("stats load", e);
        }
    }

    private void persist() {
        lastPersist = System.currentTimeMillis();
        synchronized (history) {
            platform.store().put("stats", Json.write(Json.obj("totalIn", totalIn.get(), "totalOut", totalOut.get(),
                    "fastestBps", fastestBps, "transfers", transferCount)));
            platform.store().put("history", Json.write(history));
        }
    }
}
