package app.beam.core;

import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.util.List;
import java.util.Map;

/**
 * Everything the transfer engine needs from the device. Android implements it with
 * MediaStore / SAF; the dev harness implements it with plain folders.
 */
public interface Platform {

    /** kind: "video", "image", "audio", "outbox" or "all". Outbox = files the phone is offering to the laptop. */
    List<MediaItem> list(String kind);

    /** Opens a readable file. The channel must support position()/size()/transferTo(). */
    Source open(String id) throws IOException;

    /** JPEG bytes, or null when no thumbnail can be made. */
    byte[] thumbnail(String id, int width, int height);

    /** Creates a file that will receive an upload. Parallel chunk writes use positional FileChannel writes. */
    Incoming createIncoming(String name, String mime, String relPath, long size) throws IOException;

    /** Re-opens an unfinished upload after an app restart (token comes from Incoming.token()). Null if gone. */
    Incoming reopenIncoming(String token, String name, String mime, String relPath, long size);

    /** Removes an item from the outbox (does not delete the user's file). */
    boolean removeFromOutbox(String id);

    /** Static web assets, path like "index.html" or "js/app.js". Null when missing. */
    byte[] asset(String path);

    KeyValueStore store();

    String deviceName();

    /** Text arrived from the laptop. */
    void onClipboard(String text);

    /** Called ~4x/s while anything is moving, and once with active=false when idle again. */
    void onActivity(boolean active, int count, double bytesPerSecond, long done, long total, String label);

    /** A file finished arriving on the phone. */
    void onReceived(MediaItem item);

    void log(String msg, Throwable t);

    // ------------------------------------------------------------ whole-storage browsing & apps
    // Defaults let a platform opt out; Android implements all of them.

    /** Lists a folder. id == null/"" means the top level (storage roots + shortcuts).
     *  Throws SecurityException("all-files") when the phone hasn't granted storage access yet. */
    default Folder listFolder(String id) throws IOException { throw new IOException("Not supported"); }

    /** Every file under a folder or app id, with relPath relative to it (for ZIP downloads). */
    default List<MediaItem> walk(String id) throws IOException { throw new IOException("Not supported"); }

    /** Installed apps (kind "app", id "a:<package>"). */
    default List<MediaItem> apps() { return java.util.Collections.emptyList(); }

    /** PNG icon for an installed app, or null. */
    default byte[] appIcon(String pkg) { return null; }

    /** Puts browsed files/folders/apps into the outbox. Returns how many were added. */
    default int addToOutbox(List<String> ids) { return 0; }

    /** Receives an upload straight into a chosen folder (keeps the laptop's sub-folders). */
    default Incoming createIncomingIn(String folderId, String name, String mime, String relPath, long size) throws IOException {
        throw new IOException("Not supported");
    }

    final class Folder {
        public String id, name, parentId;
        public final List<Map<String, Object>> crumbs = new java.util.ArrayList<>();
        public final List<MediaItem> entries = new java.util.ArrayList<>();
        public final List<Map<String, Object>> shortcuts = new java.util.ArrayList<>();
        public long free = -1, total = -1;

        public Map<String, Object> toMap() {
            List<Map<String, Object>> e = new java.util.ArrayList<>();
            for (MediaItem m : entries) e.add(m.toMap());
            return Json.obj("id", id, "name", name, "parentId", parentId, "crumbs", crumbs, "entries", e,
                    "shortcuts", shortcuts, "free", free, "total", total);
        }
    }

    interface Source extends Closeable {
        String name();
        String mime();
        long size();
        long modified();
        FileChannel channel();
    }

    interface Incoming {
        String token();
        FileChannel channel();
        /** Flushes, publishes and returns the finished item. */
        MediaItem commit() throws IOException;
        void abort();
    }

    interface KeyValueStore {
        String get(String key);
        void put(String key, String value);
        void remove(String key);
    }

    final class MediaItem {
        public String id, name, mime, kind, source, relPath;
        public long size, durationMs, addedAt;
        public int width, height;
        /** Folder entries: dir = true, count = items inside (-1 unknown). Apps: pkg + version. */
        public boolean dir;
        public int count = -1;
        public String pkg, version;

        public Map<String, Object> toMap() {
            Map<String, Object> m = Json.obj(
                    "id", id, "name", name, "mime", mime, "kind", kind, "source", source,
                    "relPath", relPath, "size", size, "durationMs", durationMs,
                    "addedAt", addedAt, "width", width, "height", height);
            if (dir) { m.put("dir", true); m.put("count", count); }
            if (pkg != null) { m.put("pkg", pkg); m.put("version", version); }
            return m;
        }

        public static String kindOf(String mime, String name) {
            String m = mime == null ? "" : mime.toLowerCase();
            if (m.startsWith("video/")) return "video";
            if (m.startsWith("image/")) return "image";
            if (m.startsWith("audio/")) return "audio";
            String n = name == null ? "" : name.toLowerCase();
            if (n.matches(".*\\.(mp4|mkv|webm|mov|avi|m4v|3gp|ts)$")) return "video";
            if (n.matches(".*\\.(jpe?g|png|gif|webp|heic|heif|bmp)$")) return "image";
            if (n.matches(".*\\.(mp3|m4a|aac|flac|wav|ogg|opus)$")) return "audio";
            return "file";
        }

        public static String guessMime(String name) {
            String n = name == null ? "" : name.toLowerCase();
            int dot = n.lastIndexOf('.');
            String ext = dot < 0 ? "" : n.substring(dot + 1);
            switch (ext) {
                case "mp4": case "m4v": return "video/mp4";
                case "mkv": return "video/x-matroska";
                case "webm": return "video/webm";
                case "mov": return "video/quicktime";
                case "avi": return "video/x-msvideo";
                case "3gp": return "video/3gpp";
                case "ts": return "video/mp2t";
                case "jpg": case "jpeg": return "image/jpeg";
                case "png": return "image/png";
                case "gif": return "image/gif";
                case "webp": return "image/webp";
                case "heic": return "image/heic";
                case "mp3": return "audio/mpeg";
                case "m4a": return "audio/mp4";
                case "aac": return "audio/aac";
                case "flac": return "audio/flac";
                case "wav": return "audio/wav";
                case "ogg": case "opus": return "audio/ogg";
                case "pdf": return "application/pdf";
                case "doc": return "application/msword";
                case "docx": return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
                case "xls": return "application/vnd.ms-excel";
                case "xlsx": return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
                case "ppt": return "application/vnd.ms-powerpoint";
                case "pptx": return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
                case "epub": return "application/epub+zip";
                case "csv": return "text/csv";
                case "json": return "application/json";
                case "rar": return "application/vnd.rar";
                case "7z": return "application/x-7z-compressed";
                case "apks": case "xapk": return "application/zip";
                case "zip": return "application/zip";
                case "apk": return "application/vnd.android.package-archive";
                case "txt": return "text/plain";
                default: return "application/octet-stream";
            }
        }
    }
}
