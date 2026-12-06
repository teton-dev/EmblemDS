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
 *
 * <p>Drawn as the picker is (Glass): the page is a pane of glass over the game's blurred backdrop, under its logo.
 */
public final class ExaltHome extends Activity {
    /** The installed game's title ID; or, with none, EXTRA_ENTRY: the game to set up (EmblemGames.ALL's index). */
    static final String EXTRA_GAME = "emblem_game", EXTRA_ENTRY = "emblem_entry";
    private static final int PICK_GAME = 1, EXPORT_SAVES = 2, RESTORE_SAVES = 3, PICK_DLC = 4, IMPORT_AZAHAR = 5, IMPORT_FILE = 6;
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
    /** The page's ground, and the game's backdrop and logo on it while the page is open (let go in onDestroy). */
    private final Glass.Ground ground = new Glass.Ground();
    private android.graphics.Bitmap backdrop, logo;
    private ImageView logoView;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        EmblemGames.migrate(this);
        id = getIntent().getStringExtra(EXTRA_GAME);
        if (id != null && !EmblemGames.installed(this).contains(id)) id = null;
        int index = getIntent().getIntExtra(EXTRA_ENTRY, -1);
        entry = id != null ? EmblemGames.entry(id) : index >= 0 && index < EmblemGames.ALL.length ? EmblemGames.ALL[index] : null;
        setupOpen = id == null;
        if (state != null) {
            // what the player chose before the page was made again (turned, or back from the background)
            setupOpen = state.getBoolean("setupOpen", setupOpen);
            String g = state.getString("game"), d = state.getString("dlc");
            game = g == null ? null : Uri.parse(g); dlc = d == null ? null : Uri.parse(d);
            naga = state.getBoolean("naga", naga); toCard = state.getBoolean("toCard", toCard);
        }
        build();
        Work.attach(workPage, pageKey());
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("setupOpen", setupOpen);
        if (game != null) state.putString("game", game.toString());
        if (dlc != null) state.putString("dlc", dlc.toString());
        state.putBoolean("naga", naga); state.putBoolean("toCard", toCard);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void build() {
        getWindow().setDecorFitsSystemWindows(false);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setPadding(dp(32), dp(24), dp(32), dp(24));

        // the game's logo above the pane, where it has one (read from its file when it was set up)
        logoView = new ImageView(this);
        logoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logoView.setAdjustViewBounds(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(420), dp(96));
        lp.bottomMargin = dp(14);
        page.addView(logoView, lp);
        loadArt();

        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setGravity(Gravity.CENTER_HORIZONTAL);
        pane.setBackground(Glass.panel(this));
        pane.setPadding(dp(28), dp(22), dp(28), dp(20));
        page.addView(pane, new LinearLayout.LayoutParams(dp(520), -2));

        TextView brand = Glass.brand(this);
        brand.setGravity(Gravity.CENTER);
        pane.addView(brand);
        heading = Glass.text(this, "", 26, Glass.INK, true);
        heading.setGravity(Gravity.CENTER);
        heading.setPadding(0, dp(4), 0, 0);
        pane.addView(heading);
        View bar = new View(this);
        GradientDrawable gold = new GradientDrawable(); gold.setColor(Glass.GOLD); gold.setCornerRadius(dp(2));
        bar.setBackground(gold);
        LinearLayout.LayoutParams barSize = new LinearLayout.LayoutParams(dp(40), dp(3)); barSize.setMargins(0, dp(10), 0, dp(6));
        pane.addView(bar, barSize);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Glass.GOLD));
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams ps = new LinearLayout.LayoutParams(-1, dp(4)); ps.setMargins(0, dp(12), 0, 0);
        pane.addView(progress, ps);
        status = Glass.text(this, "", 14, Glass.MUTED, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(10), 0, dp(10));
        pane.addView(status);

        actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        pane.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        refresh();

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackground(ground);
        FrameLayout centred = new FrameLayout(this);
        centred.addView(page, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        scroll.addView(centred);
        setContentView(scroll);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) { c.hide(WindowInsets.Type.systemBars()); c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); }
    }

    /** The installed game's backdrop and logo, when they were read; else the plain ground and no logo. */
    private void loadArt() {
        releaseArt();
        if (id != null && Backdrop.extracted(this, id)) {
            backdrop = Backdrop.backdrop(this, id);
            logo = Backdrop.logo(this, id);
        }
        ground.set(backdrop);
        logoView.setImageBitmap(logo);
        logoView.setVisibility(logo != null ? View.VISIBLE : View.GONE);
    }

    private void releaseArt() {
        ground.set(null);
        if (logoView != null) logoView.setImageDrawable(null);
        if (backdrop != null) backdrop.recycle();
        if (logo != null) logo.recycle();
        backdrop = logo = null;
    }

    @Override protected void onDestroy() { Work.detach(workPage); releaseArt(); super.onDestroy(); }

    private String name() { return entry != null ? entry.name : "a game"; }
    private boolean awakening() { return entry == null || entry.awakeningMods; }

    private void refresh() {
        actions.removeAllViews();
        heading.setText(setupOpen ? "Set up " + (entry != null ? entry.name : "a game") : name());
        if (busy) {
            // only for a job that looks at it (setup, rebuild); a short save import just finishes
            if (shownWork != null && shownWork.cancellable) actions.addView(button("Stop", false, v -> { shownWork.stop(); ExaltSetup.nativeCancel(); status.setText("Stopping…"); }));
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
                // one choice of two: radio buttons, as tapping the ticked one must keep it (a check box unticked
                // "Internal storage" when tapped, and that chose the card)
                RadioButton[] where = new RadioButton[2];
                where[0] = tick(new RadioButton(this), "Internal storage", !toCard, on -> { if (on) { toCard = false; where[1].setChecked(false); } });
                where[1] = tick(new RadioButton(this), "microSD card: the game, its HD textures and HD movies (its code and saves stay internal)", toCard, on -> { if (on) { toCard = true; where[0].setChecked(false); } });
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
            boolean unfinished = EmblemGames.setupUnfinished(this, id);
            if (status.getText().length() == 0) status.setText(unfinished
                    ? "Setup didn't finish, so the game's mods or files may be incomplete. Set it up again."
                    : EmblemGames.launchFailed(this, id)
                    ? "The game stopped last time. Set it up again if its files are damaged, or try again." : "Ready.");
            if (!unfinished) actions.addView(button("Play", true, v -> { EmblemGames.setLaunchFailed(this, id, false); play(); }));
            if (!unfinished && Exalt.codePending(this, id)) actions.addView(button("Rebuild for these mods (5-15 minutes)", false, v -> rebuild()));
            actions.addView(button("Set up the game again", false, v -> { setupOpen = true; status.setText(setupText()); refresh(); }));
            actions.addView(button("Export in-game saves", false, v -> pickSaves(true)));
            actions.addView(button("Restore in-game saves", false, v -> pickSaves(false)));
            actions.addView(button("Import saves from Azahar", false, v -> pickAzahar()));
            actions.addView(button("Import one save file", false, v -> pickSaveFile()));
            if (hasEarlierSaves()) actions.addView(button("Undo the last restore or import", false, v -> undoRestore()));
            actions.addView(button("Back to the games", false, v -> games()));
        }
        View first = actions.getChildAt(setupOpen && !busy ? 1 : 0);
        if (first != null) first.post(first::requestFocusFromTouch);
    }

    private String setupText() {
        return "Choose your own decrypted copy of " + name() + " (the " + (entry == EmblemGames.AWAKENING_EUR ? "European" : "US") + " release" + (entry == EmblemGames.FATES ? ", Special Edition" : "")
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
        words.addView(Glass.text(this, title, 16, Glass.INK, true));
        TextView n = Glass.text(this, note, 13, Glass.MUTED, false);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        words.addView(n);
        row.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    private Button button(String label, boolean primary, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label); b.setAllCaps(false); b.setTextSize(16);
        b.setTextColor(primary ? 0xFF1A1405 : Glass.INK);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setStateListAnimator(null);
        b.setSingleLine(true); b.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        b.setBackground(primary ? Glass.primary(this) : Glass.row(this, true));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52)); lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    private interface Toggle { void on(boolean v); }

    private CheckBox check(String label, boolean on, Toggle t) { return tick(new CheckBox(this), label, on, t); }

    private <B extends CompoundButton> B tick(B c, String label, boolean on, Toggle t) {
        c.setText(label); c.setTextSize(16); c.setTextColor(Glass.INK);
        c.setButtonTintList(android.content.res.ColorStateList.valueOf(Glass.GOLD));
        c.setChecked(on);
        c.setPadding(dp(8), 0, dp(14), 0);
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, chosen());
        s.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0));
        c.setBackground(s);
        c.setOnCheckedChangeListener((b, v) -> t.on(v));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52)); lp.setMargins(0, dp(6), 0, dp(6));
        c.setLayoutParams(lp);
        return c;
    }

    /** A tick's focused look: the chosen row's gold glass. */
    private android.graphics.drawable.Drawable chosen() {
        android.graphics.drawable.Drawable row = Glass.row(this, true);
        row.setState(new int[]{android.R.attr.state_activated});
        return row.getCurrent();
    }

    /** The view A went down on and whether B went down here: a release acts only on the press it ends. */
    private View aPressedOn;
    private boolean bPressedHere;

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) { aPressedOn = null; bPressedHere = false; }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        // A press that opened this page (the picker acts on key down) goes on here as key repeats and ends as a key up;
        // only a key down that starts on this page may click, and only the view it went down on (a refresh can replace
        // the focused button while A is held), or the held button would click whatever is focused when it is released.
        boolean first = e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0;
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) {
            if (first) aPressedOn = getCurrentFocus();
            else if (e.getAction() == KeyEvent.ACTION_UP) {
                View pressed = aPressedOn; aPressedOn = null;
                if (pressed != null && !e.isCanceled() && pressed == getCurrentFocus() && pressed.isAttachedToWindow()) pressed.performClick();
            }
            return true;
        }
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) {
            if (first) bPressedHere = true;
            else if (e.getAction() == KeyEvent.ACTION_UP) {
                boolean pressed = bPressedHere; bPressedHere = false;
                if (pressed && !e.isCanceled() && !busy) games();
            }
            return true;
        }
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
        android.content.Context app = getApplicationContext();
        // another game may still run in the background (left with Home): ask before its process ends
        new Thread(() -> {
            String running = GamePicker.runningGame(app);
            if (running != null && !running.equals(game)) {
                runOnUiThread(() -> {
                    busy = false;
                    GamePicker.confirmSwitch(this, running, () -> start(game));
                });
                return;
            }
            runOnUiThread(() -> { busy = false; start(game); });
        }, "emblem-check-running").start();
    }

    /** Ends another game's process (the player agreed, or none runs), then starts the game. */
    private void start(String game) {
        if (busy) return;
        busy = true;
        EmblemGames.setCurrent(this, game);
        android.content.Context app = getApplicationContext();
        new Thread(() -> {
            try { GamePicker.endOtherGame(app, game); }
            catch (java.io.IOException e) {
                runOnUiThread(() -> { busy = false; status.setText(e.getMessage()); refresh(); });
                return;
            }
            GameImport.recoverBeforeLaunch(app, game);
            runOnUiThread(() -> {
                busy = false;
                try {
                    GameLaunch.start(this, GameLaunch.intent(this, game));
                    releaseArt();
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

    // Azahar's save is a folder, so this picks one: its sdmc folder, or anything down to title/<high>/<low>/data.
    private void pickAzahar() {
        if (busy) return;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), IMPORT_AZAHAR);
    }

    private void pickSaveFile() {
        if (busy) return;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), IMPORT_FILE);
    }

    /** A loose save file replaces one slot of the game's save, which the player names: nothing here guesses it. */
    private void chooseSlotFor(Uri uri, String saves) {
        android.content.Context app = getApplicationContext();
        String name = ExaltSetup.displayName(app, uri);
        new Thread(() -> {
            try {
                java.io.File files = app.getFilesDir();
                java.util.List<String> slots;
                byte[] head;
                try (SaveArchive.Guard ignored = SaveArchive.lock(files, saves)) {
                    SaveArchive.recover(files, saves);
                    slots = SaveArchive.slots(files, saves);
                }
                try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("Cannot read the chosen file.");
                    head = Streams.readUpTo(in, 4);
                }
                if (slots.isEmpty()) throw new java.io.IOException("This game has no saves yet. Start the game and save once, or restore a full backup ZIP first.");
                int guess = Math.max(-1, slots.indexOf(SaveArchive.suggestSlot(slots, name, head)));
                runOnUiThread(() -> askSlot(uri, saves, name, slots, guess));
            } catch (Exception e) {
                runOnUiThread(() -> status.setText(e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }, "save-file-slots").start();
    }

    private void askSlot(Uri uri, String saves, String name, java.util.List<String> slots, int guess) {
        int[] chosen = {guess};
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Replace which save slot with " + name + "?")
                .setSingleChoiceItems(slots.toArray(new String[0]), guess, (d, which) -> {
                    chosen[0] = which;
                    ((AlertDialog) d).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                })
                .setPositiveButton("Replace", (d, w) -> importFile(uri, saves, slots.get(chosen[0])))
                .setNegativeButton("Cancel", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(guess >= 0);
    }

    private void importFile(Uri uri, String saves, String slot) {
        android.content.Context app = getApplicationContext();
        run("Importing " + slot + "…", work -> {
            java.io.File files = app.getFilesDir();
            try (SaveArchive.Guard ignored = SaveArchive.lock(files, saves)) {
                SaveArchive.recover(files, saves);
                try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("Cannot read the chosen file.");
                    SaveArchive.restoreFile(files, saves, slot, in);
                }
            }
            return slot + " replaced. Your previous saves are kept as a recovery copy.";
        });
    }

    private void pickSaves(boolean export) {
        if (busy) return;
        Intent i = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(export ? "application/zip" : "*/*");
        if (export) i.putExtra(Intent.EXTRA_TITLE, "EmblemDS-" + (entry == null ? id : entry.code.replace("CTR-P-", "")) + "-saves-"
                + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new java.util.Date()) + ".zip");
        startActivityForResult(i, export ? EXPORT_SAVES : RESTORE_SAVES);
    }

    /**
     * The page's job (setup, rebuild, saves), one per process: its worker outlives the page, so a page made again
     * (turned, or back from the background) shows the job's progress and result, and no second job starts beside it.
     * Its state changes on the main thread (ui); apart from the Activity so the host's tests can check it.
     */
    static final class Work implements ExaltSetup.Ui {
        interface Task { String run(Work work) throws Exception; }
        /** A page showing a job: called with its progress, then once with its result. */
        interface Page { void show(Work work); }
        private static Work current; // main thread only
        /** the page that started it (pageKey) */
        final String page;
        private final java.util.concurrent.Executor ui;
        private Page shown;
        /** the latest progress; then the result, once done */
        String status;
        boolean done, succeeded;
        /** a setup: the title it set up (written by the worker before its result is posted) */
        volatile String made;
        /** whether Stop can end the job, and whether the player pressed it */
        final boolean cancellable;
        private volatile boolean stopRequested;

        private Work(String page, String status, java.util.concurrent.Executor ui, boolean cancellable) {
            this.page = page; this.status = status; this.ui = ui; this.cancellable = cancellable;
        }

        void stop() { stopRequested = true; }
        @Override public boolean cancelled() { return stopRequested; }

        /** Runs task on a worker thread for the page; null while another job runs. A result nobody saw is dropped. */
        static Work start(Page shown, String page, String working, java.util.concurrent.Executor ui, Task task) {
            return start(shown, page, working, ui, false, task);
        }

        /** The same; cancellable: the job looks at Stop (ExaltSetup.Ui.cancelled), so the page offers it. */
        static Work start(Page shown, String page, String working, java.util.concurrent.Executor ui, boolean cancellable, Task task) {
            if (current != null && !current.done) return null;
            Work work = new Work(page, working, ui, cancellable);
            current = work;
            work.shown = shown;
            new Thread(() -> {
                String result;
                boolean ok = false;
                try { result = task.run(work); ok = true; }
                catch (Exception e) { result = "Failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()); }
                String text = result;
                boolean succeeded = ok;
                ui.execute(() -> { work.done = true; work.succeeded = succeeded; work.status = text; work.update(); });
            }, "emblem-home").start();
            work.update();
            return work;
        }

        /** Shows the job the page started, if one is running or finished unseen, on that page made again. */
        static void attach(Page shown, String page) {
            if (current == null || !current.page.equals(page)) return;
            current.shown = shown;
            current.update();
        }

        static void detach(Page shown) { if (current != null && current.shown == shown) current.shown = null; }

        @Override public void say(String text) { ui.execute(() -> { status = text; update(); }); }

        private void update() {
            if (shown == null) return;
            if (done && current == this) current = null; // seen
            shown.show(this);
        }
    }

    private final Work.Page workPage = this::show;

    /** Which page this is, as it was opened: a page made again finds its job by it. */
    private String pageKey() { return getIntent().getStringExtra(EXTRA_GAME) + "|" + getIntent().getIntExtra(EXTRA_ENTRY, -1); }

    private void run(String working, Work.Task task) { run(working, false, task); }

    private void run(String working, boolean cancellable, Work.Task task) {
        // the main thread's own handler, not this page's: the job may outlive the page
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        if (Work.start(workPage, pageKey(), working, main::post, cancellable, task) == null) status.setText(ExaltSetup.BUSY);
    }

    /** The job's progress, or its result once done. */
    private Work shownWork;

    private void show(Work work) {
        if (isDestroyed()) return;
        shownWork = work;
        if (!work.done) {
            status.setText(work.status);
            if (busy) return;
            busy = true; progress.setVisibility(View.VISIBLE);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            refresh();
            return;
        }
        busy = false; progress.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (work.succeeded && work.made != null) { id = work.made; entry = EmblemGames.entry(id); loadArt(); }
        if (work.succeeded && setupOpen) { setupOpen = false; game = null; dlc = null; }
        status.setText(work.status); refresh();
    }

    /** Whether the saves from before the last restore or import are still kept (SaveArchive.undoRestore). */
    private boolean hasEarlierSaves() {
        try { return SaveArchive.hasPrevious(getFilesDir(), id); }
        catch (java.io.IOException e) { return false; }
    }

    private void undoRestore() {
        if (busy) return;
        String saves = id;
        android.content.Context app = getApplicationContext();
        run("Going back to your earlier saves…", work -> {
            try (SaveArchive.Guard ignored = SaveArchive.lock(app.getFilesDir(), saves)) { SaveArchive.undoRestore(app.getFilesDir(), saves); }
            return "Your earlier saves are back. The saves you had are kept: undo again to bring them back.";
        });
    }

    private void rebuild() {
        if (busy) return;
        String rebuilt = id;
        android.content.Context app = getApplicationContext();
        run("Starting the rebuild…", true, work -> {
            ExaltSetup.rebuild(app, rebuilt, work);
            return "The game's code is rebuilt for your mods. Press Play.";
        });
    }

    private void setup() {
        if (busy || game == null) return;
        Uri g = game, d = dlc;
        boolean n = naga && awakening();
        // set up again: where the game is now; new: as chosen (with a card in)
        boolean card = id != null ? GameStorage.place(this, id) != GameStorage.Place.INTERNAL : toCard && GameStorage.card(this) != null;
        // set up again: only this game's file is taken (another game's would replace it)
        String again = id;
        android.content.Context app = getApplicationContext();
        run("Starting setup…", true, work -> {
            String made = ExaltSetup.run(app, g, d, n, card, again, work);
            EmblemGames.Entry madeEntry = EmblemGames.entry(made);
            work.say("Reading the game's pictures for the game list…");
            Backdrop.refresh(app, made);
            work.made = made;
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
        android.content.Context app = getApplicationContext();
        if (request == IMPORT_FILE) { chooseSlotFor(uri, saves); return; }
        if (request == IMPORT_AZAHAR) { run("Importing Azahar saves…", work -> {
            java.io.File files = app.getFilesDir();
            try (SaveArchive.Guard ignored = SaveArchive.lock(files, saves)) {
                SaveArchive.recover(files, saves);
                String extra = SaveArchive.restoreAzahar(files, saves, new GameImport.DocumentsSource(app.getContentResolver(), uri),
                        android.provider.DocumentsContract.getTreeDocumentId(uri));
                return "Azahar saves imported. Your previous saves are kept as a recovery copy." + (extra == null ? "" : "\n" + extra);
            }
        }); return; }
        if (request == EXPORT_SAVES || request == RESTORE_SAVES) run(request == EXPORT_SAVES ? "Exporting saves…" : "Restoring saves…", work -> {
            java.io.File files = app.getFilesDir();
            try (SaveArchive.Guard ignored = SaveArchive.lock(files, saves)) {
                SaveArchive.recover(files, saves);
                if (request == EXPORT_SAVES) try (java.io.OutputStream out = app.getContentResolver().openOutputStream(uri, "w")) {
                    if (out == null) throw new java.io.IOException("Cannot write the chosen file.");
                    SaveArchive.exportZip(files, saves, out);
                } else try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("Cannot read the chosen file.");
                    SaveArchive.restoreZip(files, saves, in);
                }
            }
            return request == EXPORT_SAVES ? "Saves exported." : "Saves restored. Your previous saves are kept as a recovery copy.";
        });
    }
}
