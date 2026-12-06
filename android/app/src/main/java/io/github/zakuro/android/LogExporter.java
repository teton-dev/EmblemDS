package io.github.zakuro.android;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * ExaltDS: saves this app's log to Download/exaltds_logs so a bug report can come with it. From the sidebar (Save
 * diagnostic log), and on the launch after the game crashed, hung or was killed: that log is saved at once, with no
 * question asked. Nothing is sent anywhere.
 *
 * The log is logcat (the app writes no log file), which outlives the process, so the previous run's lines are still
 * there on the next launch. Faults come from the exit records Android keeps (API 30). A swipe-away, Quit or restart
 * is not a fault. Each launch remembers the newest exit it saw in files/fault_asked, so every fault is saved once.
 * Every saved log lists the app's recent exits, so a kill that is not itself a fault still shows up.
 */
final class LogExporter {
    static final String FOLDER = "exaltds_logs";
    private static final String SEEN = "fault_asked";
    private static final int TRACE_BYTES = 256 << 10;
    private LogExporter() {}

    /** The sidebar's Save diagnostic log. Blocking (reads logcat); returns where the file went. */
    static String saveCurrent(Context c) throws Exception {
        return write(c, "manual", "Saved from the sidebar (Save diagnostic log).", Diagnostics.log());
    }

    /**
     * Game.onCreate: when the run before this one crashed, hung or was killed, saves its log right away (this run's
     * lines push it out of logcat's ring). On a thread of its own.
     */
    static void checkPreviousRun(Context context) {
        Context c = context.getApplicationContext();
        new Thread(() -> {
            try {
                String saved = savePreviousFault(c);
                if (saved != null) toast(c, "The game closed unexpectedly. Log saved to " + saved);
            } catch (Exception e) {
                android.util.Log.e("Zakuro", "Saving the previous run's log", e);
                toast(c, "Could not save the log: " + e.getMessage());
            }
        }, "ExaltDS fault log").start();
    }

    /** Saves the log of the run before this one if it ended in a fault not saved yet; returns where it went, else null. */
    private static String savePreviousFault(Context c) throws Exception {
        File seen = new File(c.getFilesDir(), SEEN);
        long last = -1;
        try { last = Long.parseLong(new String(Files.readAllBytes(seen.toPath()), StandardCharsets.UTF_8).trim()); }
        catch (Exception ignored) {}
        List<ApplicationExitInfo> exits = c.getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(c.getPackageName(), 0, 16);
        long newest = last;
        ApplicationExitInfo fault = null;
        for (ApplicationExitInfo e : exits) {
            newest = Math.max(newest, e.getTimestamp());
            if (fault == null && last >= 0 && e.getTimestamp() > last && faultKind(e) != null) fault = e;
        }
        // first launch with this feature: older faults have no log left to save, so they only set the baseline
        if (last < 0) newest = Math.max(newest, System.currentTimeMillis());
        Files.write(seen.toPath(), Long.toString(newest).getBytes(StandardCharsets.UTF_8));
        if (fault == null) return null;

        String prefix = faultKind(fault);
        String reason = "The game " + describe(fault.getReason()) + " at " + stamp(fault.getTimestamp(), "yyyy-MM-dd HH:mm:ss z")
                + " (process " + fault.getProcessName() + ", status " + fault.getStatus()
                + (fault.getDescription() != null ? ", " + fault.getDescription() : "") + ").";
        android.util.Log.e("Zakuro", "Previous run: " + reason);
        StringBuilder log = new StringBuilder(recentExits(exits)).append('\n').append(Diagnostics.log());
        byte[] trace = trace(fault);
        // an ANR's trace is text (every thread's stack); a native crash's is the binary tombstone, saved beside the log
        if (fault.getReason() == ApplicationExitInfo.REASON_ANR) log.append("\n---- ANR traces ----\n").append(new String(trace, StandardCharsets.UTF_8));
        String path = write(c, prefix, reason, log.toString());
        if (fault.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE && trace.length > 0)
            publish(c, path.substring(path.lastIndexOf('/') + 1).replace(".txt", ".tombstone.pb"), "application/octet-stream", trace);
        return path;
    }

    /** File prefix for an exit that is a fault, null for one that is not (swipe-away, Quit, update…). */
    private static String faultKind(ApplicationExitInfo e) {
        switch (e.getReason()) {
            case ApplicationExitInfo.REASON_ANR: return "hang";
            case ApplicationExitInfo.REASON_CRASH: case ApplicationExitInfo.REASON_CRASH_NATIVE: return "crash";
            // the system or lmkd ended it: no crash report exists, so these are the only record
            case ApplicationExitInfo.REASON_SIGNALED: case ApplicationExitInfo.REASON_LOW_MEMORY:
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: case ApplicationExitInfo.REASON_FREEZER: return "killed";
            default: return null;
        }
    }

    private static String describe(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_ANR: return "stopped responding (ANR)";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "crashed (native)";
            case ApplicationExitInfo.REASON_CRASH: return "crashed (Java)";
            case ApplicationExitInfo.REASON_SIGNALED: return "was killed by a signal";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "was killed for memory";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "was killed for resource use";
            case ApplicationExitInfo.REASON_FREEZER: return "was killed by the freezer";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "was closed by the user";
            case ApplicationExitInfo.REASON_USER_STOPPED: return "was stopped by the user";
            case ApplicationExitInfo.REASON_EXIT_SELF: return "exited by itself";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "was restarted for a permission change";
            case ApplicationExitInfo.REASON_OTHER: return "was ended by the system";
            default: return "ended (reason " + reason + ")";
        }
    }

    /** Android's last exit records for this app, newest first: faults and also the exits that are not. */
    private static String recentExits(List<ApplicationExitInfo> exits) {
        StringBuilder out = new StringBuilder("---- Recent exits (newest first) ----\n");
        for (ApplicationExitInfo e : exits)
            out.append(stamp(e.getTimestamp(), "yyyy-MM-dd HH:mm:ss")).append("  ").append(e.getProcessName())
                    .append("  ").append(describe(e.getReason())).append("  status ").append(e.getStatus())
                    .append("  rss ").append(e.getRss() >> 10).append(" MB  pss ").append(e.getPss() >> 10).append(" MB")
                    .append(e.getDescription() != null ? "  " + e.getDescription() : "").append('\n');
        return out.toString();
    }

    /** The exit's trace: an ANR's thread stacks (text) or a native crash's tombstone (binary); empty when none was kept. */
    private static byte[] trace(ApplicationExitInfo e) {
        try (InputStream in = e.getTraceInputStream()) {
            if (in == null) return new byte[0];
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192]; int n;
            while (out.size() < TRACE_BYTES && (n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toByteArray();
        } catch (Exception x) {
            android.util.Log.e("Zakuro", "Reading the exit trace", x);
            return ("(trace unavailable: " + x + ")\n").getBytes(StandardCharsets.UTF_8);
        }
    }

    static void toast(Context c, String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, text, Toast.LENGTH_LONG).show());
    }

    /** Download/exaltds_logs/exaltds_<prefix>_<time>.txt. Returns its path. */
    private static String write(Context c, String prefix, String reason, String log) throws Exception {
        String name = "exaltds_" + prefix + "_" + stamp(System.currentTimeMillis(), "yyyy-MM-dd_HHmmss") + ".txt";
        return publish(c, name, "text/plain", (header(c, reason) + Diagnostics.redact(log)).getBytes(StandardCharsets.UTF_8));
    }

    /** Puts a file in Download/exaltds_logs through MediaStore: no storage permission. Returns its path. */
    private static String publish(Context c, String name, String mime, byte[] bytes) throws Exception {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("Downloads refused the file");
        try {
            try (OutputStream out = cr.openOutputStream(uri, "w")) {
                if (out == null) throw new IOException("Downloads gave no file to write");
                out.write(bytes);
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            // a pending file is invisible: only a published one is saved
            int published = cr.update(uri, v, null, null);
            if (published != 1) throw new IOException("Downloads did not publish " + name + " (" + published + " rows updated)");
        } catch (Exception e) {
            try { cr.delete(uri, null, null); } catch (Exception ignored) {}
            throw e;
        }
        return "Download/" + FOLDER + "/" + name;
    }

    private static String header(Context c, String reason) throws Exception {
        android.content.pm.PackageInfo info = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
        return "ExaltDS diagnostic log\n"
                + "Reason: " + reason + "\n"
                + "Saved: " + stamp(System.currentTimeMillis(), "yyyy-MM-dd HH:mm:ss z") + "\n"
                + "App version: " + info.versionName + " (" + info.getLongVersionCode() + ")\n"
                + "Device: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "SoC: " + (Build.VERSION.SDK_INT >= 31 ? Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL : Build.HARDWARE) + "\n"
                + "Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "\nThe log below is this app's own (logcat). Document picker addresses are removed; app file paths and file "
                + "names remain. Nothing was sent anywhere: attach this file to your bug report.\n\n";
    }

    private static String stamp(long millis, String pattern) { return new SimpleDateFormat(pattern, Locale.ROOT).format(new Date(millis)); }
}
