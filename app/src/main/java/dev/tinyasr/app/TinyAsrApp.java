package dev.tinyasr.app;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Installs a lightweight crash recorder so any unexpected exception is saved
 * to {@code filesDir/last_crash.txt} and shown cleanly inside the app on the
 * next launch instead of looping on Android's generic "clear cache" dialog.
 */
public final class TinyAsrApp extends Application {

    private static final String TAG = "tinyasr";
    private static final String CRASH_FILE = "last_crash.txt";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        final File crashFile = new File(getFilesDir(), CRASH_FILE);

        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                writeCrash(crashFile, thread, throwable);
            } catch (Throwable ignored) {
                // Never mask the original failure.
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
    }

    private static void writeCrash(File file, Thread thread, Throwable t) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        pw.println(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                + "  thread=" + (thread == null ? "unknown" : thread.getName()));
        t.printStackTrace(pw);
        pw.flush();
        String trace = sw.toString();
        Log.e(TAG, "uncaught exception:\n" + trace);
        try (FileOutputStream os = new FileOutputStream(file, false)) {
            os.write(trace.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } catch (Throwable ignored) {
            // ignore
        }
    }

    public static String readLastCrash(Context context) {
        File f = new File(context.getFilesDir(), CRASH_FILE);
        if (!f.isFile() || f.length() == 0) {
            return null;
        }
        try (InputStream in = new FileInputStream(f)) {
            int cap = (int) Math.min(f.length(), 16 * 1024);
            byte[] buf = new byte[cap];
            int off = 0;
            while (off < cap) {
                int n = in.read(buf, off, cap - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void clearLastCrash(Context context) {
        File f = new File(context.getFilesDir(), CRASH_FILE);
        if (f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
