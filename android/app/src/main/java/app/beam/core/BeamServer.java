package app.beam.core;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;

/** All of Beam's HTTP API plus the static web UI. */
public final class BeamServer implements HttpServer.Handler {

    public static final String VERSION = "1.0.0";
    public static final int DEFAULT_CHUNK = 8 * 1024 * 1024;
    private static final String COOKIE = "beam_t";

    private final Platform platform;
    private final EventHub events = new EventHub();
    private final TransferTracker tracker;
    private final HttpServer http;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, UploadSession> uploads = new ConcurrentHashMap<>();
    private final Map<String, byte[]> thumbCache = new LinkedHashMap<String, byte[]>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> e) { return size() > 300; }
    };
    private static final ThreadLocal<ByteBuffer> BUF = new ThreadLocal<ByteBuffer>() {
        @Override protected ByteBuffer initialValue() { return ByteBuffer.allocateDirect(1024 * 1024); }
    };
    private static final ByteBuffer ZEROS = ByteBuffer.allocateDirect(1024 * 1024);

    private final Map<String, String> assetTags = new ConcurrentHashMap<>();
    private volatile String pin;
    private int failedPins;
    private long lockedUntil;

    public BeamServer(Platform platform) {
        this.platform = platform;
        this.tracker = new TransferTracker(platform, events);
        this.http = new HttpServer(this, platform);
        rotatePin();
        loadUploads();
    }

    // ---------------------------------------------------------------- lifecycle

    public int start() throws IOException {
        int port = http.start(8080, 8090, 8765, 0);
        tracker.start();
        return port;
    }

    public void stop() {
        tracker.stop();
        persistUploads();
        http.stop();
    }

    public boolean isRunning() { return http.isRunning(); }

    public int port() { return http.port(); }

    public String pin() { return pin; }

    /** Token the phone's own UI uses (only accepted from 127.0.0.1). */
    public String ownerToken() {
        String t = platform.store().get("owner");
        if (t == null) {
            t = randomHex(24);
            platform.store().put("owner", t);
        }
        return t;
    }

    /** Called by the platform when the library or outbox changed (share sheet, picker, deletion...). */
    public void notifyLibraryChanged(String why) {
        events.broadcast("library", Json.obj("why", why), false);
    }

    /** Phone -> laptop clipboard / shared text. */
    public void pushClipboard(String text) {
        events.broadcast("clipboard", Json.obj("text", text, "from", "phone", "at", System.currentTimeMillis()), false);
    }

    public void rotatePin() {
        pin = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        events.broadcast("pin", Json.obj("pin", pin), true);
    }

    // ---------------------------------------------------------------- routing

    @Override
    public void handle(HttpServer.Request req, HttpServer.Response res) throws IOException {
        String p = req.path;
        res.header("X-Content-Type-Options", "nosniff");
        if (!p.startsWith("/api/")) { serveAsset(req, res); return; }

        String m = req.method;
        // public endpoints
        if (p.equals("/api/info")) { info(req, res); return; }
        if (p.equals("/api/pair") && m.equals("POST")) { pair(req, res); return; }
        if (p.equals("/api/auth/claim") && m.equals("POST")) { claim(req, res); return; }

        String token = tokenOf(req);
        boolean owner = isOwner(req, token);
        if (!owner && !isDevice(token)) { res.json(401, Json.obj("error", "Pair this device first")); return; }
        if (!owner) touchDevice(token);

        String[] seg = p.substring(5).split("/");
        String head = seg[0];
        switch (head) {
            case "events": events.serve(res, owner, Json.write(Json.obj("owner", owner,
                    "active", tracker.activeList(), "graph", tracker.graph(), "pin", owner ? pin : null))); return;
            case "library": library(req, res); return;
            case "files": if (seg.length > 1) { file(req, res, seg[1]); return; } break;
            case "thumb": if (seg.length > 1) { thumb(req, res, seg[1]); return; } break;
            case "uploads": uploads(req, res, seg); return;
            case "fs": listFolder(req, res); return;
            case "zip": zip(req, res); return;
            case "apps": res.json(200, Json.obj("apps", maps(platform.apps()))); return;
            case "appicon": if (seg.length > 1) { appIcon(res, seg[1]); return; } break;
            case "outbox":
                if (m.equals("POST") && seg.length > 1 && seg[1].equals("add")) {
                    if (!owner) break;
                    @SuppressWarnings("unchecked")
                    List<String> ids = (List<String>) (List<?>) Json.parseObject(req.bodyString(256 * 1024)).getOrDefault("ids", new ArrayList<>());
                    int n = platform.addToOutbox(ids);
                    if (n > 0) notifyLibraryChanged("outbox");
                    res.json(200, Json.obj("added", n));
                    return;
                }
                if (m.equals("DELETE") && seg.length > 1) {
                    boolean ok = platform.removeFromOutbox(seg[1]);
                    notifyLibraryChanged("outbox");
                    res.json(ok ? 200 : 404, Json.obj("ok", ok));
                    return;
                }
                break;
            case "clipboard": if (m.equals("POST")) { clipboard(req, res, owner); return; } break;
            case "stats": res.json(200, tracker.stats()); return;
            case "progress": if (seg.length > 1 && m.equals("PUT")) { progress(req, res, seg[1]); return; } break;
            case "plays": if (seg.length > 1 && m.equals("POST")) { play(res, seg[1]); return; } break;
            case "upnext": if (m.equals("POST")) { upNext(req, res); return; } break;
            case "speedtest": speedtest(req, res); return;
            case "logout": if (!owner) removeDevice(deviceId(token)); res.json(200, Json.obj("ok", true)); return;
            case "pin":
                if (!owner) break;
                if (m.equals("POST")) rotatePin();
                res.json(200, Json.obj("pin", pin));
                return;
            case "devices":
                if (!owner) break;
                if (m.equals("DELETE") && seg.length > 1) {
                    boolean ok = removeDevice(seg[1]);
                    res.json(ok ? 200 : 404, Json.obj("ok", ok));
                } else res.json(200, Json.obj("devices", deviceList()));
                return;
            default: break;
        }
        res.json(404, Json.obj("error", "Not found"));
    }

    // ---------------------------------------------------------------- auth

    private String tokenOf(HttpServer.Request req) {
        String t = req.header("x-beam-token");
        if (t == null) t = req.cookies.get(COOKIE);
        if (t == null) t = req.query.get("t");
        return t;
    }

    private boolean isOwner(HttpServer.Request req, String token) {
        return token != null && req.isLoopback() && MessageDigest.isEqual(token.getBytes(), ownerToken().getBytes());
    }

    private Map<String, Object> devices() { return Json.parseObject(platform.store().get("devices")); }

    private synchronized boolean isDevice(String token) {
        return token != null && devices().containsKey(token);
    }

    private long lastTouchSave;

    @SuppressWarnings("unchecked")
    private synchronized void touchDevice(String token) {
        long now = System.currentTimeMillis();
        if (now - lastTouchSave < 30_000) return;
        lastTouchSave = now;
        Map<String, Object> d = devices();
        Object v = d.get(token);
        if (v instanceof Map) {
            ((Map<String, Object>) v).put("lastSeen", now);
            platform.store().put("devices", Json.write(d));
        }
    }

    private static String deviceId(String token) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(String.format("%02x", h[i]));
            return sb.toString();
        } catch (Exception e) {
            return token.substring(0, Math.min(8, token.length()));
        }
    }

    @SuppressWarnings("unchecked")
    private synchronized List<Map<String, Object>> deviceList() {
        List<Map<String, Object>> l = new ArrayList<>();
        for (Map.Entry<String, Object> e : devices().entrySet()) {
            Map<String, Object> d = new LinkedHashMap<>((Map<String, Object>) e.getValue());
            d.put("id", deviceId(e.getKey()));
            l.add(d);
        }
        return l;
    }

    private synchronized boolean removeDevice(String id) {
        Map<String, Object> d = devices();
        String found = null;
        for (String tok : d.keySet()) if (deviceId(tok).equals(id)) found = tok;
        if (found == null) return false;
        d.remove(found);
        platform.store().put("devices", Json.write(d));
        events.broadcast("devices", Json.obj("devices", deviceList()), true);
        return true;
    }

    private void info(HttpServer.Request req, HttpServer.Response res) throws IOException {
        String token = tokenOf(req);
        boolean owner = isOwner(req, token);
        res.json(200, Json.obj("name", platform.deviceName(), "version", VERSION, "port", http.port(),
                "owner", owner, "authed", owner || isDevice(token)));
    }

    private void pair(HttpServer.Request req, HttpServer.Response res) throws IOException {
        Map<String, Object> body = req.json();
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (now < lockedUntil) {
                res.json(429, Json.obj("error", "Too many tries. Wait a few seconds.", "retryMs", lockedUntil - now));
                return;
            }
            String given = Json.str(body, "pin", "").replaceAll("\\D", "");
            if (!MessageDigest.isEqual(given.getBytes(), pin.getBytes())) {
                if (++failedPins >= 5) { lockedUntil = now + 30_000; failedPins = 0; }
                res.json(403, Json.obj("error", "That PIN doesn't match the one on the phone."));
                return;
            }
            failedPins = 0;
            String token = randomHex(24);
            Map<String, Object> d = devices();
            String name = Json.str(body, "name", "Laptop");
            if (name.length() > 40) name = name.substring(0, 40);
            d.put(token, Json.obj("name", name, "addedAt", now, "lastSeen", now,
                    "address", req.remoteAddress(), "agent", trim(req.header("user-agent"), 120)));
            platform.store().put("devices", Json.write(d));
            rotatePin();
            events.broadcast("devices", Json.obj("devices", deviceList()), true);
            events.broadcast("paired", Json.obj("name", name), true);
            res.header("Set-Cookie", cookie(token));
            res.json(200, Json.obj("ok", true));
        }
    }

    private void claim(HttpServer.Request req, HttpServer.Response res) throws IOException {
        Map<String, Object> body = req.json();
        String t = Json.str(body, "token", "");
        if (!req.isLoopback() || !MessageDigest.isEqual(t.getBytes(), ownerToken().getBytes())) {
            res.json(403, Json.obj("error", "Not allowed"));
            return;
        }
        res.header("Set-Cookie", cookie(t));
        res.json(200, Json.obj("ok", true));
    }

    private static String cookie(String token) {
        return COOKIE + "=" + token + "; Path=/; Max-Age=31536000; SameSite=Strict; HttpOnly";
    }

    // ---------------------------------------------------------------- library

    private void library(HttpServer.Request req, HttpServer.Response res) throws IOException {
        String kind = req.query.getOrDefault("kind", "all");
        List<Map<String, Object>> items = new ArrayList<>();
        for (Platform.MediaItem it : platform.list(kind)) items.add(it.toMap());
        res.json(200, Json.obj("items", items,
                "progress", Json.parseObject(platform.store().get("progress")),
                "plays", Json.parseObject(platform.store().get("plays")),
                "upNext", Json.parse(orDefault(platform.store().get("upnext"), "[]")),
                "received", Json.parse(orDefault(platform.store().get("received"), "[]"))));
    }

    private synchronized void progress(HttpServer.Request req, HttpServer.Response res, String id) throws IOException {
        Map<String, Object> b = req.json();
        Map<String, Object> all = Json.parseObject(platform.store().get("progress"));
        double pos = Json.dbl(b, "pos", 0), dur = Json.dbl(b, "dur", 0);
        if (dur > 0 && pos / dur > 0.95) all.remove(id); // finished: drops out of Continue Watching
        else if (pos > 5) all.put(id, Json.obj("pos", pos, "dur", dur, "at", System.currentTimeMillis()));
        // keep the 40 most recent
        if (all.size() > 40) {
            String oldest = null;
            long best = Long.MAX_VALUE;
            for (Map.Entry<String, Object> e : all.entrySet()) {
                @SuppressWarnings("unchecked") long at = Json.num((Map<String, Object>) e.getValue(), "at", 0);
                if (at < best) { best = at; oldest = e.getKey(); }
            }
            all.remove(oldest);
        }
        platform.store().put("progress", Json.write(all));
        res.json(200, Json.obj("ok", true));
    }

    private synchronized void play(HttpServer.Response res, String id) throws IOException {
        Map<String, Object> plays = Json.parseObject(platform.store().get("plays"));
        plays.put(id, Json.num(plays, id, 0) + 1);
        platform.store().put("plays", Json.write(plays));
        res.json(200, Json.obj("ok", true));
    }

    @SuppressWarnings("unchecked")
    private synchronized void upNext(HttpServer.Request req, HttpServer.Response res) throws IOException {
        Map<String, Object> b = req.json();
        String id = Json.str(b, "id", null);
        boolean on = !Boolean.FALSE.equals(b.get("on"));
        Object cur = Json.parse(orDefault(platform.store().get("upnext"), "[]"));
        List<Object> list = cur instanceof List ? (List<Object>) cur : new ArrayList<>();
        list.remove(id);
        if (on && id != null) list.add(0, id);
        while (list.size() > 30) list.remove(list.size() - 1);
        platform.store().put("upnext", Json.write(list));
        events.broadcast("upnext", Json.obj("upNext", list), false);
        res.json(200, Json.obj("upNext", list));
    }

    private void clipboard(HttpServer.Request req, HttpServer.Response res, boolean owner) throws IOException {
        String text = Json.str(req.json(), "text", "");
        if (text.isEmpty()) { res.json(400, Json.obj("error", "Nothing to send")); return; }
        if (text.length() > 200_000) text = text.substring(0, 200_000);
        if (owner) pushClipboard(text);
        else {
            platform.onClipboard(text);
            events.broadcast("clipboard", Json.obj("text", text, "from", "laptop", "at", System.currentTimeMillis()), false);
        }
        res.json(200, Json.obj("ok", true));
    }

    // ---------------------------------------------------------------- downloads / streaming

    private void file(HttpServer.Request req, HttpServer.Response res, String id) throws IOException {
        Platform.Source src;
        try {
            src = platform.open(id);
        } catch (Exception e) {
            res.json(404, Json.obj("error", "File not available"));
            return;
        }
        try {
            long size = src.size();
            String etag = "\"" + Long.toHexString(size) + "-" + Long.toHexString(src.modified()) + "\"";
            long start = 0, end = size - 1;
            boolean partial = false;
            String range = req.header("range");
            String ifRange = req.header("if-range");
            if (range != null && (ifRange == null || ifRange.equals(etag) || ifRange.equals(httpDate(src.modified())))
                    && range.startsWith("bytes=") && !range.contains(",")) {
                String spec = range.substring(6).trim();
                int dash = spec.indexOf('-');
                try {
                    if (dash == 0) {
                        long n = Long.parseLong(spec.substring(1));
                        start = Math.max(0, size - n);
                    } else {
                        start = Long.parseLong(spec.substring(0, dash));
                        if (dash < spec.length() - 1) end = Math.min(size - 1, Long.parseLong(spec.substring(dash + 1)));
                    }
                    partial = true;
                } catch (NumberFormatException ignored) { /* serve whole file */ }
                if (partial && (start >= size || start > end)) {
                    res.header("Content-Range", "bytes */" + size);
                    res.json(416, Json.obj("error", "Bad range"));
                    return;
                }
            }
            long count = size == 0 ? 0 : end - start + 1;
            res.header("Accept-Ranges", "bytes").header("ETag", etag)
                    .header("Last-Modified", httpDate(src.modified()))
                    .header("Content-Type", src.mime() == null ? "application/octet-stream" : src.mime())
                    .header("Cache-Control", "private, no-cache");
            if (req.query.containsKey("dl")) {
                String ascii = src.name().replaceAll("[^\\x20-\\x7e]", "_").replace("\"", "'");
                res.header("Content-Disposition", "attachment; filename=\"" + ascii + "\"; filename*=UTF-8''"
                        + URLEncoder.encode(src.name(), "UTF-8").replace("+", "%20"));
            }
            if (partial) res.status(206).header("Content-Range", "bytes " + start + "-" + end + "/" + size);
            else res.status(200);
            if (req.method.equals("HEAD")) { res.begin(count); return; }

            // Downloads (not playback) show up in the transfer dock and stats.
            TransferTracker.Transfer t = null;
            String x = req.query.get("x");
            if (req.query.containsKey("dl") || x != null) {
                String tid = x != null ? "x-" + x : "dl-" + randomHex(6);
                t = tracker.begin(tid, src.name(), TransferTracker.OUT, Platform.MediaItem.kindOf(src.mime(), src.name()),
                        size, x != null ? 0 : start);
            }
            final TransferTracker.Transfer tt = t;
            res.sendFileRange(src.channel(), start, count, tt == null ? null : tt::add);
            if (tt != null && tt.done() >= tt.size) tracker.finish(tt.id, true);
        } finally {
            try { src.close(); } catch (IOException ignored) {}
        }
    }

    private void thumb(HttpServer.Request req, HttpServer.Response res, String id) throws IOException {
        int w = clamp(parseInt(req.query.get("w"), 480), 64, 1920);
        int h = clamp(parseInt(req.query.get("h"), 270), 64, 1920);
        String key = id + "@" + w + "x" + h;
        byte[] jpg;
        synchronized (thumbCache) { jpg = thumbCache.get(key); }
        if (jpg == null) {
            jpg = platform.thumbnail(id, w, h);
            if (jpg == null) { res.json(404, Json.obj("error", "No thumbnail")); return; }
            synchronized (thumbCache) { thumbCache.put(key, jpg); }
        }
        res.header("Cache-Control", "private, max-age=86400");
        res.send(200, "image/jpeg", jpg);
    }

    private void speedtest(HttpServer.Request req, HttpServer.Response res) throws IOException {
        if (req.method.equals("POST")) {
            long t0 = System.nanoTime();
            ByteBuffer buf = BUF.get();
            long got = 0;
            while (true) {
                buf.clear();
                int n = req.read(buf);
                if (n < 0) break;
                got += n;
            }
            long ms = Math.max(1, (System.nanoTime() - t0) / 1_000_000);
            res.json(200, Json.obj("bytes", got, "ms", ms));
            return;
        }
        long mb = clamp(parseInt(req.query.get("mb"), 32), 1, 512);
        long total = mb * 1024 * 1024;
        res.header("Content-Type", "application/octet-stream").header("Cache-Control", "no-store");
        res.begin(total);
        long sent = 0;
        while (sent < total) {
            ByteBuffer z = ZEROS.duplicate();
            z.limit((int) Math.min(z.capacity(), total - sent));
            sent += z.remaining();
            res.write(z);
        }
    }

    // ---------------------------------------------------------------- uploads

    private final class UploadSession {
        String id, fingerprint, name, mime, relPath, token;
        long size, chunkSize;
        int chunks;
        final BitSet received = new BitSet();
        volatile Platform.Incoming incoming;
        long receivedBytes() {
            long b = 0;
            for (int i = received.nextSetBit(0); i >= 0; i = received.nextSetBit(i + 1)) b += chunkLen(i);
            return b;
        }
        long chunkLen(int i) { return Math.min(chunkSize, size - (long) i * chunkSize); }
        synchronized Platform.Incoming incoming() throws IOException {
            if (incoming == null) {
                incoming = platform.reopenIncoming(token, name, mime, relPath, size);
                if (incoming == null) throw new IOException("Upload expired, start again");
            }
            return incoming;
        }
        Map<String, Object> toMap() {
            List<Integer> got = new ArrayList<>();
            for (int i = received.nextSetBit(0); i >= 0; i = received.nextSetBit(i + 1)) got.add(i);
            return Json.obj("id", id, "chunkSize", chunkSize, "chunks", chunks, "received", got, "size", size);
        }
    }

    private void uploads(HttpServer.Request req, HttpServer.Response res, String[] seg) throws IOException {
        String m = req.method;
        if (seg.length == 1 && m.equals("POST")) { createUpload(req, res); return; }
        if (seg.length < 2) { res.json(404, Json.obj("error", "Not found")); return; }
        UploadSession s = uploads.get(seg[1]);
        if (s == null) { res.json(404, Json.obj("error", "Upload not found")); return; }
        if (seg.length == 2 && m.equals("GET")) { res.json(200, s.toMap()); return; }
        if (seg.length == 2 && m.equals("DELETE")) {
            uploads.remove(s.id);
            tracker.forget(s.id);
            try { s.incoming().abort(); } catch (IOException ignored) {}
            persistUploads();
            res.json(200, Json.obj("ok", true));
            return;
        }
        if (seg.length == 3 && seg[2].equals("complete") && m.equals("POST")) { completeUpload(s, res); return; }
        if (seg.length == 3 && m.equals("PUT")) { putChunk(req, res, s, parseInt(seg[2], -1)); return; }
        res.json(404, Json.obj("error", "Not found"));
    }

    private void createUpload(HttpServer.Request req, HttpServer.Response res) throws IOException {
        Map<String, Object> b = req.json();
        String name = cleanName(Json.str(b, "name", "file"));
        long size = Json.num(b, "size", -1);
        if (size < 0) { res.json(400, Json.obj("error", "Missing size")); return; }
        String relPath = cleanRelPath(Json.str(b, "relPath", ""));
        String mime = Json.str(b, "mime", "");
        if (mime.isEmpty() || mime.equals("application/octet-stream")) mime = Platform.MediaItem.guessMime(name);
        String destDir = Json.str(b, "destDir", "");
        String fp = name + "|" + size + "|" + relPath + "|" + Json.num(b, "lastModified", 0) + "|" + destDir;

        for (UploadSession s : uploads.values()) {
            if (s.fingerprint.equals(fp)) {
                try {
                    s.incoming();
                    res.json(200, s.toMap()); // resume
                    return;
                } catch (IOException gone) {
                    uploads.remove(s.id);
                }
            }
        }
        long chunk = clamp(Json.num(b, "chunkSize", DEFAULT_CHUNK), 256 * 1024, 64L * 1024 * 1024);
        UploadSession s = new UploadSession();
        s.id = randomHex(8);
        s.fingerprint = fp;
        s.name = name; s.mime = mime; s.relPath = relPath; s.size = size; s.chunkSize = chunk;
        s.chunks = (int) ((size + chunk - 1) / chunk);
        try {
            s.incoming = destDir.isEmpty()
                    ? platform.createIncoming(name, mime, relPath, size)
                    : platform.createIncomingIn(destDir, name, mime, relPath, size);
        } catch (SecurityException e) {
            res.json(403, Json.obj("error", "Allow X Beam to manage files on the phone first", "needsPermission", true));
            return;
        } catch (IOException e) {
            res.json(507, Json.obj("error", "Phone couldn't create the file: " + e.getMessage()));
            return;
        }
        s.token = s.incoming.token();
        uploads.put(s.id, s);
        persistUploads();
        res.json(201, s.toMap());
    }

    private void putChunk(HttpServer.Request req, HttpServer.Response res, UploadSession s, int idx) throws IOException {
        if (idx < 0 || idx >= s.chunks) { res.json(400, Json.obj("error", "Bad chunk")); return; }
        long expect = s.chunkLen(idx);
        if (req.contentLength != expect) { res.json(400, Json.obj("error", "Chunk length " + req.contentLength + " != " + expect)); return; }
        synchronized (s) {
            if (s.received.get(idx)) { res.json(200, Json.obj("ok", true, "dup", true)); return; }
        }
        FileChannel fc = s.incoming().channel();
        TransferTracker.Transfer t = tracker.begin(s.id, s.name, TransferTracker.IN,
                Platform.MediaItem.kindOf(s.mime, s.name), s.size, s.receivedBytes());
        ByteBuffer buf = BUF.get();
        CRC32 crc = new CRC32();
        long pos = (long) idx * s.chunkSize;
        long got = 0;
        while (true) {
            buf.clear();
            int n = req.read(buf);
            if (n < 0) break;
            buf.flip();
            crc.update(buf.duplicate());
            while (buf.hasRemaining()) pos += fc.write(buf, pos);
            got += n;
            t.add(n);
        }
        String want = req.header("x-chunk-crc");
        if (want != null && !want.equalsIgnoreCase(Long.toHexString(crc.getValue()))) {
            t.add(-got);
            res.json(409, Json.obj("error", "Checksum mismatch, resend", "chunk", idx));
            return;
        }
        int count;
        synchronized (s) {
            s.received.set(idx);
            count = s.received.cardinality();
        }
        persistUploads();
        res.json(200, Json.obj("ok", true, "received", count, "chunks", s.chunks));
    }

    private void completeUpload(UploadSession s, HttpServer.Response res) throws IOException {
        synchronized (s) {
            if (s.received.cardinality() < s.chunks) {
                res.json(409, s.toMap());
                return;
            }
        }
        Platform.MediaItem item;
        try {
            item = s.incoming().commit();
        } catch (IOException e) {
            res.json(500, Json.obj("error", "Couldn't save: " + e.getMessage()));
            return;
        }
        uploads.remove(s.id);
        persistUploads();
        if (tracker.get(s.id) == null) tracker.begin(s.id, s.name, TransferTracker.IN, item.kind, s.size, s.size);
        tracker.finish(s.id, true);
        rememberReceived(item.id);
        platform.onReceived(item);
        events.broadcast("received", Json.obj("item", item.toMap()), false);
        notifyLibraryChanged("received");
        res.json(200, Json.obj("ok", true, "item", item.toMap()));
    }

    @SuppressWarnings("unchecked")
    private synchronized void rememberReceived(String id) {
        Object cur = Json.parse(orDefault(platform.store().get("received"), "[]"));
        List<Object> list = cur instanceof List ? (List<Object>) cur : new ArrayList<>();
        list.remove(id);
        list.add(0, id);
        while (list.size() > 200) list.remove(list.size() - 1);
        platform.store().put("received", Json.write(list));
    }

    private synchronized void persistUploads() {
        List<Object> l = new ArrayList<>();
        for (UploadSession s : uploads.values()) {
            StringBuilder bits = new StringBuilder();
            synchronized (s) { for (int i = 0; i < s.chunks; i++) bits.append(s.received.get(i) ? '1' : '0'); }
            l.add(Json.obj("id", s.id, "fp", s.fingerprint, "name", s.name, "mime", s.mime, "relPath", s.relPath,
                    "size", s.size, "chunkSize", s.chunkSize, "token", s.token, "bits", bits.toString()));
        }
        platform.store().put("uploads", Json.write(l));
    }

    @SuppressWarnings("unchecked")
    private void loadUploads() {
        try {
            Object o = Json.parse(platform.store().get("uploads"));
            if (!(o instanceof List)) return;
            for (Object x : (List<Object>) o) {
                Map<String, Object> m = (Map<String, Object>) x;
                UploadSession s = new UploadSession();
                s.id = Json.str(m, "id", randomHex(8));
                s.fingerprint = Json.str(m, "fp", "");
                s.name = Json.str(m, "name", "file");
                s.mime = Json.str(m, "mime", "application/octet-stream");
                s.relPath = Json.str(m, "relPath", "");
                s.size = Json.num(m, "size", 0);
                s.chunkSize = Json.num(m, "chunkSize", DEFAULT_CHUNK);
                s.token = Json.str(m, "token", "");
                s.chunks = (int) ((s.size + s.chunkSize - 1) / s.chunkSize);
                String bits = Json.str(m, "bits", "");
                for (int i = 0; i < bits.length(); i++) if (bits.charAt(i) == '1') s.received.set(i);
                uploads.put(s.id, s);
            }
        } catch (Exception e) {
            platform.log("load uploads", e);
        }
    }

    // ---------------------------------------------------------------- whole-storage browsing

    private static List<Map<String, Object>> maps(List<Platform.MediaItem> l) {
        List<Map<String, Object>> out = new ArrayList<>(l.size());
        for (Platform.MediaItem it : l) out.add(it.toMap());
        return out;
    }

    private void listFolder(HttpServer.Request req, HttpServer.Response res) throws IOException {
        try {
            Platform.Folder f = platform.listFolder(req.query.getOrDefault("id", ""));
            res.json(200, f.toMap());
        } catch (SecurityException e) {
            res.json(403, Json.obj("error", "Allow X Beam to see all files on the phone", "needsPermission", true));
        } catch (IOException e) {
            res.json(404, Json.obj("error", e.getMessage() == null ? "Folder not found" : e.getMessage()));
        } catch (IllegalArgumentException e) {
            res.json(400, Json.obj("error", "Bad folder"));
        }
    }

    private void appIcon(HttpServer.Response res, String pkg) throws IOException {
        String key = "icon:" + pkg;
        byte[] png;
        synchronized (thumbCache) { png = thumbCache.get(key); }
        if (png == null) {
            png = platform.appIcon(pkg);
            if (png == null) { res.json(404, Json.obj("error", "No icon")); return; }
            synchronized (thumbCache) { thumbCache.put(key, png); }
        }
        res.header("Cache-Control", "private, max-age=86400");
        res.send(200, "image/png", png);
    }

    /**
     * Streams a ZIP of folders, files and/or apps (split APKs become .apks). Built on the fly, so a
     * 10 GB folder starts downloading instantly and never needs temp space on the phone.
     */
    private void zip(HttpServer.Request req, HttpServer.Response res) throws IOException {
        List<Platform.MediaItem> files = new ArrayList<>();
        for (String id : req.query.getOrDefault("ids", "").split(",")) {
            if (id.trim().isEmpty()) continue;
            try {
                files.addAll(platform.walk(id.trim()));
            } catch (SecurityException e) {
                res.json(403, Json.obj("error", "Allow X Beam to see all files on the phone", "needsPermission", true));
                return;
            } catch (IOException | IllegalArgumentException e) {
                res.json(404, Json.obj("error", "Not found: " + id));
                return;
            }
        }
        if (files.isEmpty()) { res.json(404, Json.obj("error", "Nothing to download")); return; }
        String name = cleanName(req.query.getOrDefault("name", "X Beam.zip"));
        long total = 0;
        for (Platform.MediaItem f : files) total += f.size;
        String ascii = name.replaceAll("[^\\x20-\\x7e]", "_").replace("\"", "'");
        res.header("Content-Type", "application/zip")
                .header("Cache-Control", "no-store")
                .header("X-Total-Bytes", String.valueOf(total))
                .header("Content-Disposition", "attachment; filename=\"" + ascii + "\"; filename*=UTF-8''"
                        + URLEncoder.encode(name, "UTF-8").replace("+", "%20"));
        TransferTracker.Transfer t = tracker.begin("zip-" + randomHex(6), name, TransferTracker.OUT, "file", total, 0);
        boolean ok = false;
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(new java.io.BufferedOutputStream(res.beginStream(), 1 << 20))) {
            zos.setLevel(java.util.zip.Deflater.NO_COMPRESSION); // movies/APKs are already compressed: just move bytes
            java.util.Set<String> used = new java.util.HashSet<>();
            byte[] buf = new byte[1 << 20];
            for (Platform.MediaItem f : files) {
                String path = (f.relPath == null || f.relPath.isEmpty() ? "" : f.relPath + "/") + f.name;
                String unique = path;
                for (int n = 2; !used.add(unique); n++) {
                    int dot = path.lastIndexOf('.');
                    unique = dot > path.lastIndexOf('/') ? path.substring(0, dot) + " (" + n + ")" + path.substring(dot) : path + " (" + n + ")";
                }
                Platform.Source src;
                try { src = platform.open(f.id); } catch (IOException e) { continue; } // vanished or unreadable: skip
                try {
                    java.util.zip.ZipEntry e = new java.util.zip.ZipEntry(unique);
                    if (f.addedAt > 0) e.setTime(f.addedAt);
                    zos.putNextEntry(e);
                    java.io.InputStream in = java.nio.channels.Channels.newInputStream(src.channel());
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        zos.write(buf, 0, n);
                        t.add(n);
                    }
                    zos.closeEntry();
                } finally {
                    try { src.close(); } catch (IOException ignored) {}
                }
            }
            zos.finish();
            ok = true;
        } finally {
            tracker.finish(t.id, ok);
            if (!ok) tracker.forget(t.id);
        }
    }

    // ---------------------------------------------------------------- static UI

    private void serveAsset(HttpServer.Request req, HttpServer.Response res) throws IOException {
        String p = req.path;
        if (p.equals("/") || p.isEmpty()) p = "/index.html";
        if (p.contains("..")) { res.text(400, "Bad path"); return; }
        byte[] data = platform.asset(p.substring(1));
        if (data == null) data = platform.asset("index.html"); // client-side routes
        if (data == null) { res.text(404, "Beam UI missing"); return; }
        // ETag + no-cache: the browser revalidates (cheap 304) instead of re-downloading every module.
        String tag = assetTags.get(p);
        if (tag == null) {
            CRC32 c = new CRC32();
            c.update(data, 0, data.length);
            tag = "\"" + Long.toHexString(c.getValue()) + "-" + data.length + "\"";
            assetTags.put(p, tag);
        }
        res.header("Cache-Control", "no-cache");
        res.header("ETag", tag);
        res.header("Referrer-Policy", "no-referrer");
        if (tag.equals(req.header("if-none-match"))) { res.status(304).sendEmpty(); return; }
        String ct = contentType(p);
        if (ct.startsWith("text/html")) res.header("X-Frame-Options", "DENY");
        if (req.method.equals("HEAD")) { res.header("Content-Type", ct).begin(data.length); return; }
        res.send(200, ct, data);
    }

    private static String contentType(String p) {
        String l = p.toLowerCase(Locale.ROOT);
        if (l.endsWith(".html")) return "text/html; charset=utf-8";
        if (l.endsWith(".js") || l.endsWith(".mjs")) return "text/javascript; charset=utf-8";
        if (l.endsWith(".css")) return "text/css; charset=utf-8";
        if (l.endsWith(".svg")) return "image/svg+xml";
        if (l.endsWith(".png")) return "image/png";
        if (l.endsWith(".json") || l.endsWith(".webmanifest")) return "application/json";
        if (l.endsWith(".woff2")) return "font/woff2";
        if (l.endsWith(".ico")) return "image/x-icon";
        if (l.endsWith(".wasm")) return "application/wasm";
        if (l.endsWith(".map")) return "application/json";
        if (l.endsWith(".ttf") || l.endsWith(".otf")) return "font/ttf";
        return "text/html; charset=utf-8";
    }

    // ---------------------------------------------------------------- helpers

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    static String cleanName(String n) {
        n = n.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.isEmpty()) n = "file";
        if (n.length() > 180) {
            int dot = n.lastIndexOf('.');
            String ext = dot > 0 && n.length() - dot < 12 ? n.substring(dot) : "";
            n = n.substring(0, 180 - ext.length()) + ext;
        }
        return n;
    }

    static String cleanRelPath(String p) {
        StringBuilder sb = new StringBuilder();
        for (String part : p.replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(cleanName(part));
        }
        String s = sb.toString();
        return s.length() > 200 ? s.substring(0, 200) : s;
    }

    private static String httpDate(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date(ms <= 0 ? 0 : ms));
    }

    private static String orDefault(String v, String d) { return v == null ? d : v; }

    private static String trim(String s, int n) { return s == null ? "" : s.length() > n ? s.substring(0, n) : s; }

    private static int parseInt(String s, int d) {
        try { return s == null ? d : Integer.parseInt(s); } catch (NumberFormatException e) { return d; }
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static long clamp(long v, long lo, long hi) { return Math.max(lo, Math.min(hi, v)); }
}
