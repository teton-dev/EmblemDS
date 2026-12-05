package io.github.zakuro.android;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Presentation;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;

/**
 * ExaltDS's in-game menu: a panel that slides in from the left (Back, or the controller's menu button), after Somniel's
 * sidebar. Plain Android views in a full-screen dialog over the game, which pauses while it is open.
 *
 * Live: the performance monitor. Saved at once and applied by "Apply and restart" (the game reads them at start): combat
 * frame rate, 16:9, feet, resolution, HD textures, mods and the GPU driver.
 */
final class Sidebar {
    static final int PICK_MOD = 0x5100, PICK_DRIVER = 0x5101, PICK_CODE = 0x5102, PICK_ZIP = 0x5103, EXPORT_SAVES = 0x5104, IMPORT_SAVES = 0x5105, PICK_VIDEO = 0x5106;
    private static final String[] PERF = {"Off", "FPS", "FPS + frame time", "FPS + frame time + temps"};

    private final Game game;
    private final String id;
    private final float dp;
    private Dialog dialog;
    private FrameLayout root;
    private View scrim;
    private LinearLayout panel, main, mods, drivers;
    private ScrollView scroll;
    private boolean open, handedOff, busy, movieImport;
    private GameSettings s;
    /** what this run started with, to tell which changes need a restart */
    private final String started;
    private boolean modsChanged;
    private Button apply;
    private TextView modsStatus, driverStatus;
    private Button rebuildRow;
    private LinearLayout modsList;

    Sidebar(Game game, String id) {
        this.game = game; this.id = id;
        dp = game.getResources().getDisplayMetrics().density;
        s = GameSettings.load(game, id);
        started = snapshot(s);
    }

    /** The settings that need a restart; the device HUD is live, so it is left out. */
    private static String snapshot(GameSettings s) {
        Object clock = s.values.get("device_hud");
        s.values.put("device_hud", true);
        String out = s.json() + "|" + s.resolution + "|" + s.textures + "|" + s.driver;
        if (clock == null) s.values.remove("device_hud"); else s.values.put("device_hud", clock);
        return out;
    }

    static final String NAGA_NOTICE = "You'll receive Naga's Tear the next time you enter the world map: Robin and Chrom "
            + "find it, and Recall Fate appears in the map menu during battles.\n\n"
            + "Naga's Tear is experimental. It needs a restart: choose Apply and restart.";

    private void notice(String title, String message) {
        AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle(title).setMessage(message)
                .setPositiveButton("OK", null).create();
        show(d); game.palette().dialog(d, false);
    }

    /** Download/exaltds_logs, for bug reports (LogExporter). Java only: works while the game is hung. */
    private void saveLog() {
        toast("Saving the log…");
        new Thread(() -> {
            try { LogExporter.toast(game, "Log saved to " + LogExporter.saveCurrent(game)); }
            catch (Exception e) { android.util.Log.e("Zakuro", "Saving the log", e); LogExporter.toast(game, "Could not save the log: " + e.getMessage()); }
        }, "ExaltDS log").start();
    }

    // ---- updates (ExaltUpdater) ----

    private void checkUpdate() {
        toast("Checking for updates…");
        new Thread(() -> {
            String error = null;
            ExaltUpdater.Release r = null;
            try { r = ExaltUpdater.latest(game); } catch (Exception e) { error = e.getMessage(); }
            ExaltUpdater.Release release = r;
            String failed = error;
            game.runOnUiThread(() -> {
                if (failed != null) { toast("Could not check: " + failed); return; }
                String current = ExaltUpdater.currentVersion(game);
                if (!ExaltUpdater.newer(release.tag, current)) { toast("EmblemDS " + current + " is the latest version."); return; }
                String notes = release.notes == null ? "" : release.notes.trim();
                if (notes.length() > 600) notes = notes.substring(0, 600) + "…";
                AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle("EmblemDS " + release.tag + " is available")
                        .setMessage((notes.isEmpty() ? "" : notes + "\n\n") + String.format(Locale.ROOT, "Download %.0f MB and install it? Your game, saves and settings stay.", release.size / 1048576.0))
                        .setPositiveButton("Update", (x, w) -> update(release)).setNegativeButton("Not now", null).create();
                show(d); game.palette().dialog(d, false);
            });
        }, "exalt-update-check").start();
    }

    private void update(ExaltUpdater.Release release) {
        if (!ExaltUpdater.canInstall(game)) {
            toast("Allow EmblemDS to install apps, then choose Check for updates again.");
            ExaltUpdater.openInstallSettings(game);
            return;
        }
        new Thread(() -> {
            try {
                java.io.File apk = ExaltUpdater.download(game, release, m -> game.runOnUiThread(() -> toast(m)));
                game.runOnUiThread(() -> toast("Installing " + release.tag + "… EmblemDS closes when it is done."));
                ExaltUpdater.install(game, apk, error -> game.runOnUiThread(() -> { if (error != null) toast("The update was not installed: " + error); }));
            } catch (Exception e) {
                game.runOnUiThread(() -> toast("The update failed: " + e.getMessage()));
            }
        }, "exalt-update").start();
    }
    private int px(float v) { return Math.round(v * dp); }
    boolean isOpen() { return open; }
    /** a picker is up: the menu's window may go while the game's activity is stopped */
    private boolean picking;

    // ---- open and close ----

    void open() {
        if (open || game.isFinishing()) return;
        open = true; handedOff = false;
        s = GameSettings.load(game, id);
        game.command(Game.PAUSE);
        build();
        showDialog();
        panel.setTranslationX(-panelWidth());
        panel.animate().translationX(0).setDuration(180).setListener(null).start();
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(180).start();
        show(main);
    }

    /** Puts the built menu in a window of its own: on the bottom screen when there is one, else over the game. */
    private void showDialog() {
        if (root.getParent() instanceof ViewGroup) ((ViewGroup) root.getParent()).removeView(root);
        dialog = newDialog();
        try { prepare(dialog).show(); }
        catch (WindowManager.InvalidDisplayException refused) {
            android.util.Log.w("Zakuro", "The bottom screen refused the menu", refused);
            if (root.getParent() instanceof ViewGroup) ((ViewGroup) root.getParent()).removeView(root);
            dialog = new Dialog(game, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            prepare(dialog).show();
        }
        Window w = dialog.getWindow();
        w.setDecorFitsSystemWindows(false);
        if (w.getInsetsController() != null) {
            w.getInsetsController().hide(WindowInsets.Type.systemBars());
            w.getInsetsController().setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    private Dialog prepare(Dialog d) {
        d.setContentView(root);
        d.setOnKeyListener((x, code, e) -> key(code, e));
        // a picker on the main screen stops the game's activity, which takes the menu's window with it: the game stays paused, result() puts the menu back
        d.setOnDismissListener(x -> { dialog = null; if (open && !picking) { open = false; if (!handedOff) game.command(Game.RESUME); } });
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setLayout(-1, -1);
        w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        if (d instanceof Presentation) w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        w.getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        return d;
    }

    /** Starts a picker (on the main screen); the menu comes back when its result arrives. */
    private void launch(Intent intent, int request) {
        picking = true;
        try { game.startActivityForResult(intent, request); }
        catch (RuntimeException e) { picking = false; throw e; }
    }

    /** The display of the bottom screen on a dual-screen device, where the menu goes so that it is within reach; null on one screen. */
    private Display bottom() { return game.bottomDisplay(); }

    private Dialog newDialog() {
        int theme = android.R.style.Theme_Translucent_NoTitleBar_Fullscreen;
        Display display = bottom();
        if (display != null) {
            Presentation presentation = new Presentation(game, display, theme);
            // a window of the second display; show() falls back to the main screen when the display refuses it
            return presentation;
        }
        return new Dialog(game, theme);
    }

    /** The panel is a strip of the main screen, and the whole bottom screen when the menu is there. */
    private int panelWidth() {
        Display display = bottom();
        if (display == null) return px(360);
        android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
        display.getRealMetrics(metrics);
        return metrics.widthPixels;
    }

    /**
     * Shows a dialog the menu opened. Made from the menu's window on the bottom screen, it has to be a window of that
     * kind (a presentation, type 2037 as WindowManager defines it): an ordinary dialog's window is refused there. Like
     * the menu's, it takes no input focus there (see onKey).
     */
    private void show(Dialog d) {
        if (dialog instanceof Presentation) {
            d.getWindow().setType(TYPE_PRESENTATION);
            d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            child = d;
        }
        d.show();
    }

    /** the dialog the menu opened on the bottom screen, which gets the keys while it shows */
    private Dialog child;

    /**
     * Keys for the menu on the bottom screen, which Game passes on. The menu's windows there take no input focus: a
     * focusable window that is touched makes the bottom screen the one keys go to, and it stays so after the menu closes,
     * so the controller and Back would reach the bottom screen's own app instead of the game. Without focus, the
     * framework moves no focus between rows either; this does. On one screen the menu's window has the keys itself.
     */
    boolean onKey(KeyEvent e) {
        if (!open || !(dialog instanceof Presentation)) return false;
        int code = e.getKeyCode();
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        if (child != null && child.isShowing()) {
            View tree = child.getWindow().getDecorView();
            // as Back on a focused dialog: a dialog made not cancelable keeps it
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) { if (up) child.onBackPressed(); return true; }
            return navigate(tree, e);
        }
        child = null;
        if (code == KeyEvent.KEYCODE_BUTTON_A) return navigate(root, e);
        if (key(code, e)) return true;
        return navigate(root, e);
    }

    /** Hands a key to the focused view of a window that has no input focus; moves the focus on the d-pad. */
    private boolean navigate(View tree, KeyEvent e) {
        View focused = tree.findFocus();
        int code = e.getKeyCode();
        // A confirms like the d-pad's centre (a list's item, a button, a check box)
        KeyEvent sent = code == KeyEvent.KEYCODE_BUTTON_A
                ? new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER, e.getRepeatCount(), e.getMetaState())
                : e;
        if (focused != null && tree.dispatchKeyEvent(sent)) return true;
        int direction;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: direction = View.FOCUS_UP; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: direction = View.FOCUS_DOWN; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: direction = View.FOCUS_LEFT; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: direction = View.FOCUS_RIGHT; break;
            default: return code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        View next = focused == null ? null : focused.focusSearch(direction);
        if (next != null) next.requestFocusFromTouch();
        else if (focused == null) tree.requestFocus(View.FOCUS_DOWN);
        return true;
    }

    private static final int TYPE_PRESENTATION = 2037; // WindowManager.LayoutParams.TYPE_PRESENTATION, which is not in the SDK

    /** What dialogs the menu opens are made from: its own window's context, so that they appear on the screen it is on. */
    private android.content.Context ui() { return dialog != null ? dialog.getContext() : game; }

    void dismissNow() { if (dialog != null) { handedOff = true; dialog.dismiss(); } }

    /** Closes the panel; the game resumes unless an action hands the pause to a dialog of its own. */
    void close() { close(false); }
    private void close(boolean handOff) {
        if (!open || dialog == null) return;
        handedOff = handOff;
        Dialog d = dialog;
        scrim.animate().alpha(0f).setDuration(140).start();
        panel.animate().translationX(-panelWidth()).setDuration(140).setListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) { d.dismiss(); }
        }).start();
    }

    private boolean key(int code, KeyEvent e) {
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) { if (up) back(); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_MODE || code == KeyEvent.KEYCODE_BUTTON_START || code == KeyEvent.KEYCODE_BUTTON_THUMBR) { if (up) close(); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_A) {
            View f = dialog == null ? null : dialog.getCurrentFocus();
            if (up && f != null) f.performClick();
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) {
            if (up) scroll.pageScroll(code == KeyEvent.KEYCODE_BUTTON_L1 ? View.FOCUS_UP : View.FOCUS_DOWN);
            return true;
        }
        return false;
    }

    private void back() { if (main.getVisibility() == View.VISIBLE) close(); else show(main); }

    private void show(LinearLayout page) {
        // back on the main page: rebuild it, so rows that depend on an import (feet, HD textures) are current
        if (page == main && main.getVisibility() != View.VISIBLE) { main.removeAllViews(); buildMain(); refreshApply(); }
        for (LinearLayout p : new LinearLayout[]{main, mods, drivers}) p.setVisibility(p == page ? View.VISIBLE : View.GONE);
        if (page == mods) refreshMods();
        if (page == drivers) refreshDrivers();
        scroll.scrollTo(0, 0);
        View first = null;
        for (int i = 0; i < page.getChildCount() && first == null; i++) {
            View v = page.getChildAt(i);
            if (v.getVisibility() == View.VISIBLE && v.isFocusable() && v.isEnabled()) first = v;
        }
        if (first != null) { View f = first; f.post(f::requestFocusFromTouch); } // the Thor stays in touch mode; plain requestFocus shows no ring
    }

    // ---- layout ----

    private void build() {
        // a swipe in from an edge closes the menu, as it opened it (the bottom screen has no system back gesture); watched, not swallowed
        EdgeSwipe swipe = new EdgeSwipe(dp, game::edgeSwipe);
        root = new FrameLayout(game) {
            @Override public boolean dispatchTouchEvent(MotionEvent e) { swipe.onTouch(e, getWidth()); return super.dispatchTouchEvent(e); }
        };
        scrim = new View(game);
        scrim.setBackgroundColor(0x99000000);
        scrim.setOnClickListener(v -> close());
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        panel = new LinearLayout(game);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{Exalt.PANEL_TOP, Exalt.PANEL_BOTTOM});
        float r = px(18);
        bg.setCornerRadii(new float[]{0, 0, r, r, r, r, 0, 0});
        panel.setBackground(bg);
        panel.setClipToOutline(true);
        panel.setClickable(true);
        root.addView(panel, new FrameLayout.LayoutParams(panelWidth(), -1, Gravity.START));

        TextView title = text("EmblemDS", 22, Exalt.INK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        String version = "";
        try { version = "  v" + game.getPackageManager().getPackageInfo(game.getPackageName(), 0).versionName; } catch (Exception ignored) { }
        String name = "EmblemDS";
        android.text.SpannableString ss = new android.text.SpannableString(name + version);
        // the version after the name, small and muted
        ss.setSpan(new android.text.style.RelativeSizeSpan(0.55f), name.length(), ss.length(), 0);
        ss.setSpan(new android.text.style.ForegroundColorSpan(Exalt.MUTED), name.length(), ss.length(), 0);
        ss.setSpan(new android.text.style.StyleSpan(Typeface.NORMAL), name.length(), ss.length(), 0);
        title.setText(ss);
        title.setPadding(0, 0, 0, 0);
        // the game's wordmark on the right, beside the X (read from the game's own file; absent until it is read, or where it can't be)
        ImageView logo = new ImageView(game);
        logo.setScaleType(ImageView.ScaleType.FIT_END);
        logo.setVisibility(View.GONE);
        logo.setContentDescription("Fire Emblem Awakening");
        LinearLayout head = new LinearLayout(game);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(px(20), px(14), px(60), px(4));
        head.addView(title);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(28), 1f);
        lp.setMargins(px(16), px(2), 0, 0); // a little below the name's centre, within the row
        head.addView(logo, lp);
        FrameLayout header = new FrameLayout(game);
        header.addView(head, new FrameLayout.LayoutParams(-1, -2));
        // closes the menu without a swipe
        ImageView x = new ImageView(game);
        x.setImageDrawable(new Glyph(Glyph.Kind.CLOSE, Exalt.INK, Exalt.GOLD_SOFT));
        x.setBackground(focusBg());
        x.setContentDescription("Close the menu");
        x.setOnClickListener(v -> close());
        x.setPadding(px(6), px(6), px(6), px(6));
        FrameLayout.LayoutParams xp = new FrameLayout.LayoutParams(px(44), px(44), Gravity.TOP | Gravity.END);
        xp.setMargins(0, px(10), px(10), 0);
        header.addView(x, xp);
        panel.addView(header, new LinearLayout.LayoutParams(-1, -2));
        new Thread(() -> {
            android.graphics.Bitmap found = EmblemGames.isAwakening(id) ? Logo.load(game, id) : CartArt.banner(game, id);
            // an opaque banner picture (no logo in the banner) is no wordmark: the name alone then
            android.graphics.Bitmap mark = found != null && found.hasAlpha() ? found : null;
            if (mark != null) game.runOnUiThread(() -> { logo.setImageBitmap(mark); logo.setVisibility(View.VISIBLE); });
        }, "exalt-logo").start();
        View accent = new View(game);
        GradientDrawable ab = new GradientDrawable();
        ab.setColor(Exalt.GOLD); ab.setCornerRadius(px(2));
        accent.setBackground(ab);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(px(32), px(3));
        alp.setMargins(px(20), px(2), 0, px(8));
        panel.addView(accent, alp);

        main = column(); mods = column(); drivers = column();
        LinearLayout pages = column();
        pages.addView(main); pages.addView(mods); pages.addView(drivers);
        scroll = new ScrollView(game);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(pages);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        buildMain(); buildMods(); buildDrivers();
        refreshApply();
    }

    private void buildMain() {
        apply = row("Apply and restart", Glyph.Kind.APPLY, v -> restart());
        apply.setTextColor(Exalt.GOLD);
        apply.setTypeface(Typeface.DEFAULT_BOLD);
        main.addView(apply);
        main.addView(row("Resume", Glyph.Kind.RESUME, v -> close()));
        main.addView(row("Quick Save", Glyph.Kind.QUICK_SAVE, v -> { game.command(Game.SAVE); close(); }));
        main.addView(row("Quick Load", Glyph.Kind.QUICK_LOAD, v -> { close(true); game.confirmLoad(); }));
        main.addView(row("Save to slot", Glyph.Kind.SLOT_SAVE, v -> { close(true); game.slotMenu(true); }));
        main.addView(row("Load from slot", Glyph.Kind.SLOT_LOAD, v -> { close(true); game.slotMenu(false); }));
        main.addView(row("Export saves", Glyph.Kind.EXPORT, v -> exportSaves()));
        main.addView(row("Import saves", Glyph.Kind.IMPORT, v -> importSaves()));
        main.addView(divider());

        // performance monitor: live
        TextView perfLabel = label("Performance monitor: " + PERF[Exalt.perfLevel(game)]);
        main.addView(perfLabel);
        SeekBar perf = seek(3, Exalt.perfLevel(game));
        perf.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                perfLabel.setText("Performance monitor: " + PERF[p]);
                Exalt.prefs(game).edit().putInt("perf_level", p).apply();
                game.setPerfLevel(p);
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        main.addView(perf, new LinearLayout.LayoutParams(-1, px(40)));
        // the device HUD (time, battery, network) on the bottom screen: live; the picture moves down for it at the next start
        main.addView(check("Device HUD", s.flag("device_hud"), on -> {
            s.values.put("device_hud", on);
            try { s.save(game); } catch (Exception e) { toast("Could not save: " + e.getMessage()); }
            game.setDeviceHud(on);
            refreshApply();
        }));
        main.addView(divider());

        main.addView(label("Takes effect after Apply and restart"));
        // EmblemDS's Awakening-only options (overrides and layers at Awakening's addresses); 16:9, combat and HD movies
        // are each game's own, shown where its entry has them
        boolean awakening = EmblemGames.isAwakening(id);
        EmblemGames.Entry entry = EmblemGames.entry(id);
        if (entry != null && entry.combat.length > 0) {
            String[] speeds = new String[entry.combat.length + 1];
            speeds[0] = "30 fps (original)";
            for (int i = 0; i < entry.combat.length; i++) speeds[i + 1] = entry.combat[i][0];
            Button combat = row("", null);
            combat.setText("Combat: " + speeds[Exalt.combat(s, entry)] + "  ▾");
            combat.setOnClickListener(v -> choose("Combat", speeds, Exalt.combat(s, entry), i -> {
                Exalt.setCombat(s, entry, i); save(); combat.setText("Combat: " + speeds[i] + "  ▾");
            }));
            main.addView(combat);
        }
        String[] scales = {"1× (native)", "2×", "3×", "4×"};
        Button res = row("", null);
        res.setText("Resolution: " + scales[s.resolution - 1] + "  ▾");
        res.setOnClickListener(v -> choose("Resolution", scales, s.resolution - 1, i -> {
            s.resolution = i + 1; save(); res.setText("Resolution: " + scales[i] + "  ▾");
        }));
        main.addView(res);
        if (entry != null && entry.wide != null) main.addView(check("16:9 widescreen", Exalt.wide(s, entry), on -> { Exalt.setWide(s, entry, on); save(); }));
        Exalt.Layer feet = Exalt.feet(game, id);
        CheckBox feetBox = check("Feet on the ground (feet mod)", feet != null && feet.on, on -> {
            Exalt.Layer f = Exalt.feet(game, id);
            if (f != null) { Exalt.setOn(game, id, f.name, on); modsChanged = true; refreshApply(); }
        });
        if (feet == null) { feetBox.setEnabled(false); feetBox.setAlpha(0.45f); feetBox.setText("Feet mod: import it in Mods / textures"); }
        if (awakening) main.addView(feetBox);
        // Naga's Tear: offers the relic to campaigns that don't have it yet (Robin and Chrom's scene on the world map).
        // A campaign that has it keeps it in its save; turning this off only stops offering it.
        Exalt.Layer naga = Exalt.naga(game, id);
        CheckBox nagaBox = check("Naga's Tear (experimental)", naga != null && naga.on, on -> {
            Exalt.Layer n = Exalt.naga(game, id);
            if (n != null) { Exalt.setOn(game, id, n.name, on); modsChanged = true; refreshApply(); }
            if (on) notice("Naga's Tear", NAGA_NOTICE);
        });
        if (naga == null) { nagaBox.setEnabled(false); nagaBox.setAlpha(0.45f); nagaBox.setText("Naga's Tear: set it up from the start page"); }
        if (awakening) main.addView(nagaBox);
        // SpotPass bonuses (exalt-mods' bonus_box.c): Nintendo's servers are gone, so the Bonus Box gets everything they
        // delivered. A save keeps what it received when this goes off.
        if (awakening) main.addView(check("Unlock bonus box content", s.flag("bonus_box"), on -> { s.values.put("bonus_box", on); save(); }));
        boolean pack = hasPack();
        CheckBox hd = check("HD textures", pack && s.textures, on -> { s.textures = on; save(); });
        if (!pack) { hd.setEnabled(false); hd.setAlpha(0.45f); hd.setText("HD textures: import a pack in Mods / textures"); }
        main.addView(hd);
        main.addView(divider());

        // (Recall Fate is chosen from the game's own map menu; "Replace native game code" is left out for now: setup
        // builds the game code on the device)
        main.addView(row("Mods / textures", Glyph.Kind.MODS, v -> show(mods)));
        main.addView(row("GPU driver", Glyph.Kind.GPU, v -> show(drivers)));
        main.addView(row("All settings", Glyph.Kind.SETTINGS, v -> { close(true); game.openSettings(); }));
        main.addView(divider());
        if (ExaltTelemetry.available(game))
            main.addView(check("Share anonymous diagnostics", ExaltTelemetry.enabled(game), on -> {
                ExaltTelemetry.setConsent(game, on);
                game.telemetry(on);
            }));
        main.addView(row("Save diagnostic log", Glyph.Kind.LOG, v -> saveLog()));
        if (ExaltUpdater.available(game)) main.addView(row("Check for updates", Glyph.Kind.UPDATE, v -> checkUpdate()));
        main.addView(divider());
        main.addView(row("Restart game", Glyph.Kind.RESTART, v -> { close(true); game.confirmRestart(); }));
        main.addView(row("Switch or add game", Glyph.Kind.SWITCH, v -> { close(true); game.confirmPicker(); }));
        main.addView(row("Set up the game again", Glyph.Kind.SETUP, v -> { close(true); game.confirmHome(); }));
        Button quit = row("Quit EmblemDS", Glyph.Kind.QUIT, v -> { close(true); game.confirmQuit(); });
        quit.setTextColor(Exalt.DANGER);
        main.addView(quit);
    }

    private boolean hasPack() {
        try { return GameSettings.hasTextures(GameImport.active(game, id), id); } catch (Exception e) { return false; }
    }

    private void save() {
        try { s.save(game); } catch (Exception e) { toast("Could not save: " + e.getMessage()); }
        refreshApply();
    }

    private void refreshApply() {
        if (apply == null) return;
        boolean pending = modsChanged || !snapshot(s).equals(started);
        apply.setVisibility(pending ? View.VISIBLE : View.GONE);
    }

    /** Saves are written already; mods are linked into place, then the game starts again with the saved settings. */
    private void restart() {
        if (busy) return;
        busy = true;
        toast("Restarting…");
        boolean linkMods = modsChanged;
        new Thread(() -> {
            String error = null;
            try { if (linkMods) Exalt.apply(game, id); } catch (Exception e) { error = e.getMessage(); }
            String failed = error;
            game.runOnUiThread(() -> {
                busy = false;
                if (failed != null) { toast("Mods could not be applied: " + failed); return; }
                close(true);
                game.relaunch();
            });
        }, "exalt-apply").start();
    }

    // ---- mods and textures ----

    private void buildMods() {
        mods.addView(backRow("Mods / textures"));
        modsStatus = text("", 14, Exalt.MUTED);
        modsStatus.setPadding(px(20), px(10), px(20), px(8));
        mods.addView(modsStatus);
        modsList = column();
        mods.addView(modsList);
        mods.addView(row("Import from ZIP", v -> pick(PICK_ZIP)));
        mods.addView(row("Import from folder", v -> pick(PICK_MOD)));
        rebuildRow = row("Rebuild for these mods (5-15 minutes)", v -> { close(true); game.confirmHome("Rebuild for these mods?",
                "Mods that patch the game's code already work, but the patched parts run in a slower mode. Rebuilding builds them into the game's library. The game closes and the start screen opens: press Rebuild for these mods there. It takes 5 to 15 minutes; keep EmblemDS open and the device charging. Unsaved progress is lost; saves, save states, mods and textures are kept."); });
        mods.addView(rebuildRow);
        mods.addView(row("Remove a mod", v -> removeMod()));
        mods.addView(row("Remove texture pack", v -> removePack()));
        boolean movies = hasMovies();
        if (movies) mods.addView(row("HD movies from your video", v -> pickVideo()));
        if (movies) mods.addView(row("Remove HD movies", v -> removeMovies()));
        TextView note = text("Choose ZIPs or 7z archives as downloaded (several at once is fine) or an extracted folder. A mod holds a romfs folder (like the feet mod), code patches (ips) or modpacks; a texture pack holds PNG pictures and is added to the installed pack." + (movies ? " HD movies: choose your own video of the game's anime movies (a disc rip or a recording); EmblemDS finds each movie in it and plays it in place of the game's. That takes a while." : "") + " Changes apply after Apply and restart.", 12, Exalt.MUTED);
        note.setPadding(px(20), px(8), px(20), px(12));
        mods.addView(note);
    }

    private void refreshMods() {
        modsList.removeAllViews();
        List<Exalt.Layer> layers = Exalt.list(game, id);
        for (Exalt.Layer l : layers)
            modsList.addView(check(l.name, l.on, on -> { Exalt.setOn(game, id, l.name, on); modsChanged = true; refreshApply(); }));
        if (movieImport) return; // the import shows its progress there
        boolean rebuild = Exalt.codePending(game, id);
        rebuildRow.setVisibility(rebuild ? View.VISIBLE : View.GONE);
        modsStatus.setText((layers.isEmpty() ? "No mods imported." : layers.size() + (layers.size() == 1 ? " mod." : " mods."))
                + (rebuild ? "\nCode patches are active. Rebuilding for these mods (below) is optional." : "")
                + "\nHD texture pack: " + (hasPack() ? (s.textures ? "installed, on" : "installed, off") : "none")
                + (hasMovies() ? "\nHD movies: " + (ExaltMovies.installed(game, id) ? "installed" : "none") : ""));
    }

    /** Whether HD movies know this game's movies (its entry says so). */
    private boolean hasMovies() { EmblemGames.Entry title = EmblemGames.entry(id); return title != null && title.hdMovies; }

    private void recallFate() {
        int[] turns = game.recallTurns();
        if (turns.length == 0) { toast("Nothing to recall yet: the start of each player phase of this battle is kept from the next one on."); return; }
        String[] names = new String[turns.length];
        for (int i = 0; i < names.length; i++) names[i] = "Turn " + turns[i] + " · Player Phase";
        AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle("Recall Fate")
                // the recall first, then a plain close, which resumes the game (a hand-off would leave it paused)
                .setItems(names, (x, i) -> { game.command(Game.RECALL | turns[i] << 4); close(); })
                .setNegativeButton("Cancel", null).create();
        show(d); game.palette().dialog(d, false);
    }

    private void removeMod() {
        List<Exalt.Layer> layers = Exalt.list(game, id);
        if (layers.isEmpty()) { toast("No mods to remove."); return; }
        String[] names = new String[layers.size()];
        for (int i = 0; i < names.length; i++) names[i] = layers.get(i).name;
        AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle("Remove a mod")
                .setItems(names, (x, i) -> { Exalt.delete(game, id, names[i]); modsChanged = true; refreshMods(); refreshApply(); toast("Removed " + names[i] + "."); })
                .setNegativeButton("Cancel", null).create();
        show(d); game.palette().dialog(d, false);
    }

    // ---- GPU driver ----

    private Button driverRow;

    private void buildDrivers() {
        drivers.addView(backRow("GPU driver"));
        driverRow = row("", v -> chooseDriver());
        drivers.addView(driverRow);
        drivers.addView(row("Import driver ZIP", v -> pick(PICK_DRIVER)));
        driverStatus = text("A driver ZIP holds meta.json and the driver's .so (Turnip, for example). Only import drivers you trust: they run inside the app. The change applies after Apply and restart.", 12, Exalt.MUTED);
        driverStatus.setPadding(px(20), px(8), px(20), px(12));
        drivers.addView(driverStatus);
    }

    private List<String[]> installedDrivers() {
        List<String[]> out = new ArrayList<>();
        File[] folders = new File(game.getFilesDir(), "drivers").listFiles(f -> f.isDirectory() && f.getName().matches("[0-9a-fA-F-]{36}"));
        if (folders != null) for (File f : folders) try {
            String library = GameSettings.driverLibrary(f);
            org.json.JSONObject meta = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(new File(f, "meta.json").toPath()), java.nio.charset.StandardCharsets.UTF_8));
            out.add(new String[]{f.getName(), meta.optString("name", library) + " " + meta.optString("driverVersion", "")});
        } catch (Exception ignored) { }
        return out;
    }

    private void refreshDrivers() {
        String name = "System driver";
        if (s.flag("custom_driver")) for (String[] d : installedDrivers()) if (d[0].equals(s.driver)) name = d[1].trim();
        driverRow.setText("Driver: " + name + "  ▾");
    }

    private void chooseDriver() {
        List<String[]> list = installedDrivers();
        String[] names = new String[list.size() + 1];
        names[0] = "System driver";
        int at = 0;
        for (int i = 0; i < list.size(); i++) { names[i + 1] = list.get(i)[1].trim(); if (s.flag("custom_driver") && list.get(i)[0].equals(s.driver)) at = i + 1; }
        choose("GPU driver", names, at, i -> {
            s.values.put("custom_driver", i > 0);
            if (i > 0) s.driver = list.get(i - 1)[0];
            save(); refreshDrivers();
        });
    }

    // ---- file pickers (Game forwards the results) ----

    private void pick(int request) {
        Intent intent = request == PICK_MOD
                ? new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(request == PICK_CODE || request == PICK_ZIP ? "*/*" : "application/zip").addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // archives are told apart by their first bytes (ZIP or 7z), so no type filter: file managers label them in many ways
        if (request == PICK_ZIP) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { launch(intent, request); }
        catch (android.content.ActivityNotFoundException e) { toast("No file picker is available."); }
    }

    private void exportSaves() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, "EmblemDS-saves.zip");
        try { launch(intent, EXPORT_SAVES); }
        catch (android.content.ActivityNotFoundException e) { toast("No file picker is available."); }
    }

    private void importSaves() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/x-zip-compressed", "application/x-zip", "application/octet-stream"});
        try { launch(intent, IMPORT_SAVES); }
        catch (android.content.ActivityNotFoundException e) { toast("No file picker is available."); }
    }

    /** Writes the in-game saves (the game is paused, and holds the save lock itself) to the chosen ZIP. */
    private void exportTo(Uri uri) {
        busy = true;
        toast("Exporting saves…");
        new Thread(() -> {
            String message;
            try (java.io.OutputStream out = game.getContentResolver().openOutputStream(uri, "w")) {
                if (out == null) throw new java.io.IOException("Cannot write the chosen file.");
                SaveArchive.exportZip(game.getFilesDir(), id, out);
                message = "Saves exported.";
            } catch (Exception e) { message = "Export failed: " + e.getMessage(); }
            String done = message;
            game.runOnUiThread(() -> { busy = false; toast(done); });
        }, "exalt-saves").start();
    }

    /**
     * Copies the chosen ZIP aside as a draft; once the player confirms, Game.prepareSaves restores it at the next start,
     * before the game opens any save. A draft never confirmed is never restored.
     */
    private void importFrom(Uri uri) {
        busy = true;
        java.io.File files = game.getFilesDir();
        new Thread(() -> {
            String error = null;
            try (java.io.InputStream in = game.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("Cannot read the chosen file.");
                java.nio.file.Path draft = SaveArchive.importDraft(files, id);
                try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(draft)) {
                    byte[] buffer = new byte[65536]; long total = 0; int n;
                    while ((n = in.read(buffer)) > 0) {
                        total += n;
                        if (total > SaveArchive.MAX_ZIP_BYTES) throw new java.io.IOException("This file is too large to be a save export.");
                        out.write(buffer, 0, n);
                    }
                }
            } catch (Exception e) {
                error = e.getMessage();
                discardImport(files);
            }
            String failed = error;
            game.runOnUiThread(() -> {
                busy = false;
                if (failed != null) { toast("Import failed: " + failed); return; }
                show(new android.app.AlertDialog.Builder(ui()).setTitle("Import saves?")
                        .setMessage("Your current in-game saves are replaced (a recovery copy is kept) and the game restarts. Save states are not touched.")
                        .setPositiveButton("Import and restart", (d, w) -> {
                            try { SaveArchive.confirmImport(files, id); }
                            catch (java.io.IOException e) { discardImport(files); toast("Import failed: " + e.getMessage()); return; }
                            close(true); game.relaunch();
                        })
                        .setNegativeButton("Cancel", (d, w) -> discardImport(files))
                        .setOnCancelListener(d -> discardImport(files)).create());
            });
        }, "exalt-saves").start();
    }

    private void discardImport(java.io.File files) {
        try { SaveArchive.discardImport(files, id); }
        catch (java.io.IOException e) { android.util.Log.w("Zakuro", "Discarding a save import draft", e); }
    }

    /** True when the result was one of the sidebar's pickers. */
    // ---- HD movies from the player's video (ExaltMovies) ----

    private void pickVideo() {
        if (busy) { toast("Another import is running."); return; }
        String why = ExaltMovies.unavailable();
        if (why != null) { toast(why); return; }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { launch(intent, PICK_VIDEO); }
        catch (android.content.ActivityNotFoundException e) { toast("No file picker is available."); }
    }

    private void importVideo(Uri uri) {
        busy = true; movieImport = true;
        importStatus("HD movies: starting…");
        Thread worker = new Thread(() -> {
            String message;
            try { message = "HD movies imported. " + ExaltMovies.importFrom(game, id, uri) + " Apply and restart to see them."; }
            catch (Exception e) { message = "HD movie import failed: " + e.getMessage(); }
            String done = message;
            game.runOnUiThread(() -> {
                busy = false; movieImport = false;
                if (done.startsWith("HD movies imported")) modsChanged = true;
                toast(done);
                if (open) { refreshMods(); refreshApply(); }
            });
        }, "exalt-hd-movies");
        worker.start();
        // the native side's progress, until it ends
        new Thread(() -> {
            while (worker.isAlive()) {
                String now = ExaltMovies.status();
                if (now != null && !now.isEmpty()) importStatus("HD movies: " + now);
                try { Thread.sleep(500); } catch (InterruptedException e) { return; }
            }
        }, "exalt-hd-movies-status").start();
    }

    private void removeMovies() {
        if (busy) { toast("An import is running."); return; }
        if (!ExaltMovies.installed(game, id)) { toast("No HD movies are installed."); return; }
        AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle("Remove HD movies")
                .setMessage("Remove the HD movies? The game plays its own movies again. Import them from your video to get them back.")
                .setPositiveButton("Remove", (x, w) -> {
                    if (ExaltMovies.remove(game, id)) { modsChanged = true; toast("HD movies removed."); }
                    refreshMods(); refreshApply();
                })
                .setNegativeButton("Cancel", null).create();
        show(d); game.palette().dialog(d, false);
    }

    boolean result(int request, int code, Intent data) {
        if (picking) {
            picking = false;
            // the game puts its bottom screen back when it resumes, over the menu's window: once that is done, the menu's goes on top again
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (!open || game.isFinishing()) return;
                if (dialog != null) { dialog.setOnDismissListener(null); dialog.dismiss(); } // dismissing is not closing: no resume, the new window follows
                showDialog();
            });
        }
        if (request == PICK_VIDEO) {
            if (code == android.app.Activity.RESULT_OK && data != null && data.getData() != null && !busy) importVideo(data.getData());
            return true;
        }
        if (request == EXPORT_SAVES || request == IMPORT_SAVES) {
            if (code == android.app.Activity.RESULT_OK && data != null && data.getData() != null && !busy) {
                if (request == EXPORT_SAVES) exportTo(data.getData()); else importFrom(data.getData());
            }
            return true;
        }
        if (request != PICK_MOD && request != PICK_ZIP && request != PICK_DRIVER && request != PICK_CODE) return false;
        if (code != android.app.Activity.RESULT_OK || data == null || busy) return true;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return true;
        busy = true;
        if (request == PICK_MOD || request == PICK_ZIP) { importNext(uris, 0, request == PICK_ZIP, new ArrayList<>()); return true; }
        Uri uri = uris.get(0);
        toast(request == PICK_CODE ? "Replacing native game code…" : "Importing driver…");
        new Thread(() -> {
            String message;
            try {
                if (request == PICK_CODE) { GameImport.replaceCode(game, id, uri, (bytes, files, name) -> { }); message = "Native game code replaced. Apply and restart to use it."; }
                else { Launcher.installDriver(game, id, uri); message = "Driver imported and selected."; }
            } catch (Exception e) { message = "Import failed: " + e.getMessage(); }
            String done = message;
            game.runOnUiThread(() -> {
                busy = false;
                s = GameSettings.load(game, id); // the driver import saved its choice itself
                if (request == PICK_CODE && !done.startsWith("Import failed")) modsChanged = true; // shows Apply and restart
                toast(done);
                if (open) { refreshDrivers(); refreshApply(); }
            });
        }, "exalt-import").start();
        return true;
    }

    private void importStatus(String text) { game.runOnUiThread(() -> { if (modsStatus != null) modsStatus.setText(text); }); }
    private static String part(List<Uri> uris, int at) { return uris.size() > 1 ? " (" + (at + 1) + " of " + uris.size() + ")" : ""; }
    private GameImport.Progress progress(String part) {
        return (bytes, files, name) -> importStatus(String.format(Locale.ROOT, "Importing%s… %.1f MB, %d files", part, bytes / 1048576.0, files));
    }

    /**
     * Imports the picked folder or ZIPs one after another (a pack split over several ZIPs adds up). When a texture pack
     * has pictures for textures the installed pack already has, asks whether to overwrite those or skip them.
     */
    private void importNext(List<Uri> uris, int at, boolean zip, List<String> messages) {
        if (at >= uris.size()) {
            busy = false;
            s = GameSettings.load(game, id);
            boolean any = false;
            for (String m : messages) if (!m.startsWith("Import failed") && !m.startsWith("Skipped") && !m.startsWith("Nothing")) any = true;
            if (any) { modsChanged = true; if (hasPack() && !s.textures) { s.textures = true; save(); } }
            boolean failed = false;
            for (String m : messages) if (m.startsWith("Import failed")) failed = true;
            // a toast shows two lines: what each of several picks did, or why one failed, must stay readable
            if (messages.size() > 1 || failed) {
                AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle(failed ? "Import finished with problems" : "Import finished")
                        .setMessage(String.join("\n\n", messages)).setPositiveButton("OK", null).create();
                show(d); game.palette().dialog(d, false);
            } else toast(String.join("\n", messages));
            if (open) { refreshMods(); refreshApply(); }
            return;
        }
        String part = part(uris, at);
        importStatus("Checking" + part + "…");
        new Thread(() -> {
            Exalt.Picked picked = null;
            try {
                picked = Exalt.pick(game, id, uris.get(at), zip, progress(part));
                if (picked.done != null) { messages.add(picked.done); next(uris, at, zip, messages); return; }
                Exalt.Picked pack = picked; picked = null; // closed once added or cancelled
                if (pack.pack.clashing.isEmpty()) addPack(pack, false, uris, at, zip, messages);
                else game.runOnUiThread(() -> askClashes(pack, uris, at, zip, messages));
            } catch (ZipSource.NotZip e) {
                // picked along with the ZIPs (a pack's README or a loose picture beside them): not an import of its own
                String name = GameImport.documentName(game.getContentResolver(), uris.get(at));
                messages.add("Skipped " + (name.isEmpty() ? "a file" : name) + ": not a ZIP or 7z archive.");
                next(uris, at, zip, messages);
            } catch (Exception e) {
                messages.add("Import failed" + part + ": " + e.getMessage());
                next(uris, at, zip, messages);
            } finally { if (picked != null) picked.close(); }
        }, "exalt-import").start();
    }
    private void next(List<Uri> uris, int at, boolean zip, List<String> messages) {
        game.runOnUiThread(() -> importNext(uris, at + 1, zip, messages));
    }

    /** Adds a checked texture pack on a background thread, then goes on with the next pick. */
    private void addPack(Exalt.Picked picked, boolean overwrite, List<Uri> uris, int at, boolean zip, List<String> messages) {
        String part = part(uris, at);
        importStatus("Importing" + part + "…");
        new Thread(() -> {
            try { messages.add(GameImport.addTextures(game, picked.pack, overwrite, progress(part))); }
            catch (Exception e) { messages.add("Import failed" + part + ": " + e.getMessage()); }
            finally { picked.close(); }
            next(uris, at, zip, messages);
        }, "exalt-import").start();
    }

    private void askClashes(Exalt.Picked picked, List<Uri> uris, int at, boolean zip, List<String> messages) {
        GameImport.TextureImport pack = picked.pack;
        int clashes = pack.clashing.size(), total = pack.plan.files.size();
        String name = GameImport.documentName(game.getContentResolver(), uris.get(at));
        String what = name.isEmpty() ? "This texture pack" : "“" + name + "”";
        String message = what + " has " + clashes + (clashes == 1 ? " file" : " files") + " (of " + total
                + ") for textures the installed pack already covers. The game uses one picture per texture.\n\n"
                + "Overwrite: use this pack's pictures and remove the installed ones.\n"
                + "Skip: keep the installed pictures and add only the " + (total - clashes) + " new files.";
        boolean[] chosen = {false};
        AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle("Some pictures are already installed")
                .setMessage(message)
                .setPositiveButton("Overwrite", (x, w) -> { chosen[0] = true; addPack(picked, true, uris, at, zip, messages); })
                .setNeutralButton("Skip", (x, w) -> { chosen[0] = true; addPack(picked, false, uris, at, zip, messages); })
                .setNegativeButton("Cancel", null)
                // only a button decides: cancelling leaves part of the pack out, and the prompt pops up mid-import, where
                // a touch outside it or the Duo's edge swipe (which also sends Back) was meant for the menu
                .setCancelable(false).create();
        d.setOnDismissListener(x -> {
            if (chosen[0]) return;
            picked.close();
            messages.add("Skipped " + (name.isEmpty() ? "the texture pack" : name) + ": cancelled.");
            importNext(uris, at + 1, zip, messages);
        });
        show(d); game.palette().dialog(d, false);
    }

    private void removePack() {
        if (!hasPack()) { toast("No texture pack is installed."); return; }
        AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle("Remove texture pack")
                .setMessage("Remove every imported HD picture? Import the pack again to get them back.")
                .setPositiveButton("Remove", (x, w) -> {
                    if (busy) { toast("An import is running."); return; }
                    busy = true;
                    importStatus("Removing the texture pack…");
                    // thousands of pictures, maybe on a microSD card: deleting them takes long enough to freeze the screen
                    new Thread(() -> {
                        String failed = null;
                        try { GameImport.removeTextures(game, id); }
                        catch (Exception e) { failed = "Could not remove the pack: " + e.getMessage(); }
                        String problem = failed;
                        game.runOnUiThread(() -> {
                            busy = false;
                            if (problem == null) { s.textures = false; save(); modsChanged = true; toast("Texture pack removed."); }
                            else toast(problem);
                            if (open) { refreshMods(); refreshApply(); }
                        });
                    }, "exalt-remove-pack").start();
                })
                .setNegativeButton("Cancel", null).create();
        show(d); game.palette().dialog(d, false);
    }

    // ---- widgets (after Somniel's skin, in ExaltDS colours) ----

    private interface Toggle { void on(boolean v); }
    private interface Choice { void pick(int i); }

    /** A list to choose from, as a dialog of the menu (a popup's window would take input focus on the bottom screen). */
    private void choose(String title, String[] names, int selected, Choice c) {
        AlertDialog d = new AlertDialog.Builder(ui(), game.palette().dialogTheme()).setTitle(title)
                .setSingleChoiceItems(names, selected, (x, i) -> { c.pick(i); x.dismiss(); })
                .setNegativeButton("Cancel", null).create();
        show(d); game.palette().dialog(d, false);
    }

    private void toast(String t) { Toast.makeText(game, t, Toast.LENGTH_LONG).show(); }

    private LinearLayout column() { LinearLayout l = new LinearLayout(game); l.setOrientation(LinearLayout.VERTICAL); return l; }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(game); t.setText(s); t.setTextSize(sp); t.setTextColor(color); return t;
    }

    private TextView label(String s) {
        TextView t = text(s, 13, Exalt.MUTED);
        t.setLetterSpacing(0.02f);
        t.setPadding(px(20), px(8), px(20), 0);
        return t;
    }

    private View divider() {
        View v = new View(game);
        v.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, px(1)));
        lp.setMargins(px(20), px(6), px(20), px(6));
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, px(42));
        lp.setMargins(px(8), px(1), px(8), px(1));
        return lp;
    }

    private StateListDrawable focusBg() {
        StateListDrawable d = new StateListDrawable();
        GradientDrawable hi = new GradientDrawable();
        hi.setColor(Exalt.FOCUS); hi.setCornerRadius(px(10)); hi.setStroke(Math.max(1, px(1)), Exalt.GOLD_SOFT);
        GradientDrawable press = new GradientDrawable();
        press.setColor(Exalt.PRESS); press.setCornerRadius(px(10));
        d.addState(new int[]{android.R.attr.state_pressed}, press);
        d.addState(new int[]{android.R.attr.state_focused}, hi);
        d.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        return d;
    }

    /** A row led by one of the menu's icons. */
    private Button row(String label, Glyph.Kind icon, View.OnClickListener l) {
        Button b = row(label, l);
        Glyph g = new Glyph(icon, Exalt.GOLD, Exalt.GOLD_SOFT);
        g.setBounds(0, 0, px(30), px(30));
        b.setCompoundDrawables(g, null, null, null);
        b.setCompoundDrawablePadding(px(12));
        return b;
    }

    private Button row(String label, View.OnClickListener l) {
        Button b = new Button(game);
        b.setText(label); b.setAllCaps(false); b.setTextSize(16);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setTextColor(Exalt.INK);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setPadding(px(14), 0, px(14), 0);
        b.setStateListAnimator(null);
        b.setBackground(focusBg());
        b.setOnClickListener(l);
        b.setLayoutParams(rowParams());
        return b;
    }

    private Button backRow(String title) {
        Button b = row("‹  " + title, v -> show(main));
        b.setTypeface(Typeface.DEFAULT_BOLD);
        return b;
    }

    private CheckBox check(String label, boolean on, Toggle t) {
        CheckBox c = new CheckBox(game);
        c.setText(label); c.setTextSize(16); c.setTextColor(Exalt.INK);
        c.setButtonTintList(android.content.res.ColorStateList.valueOf(Exalt.GOLD));
        c.setChecked(on);
        c.setPadding(px(8), 0, px(14), 0);
        c.setBackground(focusBg());
        c.setOnCheckedChangeListener((b, v) -> t.on(v));
        c.setLayoutParams(rowParams());
        return c;
    }

    private SeekBar seek(int max, int value) {
        SeekBar s = new SeekBar(game);
        float r = px(3);
        GradientDrawable track = new GradientDrawable(); track.setColor(0x40FFFFFF); track.setCornerRadius(r);
        GradientDrawable fill = new GradientDrawable(); fill.setColor(Exalt.GOLD); fill.setCornerRadius(r);
        android.graphics.drawable.LayerDrawable bar = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                track, new android.graphics.drawable.ClipDrawable(fill, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)});
        bar.setId(0, android.R.id.background); bar.setId(1, android.R.id.progress);
        bar.setLayerHeight(0, px(6)); bar.setLayerHeight(1, px(6));
        bar.setLayerGravity(0, Gravity.CENTER_VERTICAL); bar.setLayerGravity(1, Gravity.CENTER_VERTICAL);
        s.setProgressDrawable(bar);
        GradientDrawable knob = new GradientDrawable(); knob.setShape(GradientDrawable.OVAL); knob.setColor(Color.WHITE); knob.setSize(px(18), px(18));
        s.setThumb(knob);
        s.setMax(max); s.setKeyProgressIncrement(1); s.setProgress(value);
        s.setPadding(px(28), px(8), px(28), px(8));
        s.setBackground(focusBg());
        return s;
    }
}
