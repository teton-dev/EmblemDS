package io.github.zakuro.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.util.Locale;

/**
 * One game's page, opened from the game picker (GamePicker) or from the game's menu: set the game up from the
 * player's own files (ExaltSetup), or, once it is set up, play it, rebuild its code for new mods, set it up again,
 * and move its in-game saves in and out as save ZIPs.
 *
 * <p>Setup is three steps on one page: the game file (any game EmblemDS plays: setup says which it is), the DLC if
 * the player has it, and the game's options (Naga's Tear, for Awakening); then Set up, with its progress below.
 */
public final class ExaltHome extends Activity {
    /** The installed game's title ID; or, with none, EXTRA_ENTRY: the game to set up (EmblemGames.ALL's index). */
    static final String EXTRA_GAME = "emblem_game", EXTRA_ENTRY = "emblem_entry";
    private static final int PICK_GAME = 1, EXPORT_SAVES = 2, RESTORE_SAVES = 3, PICK_DLC = 4;
    private TextView heading, status;
    private ProgressBar progress;
    private LinearLayout actions;
    private boolean busy, setupOpen;
    /** The installed game this page is for, or null while setting one up. */
    private String id;
    /** The game the player came to set up (may turn out to be another: setup takes whichever the file is). */
    private EmblemGames.Entry entry;
    private Uri game, dlc;
    /** Naga's Tear is on unless the player unticks it (Awakening). */
    private boolean naga = true;
    /** Keep the game's files on the microSD card (GameStorage) instead of internal storage. */
    private boolean toCard;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        EmblemGames.migrate(this);
        id = getIntent().getStringExtra(EXTRA_GAME);
        if (id != null && !EmblemGames.installed(this).contains(id)) id = null;
        int index = getIntent().getIntExtra(EXTRA_ENTRY, -1);
        entry = id != null ? EmblemGames.entry(id) : index >= 0 && index < EmblemGames.ALL.length ? EmblemGames.ALL[index] : null;
        setupOpen = id == null;
        build();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void build() {
        getWindow().setDecorFitsSystemWindows(false);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF17234A, 0xFF0A0F22});
        page.setBackground(bg);
        page.setPadding(dp(32), dp(28), dp(32), dp(24));

        TextView brand = new TextView(this);
        brand.setText("EmblemDS"); brand.setTextSize(15); brand.setTextColor(Exalt.GOLD); brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setLetterSpacing(0.12f); brand.setGravity(Gravity.CENTER);
        page.addView(brand);
        heading = new TextView(this);
        heading.setTextSize(28); heading.setTextColor(Exalt.INK); heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setGravity(Gravity.CENTER);
        page.addView(heading);
        View bar = new View(this);
        GradientDrawable gold = new GradientDrawable(); gold.setColor(Exalt.GOLD); gold.setCornerRadius(dp(2));
        bar.setBackground(gold);
        LinearLayout.LayoutParams barSize = new LinearLayout.LayoutParams(dp(40), dp(3)); barSize.setMargins(0, dp(8), 0, dp(8));
        page.addView(bar, barSize);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Exalt.GOLD));
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams ps = new LinearLayout.LayoutParams(dp(420), dp(4)); ps.setMargins(0, dp(12), 0, 0);
        page.addView(progress, ps);
        status = new TextView(this);
        status.setTextSize(14); status.setTextColor(Exalt.MUTED); status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(10), 0, dp(10));
        page.addView(status);

        actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        page.addView(actions, new LinearLayout.LayoutParams(dp(440), -2));
        refresh();

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackground(bg);
        scroll.addView(page);
        setContentView(scroll);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) { c.hide(WindowInsets.Type.systemBars()); c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); }
    }

    private String name() { return entry != null ? entry.name : "a game"; }
    private boolean awakening() { return entry == null || entry.awakeningMods; }

    private void refresh() {
        actions.removeAllViews();
        heading.setText(setupOpen ? "Set up " + (entry != null ? entry.name : "a game") : name());
        if (busy) {
            actions.addView(button("Stop", false, v -> { ExaltSetup.nativeCancel(); status.setText("Stopping…"); }));
        } else if (setupOpen) {
            if (status.getText().length() == 0) status.setText(setupText());
            actions.addView(step("1", "Your game file", game == null ? "A decrypted .3ds, .cci or .cia" : ExaltSetup.displayName(this, game)));
            actions.addView(button(game == null ? "Choose the game file" : "Choose another file", game == null, v -> pick(PICK_GAME)));
            actions.addView(step("2", "DLC (optional)", dlc == null ? "The game's decrypted DLC .cia, if you have it" : ExaltSetup.displayName(this, dlc)));
            actions.addView(button(dlc == null ? "Add the DLC" : "Choose another DLC file", false, v -> pick(PICK_DLC)));
            int next = 3;
            if (id == null && GameStorage.card(this) != null) {
                // where a new game goes; one set up again stays where it is (it can be moved from the game list)
                actions.addView(step(String.valueOf(next++), "Where to keep it", String.format(Locale.ROOT,
                        "Free: %.1f GB internal, %.1f GB on the microSD card", GameStorage.internalFree(this) / 1e9, GameStorage.cardFree(this) / 1e9)));
                // two ticks that work as one choice
                CheckBox[] where = new CheckBox[2];
                where[0] = check("Internal storage", !toCard, on -> { toCard = !on; where[1].setChecked(toCard); });
                where[1] = check("microSD card (the game's code and saves stay internal)", toCard, on -> { toCard = on; where[0].setChecked(!toCard); });
                actions.addView(where[0]);
                actions.addView(where[1]);
            }
            if (awakening()) {
                actions.addView(step(String.valueOf(next), "Options", "Fire Emblem Awakening only"));
                actions.addView(check("Naga's Tear (experimental)", naga, on -> {
                    naga = on;
                    if (on) new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Naga's Tear")
                            .setMessage("You'll receive Naga's Tear the next time you enter the world map: Robin and Chrom find it, and "
                                    + "Recall Fate appears in the map menu during battles.\n\nNaga's Tear is experimental. You can turn it "
                                    + "off or on later in the menu (it then needs Apply and restart).")
                            .setPositiveButton("OK", null).show();
                }));
            }
            Button go = button("Set up", game != null, v -> setup());
            go.setEnabled(game != null);
            go.setAlpha(game != null ? 1f : 0.5f);
            actions.addView(go);
            if (id != null) actions.addView(button("Cancel", false, v -> { setupOpen = false; status.setText(""); refresh(); }));
            else actions.addView(button("Back to the games", false, v -> games()));
        } else {
            if (status.getText().length() == 0) status.setText(EmblemGames.launchFailed(this, id)
                    ? "The game stopped last time. Set it up again if its files are damaged, or try again." : "Ready.");
            actions.addView(button("Play", true, v -> { EmblemGames.setLaunchFailed(this, id, false); play(); }));
            if (Exalt.codePending(this, id)) actions.addView(button("Rebuild for these mods (5-15 minutes)", false, v -> rebuild()));
            actions.addView(button("Set up the game again", false, v -> { setupOpen = true; status.setText(setupText()); refresh(); }));
            actions.addView(button("Export in-game saves", false, v -> pickSaves(true)));
            actions.addView(button("Restore in-game saves", false, v -> pickSaves(false)));
            actions.addView(button("Back to the games", false, v -> games()));
        }
        View first = actions.getChildAt(setupOpen && !busy ? 1 : 0);
        if (first != null) first.post(first::requestFocusFromTouch);
    }

    private String setupText() {
        return "Choose your own decrypted copy of " + name() + " (the US release" + (entry == EmblemGames.FATES ? ", Special Edition" : "")
                + "). EmblemDS builds the game's code for this device from it: this takes about 5 to 15 minutes. "
                + "Keep EmblemDS open and the device charging. Your saves stay as they are.";
    }

    /** A step's number, title and note above its button. */
    private View step(String number, String title, String note) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(14), 0, 0);
        TextView badge = new TextView(this);
        badge.setText(number); badge.setTextSize(14); badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(0xFF1A1405); badge.setGravity(Gravity.CENTER);
        GradientDrawable dot = new GradientDrawable(); dot.setShape(GradientDrawable.OVAL); dot.setColor(Exalt.GOLD);
        badge.setBackground(dot);
        row.addView(badge, new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(12), 0, 0, 0);
        TextView t = new TextView(this);
        t.setText(title); t.setTextSize(16); t.setTextColor(Exalt.INK); t.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(t);
        TextView n = new TextView(this);
        n.setText(note); n.setTextSize(13); n.setTextColor(Exalt.MUTED); n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        words.addView(n);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    private Button button(String label, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label); b.setAllCaps(false); b.setTextSize(16);
        b.setTextColor(primary ? 0xFF1A1405 : Exalt.INK);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setStateListAnimator(null);
        b.setSingleLine(true); b.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, shape(primary ? 0xFFF0C766 : Exalt.PRESS, 0xFFFFFFFF));
        s.addState(new int[]{android.R.attr.state_pressed}, shape(primary ? 0xFFF0C766 : Exalt.PRESS, 0));
        s.addState(new int[]{}, shape(primary ? Exalt.GOLD : Exalt.FOCUS, 0));
        b.setBackground(s);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52)); lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    private interface Toggle { void on(boolean v); }

    private CheckBox check(String label, boolean on, Toggle t) {
        CheckBox c = new CheckBox(this);
        c.setText(label); c.setTextSize(16); c.setTextColor(Exalt.INK);
        c.setButtonTintList(android.content.res.ColorStateList.valueOf(Exalt.GOLD));
        c.setChecked(on);
        c.setPadding(dp(8), 0, dp(14), 0);
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, shape(Exalt.FOCUS, 0xFFFFFFFF));
        s.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0));
        c.setBackground(s);
        c.setOnCheckedChangeListener((b, v) -> t.on(v));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52)); lp.setMargins(0, dp(6), 0, dp(6));
        c.setLayoutParams(lp);
        return c;
    }

    private GradientDrawable shape(int fill, int stroke) {
        GradientDrawable g = new GradientDrawable(); g.setColor(fill); g.setCornerRadius(dp(12));
        if (stroke != 0) g.setStroke(dp(2), stroke);
        return g;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) {
            if (e.getAction() == KeyEvent.ACTION_UP && getCurrentFocus() != null) getCurrentFocus().performClick();
            return true;
        }
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) { if (e.getAction() == KeyEvent.ACTION_UP && !busy) games(); return true; }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() { if (!busy) games(); }

    /** Back to the game picker. */
    private void games() {
        startActivity(new Intent(this, GamePicker.class).putExtra(GamePicker.EXTRA_CHOOSE, true));
        finish();
    }

    private void play() {
        if (busy) return;
        String game = id;
        busy = true;
        EmblemGames.setCurrent(this, game);
        // another game's process ends first (this page is only reached with no game open: through the game's menu,
        // which warned, or from the picker)
        android.content.Context app = getApplicationContext();
        new Thread(() -> {
            GamePicker.endOtherGame(app, game);
            runOnUiThread(() -> {
                busy = false;
                try {
                    GameLaunch.start(this, GameLaunch.intent(this, game));
                    finish();
                } catch (Exception e) {
                    // a card that is out isn't the game failing
                    if (GameStorage.place(this, game) != GameStorage.Place.CARD_MISSING) EmblemGames.setLaunchFailed(this, game, true);
                    status.setText("The game could not start: " + e.getMessage());
                }
            });
        }, "emblem-play").start();
    }

    private void pick(int request) {
        if (busy) return;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), request);
    }

    private void pickSaves(boolean export) {
        if (busy) return;
        Intent i = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(export ? "application/zip" : "*/*");
        if (export) i.putExtra(Intent.EXTRA_TITLE, "EmblemDS-" + (entry == null ? id : entry.code.replace("CTR-P-", "")) + "-saves-"
                + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new java.util.Date()) + ".zip");
        startActivityForResult(i, export ? EXPORT_SAVES : RESTORE_SAVES);
    }

    private interface Job { String run() throws Exception; }

    private void run(String working, Job job) {
        busy = true; progress.setVisibility(View.VISIBLE); status.setText(working); refresh();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String done;
            boolean ok = false;
            try { done = job.run(); ok = true; } catch (Exception e) { done = "Failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()); }
            String text = done;
            boolean succeeded = ok;
            runOnUiThread(() -> {
                busy = false; progress.setVisibility(View.GONE);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (succeeded && setupOpen) { setupOpen = false; game = null; dlc = null; }
                status.setText(text); refresh();
            });
        }, "emblem-home").start();
    }

    private void rebuild() {
        if (busy) return;
        String rebuilt = id;
        run("Starting the rebuild…", () -> {
            ExaltSetup.rebuild(getApplicationContext(), rebuilt, text -> runOnUiThread(() -> status.setText(text)));
            return "The game's code is rebuilt for your mods. Press Play.";
        });
    }

    private void setup() {
        if (busy || game == null) return;
        Uri g = game, d = dlc;
        boolean n = naga && awakening();
        // set up again: where the game is now; new: as chosen (with a card in)
        boolean card = id != null ? GameStorage.place(this, id) != GameStorage.Place.INTERNAL : toCard && GameStorage.card(this) != null;
        run("Starting setup…", () -> {
            String made = ExaltSetup.run(getApplicationContext(), g, d, n, card, text -> runOnUiThread(() -> status.setText(text)));
            EmblemGames.Entry madeEntry = EmblemGames.entry(made);
            runOnUiThread(() -> { id = made; entry = madeEntry; });
            boolean nagaOn = n && madeEntry.awakeningMods;
            return madeEntry.name + " is set up. Press Play; the menu (Back in game) has the settings, mods and textures."
                    + (nagaOn ? "\n\nNaga's Tear is on (experimental): you'll receive it the next time you enter the world map." : "");
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null || status == null) return;
        Uri uri = data.getData();
        if (request == PICK_GAME) { game = uri; refresh(); return; }
        if (request == PICK_DLC) { dlc = uri; refresh(); return; }
        String saves = id;
        if (saves == null) return;
        if (request == EXPORT_SAVES || request == RESTORE_SAVES) run(request == EXPORT_SAVES ? "Exporting saves…" : "Restoring saves…", () -> {
            try (SaveArchive.Guard ignored = SaveArchive.lock(getFilesDir(), saves)) {
                SaveArchive.recover(getFilesDir(), saves);
                if (request == EXPORT_SAVES) try (java.io.OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
                    if (out == null) throw new java.io.IOException("Cannot write the chosen file.");
                    SaveArchive.exportZip(getFilesDir(), saves, out);
                } else try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("Cannot read the chosen file.");
                    SaveArchive.restoreZip(getFilesDir(), saves, in);
                }
            }
            return request == EXPORT_SAVES ? "Saves exported." : "Saves restored. Your previous saves are kept as a recovery copy.";
        });
    }
}
