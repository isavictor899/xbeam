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
        if (id.startsWith("p:")) {
            String rel = new String(Base64.getUrlDecoder().decode(id.substring(2)));
            File f = new File(media, rel);
            try {
                if (!f.getCanonicalPath().startsWith(media.getCanonicalPath())) throw new IllegalArgumentException("outside storage");
            } catch (IOException e) { throw new IllegalArgumentException(e); }
            return f;
        }
        if (id.startsWith("a:")) return new File(root, "apps/" + id.substring(2) + ".apk");
        if (id.startsWith("f")) return new File(media, new String(Base64.getUrlDecoder().decode(id.substring(1))));
        throw new IllegalArgumentException("bad id");
    }

    String pid(File f) {
        String rel = media.toPath().relativize(f.toPath()).toString();
        return "p:" + Base64.getUrlEncoder().withoutPadding().encodeToString(rel.getBytes());
    }

    // ---- whole-storage browsing (media/ plays the phone's internal storage) ----
    boolean storageAllowed = true;

    @Override public Folder listFolder(String id) throws IOException {
        if (!storageAllowed) throw new SecurityException("all-files");
        File dir = id == null || id.isEmpty() ? media : fileOf(id);
        if (!dir.isDirectory()) throw new IOException("Folder not found");
        Folder f = new Folder();
        f.id = dir.equals(media) ? "" : pid(dir);
        f.name = dir.equals(media) ? "Internal storage" : dir.getName();
        f.parentId = dir.equals(media) ? null : (dir.getParentFile().equals(media) ? "" : pid(dir.getParentFile()));
        f.crumbs.add(Json.obj("id", "", "name", "Internal storage"));
        if (!dir.equals(media)) {
            java.util.List<File> chain = new java.util.ArrayList<>();
            for (File x = dir; !x.equals(media); x = x.getParentFile()) chain.add(0, x);
            for (File x : chain) f.crumbs.add(Json.obj("id", pid(x), "name", x.getName()));
        } else {
            for (String n : new String[]{"Download", "Movies", "Pictures", "Music", "Outbox"}) {
                File x = new File(media, n);
                if (x.isDirectory()) f.shortcuts.add(Json.obj("id", pid(x), "name", n, "icon", n.toLowerCase()));
            }
        }
        f.free = media.getUsableSpace();
        f.total = media.getTotalSpace();
        File[] kids = dir.listFiles();
        if (kids != null) {
            java.util.Arrays.sort(kids, (a, b) -> a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1) : a.getName().compareToIgnoreCase(b.getName()));
            for (File k : kids) {
                if (k.getName().startsWith(".")) continue;
                MediaItem it = new MediaItem();
                it.id = pid(k);
                it.name = k.getName();
                it.addedAt = k.lastModified();
                it.source = "storage";
                it.relPath = "";
                if (k.isDirectory()) {
                    it.dir = true;
                    it.kind = "folder";
                    it.mime = "inode/directory";
                    String[] c = k.list();
                    it.count = c == null ? 0 : c.length;
                } else {
                    it.mime = MediaItem.guessMime(k.getName());
                    it.kind = MediaItem.kindOf(it.mime, it.name);
                    it.size = k.length();
                }
                f.entries.add(it);
            }
        }
        return f;
    }

    @Override public java.util.List<MediaItem> walk(String id) throws IOException {
        if (id.startsWith("a:")) {
            File apk = fileOf(id);
            if (!apk.isFile()) throw new IOException("no app");
            MediaItem it = new MediaItem();
            it.id = id; it.name = apk.getName(); it.size = apk.length(); it.relPath = ""; it.kind = "app";
            return java.util.Collections.singletonList(it);
        }
        if (!storageAllowed) throw new SecurityException("all-files");
        File base = fileOf(id);
        java.util.List<MediaItem> out = new java.util.ArrayList<>();
        if (base.isFile()) {
            MediaItem it = new MediaItem();
            it.id = id; it.name = base.getName(); it.size = base.length(); it.relPath = ""; it.addedAt = base.lastModified();
            out.add(it);
            return out;
        }
        if (!base.isDirectory()) throw new IOException("not found");
        java.util.List<File> all = new java.util.ArrayList<>();
        walkAll(base, all);
        for (File k : all) {
            MediaItem it = new MediaItem();
            it.id = pid(k); it.name = k.getName(); it.size = k.length(); it.addedAt = k.lastModified();
            String rel = base.getParentFile().toPath().relativize(k.getParentFile().toPath()).toString();
            it.relPath = rel;
            out.add(it);
        }
        return out;
    }

    void walkAll(File d, java.util.List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) { if (f.isDirectory()) walkAll(f, out); else out.add(f); }
    }

    @Override public java.util.List<MediaItem> apps() {
        java.util.List<MediaItem> l = new java.util.ArrayList<>();
        File[] fs = new File(root, "apps").listFiles();
        if (fs == null) return l;
        for (File f : fs) {
            if (!f.getName().endsWith(".apk")) continue;
            MediaItem it = new MediaItem();
            String pkg = f.getName().replace(".apk", "");
            it.id = "a:" + pkg; it.pkg = pkg; it.version = "1.0";
            it.name = pkg.substring(pkg.lastIndexOf('.') + 1); it.name = it.name.substring(0, 1).toUpperCase() + it.name.substring(1);
            it.kind = "app"; it.size = f.length(); it.mime = "application/vnd.android.package-archive"; it.source = "app"; it.relPath = "";
            l.add(it);
        }
        return l;
    }

    @Override public int addToOutbox(java.util.List<String> ids) { return ids.size(); }

    @Override public Incoming createIncomingIn(String folderId, String name, String mime, String relPath, long size) throws IOException {
        if (!storageAllowed) throw new SecurityException("all-files");
        File dir = folderId.isEmpty() ? media : fileOf(folderId);
        if (!dir.isDirectory()) throw new IOException("Folder not found");
        File target = new File(dir, relPath.isEmpty() ? "" : relPath);
        File tmp = File.createTempFile("upl", ".part", incoming);
        Incoming in = incomingFor(tmp, name, relPath);
        return new Incoming() {
            public String token() { return in.token(); }
            public java.nio.channels.FileChannel channel() { return in.channel(); }
            public MediaItem commit() throws IOException {
                in.channel().force(false);
                in.channel().close();
                target.mkdirs();
                File dest = new File(target, name);
                for (int n = 1; dest.exists(); n++) dest = new File(target, name.replaceFirst("(\\.[^.]*)?$", " (" + n + ")$1"));
                java.nio.file.Files.move(tmp.toPath(), dest.toPath());
                MediaItem it = new MediaItem();
                it.id = pid(dest); it.name = dest.getName(); it.size = dest.length(); it.relPath = media.toPath().relativize(target.toPath()).toString();
                it.mime = MediaItem.guessMime(name); it.kind = MediaItem.kindOf(it.mime, name); it.source = "storage"; it.addedAt = dest.lastModified();
                return it;
            }
            public void abort() { in.abort(); }
        };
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
        File f;
        try { f = fileOf(id); } catch (IllegalArgumentException e) { throw new IOException(e.getMessage()); }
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
