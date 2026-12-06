package io.github.zakuro.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;

/**
 * The look of EmblemDS's front end (the game picker, both its screens, and a game's page): frosted glass over a
 * game's blurred backdrop. Every panel is a dark tint with a light sheen from the top, a fine bright edge and the
 * same corners; rows are lighter glass that turns gold when chosen. The in-game menu keeps its own look (Palette).
 *
 * <p>The glass is not a live blur: the backdrop behind it was blurred once when it was read (Backdrop), so a
 * panel over it only has to tint it. Nothing here costs anything per frame.
 */
final class Glass {
    private Glass() { }

    /** The ground when a game has no backdrop: Chrom's navy, deepening downward. */
    static final int GROUND_TOP = 0xFF17234A, GROUND_BOTTOM = 0xFF070B19;
    /** Over a backdrop, so that white text reads on any game's colours. */
    static final int SCRIM_TOP = 0x8C070A16, SCRIM_BOTTOM = 0xD9050812;
    static final int TINT = 0x66080C1E;
    static final int SHEEN_TOP = 0x2EFFFFFF, SHEEN_BOTTOM = 0x0AFFFFFF;
    static final int EDGE = 0x47FFFFFF;
    static final int ROW = 0x14FFFFFF, ROW_EDGE = 0x24FFFFFF;
    static final int CHOSEN = 0x3DE2B455, CHOSEN_EDGE = Exalt.GOLD;
    static final int DIM = 0x0AFFFFFF;
    static final int INK = Exalt.INK, MUTED = Exalt.MUTED, FAINT = 0xFF7A829C, GOLD = Exalt.GOLD;
    static final int PANEL_RADIUS = 22, ROW_RADIUS = 16, CHIP_RADIUS = 12;

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    private static GradientDrawable fill(Context c, int top, int bottom, int radius) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        g.setCornerRadius(dp(c, radius));
        return g;
    }

    private static GradientDrawable edge(Context c, int color, float width, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0);
        g.setCornerRadius(dp(c, radius));
        g.setStroke(Math.max(1, dp(c, width)), color);
        return g;
    }

    /** A pane of glass: tint, sheen, edge. */
    static Drawable panel(Context c) { return panel(c, PANEL_RADIUS); }

    static Drawable panel(Context c, int radius) {
        GradientDrawable tint = new GradientDrawable();
        tint.setColor(TINT);
        tint.setCornerRadius(dp(c, radius));
        return new LayerDrawable(new Drawable[]{tint, fill(c, SHEEN_TOP, SHEEN_BOTTOM, radius), edge(c, EDGE, 1.2f, radius)});
    }

    /** A row of a list on glass: lighter glass, gold glass with a gold edge when chosen (activated) or pressed. */
    static Drawable row(Context c, boolean enabled) {
        StateListDrawable states = new StateListDrawable();
        Drawable chosen = new LayerDrawable(new Drawable[]{fill(c, CHOSEN, 0x24E2B455, ROW_RADIUS), edge(c, CHOSEN_EDGE, 2f, ROW_RADIUS)});
        states.addState(new int[]{android.R.attr.state_activated}, chosen);
        states.addState(new int[]{android.R.attr.state_focused}, chosen);
        states.addState(new int[]{android.R.attr.state_pressed}, chosen);
        states.addState(new int[]{}, new LayerDrawable(new Drawable[]{
                fill(c, enabled ? ROW : DIM, enabled ? 0x08FFFFFF : 0x04FFFFFF, ROW_RADIUS), edge(c, ROW_EDGE, 1f, ROW_RADIUS)}));
        return states;
    }

    /** The main button of a page: solid gold, lighter with a white edge when focused. */
    static Drawable primary(Context c) {
        StateListDrawable states = new StateListDrawable();
        Drawable lit = new LayerDrawable(new Drawable[]{fill(c, 0xFFF5D58C, 0xFFE2B455, ROW_RADIUS), edge(c, 0xFFFFFFFF, 2f, ROW_RADIUS)});
        states.addState(new int[]{android.R.attr.state_focused}, lit);
        states.addState(new int[]{android.R.attr.state_pressed}, lit);
        states.addState(new int[]{}, fill(c, 0xFFEBC36A, 0xFFD3A445, ROW_RADIUS));
        return states;
    }

    /** A small pill of glass (a fact about a game: "16:9", "On microSD card"). */
    static TextView chip(Context c, String text, boolean gold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTextColor(gold ? GOLD : INK);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setSingleLine(true);
        t.setPadding(dp(c, 12), dp(c, 5), dp(c, 12), dp(c, 5));
        t.setBackground(new LayerDrawable(new Drawable[]{
                fill(c, gold ? 0x26E2B455 : 0x1FFFFFFF, gold ? 0x14E2B455 : 0x0DFFFFFF, CHIP_RADIUS),
                edge(c, gold ? 0x8CE2B455 : 0x38FFFFFF, 1f, CHIP_RADIUS)}));
        return t;
    }

    /** A small gold heading in capitals with wide spacing. */
    static TextView heading(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text.toUpperCase(java.util.Locale.ROOT));
        t.setTextColor(GOLD);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.16f);
        return t;
    }

    /** The app's name as a heading, followed by its version, smaller and muted ("EMBLEMDS  v1.1.0"). */
    static TextView brand(Context c) {
        TextView t = heading(c, "EmblemDS");
        String name = t.getText().toString(), version = "  v" + ExaltUpdater.currentVersion(c);
        android.text.SpannableString s = new android.text.SpannableString(name + version);
        int end = s.length();
        s.setSpan(new android.text.style.ForegroundColorSpan(MUTED), name.length(), end, 0);
        s.setSpan(new android.text.style.StyleSpan(Typeface.NORMAL), name.length(), end, 0);
        t.setText(s);
        return t;
    }

    static TextView text(Context c, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        return t;
    }

    /**
     * The ground behind the glass: a game's blurred backdrop scaled to cover the view (cut to its shape) under a
     * scrim, or the plain navy without one. Draws one bitmap and one gradient: as cheap as a plain background.
     */
    static final class Ground extends Drawable {
        private final Paint picture = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final Paint shade = new Paint(Paint.DITHER_FLAG);
        private final Matrix matrix = new Matrix();
        private Bitmap backdrop;
        private float scrim = 1f;

        /** The backdrop to show (null: the navy). The caller owns the bitmap and lets it go. */
        void set(Bitmap backdrop) { this.backdrop = backdrop; shaders(); invalidateSelf(); }

        /** How dark the scrim is, 0..1 (1: normal). */
        void scrim(float amount) { scrim = amount; shaders(); invalidateSelf(); }

        @Override protected void onBoundsChange(android.graphics.Rect b) { shaders(); }

        private void shaders() {
            android.graphics.Rect b = getBounds();
            if (b.isEmpty()) return;
            shade.setShader(backdrop == null
                    ? new LinearGradient(0, b.top, 0, b.bottom, GROUND_TOP, GROUND_BOTTOM, Shader.TileMode.CLAMP)
                    : new LinearGradient(0, b.top, 0, b.bottom, scale(SCRIM_TOP, scrim), scale(SCRIM_BOTTOM, scrim), Shader.TileMode.CLAMP));
        }

        private static int scale(int argb, float amount) {
            return Color.argb(Math.round(Math.min(255, Color.alpha(argb) * amount)), Color.red(argb), Color.green(argb), Color.blue(argb));
        }

        @Override public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.isEmpty()) return;
            Bitmap shown = backdrop;
            if (shown != null && !shown.isRecycled()) {
                float s = Math.max((float) b.width() / shown.getWidth(), (float) b.height() / shown.getHeight());
                matrix.setScale(s, s);
                matrix.postTranslate(b.left + (b.width() - shown.getWidth() * s) / 2, b.top + (b.height() - shown.getHeight() * s) / 2);
                canvas.drawBitmap(shown, matrix, picture);
            }
            canvas.drawRect(b, shade);
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }

    /** Fades a view's content in (a quick crossfade where the picker changes what it shows). */
    static void fadeIn(View v) {
        v.setAlpha(0f);
        v.animate().alpha(1f).setDuration(220).start();
    }
}
