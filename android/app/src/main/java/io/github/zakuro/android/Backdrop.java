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
 * Where the game has an HD texture pack, what the pack draws in place of the backdrop and logo is kept beside them
 * (-hd), and shown while the game's HD textures are on. Read again when the pack changes. Nothing of any game comes
 * with the app.
 *
 * <p>Holds no pictures itself: the picker owns the bitmaps it loads and lets them go when a game starts.
 */
final class Backdrop {
    static { System.loadLibrary("zakuro_android"); }
    private Backdrop() { }

    private static final String TAG = "EmblemDS";
    /**
     * Written once the game was read, found or not (a game without a known backdrop isn't read again), holding the
     * stamp of what it was read from.
     */
    private static final String DONE = "read";

    /** Null when the game was read, else why not. textures: the game's texture pack folder, or "" without one. */
    private static native String nativeExtract(String rom, String backdrop, String logo, String info, String textures, String hdBackdrop, String hdLogo);

    /** Titles being read right now, so a picker that resumes again doesn't start a second read. */
    private static final Set<String> reading = new HashSet<>();

    private static File folder(Context c, String id) { return new File(c.getFilesDir(), "emblem/backdrop/" + id); }

    /** Whether the game was read (perhaps before its texture pack changed): its pictures can be shown. */
    static boolean extracted(Context c, String id) { return new File(folder(c, id), DONE).isFile(); }

    /** Whether the game was read as it is now: else it is read again. */
    static boolean current(Context c, String id) {
        try {
            File done = new File(folder(c, id), DONE);
            return done.isFile() && new String(Files.readAllBytes(done.toPath()), StandardCharsets.UTF_8).equals(stamp(c, id));
        } catch (Exception e) {
            log(id, "stamp: " + e);
            return false;
        }
    }

    /**
     * What a read is made from: the app (its install time: an update may read differently) and the game's texture
     * pack (its folder's time, which a pack imported or removed changes; 0 without one).
     */
    private static String stamp(Context c, String id) throws android.content.pm.PackageManager.NameNotFoundException {
        File textures = textures(c, id);
        long installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        return installed + " " + (textures == null ? 0 : textures.lastModified());
    }

    /** The game's texture pack folder, or null without one. */
    private static File textures(Context c, String id) {
        File version = EmblemGames.version(c, id);
        return GameSettings.hasTextures(version, id) ? new File(version, "data/mods/" + id + "/textures") : null;
    }

    /**
     * Reads the game's pictures unless that was done (or is being done): blocking, off the main thread. Null when
     * they are there now, else why not (logged).
     */
    static String extract(Context c, String id) {
        synchronized (reading) {
            if (current(c, id)) return null;
            if (!reading.add(id)) return "already being read";
        }
        try {
            File version = EmblemGames.version(c, id);
            File rom = version == null ? null : new File(version, "game/game.3ds");
            if (rom == null || !rom.isFile()) return log(id, "no game file");
            File folder = folder(c, id);
            if (!folder.isDirectory() && !folder.mkdirs()) return log(id, "can't make " + folder);
            // taken before reading: a pack that changes meanwhile is read next time
            String stamp = stamp(c, id);
            File textures = textures(c, id);
            String problem = nativeExtract(rom.getPath(), new File(folder, "backdrop.bin").getPath(),
                    new File(folder, "logo.bin").getPath(), new File(folder, "info.txt").getPath(),
                    textures == null ? "" : textures.getPath(), new File(folder, "backdrop-hd.bin").getPath(),
                    new File(folder, "logo-hd.bin").getPath());
            if (problem != null) return log(id, problem);
            Files.write(new File(folder, DONE).toPath(), stamp.getBytes(StandardCharsets.UTF_8));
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
    static Bitmap backdrop(Context c, String id) { return read(picture(c, id, "backdrop")); }
    /** The game's title logo (light lettering with alpha), or null. */
    static Bitmap logo(Context c, String id) { return read(picture(c, id, "logo")); }

    /** The texture pack's picture while the game draws its HD textures (as the game would), else the game's own. */
    private static File picture(Context c, String id, String name) {
        File folder = folder(c, id), hd = new File(folder, name + "-hd.bin");
        boolean on = hd.isFile() && textures(c, id) != null && GameSettings.from(GameSettings.preferences(c).getAll(), id).textures;
        return on ? hd : new File(folder, name + ".bin");
    }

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
