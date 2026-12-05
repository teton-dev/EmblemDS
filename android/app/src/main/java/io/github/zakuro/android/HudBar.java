package io.github.zakuro.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.view.View;

/**
 * ExaltDS's device HUD: a thin, semi-transparent bar on the bottom screen with the time on the left and the network and
 * battery on the right. Game places it (over the space the bottom screen leaves free, else along the bottom edge) and
 * calls {@link #update} once a second.
 */
final class HudBar extends View {
    static final float HEIGHT_DP = 22;

    private final float dp;
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ConnectivityManager connectivity;
    private String time = "", percent = "";
    private int battery = -1, wifiBars = -1;
    private boolean charging;
    private Network network = Network.NONE;

    private enum Network { NONE, WIFI, CELLULAR, WIRED, OTHER }

    HudBar(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        connectivity = c.getSystemService(ConnectivityManager.class);
        u = dp; textSp = 12 * c.getResources().getDisplayMetrics().scaledDensity;
        text.setColor(0xF2FFFFFF); text.setTextSize(textSp);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        line.setStyle(Paint.Style.STROKE); line.setColor(0xF2FFFFFF); line.setStrokeWidth(1.2f * dp); line.setStrokeCap(Paint.Cap.ROUND);
        fill.setColor(0xF2FFFFFF);
        edge.setStyle(Paint.Style.STROKE); edge.setColor(0xFF000000); edge.setStrokeWidth(1.6f * dp); edge.setStrokeJoin(Paint.Join.ROUND);
        setBackgroundColor(0x8C000000);
        setContentDescription("Time, network and battery");
    }

    /** the size of everything in the bar, in pixels per dp: 1 dp, or more where the screen leaves room (setScale) */
    private float u;
    private final float textSp;

    /** Draws the bar and its contents {@code scale} times their normal size (1 or more). */
    void setScale(float scale) {
        float next = dp * Math.max(1f, scale);
        if (next == u) return;
        u = next;
        text.setTextSize(textSp * Math.max(1f, scale));
        line.setStrokeWidth(1.2f * u); edge.setStrokeWidth(1.6f * u);
        requestLayout(); invalidate();
    }

    /** the size factor setScale chose (1 or more) */
    float scale() { return u / dp; }

    /** the bar's height in pixels at its current scale */
    int barHeight() { return Math.round(HEIGHT_DP * u); }

    /** the width its time takes on the left, at its widest, plus a gap, in pixels */
    float leftSide() { return 10 * u + text.measureText("00:00 PM") + 8 * u; }

    /** the width its network, battery and percentage take on the right, at their widest, plus a gap, in pixels */
    float rightSide() { return 10 * u + text.measureText("100%") + 5 * u + 20 * u + 10 * u + 14 * u + 8 * u; } // onDraw, drawBattery, drawNetwork

    /** Reads the network and takes the time and battery the game already has (level -1 when unknown). */
    void update(String time, int level, boolean charging) {
        this.time = time; this.battery = level; this.charging = charging;
        this.percent = level >= 0 ? level + "%" : "";
        readNetwork();
        invalidate();
    }

    private void readNetwork() {
        network = Network.NONE; wifiBars = -1;
        if (connectivity == null) return;
        try {
            NetworkCapabilities caps = connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
            if (caps == null) return;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                network = Network.WIFI;
                int rssi = caps.getSignalStrength(); // dBm; Integer.MIN_VALUE when not known
                wifiBars = rssi == Integer.MIN_VALUE ? 3 : rssi >= -60 ? 3 : rssi >= -70 ? 2 : rssi >= -80 ? 1 : 0;
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) network = Network.CELLULAR;
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) network = Network.WIRED;
            else network = Network.OTHER;
        } catch (SecurityException e) {
            network = Network.NONE; // without ACCESS_NETWORK_STATE: shown as offline rather than guessed
        }
    }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), barHeight());
    }

    @Override protected void onDraw(Canvas c) {
        float h = getHeight(), mid = h / 2, pad = 10 * u;
        float baseline = mid - (text.descent() + text.ascent()) / 2;
        c.drawText(time, pad, baseline, text);
        // from the right: battery percentage, battery, network
        float x = getWidth() - pad;
        if (!percent.isEmpty()) {
            x -= text.measureText(percent);
            c.drawText(percent, x, baseline, text);
            x -= 5 * u;
            x = drawBattery(c, x, mid);
            x -= 10 * u;
        }
        drawNetwork(c, x, mid);
    }

    /** A battery outline filled to the level, a bolt while charging; returns its left edge. */
    private float drawBattery(Canvas c, float right, float mid) {
        float w = 20 * u, h = 10 * u, cap = 2 * u;
        RectF body = new RectF(right - w, mid - h / 2, right - cap, mid + h / 2);
        c.drawRoundRect(body, 2 * u, 2 * u, line);
        c.drawRect(right - cap, mid - h / 5, right, mid + h / 5, fill);
        float inset = 2 * u, level = Math.max(0, Math.min(100, battery)) / 100f;
        int saved = fill.getColor();
        if (battery >= 0 && battery <= 15 && !charging) fill.setColor(0xFFFF6B6B);
        c.drawRect(body.left + inset, body.top + inset, body.left + inset + (body.width() - 2 * inset) * level, body.bottom - inset, fill);
        fill.setColor(saved);
        if (charging) {
            Path bolt = new Path();
            float cx = body.centerX(), t = body.top - 2 * u, b = body.bottom + 2 * u;
            bolt.moveTo(cx + 1.5f * u, t); bolt.lineTo(cx - 3 * u, mid + 0.5f * u); bolt.lineTo(cx, mid + 0.5f * u);
            bolt.lineTo(cx - 1.5f * u, b); bolt.lineTo(cx + 3 * u, mid - 0.5f * u); bolt.lineTo(cx, mid - 0.5f * u); bolt.close();
            c.drawPath(bolt, edge); // dark edge: the bolt shows over a full battery and an empty one
            c.drawPath(bolt, fill);
        }
        return right - w;
    }

    /** Wi-Fi arcs by signal, a cellular mark, a wired mark, or a struck-out mark when offline. */
    private void drawNetwork(Canvas c, float right, float mid) {
        float s = 14 * u, left = right - s, bottom = mid + s / 2 - 1 * u;
        switch (network) {
            case WIFI: {
                float cx = left + s / 2;
                c.drawCircle(cx, bottom - 0.5f * u, 1.4f * u, fill);
                for (int i = 1; i <= 3; i++) {
                    float r = i * 4 * u;
                    line.setAlpha(i <= wifiBars ? 242 : 80);
                    c.drawArc(new RectF(cx - r, bottom - r, cx + r, bottom + r), 225, 90, false, line);
                }
                line.setAlpha(242);
                break;
            }
            case CELLULAR:
                for (int i = 0; i < 4; i++) {
                    float bw = 2.4f * u, bx = left + i * 3.6f * u, top = bottom - (i + 1) * 2.8f * u;
                    c.drawRect(bx, top, bx + bw, bottom, fill);
                }
                break;
            case WIRED: case OTHER: {
                // two linked boxes: connected, not over Wi-Fi or a phone network
                float b = 4 * u;
                c.drawRect(left, mid - b, left + b * 1.6f, mid + b, line);
                c.drawRect(right - b * 1.6f, mid - b, right, mid + b, line);
                c.drawLine(left + b * 1.6f, mid, right - b * 1.6f, mid, line);
                break;
            }
            case NONE: {
                float cx = left + s / 2;
                line.setAlpha(110);
                for (int i = 1; i <= 3; i++) {
                    float r = i * 4 * u;
                    c.drawArc(new RectF(cx - r, bottom - r, cx + r, bottom + r), 225, 90, false, line);
                }
                line.setAlpha(242);
                c.drawLine(left + 1 * u, mid - s / 2 + 1 * u, right - 1 * u, mid + s / 2 - 1 * u, line);
                break;
            }
        }
    }
}
