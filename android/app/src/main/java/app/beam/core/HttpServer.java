package app.beam.core;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Small HTTP/1.1 server built on blocking NIO channels so file bodies can go out with
 * FileChannel.transferTo (sendfile on Linux/Android) and uploads land with positional writes.
 */
public final class HttpServer {

    public interface Handler {
        void handle(Request req, Response res) throws IOException;
    }

    private static final int HEADER_LIMIT = 32 * 1024;
    private static final long IDLE_MS = 75_000;

    private final Handler handler;
    private final Platform platform;
    private ServerSocketChannel server;
    private ExecutorService pool;
    private ScheduledExecutorService watchdog;
    private final Set<Conn> conns = ConcurrentHashMap.newKeySet();
    private volatile boolean running;
    private int port;

    public HttpServer(Handler handler, Platform platform) {
        this.handler = handler;
        this.platform = platform;
    }

    /** Binds to the first free port from the list. Returns the port in use. */
    public synchronized int start(int... ports) throws IOException {
        IOException last = null;
        for (int p : ports) {
            try {
                server = ServerSocketChannel.open();
                server.setOption(StandardSocketOptions.SO_REUSEADDR, true);
                server.bind(new InetSocketAddress(p), 64);
                port = server.socket().getLocalPort();
                last = null;
                break;
            } catch (IOException e) {
                last = e;
                try { server.close(); } catch (IOException ignored) {}
            }
        }
        if (last != null) throw last;
        running = true;
        pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "beam-http");
            t.setDaemon(true);
            return t;
        });
        watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "beam-idle");
            t.setDaemon(true);
            return t;
        });
        watchdog.scheduleWithFixedDelay(this::reapIdle, 10, 10, TimeUnit.SECONDS);
        Thread acceptor = new Thread(this::acceptLoop, "beam-accept");
        acceptor.setDaemon(true);
        acceptor.start();
        return port;
    }

    public int port() { return port; }

    public boolean isRunning() { return running; }

    public synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        for (Conn c : conns) c.close();
        conns.clear();
        if (pool != null) pool.shutdownNow();
        if (watchdog != null) watchdog.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                SocketChannel ch = server.accept();
                ch.setOption(StandardSocketOptions.TCP_NODELAY, true);
                // Big socket buffers keep Wi-Fi saturated on large transfers.
                try { ch.setOption(StandardSocketOptions.SO_SNDBUF, 4 * 1024 * 1024); } catch (Exception ignored) {}
                try { ch.setOption(StandardSocketOptions.SO_RCVBUF, 4 * 1024 * 1024); } catch (Exception ignored) {}
                Conn c = new Conn(ch);
                conns.add(c);
                pool.execute(() -> serve(c));
            } catch (IOException e) {
                if (running) platform.log("accept failed", e);
            } catch (Exception e) {
                if (running) platform.log("accept error", e);
            }
        }
    }

    private void reapIdle() {
        long now = System.currentTimeMillis();
        for (Conn c : conns) {
            if (!c.streaming && now - c.lastActive > IDLE_MS) c.close();
        }
    }

    private void serve(Conn c) {
        ByteBuffer head = ByteBuffer.allocate(HEADER_LIMIT);
        try {
            while (running && c.ch.isOpen()) {
                int end = readHeaders(c, head);
                if (end < 0) break;
                Request req = parse(c, head, end);
                if (req == null) {
                    Response bad = new Response(c, false);
                    bad.text(400, "Bad request");
                    break;
                }
                // bytes already read beyond the header belong to the body (or the next request)
                head.flip();
                head.position(end);
                req.pending = ByteBuffer.allocate(head.remaining());
                req.pending.put(head);
                req.pending.flip();
                head.clear();

                Response res = new Response(c, req.keepAlive);
                try {
                    handler.handle(req, res);
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    platform.log("handler error " + req.path, e);
                    if (!res.committed) res.json(500, Json.obj("error", "Internal error"));
                    else break;
                }
                if (!res.committed) res.status(204).sendEmpty();
                if (c.streaming || !req.keepAlive || !res.keepAlive) break;
                if (!req.drainBody(16L * 1024 * 1024)) break;
                // keep anything pipelined after the body
                if (req.pending.hasRemaining()) head.put(req.pending);
            }
        } catch (IOException ignored) {
            // client went away
        } catch (Exception e) {
            platform.log("connection error", e);
        } finally {
            c.close();
            conns.remove(c);
        }
    }

    /** Reads until CRLFCRLF. Returns index just after the header block, or -1 on EOF. */
    private static int readHeaders(Conn c, ByteBuffer head) throws IOException {
        int scanFrom = 0;
        while (true) {
            int pos = head.position();
            byte[] a = head.array();
            for (int i = Math.max(3, scanFrom); i < pos; i++) {
                if (a[i] == '\n' && a[i - 1] == '\r' && a[i - 2] == '\n' && a[i - 3] == '\r') return i + 1;
            }
            scanFrom = pos;
            if (!head.hasRemaining()) throw new IOException("header too large");
            int n = c.ch.read(head);
            if (n < 0) return -1;
            c.touch();
        }
    }

    private static Request parse(Conn c, ByteBuffer head, int end) {
        String block = new String(head.array(), 0, end, StandardCharsets.ISO_8859_1);
        String[] lines = block.split("\r\n");
        if (lines.length == 0) return null;
        String[] first = lines[0].split(" ");
        if (first.length < 3) return null;
        Request r = new Request(c);
        r.method = first[0].toUpperCase(Locale.ROOT);
        String target = first[1];
        int q = target.indexOf('?');
        String rawPath = q >= 0 ? target.substring(0, q) : target;
        r.rawQuery = q >= 0 ? target.substring(q + 1) : "";
        try {
            r.path = URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return null;
        }
        for (String kv : r.rawQuery.split("&")) {
            if (kv.isEmpty()) continue;
            int eq = kv.indexOf('=');
            try {
                String k = URLDecoder.decode(eq >= 0 ? kv.substring(0, eq) : kv, "UTF-8");
                String v = eq >= 0 ? URLDecoder.decode(kv.substring(eq + 1), "UTF-8") : "";
                r.query.put(k, v);
            } catch (Exception ignored) {}
        }
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            r.headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
        }
        String cookie = r.headers.get("cookie");
        if (cookie != null) {
            for (String part : cookie.split(";")) {
                int eq = part.indexOf('=');
                if (eq > 0) r.cookies.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
            }
        }
        String cl = r.headers.get("content-length");
        try { r.contentLength = cl == null ? 0 : Long.parseLong(cl); } catch (NumberFormatException e) { return null; }
        if (r.contentLength < 0) return null;
        if ("chunked".equalsIgnoreCase(r.headers.get("transfer-encoding"))) return null; // browsers never send this to us
        r.bodyLeft = r.contentLength;
        String conn = r.headers.getOrDefault("connection", "");
        r.keepAlive = !"close".equalsIgnoreCase(conn) && first[2].endsWith("1.1");
        return r;
    }

    // -------------------------------------------------------------------------------------

    static final class Conn {
        final SocketChannel ch;
        volatile long lastActive = System.currentTimeMillis();
        volatile boolean streaming;
        final String remote;

        Conn(SocketChannel ch) {
            this.ch = ch;
            String r;
            try { r = ((InetSocketAddress) ch.getRemoteAddress()).getAddress().getHostAddress(); } catch (Exception e) { r = "?"; }
            this.remote = r;
        }

        void touch() { lastActive = System.currentTimeMillis(); }

        void close() { try { ch.close(); } catch (IOException ignored) {} }
    }

    public static final class Request {
        final Conn conn;
        public String method, path, rawQuery;
        public final Map<String, String> query = new LinkedHashMap<>();
        public final Map<String, String> headers = new LinkedHashMap<>();
        public final Map<String, String> cookies = new LinkedHashMap<>();
        public long contentLength;
        long bodyLeft;
        boolean keepAlive;
        ByteBuffer pending;

        Request(Conn c) { this.conn = c; }

        public String header(String name) { return headers.get(name.toLowerCase(Locale.ROOT)); }

        public String remoteAddress() { return conn.remote; }

        public boolean isLoopback() {
            return conn.remote.equals("127.0.0.1") || conn.remote.equals("::1") || conn.remote.equals("0:0:0:0:0:0:0:1");
        }

        /** Reads body bytes into dst. Returns bytes read, or -1 when the body is finished. */
        public int read(ByteBuffer dst) throws IOException {
            if (bodyLeft <= 0) return -1;
            int limit = (int) Math.min(dst.remaining(), bodyLeft);
            if (limit == 0) return 0;
            int n;
            if (pending.hasRemaining()) {
                n = Math.min(limit, pending.remaining());
                ByteBuffer slice = pending.duplicate();
                slice.limit(slice.position() + n);
                dst.put(slice);
                pending.position(pending.position() + n);
            } else {
                int oldLimit = dst.limit();
                dst.limit(dst.position() + limit);
                n = conn.ch.read(dst);
                dst.limit(oldLimit);
                if (n < 0) throw new IOException("client closed during body");
                conn.touch();
            }
            bodyLeft -= n;
            return n;
        }

        public String bodyString(int max) throws IOException {
            if (contentLength > max) throw new IOException("body too large");
            ByteBuffer b = ByteBuffer.allocate((int) contentLength);
            while (b.hasRemaining() && read(b) >= 0) { /* fill */ }
            return new String(b.array(), 0, b.position(), StandardCharsets.UTF_8);
        }

        public Map<String, Object> json() throws IOException {
            return Json.parseObject(bodyString(1024 * 1024));
        }

        boolean drainBody(long max) throws IOException {
            if (bodyLeft <= 0) return true;
            if (bodyLeft > max) return false;
            ByteBuffer sink = ByteBuffer.allocate(64 * 1024);
            while (bodyLeft > 0) {
                sink.clear();
                if (read(sink) < 0) break;
            }
            return true;
        }
    }

    public static final class Response {
        private final Conn conn;
        private int status = 200;
        private final Map<String, String> headers = new LinkedHashMap<>();
        boolean committed;
        boolean keepAlive;

        Response(Conn c, boolean keepAlive) {
            this.conn = c;
            this.keepAlive = keepAlive;
        }

        public Response status(int s) { status = s; return this; }

        public Response header(String k, String v) { headers.put(k, v); return this; }

        public boolean isCommitted() { return committed; }

        private void writeHead(long length) throws IOException {
            if (committed) throw new IllegalStateException("already committed");
            committed = true;
            StringBuilder sb = new StringBuilder(256);
            sb.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
            for (Map.Entry<String, String> e : headers.entrySet()) sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            if (length >= 0) sb.append("Content-Length: ").append(length).append("\r\n");
            sb.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n\r\n");
            writeFully(ByteBuffer.wrap(sb.toString().getBytes(StandardCharsets.UTF_8)));
        }

        void writeFully(ByteBuffer b) throws IOException {
            while (b.hasRemaining()) {
                conn.ch.write(b);
                conn.touch();
            }
        }

        public void send(int code, String contentType, byte[] body) throws IOException {
            status = code;
            if (contentType != null) headers.put("Content-Type", contentType);
            writeHead(body.length);
            writeFully(ByteBuffer.wrap(body));
        }

        public void sendEmpty() throws IOException { writeHead(0); }

        public void text(int code, String s) throws IOException {
            send(code, "text/plain; charset=utf-8", s.getBytes(StandardCharsets.UTF_8));
        }

        public void json(int code, Object o) throws IOException {
            headers.put("Cache-Control", "no-store");
            send(code, "application/json; charset=utf-8", Json.write(o).getBytes(StandardCharsets.UTF_8));
        }

        /** Starts a body of known length that the caller writes with write(). */
        public void begin(long length) throws IOException { writeHead(length); }

        public void write(ByteBuffer b) throws IOException { writeFully(b); }

        /**
         * Streams [from, from+count) of a file using transferTo, reporting progress after each slice.
         * Returns bytes sent.
         */
        public long sendFileRange(FileChannel fc, long from, long count, Progress progress) throws IOException {
            writeHead(count);
            long sent = 0;
            final long slice = 4L * 1024 * 1024;
            while (sent < count) {
                long n = fc.transferTo(from + sent, Math.min(slice, count - sent), conn.ch);
                if (n <= 0) {
                    // Some providers (pipes, odd FDs) refuse transferTo: fall back to a copy loop.
                    if (n == 0 && fc.size() <= from + sent) throw new IOException("file shrank");
                    sent += copyLoop(fc, from + sent, count - sent, progress);
                    break;
                }
                sent += n;
                conn.touch();
                if (progress != null) progress.add(n);
            }
            return sent;
        }

        private long copyLoop(FileChannel fc, long from, long count, Progress progress) throws IOException {
            ByteBuffer buf = ByteBuffer.allocateDirect(1024 * 1024);
            long done = 0;
            while (done < count) {
                buf.clear();
                buf.limit((int) Math.min(buf.capacity(), count - done));
                int n = fc.read(buf, from + done);
                if (n < 0) throw new IOException("unexpected EOF");
                buf.flip();
                writeFully(buf);
                done += n;
                if (progress != null) progress.add(n);
            }
            return done;
        }

        /** Body of unknown length (e.g. a ZIP built on the fly): no Content-Length, the connection closes at the end. */
        public java.io.OutputStream beginStream() throws IOException {
            keepAlive = false;
            conn.streaming = true; // long-running: don't let the idle reaper cut it
            writeHead(-1);
            return new java.io.OutputStream() {
                @Override public void write(int b) throws IOException { writeFully(ByteBuffer.wrap(new byte[]{(byte) b})); }
                @Override public void write(byte[] b, int off, int len) throws IOException { writeFully(ByteBuffer.wrap(b, off, len)); }
            };
        }

        /** Server-sent events: headers only, connection stays open and is owned by the caller. */
        public void beginEventStream() throws IOException {
            headers.put("Content-Type", "text/event-stream");
            headers.put("Cache-Control", "no-store");
            headers.put("X-Accel-Buffering", "no");
            keepAlive = false;
            conn.streaming = true;
            writeHead(-1);
        }

        private static String reason(int s) {
            switch (s) {
                case 200: return "OK";
                case 201: return "Created";
                case 204: return "No Content";
                case 206: return "Partial Content";
                case 304: return "Not Modified";
                case 400: return "Bad Request";
                case 401: return "Unauthorized";
                case 403: return "Forbidden";
                case 404: return "Not Found";
                case 409: return "Conflict";
                case 413: return "Payload Too Large";
                case 416: return "Range Not Satisfiable";
                case 423: return "Locked";
                case 429: return "Too Many Requests";
                case 500: return "Internal Server Error";
                default: return "Status";
            }
        }
    }

    public interface Progress {
        void add(long bytes);
    }
}
