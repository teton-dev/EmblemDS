package io.github.zakuro.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * The game picker's showcase, on the top screen of a device with two (GamePicker): the pointed-at game's blurred
 * backdrop filling the screen, its title logo large in the middle and, on a pane of glass below it, what the game
 * is: its name and publisher from its own HOME Menu data, its cartridge code, where its files are and what EmblemDS
 * adds to it. A game that isn't set up shows its name instead of a logo, on the plain ground.
 *
 * <p>Built once; {@link #show} changes what it shows (the backdrop crossfades). It holds the bitmaps it is given only
 * while it shows them: the picker owns and releases them.
 */
final class Showcase extends FrameLayout {
    /** Shown.place for a game whose files are on internal storage (not shown as a fact). */
    static final String INTERNAL = "Internal storage";
    /** What the showcase shows for a game. */
    static final class Shown {
        final EmblemGames.Entry game;
        final String id;
        final Bitmap backdrop, logo;
        final String name, publisher, product, place;
        final boolean failed, hdTextures, hdMovies;

        Shown(EmblemGames.Entry game, String id, Bitmap backdrop, Bitmap logo, String name, String publisher, String product, String place, boolean failed,
                boolean hdTextures, boolean hdMovies) {
            this.game = game; this.id = id; this.backdrop = backdrop; this.logo = logo; this.name = name; this.publisher = publisher;
            this.product = product; this.place = place; this.failed = failed; this.hdTextures = hdTextures; this.hdMovies = hdMovies;
        }
    }

    /** Two grounds: the last game's under, the shown one's over it (fading in after a change). */
    private final View[] grounds = new View[2];
    private final Glass.Ground[] groundArt = {new Glass.Ground(), new Glass.Ground()};
    private final ImageView logo;
    private final TextView title, name, publisher, legend;
    private final ChipFlow chips;
    private final TextView brand, clock;
    private Shown shown;

    Showcase(Context c) {
        super(c);
        for (int i = 0; i < 2; i++) {
            grounds[i] = new View(c);
            grounds[i].setBackground(groundArt[i]);
            addView(grounds[i], new LayoutParams(-1, -1));
        }

        LinearLayout column = new LinearLayout(c);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(32), dp(18), dp(32), dp(22));
        addView(column, new LayoutParams(-1, -1));

        // the strip along the top: the app's name, the time and the battery
        LinearLayout strip = new LinearLayout(c);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setBackground(Glass.panel(c, Glass.CHIP_RADIUS + 4));
        strip.setPadding(dp(18), dp(8), dp(18), dp(8));
        brand = Glass.brand(c);
        strip.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        clock = Glass.text(c, "", 15, Glass.INK, true);
        strip.addView(clock);
        column.addView(strip, new LinearLayout.LayoutParams(-1, -2));

        // the logo, or the name where there is none, in the space above the pane
        FrameLayout stage = new FrameLayout(c);
        logo = new ImageView(c);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setAdjustViewBounds(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        lp.setMargins(dp(40), dp(26), dp(40), dp(26));
        stage.addView(logo, lp);
        title = Glass.text(c, "", 38, Glass.INK, true);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        title.setGravity(Gravity.CENTER);
        title.setShadowLayer(dp(10), 0, dp(2), 0xCC000000);
        stage.addView(title, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        column.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        // the pane: name, publisher, facts, the buttons
        LinearLayout pane = new LinearLayout(c);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setBackground(Glass.panel(c));
        pane.setPadding(dp(24), dp(18), dp(24), dp(18));
        name = Glass.text(c, "", 24, Glass.INK, true);
        name.setSingleLine(true); name.setEllipsize(TextUtils.TruncateAt.END);
        pane.addView(name);
        publisher = Glass.text(c, "", 14, Glass.MUTED, false);
        publisher.setSingleLine(true); publisher.setEllipsize(TextUtils.TruncateAt.END);
        publisher.setPadding(0, dp(2), 0, 0);
        pane.addView(publisher);
        chips = new ChipFlow(c, dp(8), dp(8));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, -2);
        cp.topMargin = dp(14);
        pane.addView(chips, cp);
        legend = Glass.text(c, "", 13, Glass.MUTED, false);
        legend.setPadding(0, dp(14), 0, 0);
        pane.addView(legend);
        column.addView(pane, new LinearLayout.LayoutParams(-1, -2));
    }

    private int dp(float v) { return Glass.dp(getContext(), v); }

    /** The time and battery in the strip. */
    void status(String text) { clock.setText(text); }

    /** Shows a game (the same one again changes nothing). */
    void show(Shown next) {
        if (shown != null && shown.game == next.game && shown.id == next.id && shown.backdrop == next.backdrop && shown.logo == next.logo
                && TextUtils.equals(shown.place, next.place) && shown.failed == next.failed
                && shown.hdTextures == next.hdTextures && shown.hdMovies == next.hdMovies) return;
        boolean newGround = shown == null || shown.backdrop != next.backdrop;
        Shown previous = shown;
        shown = next;
        if (newGround) {
            // the ground under shows the last picture while the one over it fades in with the next
            Bitmap last = previous == null ? null : previous.backdrop;
            groundArt[0].set(last);
            groundArt[1].set(next.backdrop);
            grounds[1].animate().cancel();
            grounds[1].setAlpha(last == null && previous == null ? 1f : 0f);
            grounds[1].animate().alpha(1f).setDuration(260).withEndAction(() -> groundArt[0].set(null)).start();
        }
        logo.setImageBitmap(next.logo);
        logo.setVisibility(next.logo != null ? VISIBLE : GONE);
        title.setText(next.game.name.replace(": ", ":\n"));
        title.setVisibility(next.logo != null ? GONE : VISIBLE);
        Glass.fadeIn(next.logo != null ? logo : title);

        name.setText(next.name != null && !next.name.isEmpty() ? next.name : next.game.name);
        String by = next.publisher != null && !next.publisher.isEmpty() ? next.publisher : null;
        publisher.setText(next.id == null ? "Not set up: choose it to set it up from your own copy"
                : (by != null ? by + "  ·  " : "") + next.game.note);

        chips.removeAllViews();
        List<String[]> facts = new ArrayList<>();
        facts.add(new String[]{next.product != null && !next.product.isEmpty() ? next.product : next.game.code, ""});
        facts.add(new String[]{next.game.regionBadge(), ""});
        if (next.id == null) facts.add(new String[]{"Not set up", ""});
        else {
            // only what is worth a glance: trouble, and files away from internal storage
            if (next.failed) facts.add(new String[]{"Stopped last time", "gold"});
            if (next.place != null && !next.place.equals(INTERNAL)) facts.add(new String[]{next.place, "gold"});
            if (next.game.wide != null) facts.add(new String[]{"16:9", ""});
            if (next.game.combat.length > 0) facts.add(new String[]{"60 fps combat", ""});
            if (next.hdTextures) facts.add(new String[]{"HD textures", ""});
            if (next.hdMovies) facts.add(new String[]{"HD Movies", ""});
        }
        for (String[] fact : facts) {
            chips.addView(Glass.chip(getContext(), fact[0], !fact[1].isEmpty()));
        }
        legend.setText((next.id == null ? "A  Set up" : "A  Play") + "      ◀ ▶  Game      B  Close");
    }

    /** Lets go of the pictures (the picker is about to release them). */
    void clear() {
        for (Glass.Ground g : groundArt) g.set(null);
        for (View g : grounds) g.animate().cancel();
        logo.setImageDrawable(null);
        shown = null;
    }

    /** Chips left to right, wrapping to a new line instead of running off the screen. */
    private static final class ChipFlow extends android.view.ViewGroup {
        private final int hGap, vGap;

        ChipFlow(Context c, int hGap, int vGap) { super(c); this.hGap = hGap; this.vGap = vGap; }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec), x = 0, y = 0, line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View chip = getChildAt(i);
                chip.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
                if (x > 0 && x + chip.getMeasuredWidth() > width) { x = 0; y += line + vGap; line = 0; }
                x += chip.getMeasuredWidth() + hGap;
                line = Math.max(line, chip.getMeasuredHeight());
            }
            setMeasuredDimension(width, y + line);
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int width = r - l, x = 0, y = 0, line = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View chip = getChildAt(i);
                int w = chip.getMeasuredWidth(), h = chip.getMeasuredHeight();
                if (x > 0 && x + w > width) { x = 0; y += line + vGap; line = 0; }
                chip.layout(x, y, x + w, y + h);
                x += w + hGap;
                line = Math.max(line, h);
            }
        }
    }
}
