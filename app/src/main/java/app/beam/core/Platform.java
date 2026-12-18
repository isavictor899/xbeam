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

        public Map<String, Object> toMap() {
            return Json.obj(
                    "id", id, "name", name, "mime", mime, "kind", kind, "source", source,
                    "relPath", relPath, "size", size, "durationMs", durationMs,
                    "addedAt", addedAt, "width", width, "height", height);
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
                case "zip": return "application/zip";
                case "apk": return "application/vnd.android.package-archive";
                case "txt": return "text/plain";
                default: return "application/octet-stream";
            }
        }
    }
}
