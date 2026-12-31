package dev.tinyasr.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Owns the engine's model directory: {@code filesDir/tinyasr}.
 *
 * Files persist inside internal app storage so installed packs survive smooth
 * in-place APK updates without requiring uninstall.
 */
public final class ModelStore {

    private static final String TAG = "tinyasr";

    public static final String VAD = "silero_vad.onnx";
    public static final String LID = "tinylid.bin";

    private static final Pattern DUPLICATE_SUFFIX = Pattern.compile("\\s*\\(\\d+\\)$");
    private static final Pattern SAFE_NAME = Pattern.compile("[^a-zA-Z0-9._-]");

    /** Set by the Application-less entry points before any load. */
    static File dirPath;

    private ModelStore() {
    }

    public static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "tinyasr");
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "could not create " + dir);
        }
        dirPath = dir;
        return dir;
    }

    /** The engine also loads model files directly; these are the plain names. */
    public static File vadFile() {
        File dir = dirPath;
        if (dir == null) {
            throw new IllegalStateException("model directory not initialised");
        }
        return new File(dir, VAD);
    }

    public static File vad(Context context) {
        return new File(dir(context), VAD);
    }

    public static boolean hasVad(Context context) {
        File f = vad(context);
        return f.isFile() && f.length() > 0;
    }

    /** Installed .tzf packs, sorted by name. */
    public static List<File> packs(Context context) {
        List<File> out = new ArrayList<>();
        File[] files = dir(context).listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.length() > 0
                        && f.getName().toLowerCase(Locale.ROOT).endsWith(".tzf")) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    public static boolean isKnown(String name) {
        if (name == null) {
            return false;
        }
        String n = normalizeCandidateName(name).toLowerCase(Locale.ROOT);
        return n.endsWith(".tzf") || n.equals(VAD) || n.equals(LID);
    }

    /**
     * Checks whether a shared/opened URI looks like a model file (by name,
     * extension, or magic bytes) so ACTION_SEND / ACTION_VIEW can route
     * {@code .tzf.gz} packs directly to import instead of audio decoding.
     */
    public static boolean looksLikeModel(Context context, Uri uri, String mimeType) {
        if (uri == null) {
            return false;
        }
        String rawName = displayName(context, uri).toLowerCase(Locale.ROOT);
        if (rawName.contains(".tzf") || rawName.contains("silero_vad")
                || rawName.contains("tinylid") || rawName.endsWith(".onnx")
                || rawName.endsWith(".gz")) {
            return true;
        }
        if (mimeType != null) {
            String m = mimeType.toLowerCase(Locale.ROOT);
            if (m.contains("gzip")) {
                return true;
            }
        }
        return false;
    }

    /** Copies whatever assets/models ships; a no-op when no bundled packs exist. */
    public static void installBundled(Context context) throws IOException {
        String[] names;
        try {
            names = context.getAssets().list("models");
        } catch (IOException e) {
            names = null;
        }
        if (names == null) {
            return;
        }
        for (String name : names) {
            if (isKnown(name)) {
                copyAsset(context, name);
            }
        }
    }

    /**
     * Imports one picked document into the model directory.
     *
     * Handles {@code .tzf}, {@code .tzf.gz}, {@code .TZF.GZ}, double-gzipped
     * files, Android duplicate suffixes such as {@code en.tzf (1).gz} or
     * {@code en.tzf.gz (1)}, trailing {@code .bin} download suffixes, and
     * opaque content URIs (e.g. {@code msf:12345}) by sniffing the
     * decompressed magic header ({@code TZF1}..{@code TZF6}, {@code TLID},
     * or ONNX VAD).
     */
    public static File importUri(Context context, Uri uri) throws IOException {
        String originalName = displayName(context, uri);
        String candidate = normalizeCandidateName(originalName);
        File modelDir = dir(context);
        File tmpA = new File(modelDir, "import-" + System.nanoTime() + ".part");
        File tmpB = new File(modelDir, "import-" + System.nanoTime() + ".dec");

        try {
            try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
                if (raw == null) {
                    throw new IOException("cannot read " + originalName);
                }
                copyStream(raw, tmpA);
            }

            if (tmpA.length() == 0) {
                throw new IOException(originalName + " is empty");
            }

            // Decompress up to 2 gzip layers (protects against double-compressed
            // downloads or providers that serve .tzf.gz with gzip encoding).
            File payload = tmpA;
            File spare = tmpB;
            for (int pass = 0; pass < 2 && isGzipFile(payload); pass++) {
                try (InputStream in = new GZIPInputStream(
                        new BufferedInputStream(new FileInputStream(payload), 1 << 16), 1 << 16)) {
                    copyStream(in, spare);
                } catch (IOException e) {
                    throw new IOException("failed to decompress " + originalName + ": " + e.getMessage(), e);
                }
                File swap = payload;
                payload = spare;
                spare = swap;
            }

            String resolvedName = resolveTargetName(payload, candidate, originalName);
            validate(payload, resolvedName);

            File out = new File(modelDir, resolvedName);
            replaceFile(payload, out);
            Log.i(TAG, "imported " + resolvedName + " (" + out.length() + " bytes) from " + originalName);
            return out;
        } finally {
            deleteQuietly(tmpA);
            deleteQuietly(tmpB);
        }
    }

    /**
     * Reads language codes directly from a TZF3–TZF6 header without loading
     * the native engine. Returns an empty list for TZF1/TZF2 or on error.
     */
    public static List<String> readLanguages(File pack) {
        List<String> langs = new ArrayList<>();
        if (pack == null || !pack.isFile() || pack.length() < 16) {
            return langs;
        }
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new FileInputStream(pack), 16384))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            if (magic[0] != 'T' || magic[1] != 'Z' || magic[2] != 'F') {
                return langs;
            }
            char ver = (char) magic[3];
            if (ver < '3' || ver > '6') {
                return langs;
            }
            int nSettings = readLeInt(in);
            if (nSettings < 0 || nSettings > 4096) {
                return langs;
            }
            for (int i = 0; i < nSettings; i++) {
                int keyLen = readLeUnsignedShort(in);
                if (keyLen > 512) {
                    return langs;
                }
                skipFully(in, keyLen + 4);
            }
            int nText = readLeInt(in);
            if (nText < 0 || nText > 4096) {
                return langs;
            }
            for (int i = 0; i < nText; i++) {
                int keyLen = readLeUnsignedShort(in);
                if (keyLen > 512) {
                    return langs;
                }
                byte[] keyBytes = new byte[keyLen];
                in.readFully(keyBytes);
                int valLen = readLeUnsignedShort(in);
                if (valLen > 2048) {
                    return langs;
                }
                byte[] valBytes = new byte[valLen];
                in.readFully(valBytes);
                String key = new String(keyBytes, StandardCharsets.UTF_8);
                // Match "lang.0", "lang.1", ... (exclude "lang.0.full_stop", etc.)
                if (key.startsWith("lang.") && key.indexOf('.', 5) < 0) {
                    String code = new String(valBytes, StandardCharsets.UTF_8)
                            .trim().toLowerCase(Locale.ROOT);
                    if (!code.isEmpty() && !langs.contains(code)) {
                        langs.add(code);
                    }
                }
            }
        } catch (IOException ignored) {
            // Fall back to cached or filename-derived language codes.
        }
        return langs;
    }

    public static String describe(Context context) {
        List<File> installed = packs(context);
        if (installed.isEmpty()) {
            return hasVad(context) ? "VAD ready · no packs" : "No models installed";
        }
        StringBuilder sb = new StringBuilder();
        for (File f : installed) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(f.getName())
                    .append(' ')
                    .append(String.format(Locale.US, "%.1f MB", f.length() / 1048576.0));
        }
        return sb.toString();
    }

    /** Deletes installed packs, VAD and tinylid (keeps the log). */
    public static void clear(Context context) {
        File[] files = dir(context).listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.endsWith(".tzf") || n.endsWith(".part") || n.endsWith(".dec")
                    || n.equals(VAD) || n.equals(LID)) {
                deleteQuietly(f);
            }
        }
        log(context, "models cleared");
    }

    /** Append-only event log, kept small; useful when diagnosing import or engine issues. */
    public static void log(Context context, String line) {
        File f = new File(context.getFilesDir(), "tinyasr.log");
        if (f.length() > 64 * 1024) {
            File old = new File(context.getFilesDir(), "tinyasr.old.log");
            deleteQuietly(old);
            //noinspection ResultOfMethodCallIgnored
            f.renameTo(old);
        }
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
            w.write(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()));
            w.write("  ");
            w.write(line);
            w.write('\n');
        } catch (IOException e) {
            Log.w(TAG, "log write failed", e);
        }
    }

    public static String readLog(Context context) {
        File f = new File(context.getFilesDir(), "tinyasr.log");
        if (!f.isFile()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            return "cannot read log: " + e;
        }
        return sb.toString();
    }

    // --- internals -----------------------------------------------------------

    private static String normalizeCandidateName(String raw) {
        String name = sanitize(raw == null ? "" : raw.trim());
        // Strip duplicate suffixes & extra transport extensions repeatedly:
        // e.g. "en-ru-uk.tzf.gz (1)" -> "en-ru-uk.tzf"
        //      "en.tzf (1).gz"       -> "en.tzf"
        //      "en.tzf.gz.bin"       -> "en.tzf"
        for (int i = 0; i < 6; i++) {
            String prev = name;
            name = DUPLICATE_SUFFIX.matcher(name).replaceAll("").trim();
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".gz")) {
                name = name.substring(0, name.length() - 3).trim();
            } else if (lower.endsWith(".gzip")) {
                name = name.substring(0, name.length() - 5).trim();
            } else if (lower.endsWith(".tzf.bin") || lower.endsWith(".onnx.bin")) {
                name = name.substring(0, name.length() - 4).trim();
            } else if (lower.endsWith(".tzf.txt") || lower.endsWith(".onnx.txt")) {
                name = name.substring(0, name.length() - 4).trim();
            }
            if (name.equals(prev)) {
                break;
            }
        }
        return name;
    }

    private static String resolveTargetName(File payload, String candidate, String originalName)
            throws IOException {
        byte[] head = readHeader(payload, 8);
        String lower = candidate.toLowerCase(Locale.ROOT);

        if (isTzfHeader(head)) {
            String base;
            if (lower.endsWith(".tzf")) {
                base = candidate.substring(0, candidate.length() - 4);
            } else if (lower.contains(".tzf")) {
                base = candidate.substring(0, lower.indexOf(".tzf"));
            } else {
                // Opaque URI name (e.g. "msf:12345"): derive a clean name from
                // the TZF header languages when available.
                base = derivePackStem(payload, candidate);
            }
            base = SAFE_NAME.matcher(base).replaceAll("_").replaceAll("_+", "_");
            if (base.isEmpty() || base.startsWith(".")) {
                base = "model";
            }
            return base + ".tzf";
        }

        if (isTlidHeader(head)) {
            return LID;
        }

        if (lower.equals(VAD) || lower.contains("silero") || lower.endsWith(".onnx")) {
            return VAD;
        }

        if (lower.equals(LID) || lower.contains("tinylid")) {
            throw new IOException(originalName + " is not a valid TLID model");
        }

        throw new IOException("Unsupported file '" + originalName
                + "' — pick a *.tzf / *.tzf.gz pack, " + VAD + ", or " + LID);
    }

    private static String derivePackStem(File payload, String fallback) {
        List<String> langs = readLanguages(payload);
        if (!langs.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String code : langs) {
                if (sb.length() > 0) {
                    sb.append('-');
                }
                sb.append(code);
            }
            return sb.toString();
        }
        String clean = SAFE_NAME.matcher(fallback == null ? "" : fallback).replaceAll("_");
        return clean.isEmpty() ? "model" : clean;
    }

    private static boolean isGzipFile(File f) throws IOException {
        if (f.length() < 2) {
            return false;
        }
        byte[] head = readHeader(f, 2);
        return (head[0] & 0xff) == 0x1f && (head[1] & 0xff) == 0x8b;
    }

    private static boolean isTzfHeader(byte[] head) {
        return head.length >= 4
                && head[0] == 'T'
                && head[1] == 'Z'
                && head[2] == 'F'
                && head[3] >= '1'
                && head[3] <= '6';
    }

    private static boolean isTlidHeader(byte[] head) {
        return head.length >= 4
                && head[0] == 'T'
                && head[1] == 'L'
                && head[2] == 'I'
                && head[3] == 'D';
    }

    private static byte[] readHeader(File f, int maxBytes) throws IOException {
        byte[] buf = new byte[maxBytes];
        try (InputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < maxBytes) {
                int n = in.read(buf, off, maxBytes - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            if (off < maxBytes) {
                byte[] trimmed = new byte[off];
                System.arraycopy(buf, 0, trimmed, 0, off);
                return trimmed;
            }
            return buf;
        }
    }

    private static void validate(File f, String name) throws IOException {
        byte[] head = readHeader(f, 4);
        if (head.length < 4) {
            throw new IOException(name + " is too small to be a model");
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".tzf")) {
            if (!isTzfHeader(head)) {
                throw new IOException(name + " is not a valid TZF1–TZF6 pack");
            }
        } else if (lower.equals(LID)) {
            if (!isTlidHeader(head)) {
                throw new IOException(name + " is not a valid TLID model");
            }
        }
    }

    private static void copyStream(InputStream in, File outFile) throws IOException {
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(outFile), 1 << 16)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
            os.flush();
        }
    }

    private static void replaceFile(File src, File dst) throws IOException {
        deleteQuietly(dst);
        if (src.renameTo(dst)) {
            return;
        }
        // Fallback copy in case rename across mount flags ever fails.
        try (InputStream in = new BufferedInputStream(new FileInputStream(src), 1 << 16)) {
            copyStream(in, dst);
        }
        deleteQuietly(src);
    }

    private static void copyAsset(Context context, String name) throws IOException {
        File out = new File(dir(context), name);
        long expected = -1;
        try (InputStream probe = context.getAssets().open("models/" + name)) {
            expected = probe.available();
        }
        if (out.exists() && out.length() > 0 && (expected <= 0 || out.length() == expected)) {
            return;
        }
        File tmp = new File(dir(context), name + ".part");
        try (InputStream in = context.getAssets().open("models/" + name)) {
            copyStream(in, tmp);
        }
        replaceFile(tmp, out);
        Log.i(TAG, "installed bundled " + name + " (" + out.length() + " bytes)");
    }

    private static String displayName(Context context, Uri uri) {
        try (Cursor cur = context.getContentResolver().query(uri, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = cur.getString(idx);
                    if (name != null && !name.isEmpty()) {
                        return sanitize(name);
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall through to the URI path segment.
        }
        String last = uri.getLastPathSegment();
        return sanitize(last == null ? "model" : last);
    }

    private static String sanitize(String name) {
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String base = slash >= 0 ? name.substring(slash + 1) : name;
        int colon = base.lastIndexOf(':');
        if (colon >= 0 && base.indexOf('.') < colon) {
            base = base.substring(colon + 1);
        }
        return base;
    }

    private static void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static int readLeUnsignedShort(DataInputStream in) throws IOException {
        int b0 = in.readUnsignedByte();
        int b1 = in.readUnsignedByte();
        return b0 | (b1 << 8);
    }

    private static int readLeInt(DataInputStream in) throws IOException {
        int b0 = in.readUnsignedByte();
        int b1 = in.readUnsignedByte();
        int b2 = in.readUnsignedByte();
        int b3 = in.readUnsignedByte();
        return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
            } else {
                if (in.read() < 0) {
                    throw new EOFException();
                }
                remaining--;
            }
        }
    }
}
