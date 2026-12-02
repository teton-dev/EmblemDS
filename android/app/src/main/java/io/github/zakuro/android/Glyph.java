package io.github.zakuro.android;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * The menu's icons: thin gold line drawings on a 24 unit grid inside a small diamond, after the game's own menus (blue and
 * gold, sharp and light). Drawn with paths, so they are sharp at any size and need no picture files.
 */
final class Glyph extends Drawable {
    enum Kind { APPLY, RESUME, QUICK_SAVE, QUICK_LOAD, SLOT_SAVE, SLOT_LOAD, EXPORT, IMPORT, MODS, GPU, SETTINGS, LOG, UPDATE, RESTART, SETUP, SWITCH, QUIT, CLOSE }

    private final Kind kind;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG), outline = new Paint(Paint.ANTI_ALIAS_FLAG);

    Glyph(Kind kind, int color, int frame) {
        this.kind = kind;
        line.setStyle(Paint.Style.STROKE); line.setStrokeCap(Paint.Cap.ROUND); line.setStrokeJoin(Paint.Join.ROUND); line.setColor(color);
        outline.setStyle(Paint.Style.STROKE); outline.setStrokeJoin(Paint.Join.ROUND); outline.setColor(frame);
    }

    @Override public void draw(Canvas c) {
        RectF b = new RectF(getBounds());
        float s = Math.min(b.width(), b.height());
        // the diamond the game puts behind its marks
        float m = s / 2, cx = b.centerX(), cy = b.centerY();
        outline.setStrokeWidth(Math.max(1f, s / 24f));
        Path d = new Path();
        d.moveTo(cx, cy - m + 1); d.lineTo(cx + m - 1, cy); d.lineTo(cx, cy + m - 1); d.lineTo(cx - m + 1, cy); d.close();
        if (kind != Kind.CLOSE) c.drawPath(d, outline);
        // the drawing sits in the diamond's inner square: 24 units across, scaled to about 60% of the icon
        float u = s * (kind == Kind.CLOSE ? 0.55f : 0.6f) / 24f;
        c.save();
        c.translate(cx - 12 * u, cy - 12 * u);
        c.scale(u, u);
        line.setStrokeWidth(1.7f);
        shape(c);
        c.restore();
    }

    private void p(Canvas c, Path path) { c.drawPath(path, line); }
    private Path path(float... xy) {
        Path p = new Path();
        p.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) p.lineTo(xy[i], xy[i + 1]);
        return p;
    }
    private void arrow(Canvas c, float x, float y0, float y1) {
        float tip = y1, dir = y1 > y0 ? -1 : 1;
        p(c, path(x, y0, x, y1));
        p(c, path(x - 4, tip + dir * 4, x, tip, x + 4, tip + dir * 4));
    }
    private void tray(Canvas c) { p(c, path(4, 15, 4, 20, 20, 20, 20, 15)); }
    private void circleArrow(Canvas c, boolean clockwise) {
        RectF r = new RectF(4, 4, 20, 20);
        c.drawArc(r, clockwise ? -60 : 240, clockwise ? 300 : -300, false, line);
        if (clockwise) p(c, path(14.5f, 1.5f, 19.2f, 5f, 14.2f, 7.4f));
        else p(c, path(9.5f, 1.5f, 4.8f, 5f, 9.8f, 7.4f));
    }

    private void shape(Canvas c) {
        switch (kind) {
            case APPLY: circleArrow(c, true); p(c, path(9, 12.2f, 11.2f, 14.4f, 15.2f, 9.6f)); break;
            case RESUME: { Path t = path(8, 5, 18, 12, 8, 19); t.close(); p(c, t); break; }
            case QUICK_SAVE: arrow(c, 12, 4, 14); tray(c); break;
            case QUICK_LOAD: arrow(c, 12, 14, 4); tray(c); break;
            case SLOT_SAVE: case SLOT_LOAD: {
                // a book: the slot; the arrow says which way
                Path book = path(5, 4, 19, 4, 19, 20, 5, 20); book.close(); p(c, book);
                p(c, path(8, 4, 8, 20));
                if (kind == Kind.SLOT_SAVE) arrow(c, 13.5f, 7.5f, 16.5f); else arrow(c, 13.5f, 16.5f, 7.5f);
                break;
            }
            case EXPORT: p(c, path(9, 8, 4, 8, 4, 20, 20, 20, 20, 8, 15, 8)); arrow(c, 12, 15, 3.5f); break;
            case IMPORT: p(c, path(9, 8, 4, 8, 4, 20, 20, 20, 20, 8, 15, 8)); arrow(c, 12, 3.5f, 15); break;
            case MODS: {
                // three stacked diamonds: layers
                for (int i = 0; i < 3; i++) {
                    float y = 6 + i * 5f;
                    p(c, path(12, y - 3.5f, 20, y, 12, y + 3.5f, 4, y, 12, y - 3.5f));
                }
                break;
            }
            case GPU: {
                RectF chip = new RectF(7, 7, 17, 17);
                c.drawRoundRect(chip, 1.5f, 1.5f, line);
                for (int i = 0; i < 3; i++) {
                    float t = 9.5f + i * 2.5f;
                    p(c, path(t, 3.5f, t, 7)); p(c, path(t, 17, t, 20.5f));
                    p(c, path(3.5f, t, 7, t)); p(c, path(17, t, 20.5f, t));
                }
                break;
            }
            case SETTINGS: {
                c.drawCircle(12, 12, 3.2f, line);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
                    p(c, path(12 + cs * 6.2f, 12 + sn * 6.2f, 12 + cs * 9, 12 + sn * 9));
                }
                c.drawCircle(12, 12, 6.2f, line);
                break;
            }
            case LOG: {
                Path sheet = path(6, 3.5f, 14.5f, 3.5f, 18.5f, 7.5f, 18.5f, 20.5f, 6, 20.5f); sheet.close(); p(c, sheet);
                p(c, path(14.5f, 3.5f, 14.5f, 7.5f, 18.5f, 7.5f));
                p(c, path(9, 12, 15.5f, 12)); p(c, path(9, 15, 15.5f, 15)); p(c, path(9, 18, 13, 18));
                break;
            }
            case UPDATE: c.drawCircle(12, 12, 8.5f, line); arrow(c, 12, 7, 16.5f); break;
            case RESTART: circleArrow(c, false); break;
            case SETUP: {
                // a house: the start screen
                p(c, path(3.5f, 11.5f, 12, 4, 20.5f, 11.5f));
                p(c, path(6, 10, 6, 20, 18, 20, 18, 10));
                p(c, path(10, 20, 10, 14.5f, 14, 14.5f, 14, 20));
                break;
            }
            case SWITCH: {
                // two cartridges, one behind the other: the game picker
                p(c, path(9, 3.5f, 19.5f, 3.5f, 19.5f, 15, 17, 15));
                p(c, path(4.5f, 8.5f, 15, 8.5f, 15, 20.5f, 4.5f, 20.5f, 4.5f, 8.5f));
                p(c, path(7, 12, 12.5f, 12, 12.5f, 17, 7, 17, 7, 12));
                break;
            }
            case CLOSE: p(c, path(5, 5, 19, 19)); p(c, path(19, 5, 5, 19)); break;
            case QUIT: {
                c.drawArc(new RectF(4.5f, 4.5f, 19.5f, 19.5f), -50, 280, false, line);
                p(c, path(12, 3, 12, 11.5f));
                break;
            }
        }
    }

    @Override public void setAlpha(int alpha) { line.setAlpha(alpha); outline.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter f) { line.setColorFilter(f); outline.setColorFilter(f); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return -1; }
    @Override public int getIntrinsicHeight() { return -1; }
}
