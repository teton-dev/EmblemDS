package io.github.zakuro.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * A game's cartridge art for the picker, from the player's own game file (crates/zakuro-android/src/cart_art.rs): its
 * HOME Menu icon and the picture from its HOME Menu banner (the game's logo where the banner has one). Read once,
 * when the game is set up or the first time the picker shows it, and kept in files/emblem/art/&lt;title&gt;. Also
 * paints the cart's label from them: nothing of any game comes with the app, so a game that isn't set up gets a
 * label with just its name.
 */
final class CartArt {
    static { System.loadLibrary("zakuro_android"); }
    private CartArt() { }

    private static native String nativeExtract(String rom, String icon, String banner);

    private static File folder(Context c, String id) { return new File(c.getFilesDir(), "emblem/art/" + id); }

    /** Reads the art from the installed game again (after a new setup). Call off the main thread. */
    static void refresh(Context c, String id) {
        File folder = folder(c, id);
        GameImport.remove(folder);
        String problem = extract(c, id);
        if (problem != null) android.util.Log.w("EmblemDS", "Cart art of " + id + ": " + problem);
    }

    /** Null when written; else why not (logged by the caller). Call off the main thread. */
    static String extract(Context c, String id) {
        File version = EmblemGames.version(c, id);
        if (version == null) return "not installed";
        File rom = new File(version, "game/game.3ds");
        if (!rom.isFile()) return "no game file";
        File folder = folder(c, id);
        if (!folder.isDirectory() && !folder.mkdirs()) return "can't make " + folder;
        return nativeExtract(rom.getPath(), new File(folder, "icon.bin").getPath(), new File(folder, "banner.bin").getPath());
    }

    /** The game's icon (48x48), or null before it is read. */
    static Bitmap icon(Context c, String id) { return read(new File(folder(c, id), "icon.bin")); }
    /** The picture from the game's banner, or null (none, or not read yet). */
    static Bitmap banner(Context c, String id) { return read(new File(folder(c, id), "banner.bin")); }
    /** The game's logo from its banner when the banner has one (a picture with transparency, as Echoes'), else null. */
    static Bitmap logo(Context c, String id) {
        Bitmap banner = banner(c, id);
        return banner != null && banner.hasAlpha() && !opaque(banner) ? banner : null;
    }
    static boolean extracted(Context c, String id) { return new File(folder(c, id), "icon.bin").isFile(); }

    /** w, h (little endian), RGBA. */
    private static Bitmap read(File file) {
        try {
            if (!file.isFile() || file.length() > 16L << 20) return null;
            ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(file.toPath())).order(ByteOrder.LITTLE_ENDIAN);
            int w = b.getInt(), h = b.getInt();
            if (w <= 0 || h <= 0 || w > 2048 || h > 2048 || b.remaining() < (long) w * h * 4) return null;
            int[] pixels = new int[w * h];
            for (int i = 0; i < pixels.length; i++) {
                int r = b.get() & 255, g = b.get() & 255, bl = b.get() & 255, a = b.get() & 255;
                pixels[i] = a << 24 | r << 16 | g << 8 | bl;
            }
            return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            android.util.Log.w("EmblemDS", "Cart art " + file, e);
            return null;
        }
    }

    // ---- the label ----

    static final int LABEL_WIDTH = 512;
    private static final int PAPER = 0xFFF0F0EC, INK = 0xFF1B2238, MUTED = 0xFF6B7287;

    /**
     * The label, as a real one is laid out: a header strip, the game's logo large in the middle, its icon and the
     * cartridge's code along the bottom. aspect is the sticker's width over its height. Without art (not set up)
     * the game's name stands in for the logo.
     */
    static Bitmap label(Context c, EmblemGames.Entry game, String id, float aspect) {
        int w = LABEL_WIDTH, h = Math.round(LABEL_WIDTH / aspect);
        Bitmap label = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(label);
        canvas.drawColor(PAPER);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        // header: the app's name, a rule under it
        float header = h * 0.13f;
        paint.setColor(INK);
        paint.setTypeface(Typeface.create("sans-serif-black", Typeface.ITALIC));
        paint.setTextSize(header * 0.55f);
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("EmblemDS", w * 0.06f, header * 0.72f, paint);
        paint.setStrokeWidth(Math.max(2f, h * 0.006f));
        paint.setColor(0xFFC9A54E);
        canvas.drawLine(w * 0.05f, header, w * 0.95f, header, paint);

        Bitmap icon = id == null ? null : icon(c, id);
        Bitmap banner = id == null ? null : banner(c, id);
        RectF art = new RectF(w * 0.07f, header + h * 0.05f, w * 0.93f, h * 0.76f);
        if (banner != null) drawLogo(canvas, banner, art, paint);
        else {
            // the name, as large as fits on up to three lines
            paint.setColor(INK);
            paint.setTypeface(Typeface.create("serif", Typeface.BOLD));
            paint.setTextAlign(Paint.Align.CENTER);
            String[] lines = game.name.replace(": ", ":\n").replace("Fire Emblem ", "Fire Emblem\n").split("\n");
            float size = art.height() / (lines.length + 0.6f);
            paint.setTextSize(size);
            for (String line : lines) size = Math.min(size, size * art.width() / Math.max(1f, paint.measureText(line)));
            paint.setTextSize(size);
            float y = art.centerY() - (lines.length - 1) * size * 0.6f;
            for (String line : lines) { canvas.drawText(line, art.centerX(), y - (paint.ascent() + paint.descent()) / 2, paint); y += size * 1.2f; }
        }

        // bottom: the icon in a frame on the left, the cart's code on the right
        float side = h * 0.17f, left = w * 0.06f, top = h * 0.79f;
        if (icon != null) {
            Paint pixels = new Paint(); pixels.setFilterBitmap(false);
            canvas.drawBitmap(icon, null, new RectF(left, top, left + side, top + side), pixels);
            paint.setStyle(Paint.Style.STROKE); paint.setColor(0x33000000); paint.setStrokeWidth(2f);
            canvas.drawRect(left, top, left + side, top + side, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        paint.setColor(INK);
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setTextSize(h * 0.055f);
        paint.setLetterSpacing(0.08f);
        canvas.drawText(game.code.replace("CTR-P-", "CTR-") + "-USA", w * 0.94f, h * 0.93f, paint);
        paint.setLetterSpacing(0f);
        if (id == null) {
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setColor(MUTED);
            paint.setTextSize(h * 0.045f);
            canvas.drawText("Not set up", w * 0.94f, h * 0.85f, paint);
        }
        return label;
    }

    /**
     * The banner's picture in the rectangle, as large as fits. A logo with transparency is drawn as it is; an opaque
     * picture (Awakening's banner has the Brand, white on black) is drawn as ink, its brightness as coverage, so it
     * prints on the label rather than sitting on it as a dark square.
     */
    private static void drawLogo(Canvas canvas, Bitmap picture, RectF box, Paint paint) {
        float scale = Math.min(box.width() / picture.getWidth(), box.height() / picture.getHeight());
        float w = picture.getWidth() * scale, h = picture.getHeight() * scale;
        RectF to = new RectF(box.centerX() - w / 2, box.centerY() - h / 2, box.centerX() + w / 2, box.centerY() + h / 2);
        if (picture.hasAlpha() && !opaque(picture)) { canvas.drawBitmap(picture, null, to, paint); return; }
        int pw = picture.getWidth(), ph = picture.getHeight();
        int[] px = new int[pw * ph];
        picture.getPixels(px, 0, pw, 0, 0, pw, ph);
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int lum = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000;
            px[i] = lum << 24 | (INK & 0xFFFFFF);
        }
        canvas.drawBitmap(Bitmap.createBitmap(px, pw, ph, Bitmap.Config.ARGB_8888), null, to, paint);
    }

    private static boolean opaque(Bitmap b) {
        for (int y = 0; y < b.getHeight(); y += 4) for (int x = 0; x < b.getWidth(); x += 4) if (Color.alpha(b.getPixel(x, y)) < 250) return false;
        return true;
    }

    /** The back's code, mirrored as the model's texture has its stamp (the back is seen through the texture's mirror). */
    static Bitmap backCode(String code) {
        int w = 512, h = 96;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(b);
        canvas.scale(-1, 1, w / 2f, h / 2f);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xFF101012);
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(h * 0.62f);
        paint.setLetterSpacing(0.1f);
        String text = code.replace("CTR-P-", "");
        float width = paint.measureText(text);
        if (width > w * 0.95f) paint.setTextSize(paint.getTextSize() * w * 0.95f / width);
        canvas.drawText(text, w / 2f, h / 2f - (paint.ascent() + paint.descent()) / 2, paint);
        return b;
    }

}
