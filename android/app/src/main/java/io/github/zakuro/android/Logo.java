package io.github.zakuro.android;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * The game's "Fire Emblem Awakening" wordmark for the menu's header. It is read from the player's own game file (the
 * title screen's picture) the first time and kept in the app's files, so nothing of the game is shipped with the app.
 */
final class Logo {
    static { System.loadLibrary("zakuro_android"); }
    private Logo() { }

    /** Null when the game's file can't be read: the header then shows the name alone. Call off the main thread. */
    static Bitmap load(Context c, String id) {
        try {
            File version = GameImport.active(c, id);
            File rom = new File(version, "game/game.3ds");
            if (!rom.isFile()) return null;
            File cache = new File(c.getFilesDir(), "exalt/title-logo-" + id + ".bin");
            if (!cache.isFile()) {
                File parent = cache.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) return null;
                File part = new File(parent, cache.getName() + ".part");
                String error = nativeExtract(rom.getPath(), part.getPath());
                if (error != null) { android.util.Log.w("Zakuro", "The title logo: " + error); part.delete(); return null; }
                Files.move(part.toPath(), cache.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return decode(Files.readAllBytes(cache.toPath()));
        } catch (Exception e) {
            android.util.Log.w("Zakuro", "The title logo", e);
            return null;
        }
    }

    /** Width and height (little endian), then RGBA bytes. */
    static Bitmap decode(byte[] data) {
        if (data.length < 8) return null;
        ByteBuffer in = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int w = in.getInt(), h = in.getInt();
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096 || data.length != 8 + (long) w * h * 4) return null;
        int[] argb = new int[w * h];
        for (int i = 0; i < argb.length; i++) {
            int r = data[8 + i * 4] & 255, g = data[9 + i * 4] & 255, b = data[10 + i * 4] & 255, a = data[11 + i * 4] & 255;
            argb[i] = a << 24 | r << 16 | g << 8 | b;
        }
        return Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888);
    }

    /** Null when the picture was written, else what went wrong. */
    private static native String nativeExtract(String rom, String out);
}
