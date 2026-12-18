package app.beam.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Server-sent events fan-out. Each subscriber blocks its own HTTP thread while connected. */
public final class EventHub {

    private static final class Client {
        final boolean owner;
        final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(512);
        Client(boolean owner) { this.owner = owner; }
    }

    private final Set<Client> clients = ConcurrentHashMap.newKeySet();

    public int count() { return clients.size(); }

    /** ownerOnly events (PINs, device lists) never reach paired guests. */
    public void broadcast(String event, Object data, boolean ownerOnly) {
        String frame = "event: " + event + "\ndata: " + Json.write(data) + "\n\n";
        for (Client c : clients) {
            if (ownerOnly && !c.owner) continue;
            if (!c.queue.offer(frame)) {
                // slow consumer: drop oldest progress frames rather than blocking transfers
                c.queue.poll();
                c.queue.offer(frame);
            }
        }
    }

    /** Runs on the request thread until the client disconnects. */
    public void serve(HttpServer.Response res, boolean owner, String helloJson) throws IOException {
        res.beginEventStream();
        Client c = new Client(owner);
        clients.add(c);
        try {
            res.write(ByteBuffer.wrap(("retry: 1500\nevent: hello\ndata: " + helloJson + "\n\n").getBytes(StandardCharsets.UTF_8)));
            while (true) {
                String frame = c.queue.poll(15, TimeUnit.SECONDS);
                if (frame == null) frame = ": ping\n\n";
                res.write(ByteBuffer.wrap(frame.getBytes(StandardCharsets.UTF_8)));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            clients.remove(c);
        }
    }
}
