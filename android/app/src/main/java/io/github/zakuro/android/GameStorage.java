package io.github.zakuro.android;

import android.content.Context;
import android.os.Environment;
import android.os.StatFs;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Where a set-up game's large files are: on internal storage, or in the app's own folder on a microSD card.
 *
 * <p>On the card each game has a folder, {@code <card>/games/<title ID>}, with up to four parts: {@code game} (the
 * game file), {@code dlc}, {@code mods} (its texture pack, HD movies and the mods in use) and {@code layers} (the
 * mods EmblemDS keeps, Exalt.layers). The game's folder on internal storage keeps a link to each part where the part
 * itself would be, so everything that reads them by path (the runtime, setup, the mod and texture imports) finds
 * them there unchanged. The game's code stays on internal storage, since a card can't hold a program that runs,
 * and so do its saves and save states, which are small and are written while it plays.
 *
 * <p>A card's folder in Android/data belongs to the app: only it can write there, no permission is needed, and
 * Android deletes it when the app is uninstalled, as it does the internal one.
 */
final class GameStorage {
    private GameStorage() { }

    enum Place { INTERNAL, CARD, CARD_MISSING }

    /** Added to a part's name while a move copies it; such a copy is incomplete and is deleted when found. */
    private static final String COPYING = ".emblem-copying";
    /** The internal part's name while a move switches it over; resolved when found (see recover). */
    private static final String SWITCHING = ".emblem-switching";

    static final String NO_CARD = "No microSD card is in this device.";
    static final String CARD_OUT = "This game's files are on a microSD card that isn't in the device. Put the card back in, then try again.";

    /**
     * One part of a game: its name in the game's folder on the card, and where it is on internal storage. grows: a
     * part EmblemDS adds to later (mods, layers), which goes to the card even while empty so what comes later lands there.
     */
    static final class Part {
        final String name; final File internal; final boolean grows;
        Part(String name, File internal, boolean grows) { this.name = name; this.internal = internal; this.grows = grows; }
    }

    private static List<Part> parts(Context c, String id, File version) {
        List<Part> parts = new ArrayList<>();
        parts.add(new Part("game", new File(version, "game"), false));
        parts.add(new Part("dlc", new File(version, "dlc"), false));
        parts.add(new Part("mods", new File(version, "data/mods"), true));
        parts.add(new Part("layers", Exalt.layers(c, id), true));
        return parts;
    }

    /** The games folder on the microSD card that is in, or null when none is (or it can't be written). */
    static File card(Context c) {
        File[] dirs = c.getExternalFilesDirs(null);
        if (dirs != null) for (File dir : dirs) {
            if (dir == null) continue;
            try {
                if (!Environment.isExternalStorageRemovable(dir) || !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(dir))) continue;
            } catch (IllegalArgumentException notAVolume) { continue; }
            return new File(dir, "games");
        }
        return null;
    }

    /** Free bytes on the card that is in (0 with none). */
    static long cardFree(Context c) {
        File card = card(c);
        if (card == null) return 0;
        try { return new StatFs(card.getParentFile().getPath()).getAvailableBytes(); } catch (IllegalArgumentException e) { return 0; }
    }

    static long internalFree(Context c) { return new StatFs(c.getFilesDir().getPath()).getAvailableBytes(); }

    private static boolean isLink(File f) { return Files.isSymbolicLink(f.toPath()); }

    /** Where a link points (null if f isn't one). */
    private static File target(File f) {
        try { return isLink(f) ? Files.readSymbolicLink(f.toPath()).toFile() : null; } catch (IOException e) { return null; }
    }

    /** Where the set-up game's files are (by its game file). */
    static Place place(Context c, String id) {
        File version;
        try { version = GameImport.pointed(c, id); } catch (IOException e) { return Place.INTERNAL; }
        File game = new File(version, "game");
        File on = target(game);
        if (on == null) return Place.INTERNAL;
        return new File(on, "game.3ds").isFile() ? Place.CARD : Place.CARD_MISSING;
    }

    /** The game's folder on the card it is on, from its link (null when it is on internal storage). */
    static File cardFolder(File version) {
        File on = target(new File(version, "game"));
        return on == null ? null : on.getParentFile();
    }

    /** Called by GameImport.active when a game file is missing: whether that is because its card is out. */
    static boolean cardOut(File version) {
        File on = target(new File(version, "game"));
        return on != null && !on.isDirectory();
    }

    /** How much the game's movable files take (its parts wherever they are), in bytes. */
    static long size(Context c, String id) throws IOException {
        File version = GameImport.active(c, id);
        long total = 0;
        for (Part p : parts(c, id, version)) total += size(p.internal);
        return total;
    }

    private static long size(File f) {
        if (f.isDirectory()) {
            long total = 0;
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) total += size(k);
            return total;
        }
        return f.isFile() ? f.length() : 0;
    }

    // ---- moving ----

    interface Progress { void update(long done, long total); }

    /** Set to stop a move that is copying; it then cleans up and leaves the game where it was. */
    static volatile boolean stop;

    private static final Object MOVING = new Object();

    /**
     * Moves the game's parts to the card (toCard) or back to internal storage. Copies every part first, checking each
     * file's size and flushing it to the storage, and only then switches the parts over and deletes the old copies;
     * stopped or failed while copying, the game is left as it was. The game must not be running (the caller ends it).
     * Blocking: a worker thread.
     */
    static void move(Context c, String id, boolean toCard, Progress progress) throws Exception {
        synchronized (MOVING) {
            stop = false;
            File version = GameImport.active(c, id);
            List<Part> parts = parts(c, id, version);
            File folder;
            long free;
            if (toCard) {
                File card = card(c);
                if (card == null) throw new IOException(NO_CARD);
                folder = new File(card, id);
                free = cardFree(c);
            } else {
                folder = cardFolder(version);
                if (folder == null) return; // already on internal storage
                if (!folder.isDirectory()) throw new IOException(CARD_OUT);
                free = internalFree(c);
            }
            synchronized (GameImport.POINTER_LOCK) { recover(parts, folder); }
            moveParts(parts, folder, toCard, free, progress);
        }
    }

    /**
     * The move itself (move), given the game's parts, its folder on the card and the free space where they go. On the
     * card each part is linked from where it was on internal storage.
     */
    static void moveParts(List<Part> parts, File folder, boolean toCard, long free, Progress progress) throws IOException {
        if (toCard) for (Part p : parts) if (p.grows && !isLink(p.internal)) GameImport.mkdir(p.internal);
        GameImport.mkdir(folder);
        List<Part> moving = new ArrayList<>();
        long total = 0;
        for (Part p : parts) {
            boolean onCard = isLink(p.internal);
            if (toCard ? (!onCard && p.internal.isDirectory()) : onCard) { moving.add(p); total += size(p.internal); }
        }
        if (total > Math.max(0, free - GameImport.margin(total)))
            throw new IOException(String.format(java.util.Locale.ROOT, "Moving needs %.1f GB free %s; it has %.1f GB.", (total + GameImport.margin(total)) / 1e9,
                    toCard ? "on the microSD card" : "on internal storage", free / 1e9));

        // 1. copy each part beside where it goes
        long[] done = {0};
        List<File> copies = new ArrayList<>();
        boolean copied = false;
        try {
            for (Part p : moving) {
                File copy = toCard ? new File(folder, p.name + COPYING) : new File(p.internal.getParentFile(), p.internal.getName() + COPYING);
                GameImport.remove(copy);
                copies.add(copy);
                copyTree(p.internal, copy, done, total, progress);
            }
            copied = true;
        } finally {
            if (!copied) for (File copy : copies) GameImport.remove(copy);
        }

        // 2. switch each part over: from here the copies are complete, so a crash is put right by recover
        synchronized (GameImport.POINTER_LOCK) {
            for (int i = 0; i < moving.size(); i++) {
                Part p = moving.get(i);
                File copy = copies.get(i), old = switching(p);
                rename(p.internal, old);
                if (toCard) {
                    File part = new File(folder, p.name);
                    GameImport.remove(part); // one a failed move left
                    rename(copy, part);
                    Files.createSymbolicLink(p.internal.toPath(), part.getAbsoluteFile().toPath());
                } else {
                    rename(copy, p.internal);
                }
            }
        }

        // 3. the old copies go
        for (Part p : moving) {
            File old = switching(p);
            File was = target(old);
            if (was != null) GameImport.remove(was);
            GameImport.remove(old);
        }
        String[] left = folder.list();
        if (!toCard && left != null && left.length == 0) folder.delete();
    }

    private static File switching(Part p) { return new File(p.internal.getParentFile(), p.internal.getName() + SWITCHING); }

    /**
     * Puts right what a move that stopped part way left (the app was closed or the device switched off): copies that
     * were never switched in are deleted; a part caught between its old place and its new one is finished (when its
     * new copy is in) or put back. folder: the game's folder on the card, or null.
     */
    static void recover(List<Part> parts, File folder) throws IOException {
        for (Part p : parts) {
            GameImport.remove(new File(p.internal.getParentFile(), p.internal.getName() + COPYING));
            File old = switching(p);
            if (!Files.exists(old.toPath(), LinkOption.NOFOLLOW_LINKS)) continue;
            if (!Files.exists(p.internal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                // switched out but nothing switched in: the old one is still whole
                rename(old, p.internal);
                continue;
            }
            // the new one is in: the old copy goes (on the card, when the part came back to internal storage)
            File was = target(old);
            if (was != null && !isLink(p.internal)) GameImport.remove(was);
            GameImport.remove(old);
        }
        String[] names = folder == null ? null : folder.list();
        if (names != null) for (String name : names) if (name.endsWith(COPYING)) GameImport.remove(new File(folder, name));
    }

    /** Within one storage: the move is a rename, all or nothing. */
    private static void rename(File from, File to) throws IOException {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    /** Copies a part, links inside it followed (a copy of what they point to), each file checked and flushed. */
    private static void copyTree(File from, File to, long[] done, long total, Progress progress) throws IOException {
        if (from.isDirectory()) {
            GameImport.mkdir(to);
            File[] kids = from.listFiles();
            if (kids == null) throw new IOException("Can't read " + from.getName());
            for (File k : kids) copyTree(k, new File(to, k.getName()), done, total, progress);
            return;
        }
        if (!from.isFile()) return;
        long length = from.length();
        try (FileInputStream in = new FileInputStream(from); FileOutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[1 << 20];
            long last = 0;
            for (int n; (n = in.read(buffer)) > 0; ) {
                if (stop) throw new InterruptedIOException("Stopped. The game's files are where they were.");
                out.write(buffer, 0, n);
                done[0] += n;
                long now = System.nanoTime();
                if (progress != null && now - last > 250_000_000L) { last = now; progress.update(done[0], total); }
            }
            out.getFD().sync();
        } catch (IOException e) {
            throw new IOException(problem(e, from), e);
        }
        if (to.length() != length) throw new IOException("The copy of " + from.getName() + " came out a different size. Nothing was moved.");
    }

    /** What a failed copy means for the player. */
    private static String problem(IOException e, File file) {
        if (e instanceof InterruptedIOException) return e.getMessage();
        if (GameImport.outOfSpace(e)) return "Ran out of space while copying. Nothing was moved.";
        if (tooLarge(e)) return TOO_LARGE + " Nothing was moved.";
        return "Copying " + file.getName() + " failed (" + e.getMessage() + "). Nothing was moved.";
    }

    static final String TOO_LARGE = "A file of this game is larger than 4 GB, which this microSD card (formatted FAT32) can't hold. Format the card as exFAT to keep the game on it.";

    /** Whether a write failed because the file is too large for the card's file system (FAT32: 4 GB). */
    static boolean tooLarge(Throwable e) {
        for (int i = 0; e != null && i < 8; i++, e = e.getCause()) {
            if (e instanceof ErrnoException && ((ErrnoException) e).errno == OsConstants.EFBIG) return true;
            String m = e.getMessage();
            if (m != null && (m.contains("EFBIG") || m.contains("File too large"))) return true;
        }
        return false;
    }
}
