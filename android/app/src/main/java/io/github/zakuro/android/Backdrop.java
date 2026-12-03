package io.github.zakuro.android;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * What the game picker shows on the top screen for a game, from the player's own game file
 * (crates/zakuro-android/src/backdrop.rs): a backdrop from the game's own pictures, already blurred (it is blurred
 * once, when it is read, never while the picker draws), the game's title logo, and its HOME Menu details. Read once,
 * when the game is set up or the first time the picker sees it, and kept in files/emblem/backdrop/&lt;title&gt;.
 * Nothing of any game comes with the app.
 *
 * <p>Holds no pictures itself: the picker owns the bitmaps it loads and lets them go when a game starts.
 */
final class Backdrop {
    static { System.loadLibrary("zakuro_android"); }
    private Backdrop() { }

    private static final String TAG = "EmblemDS";
    /** Written once the game was read, found or not: a game without a known backdrop isn't read again. */
    private static final String DONE = "read";

    /** Null when the game was read, else why not. */
    private static native String nativeExtract(String rom, String backdrop, String logo, String info);

    /** Titles being read right now, so a picker that resumes again doesn't start a second read. */
    private static final Set<String> reading = new HashSet<>();

    private static File folder(Context c, String id) { return new File(c.getFilesDir(), "emblem/backdrop/" + id); }

    static boolean extracted(Context c, String id) { return new File(folder(c, id), DONE).isFile(); }

    /**
     * Reads the game's pictures unless that was done (or is being done): blocking, off the main thread. Null when
     * they are there now, else why not (logged).
     */
    static String extract(Context c, String id) {
        synchronized (reading) {
            if (extracted(c, id)) return null;
            if (!reading.add(id)) return "already being read";
        }
        try {
            File version = EmblemGames.version(c, id);
            File rom = version == null ? null : new File(version, "game/game.3ds");
            if (rom == null || !rom.isFile()) return log(id, "no game file");
            File folder = folder(c, id);
            if (!folder.isDirectory() && !folder.mkdirs()) return log(id, "can't make " + folder);
            String problem = nativeExtract(rom.getPath(), new File(folder, "backdrop.bin").getPath(),
                    new File(folder, "logo.bin").getPath(), new File(folder, "info.txt").getPath());
            if (problem != null) return log(id, problem);
            Files.write(new File(folder, DONE).toPath(), new byte[0]);
            return null;
        } catch (Exception e) {
            return log(id, e.toString());
        } finally {
            synchronized (reading) { reading.remove(id); }
        }
    }

    /** Reads the game's pictures again (after a new setup). Blocking, off the main thread. */
    static void refresh(Context c, String id) {
        synchronized (reading) { GameImport.remove(folder(c, id)); }
        extract(c, id);
    }

    private static String log(String id, String problem) {
        android.util.Log.w(TAG, "Backdrop of " + id + ": " + problem);
        return problem;
    }

    /** The blurred backdrop (about 200x120: shown stretched, it is soft anyway), or null. */
    static Bitmap backdrop(Context c, String id) { return read(new File(folder(c, id), "backdrop.bin")); }
    /** The game's title logo (light lettering with alpha), or null. */
    static Bitmap logo(Context c, String id) { return read(new File(folder(c, id), "logo.bin")); }

    /** The game's HOME Menu details: name, publisher, product (code), title (ID). Empty before it is read. */
    static Map<String, String> info(Context c, String id) {
        Map<String, String> info = new HashMap<>();
        File file = new File(folder(c, id), "info.txt");
        try {
            if (file.isFile() && file.length() < 4096) {
                for (String line : new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n")) {
                    int eq = line.indexOf('=');
                    if (eq > 0 && eq < line.length() - 1) info.put(line.substring(0, eq), line.substring(eq + 1));
                }
            }
        } catch (Exception e) {
            log(id, "info: " + e);
        }
        return info;
    }

    private static Bitmap read(File file) {
        try {
            if (!file.isFile() || file.length() > 8L << 20) return null;
            return Logo.decode(Files.readAllBytes(file.toPath()));
        } catch (Exception e) {
            log(file.getName(), e.toString());
            return null;
        }
    }
}
