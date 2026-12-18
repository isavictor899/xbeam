import app.beam.core.BeamServer;
import app.beam.core.Json;
import app.beam.core.Platform;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Runs the real Beam server against plain folders so the web UI can be tested off-device. */
public class DevMain implements Platform {
    final File root, media, web, incoming;
    final Map<String, String> kv = new ConcurrentHashMap<>();
    final File kvFile;
    BeamServer server;

    DevMain(File root, File web) throws IOException {
        this.root = root;
        this.media = new File(root, "media");
        this.web = web;
        this.incoming = new File(root, ".incoming");
        media.mkdirs();
        incoming.mkdirs();
        kvFile = new File(root, "kv.json");
        if (kvFile.exists()) {
            Map<String, Object> m = Json.parseObject(new String(Files.readAllBytes(kvFile.toPath()), "UTF-8"));
            for (Map.Entry<String, Object> e : m.entrySet()) kv.put(e.getKey(), String.valueOf(e.getValue()));
        }
    }

    public static void main(String[] a) throws Exception {
        DevMain p = new DevMain(new File(a[0]), new File(a[1]));
        p.server = new BeamServer(p);
        int port = p.server.start();
        if (a.length > 2) p.kv.put("owner", a[2]);
        System.out.println("PORT " + port + " PIN " + p.server.pin() + " OWNER " + p.server.ownerToken());
        Thread.currentThread().join();
    }

    static String id(File f, File media) {
        String rel = media.toPath().relativize(f.toPath()).toString();
        return "f" + Base64.getUrlEncoder().withoutPadding().encodeToString(rel.getBytes());
    }

    File fileOf(String id) {
        if (id.startsWith("f")) return new File(media, new String(Base64.getUrlDecoder().decode(id.substring(1))));
        throw new IllegalArgumentException("bad id");
    }

    MediaItem item(File f) {
        MediaItem it = new MediaItem();
        it.id = id(f, media);
        it.name = f.getName();
        it.mime = MediaItem.guessMime(f.getName());
        it.kind = MediaItem.kindOf(it.mime, it.name);
        it.size = f.length();
        it.addedAt = f.lastModified();
        String rel = media.toPath().relativize(f.getParentFile().toPath()).toString();
        it.relPath = rel;
        it.source = rel.startsWith("Outbox") ? "outbox" : "media";
        if (it.kind.equals("video")) {
            it.durationMs = 95 * 60_000L + (f.getName().hashCode() & 0xfff) * 1000L;
            it.width = f.getName().contains("4K") ? 3840 : 1920;
            it.height = f.getName().contains("4K") ? 2160 : 1080;
        }
        return it;
    }

    void walk(File d, List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) walk(f, out); else out.add(f);
        }
    }

    @Override public List<MediaItem> list(String kind) {
        List<File> files = new ArrayList<>();
        walk(media, files);
        List<MediaItem> l = new ArrayList<>();
        for (File f : files) {
            MediaItem it = item(f);
            if (kind.equals("all") || kind.equals(it.kind) || kind.equals(it.source)) l.add(it);
        }
        l.sort((x, y) -> Long.compare(y.addedAt, x.addedAt));
        return l;
    }

    @Override public Source open(String id) throws IOException {
        File f = fileOf(id);
        if (!f.isFile()) throw new IOException("missing");
        FileChannel ch = FileChannel.open(f.toPath(), StandardOpenOption.READ);
        return new Source() {
            public String name() { return f.getName(); }
            public String mime() { return MediaItem.guessMime(f.getName()); }
            public long size() { return f.length(); }
            public long modified() { return f.lastModified(); }
            public FileChannel channel() { return ch; }
            public void close() throws IOException { ch.close(); }
        };
    }

    @Override public byte[] thumbnail(String id, int w, int h) {
        try {
            File f = fileOf(id);
            File out = File.createTempFile("thumb", ".jpg");
            String kind = MediaItem.kindOf(null, f.getName());
            if (!kind.equals("video") && !kind.equals("image")) return null;
            Process pr = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", kind.equals("video") ? "-ss" : "-y",
                    kind.equals("video") ? "3" : "-y", "-i", f.getPath(), "-frames:v", "1",
                    "-vf", "scale=" + w + ":" + h + ":force_original_aspect_ratio=increase,crop=" + w + ":" + h, out.getPath())
                    .redirectErrorStream(true).start();
            pr.getInputStream().readAllBytes();
            pr.waitFor();
            byte[] b = Files.readAllBytes(out.toPath());
            out.delete();
            return b.length > 0 ? b : null;
        } catch (Exception e) {
            return null;
        }
    }

    Incoming incomingFor(File tmp, String name, String relPath) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(tmp, "rw");
        FileChannel ch = raf.getChannel();
        return new Incoming() {
            public String token() { return tmp.getName(); }
            public FileChannel channel() { return ch; }
            public MediaItem commit() throws IOException {
                ch.force(false);
                ch.close();
                String kind = MediaItem.kindOf(null, name);
                String base = kind.equals("video") ? "Movies" : kind.equals("image") ? "Pictures" : kind.equals("audio") ? "Music" : "Download";
                File dir = new File(media, base + "/X Beam" + (relPath.isEmpty() ? "" : "/" + relPath));
                dir.mkdirs();
                File dest = new File(dir, name);
                int n = 1;
                while (dest.exists()) {
                    int dot = name.lastIndexOf('.');
                    dest = new File(dir, (dot > 0 ? name.substring(0, dot) : name) + " (" + n++ + ")" + (dot > 0 ? name.substring(dot) : ""));
                }
                Files.move(tmp.toPath(), dest.toPath());
                return item(dest);
            }
            public void abort() { try { ch.close(); } catch (IOException ignored) {} tmp.delete(); }
        };
    }

    @Override public Incoming createIncoming(String name, String mime, String relPath, long size) throws IOException {
        File tmp = File.createTempFile("upl", ".part", incoming);
        return incomingFor(tmp, name, relPath);
    }

    @Override public Incoming reopenIncoming(String token, String name, String mime, String relPath, long size) {
        File tmp = new File(incoming, token);
        if (!tmp.exists()) return null;
        try { return incomingFor(tmp, name, relPath); } catch (IOException e) { return null; }
    }

    @Override public boolean removeFromOutbox(String id) {
        File f = fileOf(id);
        return f.getPath().contains("Outbox") && f.delete();
    }

    @Override public byte[] asset(String path) {
        File f = new File(web, path);
        try { return f.isFile() ? Files.readAllBytes(f.toPath()) : null; } catch (IOException e) { return null; }
    }

    @Override public KeyValueStore store() {
        return new KeyValueStore() {
            public String get(String k) { return kv.get(k); }
            public void put(String k, String v) { kv.put(k, v); save(); }
            public void remove(String k) { kv.remove(k); save(); }
        };
    }

    synchronized void save() {
        try { Files.write(kvFile.toPath(), Json.write(kv).getBytes("UTF-8")); } catch (IOException ignored) {}
    }

    @Override public String deviceName() { return "Met's Pixel"; }
    @Override public void onClipboard(String text) { System.out.println("CLIPBOARD " + text); }
    @Override public void onActivity(boolean active, int count, double bps, long done, long total, String label) {}
    @Override public void onReceived(MediaItem item) { System.out.println("RECEIVED " + item.name); }
    @Override public void log(String msg, Throwable t) { System.err.println(msg + ": " + t); }
}
